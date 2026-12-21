package com.livetracker.core.common

/**
 * Shared user-facing message mapper for [AppError] (reused by auth, map, and future features).
 */
fun AppError.toUserMessage(): String =
    when (this) {
        is AppError.Unauthenticated -> message ?: "Authentication required."
        is AppError.Forbidden -> message ?: "Access denied ($code)."
        is AppError.DomainConflict -> message ?: "Request conflict ($code)."
        is AppError.Network -> "Network unavailable. Check connection and try again."
        is AppError.Validation -> reason
        is AppError.RateLimited -> "Rate limited ($code). Please wait and retry."
        is AppError.Storage -> message ?: "Local storage error."
        is AppError.Unknown -> cause?.message ?: "Unexpected error."
    }
