package com.livetracker.core.common

/**
 * Immutable runtime build metadata passed from each app's composition root.
 */
data class BuildInfo(
    val appId: String,
    val versionCode: Int,
    val versionName: String,
    val isDebug: Boolean,
    val isBackgroundProcess: Boolean,
)
