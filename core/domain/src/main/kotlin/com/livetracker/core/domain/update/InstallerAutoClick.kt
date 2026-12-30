package com.livetracker.core.domain.update

/**
 * Pure decision core for the guarded ONE-SHOT auto-click on the system package installer
 * confirmation screen for our own verified app updates (controller C8 / tracker B15).
 *
 * Hard rules encoded here (see PROGRESS feature notes):
 * - Only `com.android.packageinstaller` windows are ever considered.
 * - The screen must be for OUR app: the installer's `app_label` view text must equal our own
 *   application label exactly (case-insensitive). Fail-closed when unverifiable.
 * - At most one click per (package, versionCode): a version is consumed by ANY terminal
 *   outcome (fired, user cancel, failure, success, expiry, already installed) and is only
 *   re-armed when a strictly higher versionCode is armed.
 * - The confirmation screen must appear within [AutoUpdateClickPolicy.CONFIRM_WINDOW_GRACE_MS]
 *   of arming (= download completion); afterwards the attempt is abandoned.
 * - Never clicks Cancel / Done / Open / OK / "Install anyway" / "Update anyway" — only an
 *   exact "Install" or "Update" label on a visible, enabled, clickable node.
 */
data class ArmedUpdateTarget(
    val packageName: String,
    val versionCode: Int,
    val releaseId: String?,
    val sessionId: Int,
    val armedAtEpochMs: Long,
    val deadlineEpochMs: Long,
)

/** Android-free snapshot of one installer-screen accessibility node. */
data class InstallerNodeSnapshot(
    val text: String?,
    val contentDescription: String?,
    val viewIdResourceName: String?,
    val className: String?,
    val isVisibleToUser: Boolean,
    val isEnabled: Boolean,
    val clickableSelfOrAncestor: Boolean,
)

enum class ClickOutcome {
    FIRED,
    SKIP_NOT_ARMED,
    SKIP_WRONG_WINDOW,
    SKIP_LABEL_UNVERIFIABLE,
    SKIP_LABEL_MISMATCH,
    SKIP_ALREADY_CONSUMED,
    SKIP_ALREADY_INSTALLED,
    SKIP_EXPIRED,
    SKIP_NO_POSITIVE_NODE,
}

object AutoUpdateClickPolicy {
    const val INSTALLER_PACKAGE: String = "com.android.packageinstaller"
    const val CONFIRM_WINDOW_GRACE_MS: Long = 60_000L
    val POSITIVE_LABELS: Set<String> = setOf("install", "update")

    fun isInstallerWindow(packageName: String): Boolean = packageName == INSTALLER_PACKAGE

    /**
     * Arming is monotonic per package: a pending reservation is only replaced by a strictly
     * higher versionCode. Same or lower versionCode can never re-arm (one shot per version).
     */
    fun shouldArm(
        current: ArmedUpdateTarget?,
        candidate: ArmedUpdateTarget,
    ): Boolean =
        current == null ||
            (candidate.packageName == current.packageName && candidate.versionCode > current.versionCode)

    @Suppress("LongParameterList")
    fun evaluate(
        pending: ArmedUpdateTarget?,
        consumedVersionCode: Int,
        nowEpochMs: Long,
        installerWindowPackage: String,
        expectedOwnLabel: String,
        dialogAppLabelText: String?,
        installedVersionCode: Int,
        positiveNodeClickable: Boolean,
    ): ClickOutcome =
        when {
            pending == null -> ClickOutcome.SKIP_NOT_ARMED
            !isInstallerWindow(installerWindowPackage) -> ClickOutcome.SKIP_WRONG_WINDOW
            dialogAppLabelText.isNullOrBlank() -> ClickOutcome.SKIP_LABEL_UNVERIFIABLE
            !dialogAppLabelText.trim().equals(expectedOwnLabel.trim(), ignoreCase = true) ->
                ClickOutcome.SKIP_LABEL_MISMATCH
            consumedVersionCode >= pending.versionCode -> ClickOutcome.SKIP_ALREADY_CONSUMED
            installedVersionCode > 0 && installedVersionCode >= pending.versionCode ->
                ClickOutcome.SKIP_ALREADY_INSTALLED
            nowEpochMs > pending.deadlineEpochMs -> ClickOutcome.SKIP_EXPIRED
            !positiveNodeClickable -> ClickOutcome.SKIP_NO_POSITIVE_NODE
            else -> ClickOutcome.FIRED
        }
}

object InstallerNodeAnalyzer {
    const val APP_LABEL_VIEW_ID: String = "com.android.packageinstaller:id/app_label"
    private val PROHIBITED_LABELS: Set<String> =
        setOf("cancel", "done", "open", "ok", "uninstall", "install anyway", "update anyway")

    /**
     * Returns the index of the single allowed auto-click target: an exact (case-insensitive)
     * "Install"/"Update" label on a visible, enabled, clickable node. Everything else —
     * including Cancel/Done/Open and the anti-malware "anyway" variants — is never returned.
     */
    fun findPositiveActionNode(nodes: List<InstallerNodeSnapshot>): Int? =
        nodes
            .indexOfFirst { node ->
                val label = (node.text ?: node.contentDescription)?.trim()?.lowercase()
                label != null &&
                    label in AutoUpdateClickPolicy.POSITIVE_LABELS &&
                    label !in PROHIBITED_LABELS &&
                    node.isVisibleToUser &&
                    node.isEnabled &&
                    node.clickableSelfOrAncestor
            }
            .takeIf { it >= 0 }

    fun findAppLabelText(nodes: List<InstallerNodeSnapshot>): String? =
        nodes
            .firstOrNull { it.viewIdResourceName == APP_LABEL_VIEW_ID && !it.text.isNullOrBlank() }
            ?.text
}
