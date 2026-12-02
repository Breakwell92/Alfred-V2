package co.dbdigital.alfred.memory

import co.dbdigital.alfred.lists.FactEntity
import co.dbdigital.alfred.lists.FactsDao
import co.dbdigital.alfred.lists.PeopleDao
import co.dbdigital.alfred.lists.PersonEntity
import co.dbdigital.alfred.lists.SyncEngine
import co.dbdigital.alfred.lists.uuidV7
import kotlinx.coroutines.flow.Flow

enum class ExtractOutcome { Created, Updated, Unchanged }

/**
 * The server's fact key (`normalise_key`): apostrophes dropped along with a possessive "s"
 * after them, then lowercase snake_case with runs of other characters collapsed to one `_`
 * and none at the ends. "Kate's Shoe Size" becomes `kate_shoe_size`.
 */
fun normaliseKey(key: String): String {
    val out = StringBuilder()
    for (c in stripPossessives(key)) {
        if (c.isLetterOrDigit()) {
            out.append(c.lowercase())
        } else if (out.isNotEmpty() && out.last() != '_') {
            out.append('_')
        }
    }
    return out.toString().trimEnd('_')
}

private fun stripPossessives(s: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '\'' || c == '’') {
            val sFollows = s.getOrNull(i + 1)?.let { it == 's' || it == 'S' } == true &&
                s.getOrNull(i + 2)?.isLetterOrDigit() != true
            i += if (sFollows) 2 else 1
        } else {
            out.append(c)
            i++
        }
    }
    return out.toString()
}

/**
 * Facts about Dan and the people he knows, cached in Room and synced by [SyncEngine]. Each
 * edit writes a dirty row and requests a sync.
 */
class MemoryRepository(
    private val dao: FactsDao,
    private val people: PeopleDao,
    private val engine: SyncEngine,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Live facts, most recently updated first. */
    fun facts(): Flow<List<FactEntity>> = dao.liveFacts()

    /** An edit made in the app: Dan confirmed it, so the fact becomes `said`. */
    suspend fun editFact(id: String, value: String, pinned: Boolean) {
        val trimmed = value.trim()
        require(trimmed.isNotEmpty()) { "Fact value must not be blank" }
        if (dao.editFact(id, trimmed, pinned, clock()) > 0) engine.requestSync()
    }

    suspend fun deleteFact(id: String) {
        if (dao.markFactDeleted(id, clock()) > 0) engine.requestSync()
    }

    /**
     * Saves an extracted fact. A live fact with the same (normalised) key is updated: its pin is
     * kept, it becomes `extracted`, and its person link changes only when [personId] is given.
     * The same value changes nothing. Otherwise a new fact is created; a deleted fact is never
     * brought back.
     */
    suspend fun upsertExtracted(key: String, value: String, personId: String?): ExtractOutcome {
        val normalised = normaliseKey(key)
        require(normalised.isNotEmpty()) { "Fact key must have letters or digits" }
        val trimmed = value.trim()
        require(trimmed.isNotEmpty()) { "Fact value must not be blank" }
        val now = clock()
        val existing = dao.liveFactByKey(normalised)
        val outcome = when {
            existing == null -> {
                dao.insertFact(
                    FactEntity(
                        id = uuidV7(now),
                        key = normalised,
                        value = trimmed,
                        personId = personId,
                        source = SOURCE_EXTRACTED,
                        pinned = false,
                        rev = 0,
                        createdAt = now,
                        updatedAt = now,
                        deletedAt = null,
                        mergedInto = null,
                        dirty = true,
                        localVersion = 1,
                    ),
                )
                ExtractOutcome.Created
            }
            existing.value == trimmed -> return ExtractOutcome.Unchanged
            else -> {
                dao.updateExtracted(existing.id, trimmed, personId, now)
                ExtractOutcome.Updated
            }
        }
        engine.requestSync()
        return outcome
    }

    /** Live facts and people, read once (for the memory summary and the extraction prompt). */
    suspend fun snapshot(): Pair<List<FactEntity>, List<PersonEntity>> = dao.liveFactsNow() to people.livePeopleNow()

    private companion object {
        const val SOURCE_EXTRACTED = "extracted"
    }
}
