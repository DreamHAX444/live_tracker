package com.livetracker.tracker.bg.location

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Accessibility service dedicated ONLY to toggling the system Location switch ON when requested
 * by a remote `location_on` command, then pressing Back to return cleanly.
 *
 * Requires ONE-TIME manual enablement by the user in Android Accessibility settings (shown in SetupActivity).
 * Zero root, zero Device Owner, zero hardcoded pixel coordinates.
 */
class LocationToggleAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "LocationToggleAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pending = activeRequest ?: return
        if (System.currentTimeMillis() > pending.deadlineMs) {
            activeRequest = null
            return
        }
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString().orEmpty()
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
