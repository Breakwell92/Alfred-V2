package co.dbdigital.alfred.lists

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/*
 * M3 tables: people, gift ideas and facts mirror the server's columns plus the same sync
 * bookkeeping as [ItemEntity] (`dirty`, `local_version`); see [SyncDao] for the merge rules.
 */

/** A person. [mergedInto] is set only on a server merge tombstone (the surviving id). */
@Entity(tableName = "people")
data class PersonEntity(
    @PrimaryKey val id: String,
    val name: String,
    val nicknames: List<String>,
    val relationship: String?,
    @ColumnInfo(name = "birthday_month") val birthdayMonth: Int?,
    @ColumnInfo(name = "birthday_day") val birthdayDay: Int?,
    @ColumnInfo(name = "birthday_year") val birthdayYear: Int?,
    val notes: String?,
    val rev: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long?,
    @ColumnInfo(name = "merged_into") val mergedInto: String?,
    val dirty: Boolean = false,
    @ColumnInfo(name = "local_version") val localVersion: Long = 0,
)

@Entity(tableName = "gift_ideas", indices = [Index("person_id")])
data class GiftIdeaEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "person_id") val personId: String,
    val idea: String,
    val notes: String?,
    val bought: Boolean,
    val rev: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long?,
    val dirty: Boolean = false,
    @ColumnInfo(name = "local_version") val localVersion: Long = 0,
)

/** A fact. [key] is normalised like the server's; [source] is `said` or `extracted`. */
@Entity(tableName = "facts", indices = [Index("key"), Index("person_id")])
data class FactEntity(
    @PrimaryKey val id: String,
    val key: String,
    val value: String,
    @ColumnInfo(name = "person_id") val personId: String?,
    val source: String,
    val pinned: Boolean,
    val rev: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long?,
    @ColumnInfo(name = "merged_into") val mergedInto: String?,
    val dirty: Boolean = false,
    @ColumnInfo(name = "local_version") val localVersion: Long = 0,
)

/** A finished conversation waiting for fact extraction (phone-only, never synced). */
@Entity(tableName = "pending_extractions")
data class PendingExtractionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val transcript: String,
    val attempts: Int = 0,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** Stores nicknames as a JSON array, like the server. */
class Converters {
    @TypeConverter
    fun nicknamesToJson(value: List<String>): String = json.encodeToString(stringList, value)

    @TypeConverter
    fun nicknamesFromJson(value: String): List<String> = json.decodeFromString(stringList, value)

    private companion object {
        val json = Json
        val stringList = ListSerializer(String.serializer())
    }
}

@Dao
abstract class PeopleDao {
    @Query("SELECT * FROM people WHERE deleted_at IS NULL ORDER BY name COLLATE NOCASE, id")
    abstract fun people(): Flow<List<PersonEntity>>

    @Query("SELECT * FROM people WHERE deleted_at IS NULL ORDER BY name COLLATE NOCASE, id")
    abstract suspend fun livePeopleNow(): List<PersonEntity>

    @Query("SELECT * FROM people WHERE id = :id AND deleted_at IS NULL")
    abstract fun person(id: String): Flow<PersonEntity?>

    /** The row in any state (tombstones included). */
    @Query("SELECT * FROM people WHERE id = :id")
    abstract suspend fun personRow(id: String): PersonEntity?

    @Query("SELECT * FROM gift_ideas WHERE person_id = :personId AND deleted_at IS NULL ORDER BY created_at, id")
    abstract fun giftIdeas(personId: String): Flow<List<GiftIdeaEntity>>

    @Query("SELECT * FROM gift_ideas WHERE person_id = :personId AND deleted_at IS NULL ORDER BY created_at, id")
    abstract suspend fun liveGiftIdeasNow(personId: String): List<GiftIdeaEntity>

    /** The row in any state (tombstones included). */
    @Query("SELECT * FROM gift_ideas WHERE id = :id")
    abstract suspend fun giftRow(id: String): GiftIdeaEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertPerson(person: PersonEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertGiftIdea(gift: GiftIdeaEntity)

    @Update protected abstract suspend fun update(person: PersonEntity)

    /** Applies [change] to a live person as a local edit (dirty, new local version). */
    @Transaction
    open suspend fun editPerson(id: String, now: Long, change: (PersonEntity) -> PersonEntity): Boolean {
        val current = personRow(id)?.takeIf { it.deletedAt == null } ?: return false
        update(change(current).copy(updatedAt = now, dirty = true, localVersion = current.localVersion + 1))
        return true
    }

    @Query(
        """
        UPDATE people SET deleted_at = :now, updated_at = :now, dirty = 1, local_version = local_version + 1
         WHERE id = :id AND deleted_at IS NULL
        """,
    )
    protected abstract suspend fun markPersonDeleted(id: String, now: Long): Int

    @Query(
        """
        UPDATE gift_ideas SET deleted_at = :now, updated_at = :now, dirty = 1, local_version = local_version + 1
         WHERE person_id = :personId AND deleted_at IS NULL
        """,
    )
    protected abstract suspend fun markGiftIdeasOfDeleted(personId: String, now: Long)

    @Query(
        """
        UPDATE facts SET person_id = NULL, updated_at = :now, dirty = 1, local_version = local_version + 1
         WHERE person_id = :personId AND deleted_at IS NULL
        """,
    )
    protected abstract suspend fun unlinkFactsOf(personId: String, now: Long)

    /** Deletes a live person like the server does: their gift ideas go, their facts are unlinked. */
    @Transaction
    open suspend fun deletePersonCascade(id: String, now: Long): Boolean {
        if (markPersonDeleted(id, now) == 0) return false
        markGiftIdeasOfDeleted(id, now)
        unlinkFactsOf(id, now)
        return true
    }

    @Query(
        """
        UPDATE gift_ideas SET bought = :bought, updated_at = :now, dirty = 1, local_version = local_version + 1
         WHERE id = :id AND deleted_at IS NULL
        """,
    )
    abstract suspend fun setBought(id: String, bought: Boolean, now: Long): Int

    @Query(
        """
        UPDATE gift_ideas SET deleted_at = :now, updated_at = :now, dirty = 1, local_version = local_version + 1
         WHERE id = :id AND deleted_at IS NULL
        """,
    )
    abstract suspend fun markGiftIdeaDeleted(id: String, now: Long): Int
}

@Dao
abstract class FactsDao {
    @Query("SELECT * FROM facts WHERE deleted_at IS NULL ORDER BY updated_at DESC, id DESC")
    abstract fun liveFacts(): Flow<List<FactEntity>>

    @Query("SELECT * FROM facts WHERE deleted_at IS NULL ORDER BY updated_at DESC, id DESC")
    abstract suspend fun liveFactsNow(): List<FactEntity>

    /** The row in any state (tombstones included). */
    @Query("SELECT * FROM facts WHERE id = :id")
    abstract suspend fun factRow(id: String): FactEntity?

    @Query("SELECT * FROM facts WHERE `key` = :key AND deleted_at IS NULL LIMIT 1")
    abstract suspend fun liveFactByKey(key: String): FactEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertFact(fact: FactEntity)

    /** An edit Dan made in the app, so the fact becomes `said`. */
    @Query(
        """
        UPDATE facts SET value = :value, pinned = :pinned, source = 'said', updated_at = :now,
               dirty = 1, local_version = local_version + 1
         WHERE id = :id AND deleted_at IS NULL
        """,
    )
    abstract suspend fun editFact(id: String, value: String, pinned: Boolean, now: Long): Int

    /** An extracted value for an existing fact: pin kept, person link replaced only when given. */
    @Query(
        """
        UPDATE facts SET value = :value, source = 'extracted', person_id = COALESCE(:personId, person_id),
               updated_at = :now, dirty = 1, local_version = local_version + 1
         WHERE id = :id AND deleted_at IS NULL
        """,
    )
    abstract suspend fun updateExtracted(id: String, value: String, personId: String?, now: Long): Int

    @Query(
        """
        UPDATE facts SET deleted_at = :now, updated_at = :now, dirty = 1, local_version = local_version + 1
         WHERE id = :id AND deleted_at IS NULL
        """,
    )
    abstract suspend fun markFactDeleted(id: String, now: Long): Int
}

@Dao
interface PendingExtractionDao {
    @Insert
    suspend fun insert(pending: PendingExtractionEntity): Long

    @Query("SELECT * FROM pending_extractions ORDER BY id")
    suspend fun all(): List<PendingExtractionEntity>

    @Query("UPDATE pending_extractions SET attempts = attempts + 1 WHERE id = :id")
    suspend fun incrementAttempts(id: Long)

    @Query("DELETE FROM pending_extractions WHERE id = :id")
    suspend fun delete(id: Long)

    /** Keeps the [keep] newest transcripts, dropping the oldest. */
    @Query("DELETE FROM pending_extractions WHERE id NOT IN (SELECT id FROM pending_extractions ORDER BY id DESC LIMIT :keep)")
    suspend fun keepNewest(keep: Int)
}
