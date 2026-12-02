package co.dbdigital.alfred.lists

import co.dbdigital.alfred.di.ApplicationScope
import co.dbdigital.alfred.remote.McpToolSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Pulls the server's changes into the app once a conversation that used the server's tools ends. */
@Singleton
class ListSyncTrigger @Inject constructor(
    private val remote: McpToolSource,
    private val lists: ListsRepository,
    @ApplicationScope private val scope: CoroutineScope,
) {
    fun onConversationEnded() {
        if (remote.consumeUsedListTool()) scope.launch { lists.requestSync() }
    }
}
