package com.livetracker.core.datasupabase

import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import io.github.jan.supabase.exceptions.HttpRequestException
import io.github.jan.supabase.exceptions.RestException
import kotlinx.coroutines.CancellationException
import java.io.IOException

private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
private const val HTTP_TOO_MANY_REQUESTS = 429

/**
 * Shared safe-call wrapper mapping Supabase/Ktor exceptions into typed AppError values.
 * Never swallows CancellationException.
 */
@Suppress("TooGenericExceptionCaught")
suspend fun <T> safeSupabaseCall(block: suspend () -> T): AppResult<T> =
    try {
        AppResult.Success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (rest: RestException) {
        AppResult.Failure(mapRestException(rest))
    } catch (http: HttpRequestException) {
        AppResult.Failure(AppError.Network(cause = http))
    } catch (io: IOException) {
        AppResult.Failure(AppError.Network(cause = io))
    } catch (other: Throwable) {
        AppResult.Failure(AppError.Unknown(cause = other))
    }

internal fun mapDomainErrorCode(
    errorCode: String,
    message: String? = null,
): AppError =
    when {
        errorCode == "UNAUTHENTICATED" -> AppError.Unauthenticated(message = message)
        errorCode.startsWith("FORBIDDEN") -> AppError.Forbidden(code = errorCode, message = message)
        errorCode == "STORAGE_QUOTA_GUARD" -> AppError.RateLimited(code = errorCode)
        else -> AppError.DomainConflict(code = errorCode, message = message)
    }

private fun mapRestException(rest: RestException): AppError =
    when (rest.statusCode) {
        HTTP_UNAUTHORIZED -> AppError.Unauthenticated(message = sanitizeErrorMessage(rest.message))
        HTTP_FORBIDDEN ->
            AppError.Forbidden(
                code = rest.error.ifBlank { "FORBIDDEN" },
                message = sanitizeErrorMessage(rest.description ?: rest.message),
            )
        HTTP_TOO_MANY_REQUESTS -> AppError.RateLimited(code = rest.error.ifBlank { "RATE_LIMITED" })
        else ->
            AppError.DomainConflict(
                code = rest.error.ifBlank { "HTTP_${rest.statusCode}" },
                message = sanitizeErrorMessage(rest.description ?: rest.message),
            )
    }

internal fun sanitizeErrorMessage(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val cleaned =
        raw
            .lineSequence()
            .map { it.trim() }
            .filterNot { line ->
                line.isEmpty() ||
                    line.startsWith("URL:", ignoreCase = true) ||
                    line.startsWith("Headers:", ignoreCase = true) ||
                    line.startsWith("Http Method:", ignoreCase = true) ||
                    line.startsWith("Hint: null", ignoreCase = true) ||
                    line.startsWith("Details: null", ignoreCase = true)
            }.joinToString(" ")
            .replace(Regex("""\b(Hint|Details)\s*[:=]\s*null\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
            .trimEnd(',', ';', ':')
            .trim()
    return cleaned.takeIf { it.isNotBlank() }
}
