package com.livetracker.core.common

/**
 * Escapes control/quote characters for safe inclusion inside a JSON string literal.
 * Shared across pure Kotlin domain policies and Android `:bg` collectors.
 */
fun escapeJson(value: String): String =
    value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
