package co.dbdigital.alfred.lists

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import co.dbdigital.alfred.reminders.BirthdaySnoozeEntity
import co.dbdigital.alfred.reminders.NotifiedEntity
import co.dbdigital.alfred.reminders.ReminderEntity
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Builds a real version-1 database file from the exported `schemas/.../1.json` SQL (what M2
 * shipped on Dan's phone), then opens it with the current Room database and [MIGRATION_1_2].
 * Room validates every table against the entities after migrating, so a CREATE TABLE that
 * doesn't match an entity fails here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-test.db"

    @Before fun setUp() {
        context.deleteDatabase(name)
    }

    @After fun tearDown() {
        context.deleteDatabase(name)
    }

    private fun createVersion1WithData() {
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            // createSql and setupQueries from schemas/co.dbdigital.alfred.lists.ListsDatabase/1.json
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `lists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `rev` INTEGER NOT NULL, " +
                    "`created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `items` (`id` TEXT NOT NULL, `list_id` TEXT NOT NULL, `text` TEXT NOT NULL, " +
                    "`done` INTEGER NOT NULL, `due_date` TEXT, `notes` TEXT, `position` REAL NOT NULL, `rev` INTEGER NOT NULL, " +
                    "`created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, `dirty` INTEGER NOT NULL, " +
                    "`local_version` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_items_list_id` ON `items` (`list_id`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
            db.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'a4e11374b098e1389653d6cf58911581')",
            )
            db.execSQL("INSERT INTO lists VALUES ('L1', 'Shopping', 1, 10, 10, NULL)")
            db.execSQL("INSERT INTO lists VALUES ('L2', 'Old', 2, 11, 11, 99)")
            db.execSQL("INSERT INTO items VALUES ('I1', 'L1', 'milk', 0, '2026-12-25', 'semi', 1.0, 3, 12, 12, NULL, 0, 0)")
            db.execSQL("INSERT INTO items VALUES ('I2', 'L1', 'bread', 0, NULL, NULL, 2.0, 0, 13, 13, NULL, 1, 2)")
            db.version = 1
        }
    }

    @Test fun migration1To2KeepsListsAndItems() = runBlocking {
        createVersion1WithData()

        val db = Room.databaseBuilder(context, ListsDatabase::class.java, name)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.listsDao()
            assertEquals(listOf(ListSummary("L1", "Shopping", 2)), dao.listSummaries().first())
            assertEquals(listOf("milk", "bread"), dao.liveItems("L1").first().map { it.text })
            val milk = dao.item("I1")!!
            assertEquals("2026-12-25", milk.dueDate)
            assertEquals("semi", milk.notes)
            // The unsynced edit is still dirty, with its local version, so it is pushed next sync.
            val bread = dao.item("I2")!!
            assertTrue(bread.dirty)
            assertEquals(2L, bread.localVersion)
            assertEquals(listOf("I2"), db.syncDao().dirtyItems().map { it.id })

            // The new tables are there and usable.
            val people = db.peopleDao()
            people.insertPerson(
                PersonEntity(
                    id = "P1", name = "Kate", nicknames = listOf("Katie"), relationship = null, birthdayMonth = null,
                    birthdayDay = null, birthdayYear = null, notes = null, rev = 0, createdAt = 1, updatedAt = 1,
                    deletedAt = null, mergedInto = null, dirty = true, localVersion = 1,
                ),
            )
            assertEquals(listOf("Katie"), people.people().first().single().nicknames)
            assertTrue(db.factsDao().liveFacts().first().isEmpty())
            db.pendingExtractionDao().insert(PendingExtractionEntity(transcript = "Dan: hi", createdAt = 5))
            assertEquals(0, db.pendingExtractionDao().all().single().attempts)
        } finally {
            db.close()
        }
    }
    /** Builds a real version-2 file from the exported `schemas/.../2.json` (what M3 shipped). */
    private fun createVersion2WithData() {
        val schema = Json.parseToJsonElement(File("schemas/co.dbdigital.alfred.lists.ListsDatabase/2.json").readText())
            .jsonObject["database"]!!.jsonObject
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            for (entity in schema["entities"]!!.jsonArray) {
                val e = entity.jsonObject
                val tableName = e["tableName"]!!.jsonPrimitive.content
                db.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", tableName))
                for (index in e["indices"]?.jsonArray ?: JsonArray(emptyList())) {
                    db.execSQL(index.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", tableName))
                }
            }
            for (q in schema["setupQueries"]!!.jsonArray) db.execSQL(q.jsonPrimitive.content)
            db.execSQL("INSERT INTO lists VALUES ('L1', 'Shopping', 1, 10, 10, NULL)")
            db.execSQL(
                "INSERT INTO people VALUES ('P1', 'Kate', '[\"Katie\"]', 'sister', 3, 14, NULL, NULL, 4, 10, 11, NULL, NULL, 1, 2)",
            )
            db.execSQL("INSERT INTO pending_extractions (transcript, attempts, created_at) VALUES ('Dan: hi', 1, 5)")
            db.version = 2
        }
    }

    @Test fun migrate2To3_keepsPeopleAndAddsReminderTables() = runBlocking {
        createVersion2WithData()

        val db = Room.databaseBuilder(context, ListsDatabase::class.java, name)
            .addMigrations(MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        try {
            val kate = db.peopleDao().personRow("P1")!!
            assertEquals(listOf("Katie"), kate.nicknames)
            assertTrue(kate.dirty)
            assertEquals(2L, kate.localVersion)
            assertEquals(listOf(ListSummary("L1", "Shopping", 0)), db.listsDao().listSummaries().first())
            assertEquals(1, db.pendingExtractionDao().all().single().attempts)

            // The reminder tables are there and usable.
            val dao = db.reminderDao()
            dao.insertReminder(
                ReminderEntity(
                    id = "R1", text = "call mum", anchorLocal = "2026-12-25T09:00", dueLocal = "2026-12-25T09:00",
                    dueAt = 1, repeat = "none", personId = null, snoozedUntil = null, doneAt = null, rev = 0,
                    createdAt = 1, updatedAt = 1, deletedAt = null, dirty = true, localVersion = 1,
                ),
            )
            assertEquals(listOf("R1"), db.syncDao().dirtyRows().reminders.map { it.id })
            dao.markNotified(NotifiedEntity("r:R1:1", 2))
            assertTrue(dao.isNotified("r:R1:1"))
            dao.upsertBirthdaySnooze(BirthdaySnoozeEntity("b:P1:2027-03-14:day", 3))
            assertEquals(1, dao.birthdaySnoozes().size)
        } finally {
            db.close()
        }
    }
}
