package co.dbdigital.alfred.llm.claude

import co.dbdigital.alfred.llm.LlmError
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.InternalServerException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import java.io.IOException

private const val STATUS_OVERLOADED = 529

/** Maps anything thrown by the SDK to an [LlmError]. The detail never includes request headers, so no API key. */
fun mapError(t: Throwable): LlmError = when {
    t is LlmError -> t
    t is UnauthorizedException || t is PermissionDeniedException -> LlmError.Auth
    t is RateLimitException -> LlmError.RateLimited
    t is InternalServerException -> LlmError.Overloaded
    t is AnthropicServiceException && t.statusCode() == STATUS_OVERLOADED -> LlmError.Overloaded
    t is AnthropicIoException || t is IOException -> LlmError.Network
    else -> LlmError.Unknown("${t.javaClass.simpleName}: ${t.message}")
}
