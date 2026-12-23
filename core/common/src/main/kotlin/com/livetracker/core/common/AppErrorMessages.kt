package com.livetracker.core.common

/**
 * Shared user-facing message mapper for [AppError] (reused by auth, map, and future features).
 */
fun AppError.toUserMessage(): String =
    when (this) {
        is AppError.Unauthenticated -> cleanNullDetails(message) ?: "Authentication required."
        is AppError.Forbidden -> formatForbiddenMessage(code, message)
        is AppError.DomainConflict -> cleanNullDetails(message) ?: "Request conflict ($code)."
        is AppError.Network -> "Network unavailable. Check connection and try again."
        is AppError.Validation -> reason
        is AppError.RateLimited -> "Rate limited ($code). Please wait and retry."
        is AppError.Storage -> cleanNullDetails(message) ?: "Local storage error."
        is AppError.Unknown -> cleanNullDetails(cause?.message) ?: "Unexpected error."
    }

private fun formatForbiddenMessage(
    code: String,
    message: String?,
): String {
    val cleaned = cleanNullDetails(message)
    return when {
        cleaned?.contains("CONTROLLER_NOT_FOUND_OR_REVOKED", ignoreCase = true) == true ||
            code == "CONTROLLER_NOT_FOUND_OR_REVOKED" ->
            "This controller installation is revoked. Restore it or re-register to control devices."
        cleaned != null -> cleaned
        else -> "Access denied ($code)."
    }
}

private fun cleanNullDetails(raw: String?): String? =
    raw
        ?.replace(Regex("""\b(Hint|Details)\s*[:=]\s*null\b""", RegexOption.IGNORE_CASE), "")
        ?.replace(Regex("""\s{2,}"""), " ")
        ?.trim()
        ?.trimEnd(',', ';', ':')
        ?.trim()
        ?.takeIf { it.isNotBlank() }
