package com.livetracker.tracker.bg.location

import java.util.Locale

private const val ACTION_LOCATION_SOURCE_SETTINGS = "android.settings.LOCATION_SOURCE_SETTINGS"

enum class OemFamily {
    PIXEL_STOCK,
    SAMSUNG_ONE_UI,
    XIAOMI_HYPER_OS,
    INFINIX_XOS,
    GENERIC_ANDROID,
}

/**
 * Per-OEM / per-Android-version Location Settings route definition.
 * Holds ONLY intent actions and runtime accessibility node identifiers — ZERO hardcoded pixel coordinates.
 */
data class LocationSettingsRoute(
    val oem: OemFamily,
    val sdkRangeLabel: String,
    val settingsAction: String,
    val settingsPackage: String?,
    val toggleViewIds: List<String>,
    val toggleTextHints: List<String>,
)

/**
 * Pure Kotlin routing table covering Pixel (stock Android 14–17), Samsung (One UI),
 * Xiaomi/Redmi (HyperOS/MIUI), and Infinix (XOS) across Android 14–17 (API 34–37).
 */
object LocationSettingsRouteTable {
    fun resolveRoute(
        manufacturer: String,
        brand: String,
        model: String,
        sdkInt: Int,
    ): LocationSettingsRoute {
        val m = manufacturer.lowercase(Locale.US)
        val b = brand.lowercase(Locale.US)
        val d = model.lowercase(Locale.US)
        val sdkBucket =
            when {
                sdkInt >= 37 -> "Android 17+"
                sdkInt == 36 -> "Android 16"
                sdkInt == 35 -> "Android 15"
                else -> "Android 14"
            }

        return when {
            m.contains("google") || b.contains("google") || d.contains("pixel") ->
                LocationSettingsRoute(
                    oem = OemFamily.PIXEL_STOCK,
                    sdkRangeLabel = sdkBucket,
                    settingsAction = ACTION_LOCATION_SOURCE_SETTINGS,
                    settingsPackage = "com.android.settings",
                    toggleViewIds =
                        listOf(
                            "com.android.settings:id/switch_widget",
                            "android:id/switch_widget",
                            "com.android.settings:id/switch_bar",
                        ),
                    toggleTextHints = listOf("Use location", "Location"),
                )

            m.contains("samsung") || b.contains("samsung") ->
                LocationSettingsRoute(
                    oem = OemFamily.SAMSUNG_ONE_UI,
                    sdkRangeLabel = sdkBucket,
                    settingsAction = ACTION_LOCATION_SOURCE_SETTINGS,
                    settingsPackage = "com.android.settings",
                    toggleViewIds =
                        listOf(
                            "com.android.settings:id/switch_widget",
                            "com.android.settings:id/switch_bar",
                            "com.android.settings:id/sesl_switch_bar_switch",
                            "android:id/switch_widget",
                        ),
                    toggleTextHints = listOf("Location", "Off", "On"),
                )

            m.contains("xiaomi") || b.contains("xiaomi") || b.contains("redmi") || b.contains("poco") ->
                LocationSettingsRoute(
                    oem = OemFamily.XIAOMI_HYPER_OS,
                    sdkRangeLabel = sdkBucket,
                    settingsAction = ACTION_LOCATION_SOURCE_SETTINGS,
                    settingsPackage = "com.android.settings",
                    toggleViewIds =
                        listOf(
                            "android:id/switch_widget",
                            "com.android.settings:id/switch_widget",
                            "android:id/checkbox",
                            "miui:id/sliding_button",
                        ),
                    toggleTextHints = listOf("Location access", "Access my location", "Location"),
                )

            m.contains("infinix") || b.contains("infinix") || m.contains("transsion") ->
                LocationSettingsRoute(
                    oem = OemFamily.INFINIX_XOS,
                    sdkRangeLabel = sdkBucket,
                    settingsAction = ACTION_LOCATION_SOURCE_SETTINGS,
                    settingsPackage = "com.android.settings",
                    toggleViewIds =
                        listOf(
                            "com.android.settings:id/switch_widget",
                            "com.android.settings:id/switch_bar",
                            "android:id/switch_widget",
                        ),
                    toggleTextHints = listOf("Use location", "Location"),
                )

            else ->
                LocationSettingsRoute(
                    oem = OemFamily.GENERIC_ANDROID,
                    sdkRangeLabel = sdkBucket,
                    settingsAction = ACTION_LOCATION_SOURCE_SETTINGS,
                    settingsPackage = "com.android.settings",
                    toggleViewIds =
                        listOf(
                            "com.android.settings:id/switch_widget",
                            "android:id/switch_widget",
                            "com.android.settings:id/switch_bar",
                        ),
                    toggleTextHints = listOf("Use location", "Location"),
                )
        }
    }
}
