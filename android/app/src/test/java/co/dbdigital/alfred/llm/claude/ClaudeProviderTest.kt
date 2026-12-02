package co.dbdigital.alfred.llm.claude

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import co.dbdigital.alfred.data.FakeKeyCipher
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.llm.Conversation
import co.dbdigital.alfred.llm.LlmError
import co.dbdigital.alfred.llm.Message
import co.dbdigital.alfred.llm.Part
import co.dbdigital.alfred.llm.Role
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ClaudeProviderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun tearDown() { scope.cancel() }

    @Test fun missingKeyThrowsBeforeNetwork() = runBlocking {
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) { File(tmp.newFolder(), "s.preferences_pb") }
        val provider = ClaudeProvider(SettingsRepository(dataStore, FakeKeyCipher()))
        val conv = Conversation("s", "d", listOf(Message(Role.USER, listOf(Part.Text("Hi")))), emptyList())

        try {
            provider.complete(conv)
            fail("expected MissingApiKey")
        } catch (e: LlmError) {
            assertEquals(LlmError.MissingApiKey, e)
        }
    }
}
