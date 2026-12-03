package co.dbdigital.alfred.ui.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.dbdigital.alfred.lists.FactEntity

/** The Memory tab: what Alfred knows, searchable, with edit on tap and swipe to forget. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryScreen(vm: MemoryViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val extractedOnly by vm.extractedOnly.collectAsStateWithLifecycle()
    val editing by vm.editing.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            vm.clearMessage()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
    ) { inner ->
        Column(
            Modifier.fillMaxSize()
                .padding(inner)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(horizontal = 16.dp),
        ) {
            Text("Memory", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(vertical = 8.dp))
            OutlinedTextField(
                value = query,
                onValueChange = vm::setQuery,
                label = { Text("Search") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            FilterChip(
                selected = extractedOnly,
                onClick = { vm.setExtractedOnly(!extractedOnly) },
                label = { Text("Extracted only") },
                modifier = Modifier.padding(vertical = 8.dp),
            )
            if (state.loaded && state.rows.isEmpty() && !state.hasFacts) {
                Text(NO_FACTS_MESSAGE, style = MaterialTheme.typography.bodyMedium)
            }
            val now = remember(state) { System.currentTimeMillis() }
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(state.rows, key = { it.fact.id }) { row ->
                    val dismiss = rememberSwipeToDismissBoxState(
                        confirmValueChange = { value ->
                            if (value != SwipeToDismissBoxValue.Settled) vm.delete(row.fact)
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
                            ) { Text("Forget", color = MaterialTheme.colorScheme.error) }
                        },
                    ) {
                        FactItem(row, now, onClick = { vm.startEdit(row.fact) })
                    }
                }
            }
        }
    }

    editing?.let { fact -> EditFactDialog(fact, onSave = vm::saveEdit, onCancel = vm::cancelEdit) }
}

@Composable
private fun FactItem(row: FactRow, now: Long, onClick: () -> Unit) {
    val fact = row.fact
    Column(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(row.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (fact.pinned) Text("📌", modifier = Modifier.padding(end = 8.dp))
            AssistChip(onClick = onClick, label = { Text(if (fact.source == "extracted") "Extracted" else "Said") })
        }
        Text(fact.value, style = MaterialTheme.typography.bodyMedium)
        row.personName?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            updatedLabel(fact.updatedAt, now),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun EditFactDialog(fact: FactEntity, onSave: (String, Boolean) -> Unit, onCancel: () -> Unit) {
    var value by remember(fact.id) { mutableStateOf(fact.value) }
    var pinned by remember(fact.id) { mutableStateOf(fact.pinned) }
    val changed = value.trim() != fact.value || pinned != fact.pinned
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(humaniseKey(fact.key)) },
        text = {
            Column {
                OutlinedTextField(value = value, onValueChange = { value = it }, label = { Text("Value") }, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Pinned", modifier = Modifier.weight(1f))
                    Switch(checked = pinned, onCheckedChange = { pinned = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(value, pinned) }, enabled = value.isNotBlank() && changed) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
