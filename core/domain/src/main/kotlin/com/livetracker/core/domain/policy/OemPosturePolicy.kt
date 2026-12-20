package com.livetracker.core.domain.policy

import com.livetracker.core.common.escapeJson

/**
 * Pure Kotlin manufacturer-aware OEM whitelist/posture checklist (B5).
 *
 * Headless note (final-plan.md): Tracker has NO UI wizard.
 * This metadata is reported to C9 diagnostics via `device_health_snapshots.forensics.oem`
 * and device identity/OS/version via `update_device_posture`.
 *
 * Out of scope: XHide / Freezer on Infinix/XOS (must never be used for the tracker).
 */
object OemPosturePolicy {
    enum class OemFamily(
        val wireValue: String,
    ) {
        INFINIX_XOS("infinix_xos"),
        XIAOMI_REDMI("xiaomi_redmi"),
        SAMSUNG("samsung"),
        GENERIC("generic"),
    }

    data class OemPosture(
        val family: OemFamily,
        val manufacturer: String,
        val model: String,
        val requiredSettings: List<String>,
        val sleepNotes: String,
        val otaResetRisk: Boolean,
    ) {
        fun toJsonObjectString(): String {
            val settingsJson =
                requiredSettings.joinToString(prefix = "[", postfix = "]", separator = ",") {
                    """"${escapeJson(it)}""""
                }
            return """{"family":"${family.wireValue}","manufacturer":"${escapeJson(manufacturer)}",""" +
                """"model":"${escapeJson(model)}","required_settings":$settingsJson,""" +
                """"sleep_notes":"${escapeJson(sleepNotes)}","ota_reset_risk":$otaResetRisk}"""
        }
    }

    fun detect(
        manufacturer: String,
        model: String = "",
    ): OemPosture {
        val m = manufacturer.trim().lowercase()
        val mod = model.trim().lowercase()
        return when {
            m.contains("infinix") || m.contains("transsion") || m.contains("tecno") || mod.contains("xos") ->
                OemPosture(
                    family = OemFamily.INFINIX_XOS,
                    manufacturer = manufacturer.trim(),
                    model = model.trim(),
                    requiredSettings =
                        listOf(
                            "Phone Master > Auto-start",
                            "Battery Lab > Unrestricted",
                            "Freezer > Excluded (never freeze tracker)",
                            "Sleep Mode Optimization > Excluded",
                        ),
                    sleepNotes = "XHide/Freezer out of scope; keep excluded from Phone Master cleanup.",
                    otaResetRisk = true,
                )

            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") ->
                OemPosture(
                    family = OemFamily.XIAOMI_REDMI,
                    manufacturer = manufacturer.trim(),
                    model = model.trim(),
                    requiredSettings =
                        listOf(
                            "Autostart > Enabled",
                            "Battery Saver > No restrictions",
                            "Recents > Lock app",
                        ),
                    sleepNotes = "OTA updates may reset Autostart and Battery Saver restrictions.",
                    otaResetRisk = true,
                )

            m.contains("samsung") ->
                OemPosture(
                    family = OemFamily.SAMSUNG,
                    manufacturer = manufacturer.trim(),
                    model = model.trim(),
                    requiredSettings =
                        listOf(
                            "Battery > Unrestricted",
                            "Background usage limits > Never sleeping apps",
                        ),
                    sleepNotes = "Without Never Sleeping Apps, One UI sleeps unused apps after ~3 d / ~16 d.",
                    otaResetRisk = false,
                )

            else ->
                OemPosture(
                    family = OemFamily.GENERIC,
                    manufacturer = manufacturer.trim(),
                    model = model.trim(),
                    requiredSettings = listOf("Battery optimization > Unrestricted"),
                    sleepNotes = "Standard Android Doze and App Standby rules apply.",
                    otaResetRisk = false,
                )
        }
    }
}
