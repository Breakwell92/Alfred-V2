package co.dbdigital.alfred.ui.people

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.dbdigital.alfred.lists.FactEntity
import co.dbdigital.alfred.ui.components.AlfredCard
import co.dbdigital.alfred.ui.components.AlfredTextField
import co.dbdigital.alfred.ui.components.PrimaryButton
import co.dbdigital.alfred.ui.components.SecondaryButton
import co.dbdigital.alfred.ui.components.SectionLabel
import co.dbdigital.alfred.ui.home.daysText
import co.dbdigital.alfred.ui.home.upcomingBirthdays
import co.dbdigital.alfred.ui.memory.humaniseKey
import co.dbdigital.alfred.ui.theme.AlfredTheme
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val fullDateFormat = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)

/** Day and month dropdowns (each with "None") plus an optional year. Clearing both removes the birthday; one without the other is an error. */
@Composable
fun BirthdayFields(
    month: Int?,
    day: Int?,
    year: String,
    onMonth: (Int?) -> Unit,
    onDay: (Int?) -> Unit,
    onYear: (String) -> Unit,
    error: String? = null,
) {
    val colors = AlfredTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Birthday", style = MaterialTheme.typography.labelLarge, color = colors.textMuted)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Picker(day?.toString() ?: "Day", (1..(month?.let(::daysInMonth) ?: 31)).toList(), { it.toString() }, onDay)
            Picker(month?.let(::monthName) ?: "Month", (1..12).toList(), ::monthName, onMonth)
            AlfredTextField(
                value = year,
                onValueChange = { onYear(it.filter(Char::isDigit).take(4)) },
                label = "Year (optional)",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
        }
        if (error != null) Text(error, style = MaterialTheme.typography.bodySmall, color = colors.error)
    }
}

@Composable
private fun Picker(label: String, options: List<Int>, show: (Int) -> String, onPick: (Int?) -> Unit) {
    val colors = AlfredTheme.colors
    var open by remember { mutableStateOf(false) }
    Column {
        SecondaryButton(label, onClick = { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = colors.surface2) {
            DropdownMenuItem(text = { Text("None", color = colors.textMuted) }, onClick = { open = false; onPick(null) })
            options.forEach { o ->
                DropdownMenuItem(text = { Text(show(o), color = colors.text) }, onClick = { open = false; onPick(o) })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PersonDetailScreen(onBack: () -> Unit, vm: PersonDetailViewModel = hiltViewModel()) {
    val colors = AlfredTheme.colors
    val state by vm.state.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val birthdayMessage by vm.birthdayMessage.collectAsStateWithLifecycle()
    val draft by vm.draft.collectAsStateWithLifecycle()
    val baseline by vm.baseline.collectAsStateWithLifecycle()
    val confirmingDelete by vm.pendingDelete.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf(false) }
    // Deleted here, by Alfred or on another device: nothing left to show.
    LaunchedEffect(state.loaded, state.person == null) {
        if (state.loaded && state.person == null) onBack()
    }
    val person = state.person

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.defaultMinSize(minHeight = 44.dp).clickable(onClick = onBack).semantics { contentDescription = "Back to People" },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null, tint = colors.text)
                Text(
                    "People",
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = colors.text,
                    modifier = Modifier.padding(start = 4.dp, end = 8.dp),
                )
            }
            Box(Modifier.weight(1f))
            IconButton(onClick = { editing = !editing }, enabled = person != null, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Outlined.Edit, contentDescription = "Edit person", tint = if (editing) colors.accent else colors.text)
            }
            TextButton(onClick = vm::requestDelete, enabled = person != null, modifier = Modifier.defaultMinSize(minHeight = 44.dp)) {
                Text("Delete", color = colors.error)
            }
        }
        val edit = draft
        if (person == null || edit == null) return@Column
        val changed = edit != baseline && edit.name.isNotBlank()
        val birthday = remember(person) { upcomingBirthdays(listOf(person), LocalDate.now(), 1).firstOrNull() }

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                PersonAvatar(person.name, 64.dp)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(person.name, style = MaterialTheme.typography.headlineMedium, color = colors.text)
                    person.relationship?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
                    }
                }
            }

            if (birthday != null) {
                AlfredCard(Modifier.fillMaxWidth(), highlighted = true) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            SectionLabel("Birthday", live = false)
                            Text(
                                birthday.date.format(fullDateFormat),
                                style = MaterialTheme.typography.titleLarge,
                                color = colors.text,
                            )
                        }
                        Text(
                            daysText(birthday.days),
                            style = MaterialTheme.typography.titleLarge,
                            color = colors.accent,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
            }

            Column {
                SectionLabel("Gift ideas", Modifier.padding(bottom = 8.dp))
                var giftDraft by rememberSaveable { mutableStateOf("") }
                fun submit() {
                    if (giftDraft.isNotBlank()) {
                        vm.addGiftIdea(giftDraft)
                        giftDraft = ""
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    AlfredTextField(
                        value = giftDraft,
                        onValueChange = { giftDraft = it },
                        modifier = Modifier.weight(1f),
                        placeholder = "Add a gift idea",
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submit() }),
                    )
                    SecondaryButton("Add", onClick = { submit() }, enabled = giftDraft.isNotBlank())
                }
                state.gifts.forEach { gift ->
                    key(gift.id) {
                        val dismiss = rememberSwipeToDismissBoxState(
                            confirmValueChange = { value ->
                                if (value != SwipeToDismissBoxValue.Settled) vm.deleteGiftIdea(gift.id)
                                value != SwipeToDismissBoxValue.Settled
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
                                Row(
                                    Modifier.fillMaxWidth().defaultMinSize(minHeight = 56.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    // 44dp touch target around the 24dp round check.
                                    Box(
                                        Modifier.size(44.dp)
                                            .toggleable(value = gift.bought, role = Role.Checkbox, onValueChange = { vm.setBought(gift.id, it) })
                                            .semantics { contentDescription = gift.idea },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box(
                                            Modifier.size(24.dp)
                                                .background(if (gift.bought) colors.accent else colors.background, CircleShape)
                                                .border(1.5.dp, if (gift.bought) colors.accent else colors.outlineStrong, CircleShape),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (gift.bought) {
                                                Icon(Icons.Outlined.Check, contentDescription = null, tint = colors.onAccent, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                    Text(
                                        gift.idea,
                                        style = MaterialTheme.typography.bodyLarge,
                                        textDecoration = if (gift.bought) TextDecoration.LineThrough else null,
                                        color = if (gift.bought) colors.textFaint else colors.text,
                                        modifier = Modifier.weight(1f).padding(start = 6.dp, top = 8.dp, bottom = 8.dp),
                                    )
                                }
                                HorizontalDivider(color = colors.hairline)
                            }
                        }
                    }
                }
            }

            if (state.facts.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionLabel("Things to remember")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.facts.forEach { FactChip(it) }
                    }
                }
            }

            if (editing) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionLabel("Edit")
                    AlfredTextField(
                        value = edit.name,
                        onValueChange = { vm.edit(edit.copy(name = it)); vm.clearMessage() },
                        label = "Name",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error) }
                    AlfredTextField(
                        value = edit.relationship,
                        onValueChange = { vm.edit(edit.copy(relationship = it)) },
                        label = "Relationship",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    AlfredTextField(
                        value = edit.nicknames,
                        onValueChange = { vm.edit(edit.copy(nicknames = it)) },
                        label = "Nicknames (comma-separated)",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    BirthdayFields(
                        edit.month, edit.day, edit.year,
                        onMonth = { vm.edit(edit.copy(month = it)) },
                        onDay = { vm.edit(edit.copy(day = it)) },
                        onYear = { vm.edit(edit.copy(year = it)) },
                        error = birthdayMessage,
                    )
                    AlfredTextField(
                        value = edit.notes,
                        onValueChange = { vm.edit(edit.copy(notes = it)) },
                        label = "Notes",
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    PrimaryButton("Save", onClick = { vm.save(edit) }, enabled = changed, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }

    if (confirmingDelete && person != null) {
        DeletePersonDialog(person.name, onConfirm = vm::confirmDelete, onCancel = vm::cancelDelete)
    }
}

@Composable
private fun FactChip(fact: FactEntity) {
    val colors = AlfredTheme.colors
    Text(
        "${humaniseKey(fact.key)}: ${fact.value}",
        style = MaterialTheme.typography.bodySmall,
        color = colors.text,
        modifier = Modifier
            .background(colors.surface, RoundedCornerShape(12.dp))
            .border(1.dp, colors.hairline, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}
