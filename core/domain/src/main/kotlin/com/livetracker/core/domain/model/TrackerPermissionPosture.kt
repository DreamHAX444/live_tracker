package com.livetracker.core.domain.model

/**
 * Typed 8-flag install-time permission checklist for the headless tracker (§3 Option A).
 * Serialized inside `device_health_snapshots.forensics` (`jsonb`) under the `"permissions"` key.
 *
 * Explicitly EXCLUDED (must never be added here or requested in the manifest):
 * POST_NOTIFICATIONS, SMS, Contacts, Call log, Bluetooth, Body sensors.
 */
data class TrackerPermissionPosture(
    val accurateLocationGranted: Boolean,
    val bgLocationGranted: Boolean,
    val cameraGranted: Boolean,
    val micGranted: Boolean,
    val batteryOptExempt: Boolean,
    val exactAlarmGranted: Boolean,
    val installPackagesGranted: Boolean,
    val allFilesAccessGranted: Boolean,
) {
    /**
     * Exact wire map matching docs/phase-4-tracker-plan.md §3.
     * Always contains exactly 8 keys.
     */
    fun toWireMap(): Map<String, Boolean> =
        linkedMapOf(
            KEY_ACCURATE_LOCATION to accurateLocationGranted,
            KEY_BG_LOCATION to bgLocationGranted,
            KEY_CAMERA to cameraGranted,
            KEY_MIC to micGranted,
            KEY_BATTERY_OPT_EXEMPT to batteryOptExempt,
            KEY_EXACT_ALARM to exactAlarmGranted,
            KEY_INSTALL_PACKAGES to installPackagesGranted,
            KEY_ALL_FILES_ACCESS to allFilesAccessGranted,
        )

    fun toJsonObjectString(): String =
        toWireMap().entries.joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) ->
            "\"$k\":$v"
        }

    fun allGranted(): Boolean = toWireMap().values.all { it }

    companion object {
        const val FORENSICS_KEY = "permissions"
        const val KEY_ACCURATE_LOCATION = "accurate_location_granted"
        const val KEY_BG_LOCATION = "bg_location_granted"
        const val KEY_CAMERA = "camera_granted"
        const val KEY_MIC = "mic_granted"
        const val KEY_BATTERY_OPT_EXEMPT = "battery_opt_exempt"
        const val KEY_EXACT_ALARM = "exact_alarm_granted"
        const val KEY_INSTALL_PACKAGES = "install_packages_granted"
        const val KEY_ALL_FILES_ACCESS = "all_files_access_granted"

        val REQUIRED_KEYS: List<String> =
            listOf(
                KEY_ACCURATE_LOCATION,
                KEY_BG_LOCATION,
                KEY_CAMERA,
                KEY_MIC,
                KEY_BATTERY_OPT_EXEMPT,
                KEY_EXACT_ALARM,
                KEY_INSTALL_PACKAGES,
                KEY_ALL_FILES_ACCESS,
            )
    }
}
