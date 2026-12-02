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

@Serializable
data class SyncResponse(
    val rev: Long,
    val lists: List<SyncList> = emptyList(),
    val items: List<SyncItem> = emptyList(),
)

@Serializable
private data class PushRequest(val since: Long, val items: List<SyncItem>)

/** The server rejected the bearer token (401). */
class SyncAuthException : IOException("The Alfred server rejected the token")

/** The server rejected the whole push as invalid (400). */
class SyncRejectedException(message: String) : IOException(message)

/** Alfred server's REST sync endpoint. All failures surface as [IOException]. */
interface SyncApi {
    /** `POST {baseUrl}/api/sync`: pushes [items] and returns every change after [since]. */
    suspend fun push(baseUrl: String, token: String, since: Long, items: List<SyncItem>): SyncResponse
}

class HttpSyncApi(private val http: OkHttpClient) : SyncApi {
    override suspend fun push(baseUrl: String, token: String, since: Long, items: List<SyncItem>): SyncResponse {
        val body = json.encodeToString(PushRequest.serializer(), PushRequest(since, items))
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
