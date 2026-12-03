package co.dbdigital.alfred.memory

import android.app.Application
import co.dbdigital.alfred.lists.FactEntity
import co.dbdigital.alfred.lists.PendingExtractionEntity
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.lists.SyncResponse
import co.dbdigital.alfred.lists.SyncTestEnv
import co.dbdigital.alfred.lists.serverFact
import co.dbdigital.alfred.lists.serverPerson
import co.dbdigital.alfred.llm.LlmError
import co.dbdigital.alfred.llm.Message
import co.dbdigital.alfred.llm.Part
import co.dbdigital.alfred.llm.Role
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class FakeFactExtractor(var reply: suspend (String) -> List<ExtractedFact> = { emptyList() }) : FactExtractor {
    val calls = mutableListOf<Triple<String, List<FactEntity>, List<PersonEntity>>>()

    override suspend fun extract(transcript: String, existing: List<FactEntity>, people: List<PersonEntity>): List<ExtractedFact> {
        calls += Triple(transcript, existing, people)
        return reply(transcript)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ExtractionWorkerTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var env: SyncTestEnv
    private lateinit var memory: MemoryRepository
    private lateinit var extractor: FakeFactExtractor
    private lateinit var runner: ExtractionRunner
    private var syncRequests = 0
    private var scheduled = 0
    private val pending get() = env.db.pendingExtractionDao()

    @Before fun setUp() {
        env = SyncTestEnv(tmp)
        memory = MemoryRepository(env.db.factsDao(), env.db.peopleDao(), env.engine, clock = { env.now })
        extractor = FakeFactExtractor()
        runner = ExtractionRunner(pending, extractor, memory, requestSync = { syncRequests++ }, syncNow = { env.engine.sync() })
    }

    @After fun tearDown() = env.close()

    private suspend fun queue(transcript: String = "Dan: My car reg is XY34 ZZZ") =
        pending.insert(PendingExtractionEntity(transcript = transcript, createdAt = env.now))

    private fun queueOf() = ExtractionQueue(pending, scheduler = { scheduled++ }, clock = { env.now })

    @Test fun extractsAndUpdatesExistingKey() = runBlocking {
        env.syncWith(SyncResponse(3, facts = listOf(serverFact("F1", "car_reg", "AB12 CDE", 3, pinned = true))))
        queue()
        extractor.reply = { listOf(ExtractedFact("car_reg", "XY34 ZZZ", null)) }

        assertEquals(ExtractionRunner.Outcome.Done, runner.run())

        val fact = memory.facts().first().single()
        assertEquals("F1", fact.id)
        assertEquals("XY34 ZZZ", fact.value)
        assertEquals("extracted", fact.source)
        assertTrue(fact.pinned)
        // The prompt saw the existing fact.
        assertEquals("car_reg", extractor.calls.single().second.single().key)
        assertEquals("Dan: My car reg is XY34 ZZZ", extractor.calls.single().first)
    }

    @Test fun emptyResultWritesNothing() = runBlocking {
        queue()
        assertEquals(ExtractionRunner.Outcome.Done, runner.run())

        assertTrue(memory.facts().first().isEmpty())
        assertTrue(pending.all().isEmpty())
    }

    @Test fun extractedFactForDeletedKeyCreatesNewRow() = runBlocking {
        env.syncWith(SyncResponse(3, facts = listOf(serverFact("F1", "car_reg", "AB12 CDE", 3, deletedAt = 50))))
        queue()
        extractor.reply = { listOf(ExtractedFact("car_reg", "XY34 ZZZ", null)) }

        runner.run()

        val fact = memory.facts().first().single()
        assertNotEquals("F1", fact.id)
        assertEquals("XY34 ZZZ", fact.value)
        assertEquals(50L, env.db.factsDao().factRow("F1")!!.deletedAt)
    }

    @Test fun linksMatchedPersonOnly() = runBlocking {
        env.syncWith(
            SyncResponse(3, people = listOf(serverPerson("P1", "Kate", 1, relationship = "sister"), serverPerson("P2", "Tom", 2))),
        )
        queue()
        extractor.reply = {
            listOf(
                ExtractedFact("kate_shoe_size", "6", "my sister"),
                ExtractedFact("bob_shoe_size", "9", "Bob"),
            )
        }

        runner.run()

        val facts = memory.facts().first().associateBy { it.key }
        assertEquals("P1", facts.getValue("kate_shoe_size").personId)
        assertEquals(null, facts.getValue("bob_shoe_size").personId)
        assertEquals(2, env.db.peopleDao().livePeopleNow().size)
    }

    @Test fun skipsWhatPeopleAlreadyHolds() = runBlocking {
        env.syncWith(SyncResponse(3, people = listOf(serverPerson("P1", "Rachel", 1, relationship = "mother"))))
        queue()
        extractor.reply = {
            listOf(
                ExtractedFact("mother_name", "Rachel", null),
                ExtractedFact("rachel_birthday", "29th of June", "Rachel"),
                ExtractedFact("rachel_shoe_size", "5", "Rachel"),
            )
        }

        runner.run()

        assertEquals(listOf("rachel_shoe_size"), memory.facts().first().map { it.key })
    }

    @Test fun transcriptDeletedAfterSuccess() = runBlocking {
        queue("Dan: first")
        queue("Dan: second")
        extractor.reply = { t -> listOf(ExtractedFact(if (t.contains("first")) "a" else "b", "1", null)) }

        assertEquals(ExtractionRunner.Outcome.Done, runner.run())

        assertEquals(listOf("Dan: first", "Dan: second"), extractor.calls.map { it.first })
        assertTrue(pending.all().isEmpty())
        assertEquals(setOf("a", "b"), memory.facts().first().map { it.key }.toSet())
        assertTrue(syncRequests >= 1)
    }

    @Test fun droppedAfterThreeFailures() = runBlocking {
        queue()
        extractor.reply = { throw LlmError.Network }

        assertEquals(ExtractionRunner.Outcome.Retry, runner.run())
        assertEquals(1, pending.all().single().attempts)
        assertEquals(ExtractionRunner.Outcome.Retry, runner.run())
        assertEquals(2, pending.all().single().attempts)
        assertEquals(ExtractionRunner.Outcome.Done, runner.run())

        assertTrue(pending.all().isEmpty())
        assertTrue(memory.facts().first().isEmpty())
    }

    @Test fun malformedExtractionCountsAsFailure() = runBlocking {
        queue()
        extractor.reply = { parseExtractedFacts("""{"facts":[{"key":"car_reg"}]}""") }

        assertEquals(ExtractionRunner.Outcome.Retry, runner.run())

        assertEquals(1, pending.all().single().attempts)
        assertTrue(memory.facts().first().isEmpty())
    }

    @Test fun missingApiKeyKeepsTranscriptsWithoutRetrying() = runBlocking {
        queue()
        extractor.reply = { throw LlmError.MissingApiKey }

        assertEquals(ExtractionRunner.Outcome.Done, runner.run())

        assertEquals(0, pending.all().single().attempts)
    }

    @Test fun queueSkipsAndCaps() = runBlocking {
        val q = queueOf()
        q.enqueue(listOf(Message(Role.ASSISTANT, listOf(Part.Text("I didn't catch that.")))))
        assertTrue(pending.all().isEmpty())
        assertEquals(0, scheduled)

        repeat(22) { i ->
            q.enqueue(listOf(Message(Role.USER, listOf(Part.Text("note $i"))), Message(Role.ASSISTANT, listOf(Part.Text("ok")))))
        }

        val rows = pending.all()
        assertEquals(20, rows.size)
        assertEquals("Dan: note 2\nAlfred: ok", rows.first().transcript)
        assertEquals("Dan: note 21\nAlfred: ok", rows.last().transcript)
        assertEquals(22, scheduled)
    }

    @Test fun rowThatThrowsDuringApplyCountsAttemptAndDoesNotBlockLaterRows() = runBlocking {
        queue("Dan: first")
        queue("Dan: second")
        val throwing = ExtractionRunner(pending, extractor, memory, requestSync = {
            if (syncRequests++ == 0) throw IllegalStateException("sync broke")
        }, syncNow = {})
        extractor.reply = { t -> listOf(ExtractedFact(if (t.contains("first")) "a" else "b", "1", null)) }

        assertEquals(ExtractionRunner.Outcome.Retry, throwing.run())

        val left = pending.all().single()
        assertEquals("Dan: first", left.transcript)
        assertEquals(1, left.attempts)
        assertEquals(2, extractor.calls.size)
        assertTrue(memory.facts().first().any { it.key == "b" })
    }

    @Test fun resumeSchedulesOnlyWhenTranscriptsWait() = runBlocking {
        val q = queueOf()
        q.resume()
        assertEquals(0, scheduled)

        queue()
        q.resume()
        assertEquals(1, scheduled)
    }

    @Test fun syncsBeforeTakingTheSnapshot() = runBlocking {
        // The conversation saved car_reg by tool; the post-conversation sync hasn't run yet.
        env.api.handler = { SyncResponse(5, facts = listOf(serverFact("F1", "car_reg", "XY34 ZZZ", 5))) }
        queue()

        assertEquals(ExtractionRunner.Outcome.Done, runner.run())

        assertEquals("car_reg", extractor.calls.single().second.single().key)
        assertTrue(env.api.calls.isNotEmpty())
    }

    @Test fun syncFailureDoesNotBlockExtraction() = runBlocking {
        queue()
        extractor.reply = { listOf(ExtractedFact("car_reg", "XY34 ZZZ", null)) }
        val offline = ExtractionRunner(pending, extractor, memory, requestSync = { syncRequests++ }, syncNow = {
            throw java.io.IOException("offline")
        })

        assertEquals(ExtractionRunner.Outcome.Done, offline.run())

        assertEquals("XY34 ZZZ", memory.facts().first().single().value)
        assertTrue(pending.all().isEmpty())
    }

    @Test fun cancellationDuringSyncIsRethrown() {
        runBlocking { queue() }
        val cancelled = ExtractionRunner(pending, extractor, memory, requestSync = {}, syncNow = {
            throw kotlinx.coroutines.CancellationException("stopped")
        })
        var threw = false
        try {
            runBlocking { cancelled.run() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            threw = true
        }
        assertTrue(threw)
        assertTrue(extractor.calls.isEmpty())
    }
}
