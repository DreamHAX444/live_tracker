package com.livetracker.tracker.bg.location

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.livetracker.core.domain.update.AutoUpdateClickPolicy
import com.livetracker.core.domain.update.ClickOutcome
import com.livetracker.core.domain.update.InstallerNodeAnalyzer
import com.livetracker.core.domain.update.InstallerNodeSnapshot
import com.livetracker.tracker.bg.update.AutoUpdateGuardStore

/**
 * Accessibility service dedicated ONLY to toggling the system Location switch ON when requested
 * by a remote `location_on` command, then pressing Back to return cleanly.
 *
 * Requires ONE-TIME manual enablement by the user in Android Accessibility settings.
 * Zero root, zero Device Owner, zero hardcoded pixel coordinates.
 *
 * Additional guarded responsibility (shared engine with the controller): when the system
 * package installer shows OUR OWN tracker update confirmation dialog, it may fire the ONE
 * allowed click on the positive button via [AutoUpdateGuardStore]/[AutoUpdateClickPolicy].
 * If Accessibility is off, nothing happens — the manual PackageInstaller fallback stays.
 */
class LocationToggleAccessibilityService : AccessibilityService() {
    private var guardStore: AutoUpdateGuardStore? = null
    private var ownLabel: String? = null
    private var installedVersionCode: Int = 0
    private var identityFetchedAtMs: Long = 0L
    private var lastSkipLogAtMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (guardStore == null) guardStore = AutoUpdateGuardStore(applicationContext)
        Log.i(TAG, "LocationToggleAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString().orEmpty()
        if (AutoUpdateClickPolicy.isInstallerWindow(pkg)) {
            handleInstallerEvent(root)
            return
        }
        val pending = activeRequest ?: return
        if (System.currentTimeMillis() > pending.deadlineMs) {
            activeRequest = null
            return
        }
        if (!pkg.contains("settings")) return
        if (tryClickLocationToggle(root, pending.route)) {
            Log.i(TAG, "Tapped Location toggle via Accessibility for ${pending.route.oem}")
            pending.onTapped()
            activeRequest = null
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "LocationToggleAccessibilityService interrupted")
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        activeRequest = null
        super.onDestroy()
    }

    fun requestBack() {
        performGlobalAction(GLOBAL_ACTION_BACK)
    }

    private fun handleInstallerEvent(root: AccessibilityNodeInfo) {
        val store = guardStore ?: return
        refreshIdentity()
        val label = ownLabel ?: run {
            Log.w(GUARD_TAG, "auto_click outcome=skip reason=own_label_unavailable")
            return
        }
        val nodePairs = collectSnapshots(root)
        val snapshots = nodePairs.map { it.first }
        val positiveIndex = InstallerNodeAnalyzer.findPositiveActionNode(snapshots)
        val dialogLabel = InstallerNodeAnalyzer.findAppLabelText(snapshots)
        val outcome =
            store.claimClick(
                expectedOwnLabel = label,
                installerWindowPackage = root.packageName?.toString().orEmpty(),
                dialogAppLabelText = dialogLabel,
                installedVersionCode = installedVersionCode,
                nowEpochMs = System.currentTimeMillis(),
                positiveNodeClickable = positiveIndex != null,
            )
        when (outcome) {
            ClickOutcome.FIRED -> {
                val positiveNode = positiveIndex?.let { nodePairs[it].second }
                val target = positiveNode?.let { resolveClickableAncestor(it) }
                val dispatched = target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                Log.i(
                    GUARD_TAG,
                    "auto_click outcome=${if (dispatched) "fired" else "fired_claim_click_failed"} " +
                        "process=${getProcessNameCompat()}",
                )
            }

            ClickOutcome.SKIP_NOT_ARMED, ClickOutcome.SKIP_WRONG_WINDOW, ClickOutcome.SKIP_LABEL_MISMATCH,
            ClickOutcome.SKIP_LABEL_UNVERIFIABLE, ClickOutcome.SKIP_ALREADY_CONSUMED,
            -> logSkipThrottled(outcome)

            ClickOutcome.SKIP_ALREADY_INSTALLED, ClickOutcome.SKIP_EXPIRED, ClickOutcome.SKIP_NO_POSITIVE_NODE ->
                Log.i(GUARD_TAG, "auto_click outcome=$outcome")
        }
    }

    private fun refreshIdentity() {
        val now = System.currentTimeMillis()
        if (ownLabel != null && now - identityFetchedAtMs < IDENTITY_REFRESH_MS) return
        runCatching {
            val packageManager = applicationContext.packageManager
            installedVersionCode = packageManager.getPackageInfo(packageName, 0).versionCode
            ownLabel = applicationInfo.loadLabel(packageManager).toString()
            identityFetchedAtMs = now
        }.onFailure { error ->
            Log.w(GUARD_TAG, "auto_click identity_fetch_failed error=${error.message}")
        }
    }

    private fun logSkipThrottled(outcome: ClickOutcome) {
        val now = System.currentTimeMillis()
        if (now - lastSkipLogAtMs < SKIP_LOG_INTERVAL_MS) return
        lastSkipLogAtMs = now
        Log.i(GUARD_TAG, "auto_click outcome=$outcome")
    }

    private fun collectSnapshots(root: AccessibilityNodeInfo): List<Pair<InstallerNodeSnapshot, AccessibilityNodeInfo>> {
        val result = mutableListOf<Pair<InstallerNodeSnapshot, AccessibilityNodeInfo>>()
        collectNode(root, depth = 0, clickableDepthRemaining = 0, result = result)
        return result
    }

    private fun collectNode(
        node: AccessibilityNodeInfo,
        depth: Int,
        clickableDepthRemaining: Int,
        result: MutableList<Pair<InstallerNodeSnapshot, AccessibilityNodeInfo>>,
    ) {
        if (depth > MAX_TREE_DEPTH || result.size >= MAX_NODE_COUNT) return
        val clickable = node.isClickable || clickableDepthRemaining > 0
        result += InstallerNodeSnapshot(
            text = node.text?.toString(),
            contentDescription = node.contentDescription?.toString(),
            viewIdResourceName = node.viewIdResourceName,
            className = node.className?.toString(),
            isVisibleToUser = node.isVisibleToUser,
            isEnabled = node.isEnabled,
            clickableSelfOrAncestor = clickable,
        ) to node
        val childRemaining =
            if (node.isClickable) CLICKABLE_ANCESTOR_HOPS else (clickableDepthRemaining - 1).coerceAtLeast(-1)
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            collectNode(child, depth + 1, childRemaining, result)
        }
    }

    private fun resolveClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth <= CLICKABLE_ANCESTOR_HOPS) {
            if (current.isClickable && current.isEnabled) return current
            current = current.parent
            depth++
        }
        return null
    }

    private fun getProcessNameCompat(): String = android.app.Application.getProcessName()

    private fun tryClickLocationToggle(
        root: AccessibilityNodeInfo,
        route: LocationSettingsRoute,
    ): Boolean {
        // 1. Primary: match resource-id from OEM routing table.
        for (viewId in route.toggleViewIds) {
            val matches = runCatching { root.findAccessibilityNodeInfosByViewId(viewId) }.getOrNull().orEmpty()
            for (node in matches) {
                if (clickIfUncheckedToggle(node)) return true
            }
        }

        // 2. Secondary: match text hints from OEM routing table and look near the matched node.
        for (hint in route.toggleTextHints) {
            val matches = runCatching { root.findAccessibilityNodeInfosByText(hint) }.getOrNull().orEmpty()
            for (node in matches) {
                if (clickIfUncheckedToggle(node)) return true
                node.parent?.let { parent ->
                    findFirstCheckable(parent)?.let { toggle ->
                        if (clickIfUncheckedToggle(toggle)) return true
                    }
                }
            }
        }

        // 3. Fallback: first unchecked top-level Switch / ToggleButton on the Location Settings screen.
        return findFirstCheckable(root)?.let { clickIfUncheckedToggle(it) } == true
    }

    private fun findFirstCheckable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (root.isCheckable && root.isEnabled) {
            val cls = root.className?.toString().orEmpty()
            if (cls.contains("Switch", ignoreCase = true) || cls.contains("Toggle", ignoreCase = true)) {
                return root
            }
        }
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val found = findFirstCheckable(child)
            if (found != null) return found
        }
        return null
    }

    private fun clickIfUncheckedToggle(node: AccessibilityNodeInfo): Boolean {
        if (!node.isEnabled) return false
        if (node.isCheckable && node.isChecked) return false
        if (node.isCheckable && node.isClickable) {
            return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 4) {
            if (current.isClickable && current.isEnabled) {
                if (current.isCheckable && current.isChecked) return false
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
            depth++
        }
        return false
    }

    data class PendingToggleRequest(
        val route: LocationSettingsRoute,
        val deadlineMs: Long,
        val onTapped: () -> Unit,
    )

    companion object {
        private const val TAG = "LocToggleA11y"
        private const val GUARD_TAG = "AutoUpdateGuard"
        private const val IDENTITY_REFRESH_MS = 1_000L
        private const val SKIP_LOG_INTERVAL_MS = 2_000L
        private const val MAX_TREE_DEPTH = 30
        private const val MAX_NODE_COUNT = 500
        private const val CLICKABLE_ANCESTOR_HOPS = 4

        @Volatile
        var instance: LocationToggleAccessibilityService? = null
            private set

        @Volatile
        private var activeRequest: PendingToggleRequest? = null

        fun arm(request: PendingToggleRequest) {
            activeRequest = request
        }

        fun clear() {
            activeRequest = null
        }

        fun isEnabledInSettings(context: Context): Boolean {
            val expected = ComponentName(context, LocationToggleAccessibilityService::class.java).flattenToString()
            val enabledServices =
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                ).orEmpty()
            return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}
