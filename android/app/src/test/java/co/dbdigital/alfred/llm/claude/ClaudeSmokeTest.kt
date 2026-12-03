package co.dbdigital.alfred.llm.claude

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import co.dbdigital.alfred.data.FakeKeyCipher
import co.dbdigital.alfred.data.SettingsRepository
import co.dbdigital.alfred.llm.Message
import co.dbdigital.alfred.llm.Part
import co.dbdigital.alfred.llm.Role
import co.dbdigital.alfred.llm.SystemPrompt
import co.dbdigital.alfred.tools.ConfirmOutcome
import co.dbdigital.alfred.tools.ConfirmationHandler
import co.dbdigital.alfred.tools.LocalToolSource
import co.dbdigital.alfred.tools.ToolLoop
import co.dbdigital.alfred.tools.ToolRegistry
import co.dbdigital.alfred.tools.local.time.GetCurrentTimeTool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Clock
import java.time.ZonedDateTime

/** Live call to the Messages API. Skipped unless ALFRED_LIVE_KEY is set; never run in CI. */
class ClaudeSmokeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun tearDown() { scope.cancel() }

    @Test fun answersTheTimeThroughToolLoop() = runBlocking {
        val key = System.getenv("ALFRED_LIVE_KEY")
        assumeTrue("ALFRED_LIVE_KEY not set", key != null)

        val dataStore = PreferenceDataStoreFactory.create(scope = scope) { File(tmp.newFolder(), "s.preferences_pb") }
        val settings = SettingsRepository(dataStore, FakeKeyCipher()).apply { setApiKey(key) }
        val clock = Clock.systemDefaultZone()
        val registry = ToolRegistry(listOf(LocalToolSource(setOf(GetCurrentTimeTool(clock)))))
        val loop = ToolLoop(ClaudeProvider(settings), registry)

        val now = ZonedDateTime.now(clock)
        val outcome = loop.run(
            listOf(Message(Role.USER, listOf(Part.Text("What's the time?")))),
            SystemPrompt.STATIC,
            SystemPrompt.dynamic(now),
            ConfirmationHandler { ConfirmOutcome.No },
        )

        println("Alfred: ${outcome.replyText}")
        val hour24 = now.hour.toString()
        val hour12 = ((now.hour + 11) % 12 + 1).toString()
        assertTrue(outcome.replyText, outcome.replyText.contains(hour24) || outcome.replyText.contains(hour12))
    }
}
