package co.dbdigital.alfred.ui.lists

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.dbdigital.alfred.lists.ItemEntity
import co.dbdigital.alfred.ui.components.AlfredTextField
import co.dbdigital.alfred.ui.components.PrimaryButton
import co.dbdigital.alfred.ui.theme.AlfredTheme

const val NOT_CONFIGURED_MESSAGE = "Connect the Alfred server in Tools to see your lists."
const val NO_LISTS_MESSAGE = "No lists yet. Ask Alfred to start one."
const val TOKEN_REJECTED_NOTE = "The Alfred server rejected the token. Check it in Tools."
const val OFFLINE_NOTE = "Offline. Showing saved lists."

/** The Lists tab: one tab per list, with progress, items and an add field for the selected one. */
@Composable
fun ListsScreen(vm: ListsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val colors = AlfredTheme.colors
    // The view model outlives trips to Tools and the app going to the background, so
    // re-sync whenever the screen comes back (overlapping calls are dropped by the VM).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }

    Column(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .imePadding(),
    ) {
        Text(
            "Lists",
            style = MaterialTheme.typography.headlineMedium,
            color = colors.text,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp),
        )
        when {
            !state.loaded -> Unit
            !state.configured -> Note(NOT_CONFIGURED_MESSAGE, colors.textMuted)
            else -> {
                if (state.tokenRejected) Note(TOKEN_REJECTED_NOTE, colors.error)
                if (state.offline) Note(OFFLINE_NOTE, colors.textMuted)
                if (state.lists.isEmpty()) {
                    Note(NO_LISTS_MESSAGE, colors.textMuted)
                } else {
                    ListTabs(state.lists.map { it.id to it.name }, state.selectedId, vm::select)
                    ListBody(
                        items = state.items,
                        onToggle = vm::setDone,
                        onDelete = vm::deleteItem,
                        onAdd = vm::addItem,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun Note(text: String, color: androidx.compose.ui.graphics.Color) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = color,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )
}

@Composable
private fun ListTabs(tabs: List<Pair<String, String>>, selectedId: String?, onSelect: (String) -> Unit) {
    val colors = AlfredTheme.colors
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        tabs.forEach { (id, name) ->
            val selected = id == selectedId
            Box(
                Modifier
                    .defaultMinSize(minHeight = 44.dp)
                    .background(if (selected) colors.surface2 else colors.background, RoundedCornerShape(14.dp))
                    .border(1.dp, if (selected) colors.outlineStrong else colors.hairline, RoundedCornerShape(14.dp))
                    .selectable(selected = selected, role = Role.Tab, onClick = { onSelect(id) })
                    .padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    name,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (selected) colors.text else colors.textMuted,
                )
            }
        }
    }
}

/** Progress line, item rows and the add field for one list; shared with the deep-link detail screen. */
@Composable
internal fun ListBody(
    items: List<ItemEntity>,
    onToggle: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onAdd: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        ProgressLine(progressOf(items), Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp)) {
            items(items, key = { it.id }) { item ->
                ItemRow(item, onToggle = { onToggle(item.id, it) }, onDelete = { onDelete(item.id) })
            }
        }
        AddItemBar(onAdd, Modifier.padding(20.dp))
    }
}

@Composable
private fun ProgressLine(progress: Progress, modifier: Modifier = Modifier) {
    val colors = AlfredTheme.colors
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${progress.done} of ${progress.total} done", style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
            Text(
                "${progress.percent}%",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.accent,
            )
        }
        Box(Modifier.fillMaxWidth().height(4.dp).background(colors.surface2, RoundedCornerShape(2.dp))) {
            Box(
                Modifier.fillMaxHeight()
                    .fillMaxWidth(progress.percent / 100f)
                    .background(colors.accent, RoundedCornerShape(2.dp)),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ItemRow(item: ItemEntity, onToggle: (Boolean) -> Unit, onDelete: () -> Unit) {
    val colors = AlfredTheme.colors
    val dismiss = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value != SwipeToDismissBoxValue.Settled) onDelete()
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
            ) { Text("Delete", color = colors.error, style = MaterialTheme.typography.bodyMedium) }
        },
    ) {
        Column(Modifier.background(colors.background)) {
            Row(
                Modifier.fillMaxWidth().defaultMinSize(minHeight = 56.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 44dp touch target around the 24dp round check.
                Box(
                    Modifier.size(44.dp)
                        .toggleable(value = item.done, role = Role.Checkbox, onValueChange = onToggle)
                        .semantics { contentDescription = item.text },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(24.dp)
                            .background(if (item.done) colors.accent else colors.background, CircleShape)
                            .border(1.5.dp, if (item.done) colors.accent else colors.outlineStrong, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (item.done) {
                            Icon(Icons.Outlined.Check, contentDescription = null, tint = colors.onAccent, modifier = Modifier.size(16.dp))
                        }
                    }
                }
                Text(
                    item.text,
                    style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (item.done) TextDecoration.LineThrough else null,
                    color = if (item.done) colors.textFaint else colors.text,
                    modifier = Modifier.weight(1f).padding(start = 6.dp, top = 8.dp, bottom = 8.dp),
                )
            }
            HorizontalDivider(color = colors.hairline)
        }
    }
}

@Composable
private fun AddItemBar(onAdd: (String) -> Unit, modifier: Modifier = Modifier) {
    var draft by rememberSaveable { mutableStateOf("") }
    fun submit() {
        if (draft.isNotBlank()) {
            onAdd(draft)
            draft = ""
        }
    }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        AlfredTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.weight(1f),
            placeholder = "Add an item",
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
        )
        PrimaryButton("Add", onClick = { submit() }, enabled = draft.isNotBlank())
    }
}
