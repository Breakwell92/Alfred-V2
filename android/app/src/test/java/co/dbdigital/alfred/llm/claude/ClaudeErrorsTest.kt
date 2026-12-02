package co.dbdigital.alfred.llm.claude

import co.dbdigital.alfred.llm.LlmError
import com.anthropic.core.JsonValue
import com.anthropic.core.http.Headers
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.BadRequestException
import com.anthropic.errors.InternalServerException
import com.anthropic.errors.OverloadedException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.errors.UnexpectedStatusCodeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ClaudeErrorsTest {
    private val headers = Headers.builder().build()
    private val body = JsonValue.from(mapOf("error" to "x"))

    @Test fun unauthorizedIsAuth() {
        assertEquals(LlmError.Auth, mapError(UnauthorizedException.builder().headers(headers).body(body).build()))
    }

    @Test fun permissionDeniedIsAuth() {
        assertEquals(LlmError.Auth, mapError(PermissionDeniedException.builder().headers(headers).body(body).build()))
    }

    @Test fun rateLimitIsRateLimited() {
        assertEquals(LlmError.RateLimited, mapError(RateLimitException.builder().headers(headers).body(body).build()))
    }

    @Test fun internalServerIsOverloaded() {
        val e = InternalServerException.builder().statusCode(500).headers(headers).body(body).build()
        assertEquals(LlmError.Overloaded, mapError(e))
    }

    @Test fun overloadedIsOverloaded() {
        assertEquals(LlmError.Overloaded, mapError(OverloadedException.builder().headers(headers).body(body).build()))
    }

    @Test fun status529IsOverloaded() {
        val e = UnexpectedStatusCodeException.builder().statusCode(529).headers(headers).body(body).build()
        assertEquals(LlmError.Overloaded, mapError(e))
    }

    @Test fun ioIsNetwork() {
        assertEquals(LlmError.Network, mapError(AnthropicIoException("socket closed")))
        assertEquals(LlmError.Network, mapError(IOException("no route")))
    }

    @Test fun llmErrorPassesThrough() {
        assertEquals(LlmError.MissingApiKey, mapError(LlmError.MissingApiKey))
    }

    @Test fun anythingElseIsUnknownWithClassAndMessage() {
        val bad = mapError(BadRequestException.builder().headers(headers).body(body).build())
        assertTrue(bad is LlmError.Unknown)
        assertTrue((bad as LlmError.Unknown).detail.startsWith("BadRequestException"))

        val other = mapError(IllegalStateException("weird"))
        assertEquals(LlmError.Unknown("IllegalStateException: weird"), other)
        assertFalse(other.toString().contains("sk-"))
    }
}
