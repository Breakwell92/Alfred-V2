package co.dbdigital.alfred.lists

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A list on the wire (`/api/sync`, snake_case, timestamps in ms). */
@Serializable
data class SyncList(
    val id: String,
    val name: String,
    val rev: Long,
    @SerialName("created_at") val createdAt: Long,
    @SerialName("updated_at") val updatedAt: Long,
    @SerialName("deleted_at") val deletedAt: Long? = null,
)

/** An item on the wire; pushed as a full row. */
@Serializable
data class SyncItem(
    val id: String,
    @SerialName("list_id") val listId: String,
    val text: String,
    val done: Boolean,
    @SerialName("due_date") val dueDate: String? = null,
    val notes: String? = null,
    val position: Double,
    val rev: Long = 0,
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("updated_at") val updatedAt: Long = 0,
    @SerialName("deleted_at") val deletedAt: Long? = null,
)

/**
 * A person on the wire. [mergedInto] is set only on a merge tombstone (the surviving id);
 * the server ignores it on push.
 */
@Serializable
data class SyncPerson(
    val id: String,
    val name: String,
    val nicknames: List<String> = emptyList(),
    val relationship: String? = null,
    @SerialName("birthday_month") val birthdayMonth: Int? = null,
    @SerialName("birthday_day") val birthdayDay: Int? = null,
    @SerialName("birthday_year") val birthdayYear: Int? = null,
    val notes: String? = null,
    val rev: Long = 0,
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("updated_at") val updatedAt: Long = 0,
    @SerialName("deleted_at") val deletedAt: Long? = null,
    @SerialName("merged_into") val mergedInto: String? = null,
)

/** A gift idea on the wire. */
@Serializable
data class SyncGiftIdea(
    val id: String,
    @SerialName("person_id") val personId: String,
    val idea: String,
    val notes: String? = null,
    val bought: Boolean = false,
    val rev: Long = 0,
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("updated_at") val updatedAt: Long = 0,
    @SerialName("deleted_at") val deletedAt: Long? = null,
)

/** A fact on the wire. [key] is the server's normalised form; [source] is `said` or `extracted`. */
@Serializable
data class SyncFact(
    val id: String,
    val key: String,
    val value: String,
    @SerialName("person_id") val personId: String? = null,
    val source: String = "said",
    val pinned: Boolean = false,
    val rev: Long = 0,
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("updated_at") val updatedAt: Long = 0,
    @SerialName("deleted_at") val deletedAt: Long? = null,
    @SerialName("merged_into") val mergedInto: String? = null,
)

/**
 * A reminder on the wire. [anchorLocal] and [dueLocal] are naive London "YYYY-MM-DDTHH:MM";
 * the server re-derives [dueAt] from [dueLocal], stamps its own [doneAt] time when a pushed
 * one is non-null, and treats a pushed [deletedAt] as a cancel.
 */
@Serializable
data class SyncReminder(
    val id: String,
    val text: String,
    @SerialName("anchor_local") val anchorLocal: String,
    @SerialName("due_local") val dueLocal: String,
    @SerialName("due_at") val dueAt: Long,
    val repeat: String = "none",
    @SerialName("person_id") val personId: String? = null,
    @SerialName("snoozed_until") val snoozedUntil: Long? = null,
    @SerialName("done_at") val doneAt: Long? = null,
    val rev: Long = 0,
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("updated_at") val updatedAt: Long = 0,
    @SerialName("deleted_at") val deletedAt: Long? = null,
)

@Serializable
data class SyncResponse(
    val rev: Long,
    val lists: List<SyncList> = emptyList(),
    val items: List<SyncItem> = emptyList(),
    // Null (absent) means an M2 server that doesn't know these entities: it ignored them in
    // the push, so the pushed rows must stay dirty. An M3 server always sends all three.
    val people: List<SyncPerson>? = null,
    @SerialName("gift_ideas") val giftIdeas: List<SyncGiftIdea>? = null,
    val facts: List<SyncFact>? = null,
    // Null likewise means a pre-M4 server: pushed reminders stay dirty.
    val reminders: List<SyncReminder>? = null,
)

/** One push: the dirty rows of every entity, and the `rev` the phone has applied. */
@Serializable
data class PushBatch(
    val since: Long,
    val items: List<SyncItem> = emptyList(),
    val people: List<SyncPerson> = emptyList(),
    @SerialName("gift_ideas") val giftIdeas: List<SyncGiftIdea> = emptyList(),
    val facts: List<SyncFact> = emptyList(),
    val reminders: List<SyncReminder> = emptyList(),
)

/** The server rejected the bearer token (401). */
class SyncAuthException : IOException("The Alfred server rejected the token")

/** The server rejected the whole push as invalid (400). */
class SyncRejectedException(message: String) : IOException(message)

/** Alfred server's REST sync endpoint. All failures surface as [IOException]. */
interface SyncApi {
    /** `POST {baseUrl}/api/sync`: pushes [batch]'s rows and returns every change after its `since`. */
    suspend fun push(baseUrl: String, token: String, batch: PushBatch): SyncResponse
}

class HttpSyncApi(private val http: OkHttpClient) : SyncApi {
    override suspend fun push(baseUrl: String, token: String, batch: PushBatch): SyncResponse {
        val body = json.encodeToString(PushBatch.serializer(), batch)
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/api/sync")
            .header("Authorization", "Bearer $token")
            .post(body.toRequestBody(JSON_TYPE))
            .build()
        return http.newCall(request).await().use { response ->
            val text = response.body?.string().orEmpty()
            when {
                response.code == 401 -> throw SyncAuthException()
                response.code == 400 -> throw SyncRejectedException("Sync rejected: ${text.take(200)}")
                !response.isSuccessful -> throw IOException("Sync failed with HTTP ${response.code}")
            }
            try {
                json.decodeFromString(SyncResponse.serializer(), text)
            } catch (e: SerializationException) {
                throw IOException("Malformed sync response", e)
            } catch (e: IllegalArgumentException) {
                throw IOException("Malformed sync response", e)
            }
        }
    }

    private companion object {
        val JSON_TYPE = "application/json".toMediaType()
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = true
        }
    }
}

/** Runs the call on OkHttp's dispatcher; cancelling the coroutine cancels the call. */
private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) cont.resume(response) else response.close()
        }
    })
}
