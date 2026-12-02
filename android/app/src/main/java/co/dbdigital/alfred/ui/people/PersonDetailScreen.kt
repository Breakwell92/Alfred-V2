package co.dbdigital.alfred.ui.people

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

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
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Birthday", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Picker(day?.toString() ?: "Day", (1..(month?.let(::daysInMonth) ?: 31)).toList(), { it.toString() }, onDay)
            Picker(month?.let(::monthName) ?: "Month", (1..12).toList(), ::monthName, onMonth)
            OutlinedTextField(
                value = year,
                onValueChange = { onYear(it.filter(Char::isDigit).take(4)) },
                label = { Text("Year (optional)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
        }
        if (error != null) Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun Picker(label: String, options: List<Int>, show: (Int) -> String, onPick: (Int?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        OutlinedButton(onClick = { open = true }) { Text(label) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("None") }, onClick = { open = false; onPick(null) })
            options.forEach { o -> DropdownMenuItem(text = { Text(show(o)) }, onClick = { open = false; onPick(o) }) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonDetailScreen(onBack: () -> Unit, vm: PersonDetailViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val birthdayMessage by vm.birthdayMessage.collectAsStateWithLifecycle()
    val draft by vm.draft.collectAsStateWithLifecycle()
    val baseline by vm.baseline.collectAsStateWithLifecycle()
    val confirmingDelete by vm.pendingDelete.collectAsStateWithLifecycle()
    // Deleted here, by Alfred or on another device: nothing left to show.
    LaunchedEffect(state.loaded, state.person == null) {
        if (state.loaded && state.person == null) onBack()
    }
    val person = state.person

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Back") }
            Text(person?.name.orEmpty(), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = vm::requestDelete, enabled = person != null) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
        }
        val edit = draft
        if (person == null || edit == null) return@Column
        val changed = edit != baseline && edit.name.isNotBlank()

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = edit.name,
                onValueChange = { vm.edit(edit.copy(name = it)); vm.clearMessage() },
                label = { Text("Name") },
                singleLine = true,
                isError = message != null,
                supportingText = message?.let { { Text(it) } },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = edit.relationship,
                onValueChange = { vm.edit(edit.copy(relationship = it)) },
                label = { Text("Relationship") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = edit.nicknames,
                onValueChange = { vm.edit(edit.copy(nicknames = it)) },
                label = { Text("Nicknames (comma-separated)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            BirthdayFields(
                edit.month, edit.day, edit.year,
                onMonth = { vm.edit(edit.copy(month = it)) },
                onDay = { vm.edit(edit.copy(day = it)) },
                onYear = { vm.edit(edit.copy(year = it)) },
                error = birthdayMessage,
            )
            OutlinedTextField(
                value = edit.notes,
                onValueChange = { vm.edit(edit.copy(notes = it)) },
                label = { Text("Notes") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { vm.save(edit) }, enabled = changed, modifier = Modifier.fillMaxWidth()) { Text("Save") }

            Text("Gift ideas", style = MaterialTheme.typography.titleMedium)
            var giftDraft by rememberSaveable { mutableStateOf("") }
            fun submit() {
                if (giftDraft.isNotBlank()) {
                    vm.addGiftIdea(giftDraft)
                    giftDraft = ""
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = giftDraft,
                    onValueChange = { giftDraft = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("Add a gift idea") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
                Button(onClick = { submit() }, enabled = giftDraft.isNotBlank()) { Text("Add") }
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
                            ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                        },
                    ) {
                        Row(
                            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = gift.bought, onCheckedChange = { vm.setBought(gift.id, it) })
                            Text(
                                gift.idea,
                                style = MaterialTheme.typography.bodyLarge,
                                textDecoration = if (gift.bought) TextDecoration.LineThrough else null,
                                color = if (gift.bought) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmingDelete && person != null) {
        DeletePersonDialog(person.name, onConfirm = vm::confirmDelete, onCancel = vm::cancelDelete)
    }
}
