package co.dbdigital.alfred.ui.people

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.dbdigital.alfred.ui.components.AlfredCard
import co.dbdigital.alfred.ui.components.AlfredListRow
import co.dbdigital.alfred.ui.components.AlfredTextField
import co.dbdigital.alfred.ui.components.SecondaryButton
import co.dbdigital.alfred.ui.components.SectionLabel
import co.dbdigital.alfred.ui.home.UpcomingBirthday
import co.dbdigital.alfred.ui.home.daysText
import co.dbdigital.alfred.ui.home.upcomingBirthdays
import co.dbdigital.alfred.ui.theme.AlfredTheme
import java.time.LocalDate

/** The first letter of [name] on a surface2 circle. */
@Composable
fun PersonAvatar(name: String, size: Dp, modifier: Modifier = Modifier) {
    val colors = AlfredTheme.colors
    Box(
        modifier.size(size).background(colors.surface2, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.trim().take(1).uppercase(),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.text,
        )
    }
}

/** The People tab: coming-up birthdays, then everyone, with search, an add button and swipe to delete. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleScreen(onOpenPerson: (String) -> Unit, vm: PeopleViewModel = hiltViewModel()) {
    val colors = AlfredTheme.colors
    val state by vm.state.collectAsStateWithLifecycle()
    val pending by vm.pendingDelete.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(state.people, query) { filterPeople(state.people, query) }
    val coming = remember(state.people) { upcomingBirthdays(state.people, LocalDate.now(), 3) }

    Column(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 20.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("People", style = MaterialTheme.typography.headlineMedium, color = colors.text, modifier = Modifier.weight(1f))
            SecondaryButton("+ Add", onClick = { adding = true })
        }
        AlfredTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = "Search people",
        )
        if (state.loaded && state.people.isEmpty()) {
            Text(
                NO_PEOPLE_MESSAGE,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textMuted,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            if (coming.isNotEmpty() && query.isBlank()) {
                item(key = "coming-up") {
                    Column(Modifier.padding(top = 20.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionLabel("Coming up")
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            coming.forEachIndexed { index, birthday ->
                                ComingUpCard(birthday, highlighted = index == 0, onClick = { onOpenPerson(birthday.personId) })
                            }
                        }
                    }
                }
            }
            if (shown.isNotEmpty()) {
                item(key = "everyone") { SectionLabel("Family & friends", Modifier.padding(top = 20.dp, bottom = 4.dp)) }
            } else if (state.people.isNotEmpty()) {
                item(key = "no-match") {
                    Text(
                        "No one matches that.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textMuted,
                        modifier = Modifier.padding(top = 20.dp),
                    )
                }
            }
            items(shown, key = { it.id }) { person ->
                val dismiss = rememberSwipeToDismissBoxState(
                    confirmValueChange = { value ->
                        if (value != SwipeToDismissBoxValue.Settled) vm.requestDelete(person)
                        // Snap back: the row only goes once the delete is confirmed.
                        false
                    },
                )
                SwipeToDismissBox(
                    state = dismiss,
                    enableDismissFromStartToEnd = false,
                    backgroundContent = {
                        Row(
                            Modifier.fillMaxSize().padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) { Text("Delete", color = colors.error) }
                    },
                ) {
                    Column(Modifier.fillMaxWidth().background(colors.background)) {
                        AlfredListRow(
                            title = person.name,
                            subtitle = person.relationship?.takeIf { it.isNotBlank() },
                            leading = { PersonAvatar(person.name, 40.dp) },
                            onClick = { onOpenPerson(person.id) },
                        )
                        HorizontalDivider(color = colors.hairline)
                    }
                }
            }
        }
    }

    if (adding) AddPersonSheet(vm = vm, onDismiss = { adding = false })

    pending?.let { person ->
        DeletePersonDialog(person.name, onConfirm = vm::confirmDelete, onCancel = vm::cancelDelete)
    }
}

@Composable
private fun ComingUpCard(birthday: UpcomingBirthday, highlighted: Boolean, onClick: () -> Unit) {
    val colors = AlfredTheme.colors
    AlfredCard(Modifier.width(160.dp), highlighted = highlighted, onClick = onClick) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PersonAvatar(birthday.name, 40.dp)
            Text(
                daysText(birthday.days),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.accent,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(birthday.name, style = MaterialTheme.typography.titleMedium, color = colors.text)
            Text(birthdayLine(birthday.date), style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
        }
    }
}

@Composable
fun DeletePersonDialog(name: String, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val colors = AlfredTheme.colors
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = colors.surface,
        textContentColor = colors.text,
        text = { Text(deleteQuestion(name)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete", color = colors.error) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel", color = colors.text) } },
    )
}
