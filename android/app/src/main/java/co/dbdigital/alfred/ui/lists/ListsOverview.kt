package co.dbdigital.alfred.ui.lists

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

const val NOT_CONFIGURED_MESSAGE = "Connect the Alfred server in Settings to see your lists."
const val NO_LISTS_MESSAGE = "No lists yet. Ask Alfred to create one."
const val TOKEN_REJECTED_NOTE = "The Alfred server rejected the token. Check it in Settings."
const val OFFLINE_NOTE = "Offline. Showing saved lists."

/** The lists section of the home screen. */
@Composable
fun ListsOverview(onOpenList: (String) -> Unit, vm: ListsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    // The view model outlives trips to Settings and the app going to the background, so
    // re-sync whenever the screen comes back (overlapping calls are dropped by the VM).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Lists", style = MaterialTheme.typography.titleMedium)
        when {
            !state.loaded -> Unit
            !state.configured -> Text(NOT_CONFIGURED_MESSAGE, style = MaterialTheme.typography.bodyMedium)
            else -> {
                if (state.tokenRejected) Text(TOKEN_REJECTED_NOTE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (state.offline) Text(OFFLINE_NOTE, style = MaterialTheme.typography.bodySmall)
                if (state.lists.isEmpty()) Text(NO_LISTS_MESSAGE, style = MaterialTheme.typography.bodyMedium)
                state.lists.forEach { list ->
                    Card(Modifier.fillMaxWidth().clickable { onOpenList(list.id) }) {
                        Text(
                            "${list.name} (${list.openCount})",
                            Modifier.padding(16.dp),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                }
            }
        }
    }
}
