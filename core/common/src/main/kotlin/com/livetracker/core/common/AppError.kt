package com.livetracker.core.common

/**
 * Typed error taxonomy aligned with Phase 2 API contract error codes.
 */
sealed interface AppError {
    data class Unauthenticated(
        val message: String? = null,
    ) : AppError

    data class Forbidden(
        val code: String,
        val message: String? = null,
    ) : AppError

    data class DomainConflict(
        val code: String,
        val message: String? = null,
    ) : AppError

    data class Network(
        val cause: Throwable? = null,
    ) : AppError

    data class Validation(
        val field: String,
        val reason: String,
    ) : AppError

    data class RateLimited(
        val code: String,
    ) : AppError

    data class Storage(
        val message: String? = null,
    ) : AppError

    data class Unknown(
        val cause: Throwable? = null,
    ) : AppError
}
