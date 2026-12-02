package co.dbdigital.alfred.remote

import java.net.URI
import java.net.URISyntaxException

private val LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost")

/**
 * Turns what the user typed into a server base URL like `https://mac.tailnet.ts.net`.
 * Adds `https://` when there is no scheme, drops any path, query or trailing slash,
 * and refuses plain `http://` except for loopback hosts.
 */
fun normaliseServerUrl(input: String): Result<String> {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("Enter the server address"))
    val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
    val uri = try {
        URI(withScheme)
    } catch (e: URISyntaxException) {
        return Result.failure(IllegalArgumentException("That doesn't look like a web address"))
    }
    val scheme = uri.scheme?.lowercase()
    val host = uri.host?.lowercase()
        ?: return Result.failure(IllegalArgumentException("That doesn't look like a web address"))
    when (scheme) {
        "https" -> Unit
        "http" -> if (host !in LOOPBACK_HOSTS) {
            return Result.failure(IllegalArgumentException("Use https:// for the server"))
        }
        else -> return Result.failure(IllegalArgumentException("Use https:// for the server"))
    }
    val port = if (uri.port == -1) "" else ":${uri.port}"
    return Result.success("$scheme://$host$port")
}
