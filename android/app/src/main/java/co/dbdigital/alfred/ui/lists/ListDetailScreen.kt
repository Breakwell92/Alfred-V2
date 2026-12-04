package co.dbdigital.alfred.ui.lists

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.dbdigital.alfred.ui.theme.AlfredTheme

/** One list on its own screen, reached by deep link; the tabbed Lists screen is the main path. */
@Composable
fun ListDetailScreen(onBack: () -> Unit, vm: ListDetailViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val colors = AlfredTheme.colors
    // The list was deleted on the server: nothing left to show here.
    LaunchedEffect(state.loaded, state.name) {
        if (state.loaded && state.name == null) onBack()
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Back", color = colors.accent) }
            Text(state.name.orEmpty(), style = MaterialTheme.typography.headlineMedium, color = colors.text)
        }
        ListBody(
            items = state.items,
            onToggle = vm::setDone,
            onDelete = vm::deleteItem,
            onAdd = vm::addItem,
            modifier = Modifier.weight(1f),
        )
    }
}
