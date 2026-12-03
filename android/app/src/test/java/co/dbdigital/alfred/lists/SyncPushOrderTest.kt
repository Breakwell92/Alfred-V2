package co.dbdigital.alfred.lists

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The server applies pushed rows in order. A deleted fact and a new row re-using its key must
 * arrive delete first: the other way round the new row folds into the old fact, and the delete
 * then removes both. So dirty rows go tombstones first, then by local_version.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SyncPushOrderTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var env: SyncTestEnv

    @Before fun setUp() {
        env = SyncTestEnv(tmp)
    }

    @After fun tearDown() = env.close()

    private fun fact(id: String, version: Long, deletedAt: Long? = null) =
        FactEntity(id, "car_reg", "v-$id", null, "said", false, 0, 1, 1, deletedAt, null, dirty = true, localVersion = version)

    private fun person(id: String, version: Long, deletedAt: Long? = null) =
        PersonEntity(id, "Kate", emptyList(), "sister", null, null, null, null, 0, 1, 1, deletedAt, null, dirty = true, localVersion = version)

    @Test fun tombstonesArePushedFirstThenByLocalVersion() = runBlocking {
        // The new row happens to sit earlier in the table than the tombstone it replaces.
        env.db.factsDao().insertFact(fact("F-new", version = 3))
        env.db.factsDao().insertFact(fact("F-other", version = 1))
        env.db.factsDao().insertFact(fact("F-old", version = 7, deletedAt = 5))
        env.db.peopleDao().insertPerson(person("P-new", version = 2))
        env.db.peopleDao().insertPerson(person("P-old", version = 9, deletedAt = 5))

        val pushed = env.db.syncDao().dirtyRows()

        assertEquals(listOf("F-old", "F-other", "F-new"), pushed.facts.map { it.id })
        assertEquals(listOf("P-old", "P-new"), pushed.people.map { it.id })
    }

    @Test fun deleteAndRecreateSameKeyArriveDeleteFirst() = runBlocking {
        env.db.factsDao().insertFact(fact("F-new", version = 1))
        env.db.factsDao().insertFact(fact("F-old", version = 4, deletedAt = 5))

        env.engine.sync()

        val sent = env.api.calls.first().batch.facts
        assertEquals(listOf("F-old", "F-new"), sent.map { it.id })
        assertEquals(listOf(true, false), sent.map { it.deletedAt != null })
    }
}
