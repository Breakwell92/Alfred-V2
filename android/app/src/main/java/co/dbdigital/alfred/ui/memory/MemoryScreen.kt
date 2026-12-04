package co.dbdigital.alfred.ui.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.dbdigital.alfred.lists.FactEntity
import co.dbdigital.alfred.ui.components.AlfredTextField
import co.dbdigital.alfred.ui.theme.AlfredTheme
import java.time.ZoneId

private val FILTERS = listOf(FactFilter.ALL to "All", FactFilter.SAID to "Said", FactFilter.EXTRACTED to "Extracted")

/** The Memory tab: what Alfred knows, filtered by where it learned it, searchable, with edit on tap and swipe to forget. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryScreen(vm: MemoryViewModel = hiltViewModel()) {
    val colors = AlfredTheme.colors
    val state by vm.state.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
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
        containerColor = colors.background,
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
    ) { inner ->
        Column(
            Modifier.fillMaxSize()
                .padding(inner)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(horizontal = 20.dp),
        ) {
            Column(Modifier.padding(top = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Memory", style = MaterialTheme.typography.headlineMedium, color = colors.text)
                Text(
                    "What Alfred knows about you, and where it learned it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textMuted,
                )
            }
            Row(Modifier.selectableGroup().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FILTERS.forEach { (value, label) ->
                    FilterPill(label, selected = filter == value, onClick = { vm.setFilter(value) })
                }
            }
            AlfredTextField(
                value = query,
                onValueChange = vm::setQuery,
                modifier = Modifier.fillMaxWidth(),
                placeholder = "Search memory",
            )
            if (state.loaded && !state.hasFacts) {
                Text(
                    NO_FACTS_MESSAGE,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textMuted,
                    modifier = Modifier.padding(top = 16.dp),
                )
            } else if (state.loaded && state.rows.isEmpty()) {
                Text(
                    "Nothing matches that.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textMuted,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            val zone = remember { ZoneId.systemDefault() }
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
                            ) { Text("Forget", color = colors.error) }
                        },
                    ) {
                        Column(Modifier.fillMaxWidth().background(colors.background)) {
                            FactItem(row, zone, onClick = { vm.startEdit(row.fact) })
                            HorizontalDivider(color = colors.hairline)
                        }
                    }
                }
            }
        }
    }

    editing?.let { fact -> EditFactDialog(fact, onSave = vm::saveEdit, onCancel = vm::cancelEdit) }
}

@Composable
private fun FilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = AlfredTheme.colors
    val shape = RoundedCornerShape(999.dp)
    Box(
        Modifier
            .defaultMinSize(minHeight = 44.dp)
            .background(if (selected) colors.accentSoft else colors.surface, shape)
            .border(1.dp, if (selected) colors.accentLine else colors.hairline, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = if (selected) colors.accent else colors.textMuted,
        )
    }
}

@Composable
private fun FactItem(row: FactRow, zone: ZoneId, onClick: () -> Unit) {
    val colors = AlfredTheme.colors
    val fact = row.fact
    Row(
        Modifier.fillMaxWidth()
            .defaultMinSize(minHeight = 58.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(fact.value, style = MaterialTheme.typography.bodyLarge, color = colors.text)
            Text(
                listOfNotNull(row.title, row.personName, factSubtitle(fact, zone)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
            )
        }
        if (fact.pinned) {
            Icon(Icons.Outlined.PushPin, contentDescription = "Pinned", tint = colors.textMuted, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun EditFactDialog(fact: FactEntity, onSave: (String, Boolean) -> Unit, onCancel: () -> Unit) {
    val colors = AlfredTheme.colors
    var value by remember(fact.id) { mutableStateOf(fact.value) }
    var pinned by remember(fact.id) { mutableStateOf(fact.pinned) }
    val changed = value.trim() != fact.value || pinned != fact.pinned
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = colors.surface,
        titleContentColor = colors.text,
        textContentColor = colors.text,
        title = { Text(humaniseKey(fact.key)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AlfredTextField(value = value, onValueChange = { value = it }, label = "Value", modifier = Modifier.fillMaxWidth())
                Row(
                    Modifier.fillMaxWidth()
                        .defaultMinSize(minHeight = 44.dp)
                        .toggleable(value = pinned, role = Role.Switch, onValueChange = { pinned = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Pinned", color = colors.text, modifier = Modifier.weight(1f))
                    Switch(
                        checked = pinned,
                        onCheckedChange = null,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = colors.text,
                            checkedTrackColor = colors.outlineStrong,
                            checkedBorderColor = colors.textMuted,
                            uncheckedThumbColor = colors.textMuted,
                            uncheckedTrackColor = colors.surface2,
                            uncheckedBorderColor = colors.outlineStrong,
                        ),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(value, pinned) }, enabled = value.isNotBlank() && changed) {
                Text("Save", color = if (value.isNotBlank() && changed) colors.accent else colors.textFaint)
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel", color = colors.text) } },
    )
}
