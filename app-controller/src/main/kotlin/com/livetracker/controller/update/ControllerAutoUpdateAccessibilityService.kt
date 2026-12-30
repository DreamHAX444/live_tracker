package com.livetracker.controller.update

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.livetracker.core.domain.update.AutoUpdateClickPolicy
import com.livetracker.core.domain.update.ClickOutcome
import com.livetracker.core.domain.update.InstallerNodeAnalyzer
import com.livetracker.core.domain.update.InstallerNodeSnapshot
import java.util.logging.Logger

/**
 * Controller "Trace Auto Update" AccessibilityService (production).
 *
 * Watches ONLY `com.android.packageinstaller` windows. When our own verified update
 * confirmation dialog appears, it fires the ONE allowed click on the positive button via the
 * shared guarded engine (`AutoUpdateClickPolicy` + `AutoUpdateGuardStore`, claim persisted with
 * commit() BEFORE performAction). If Accessibility is off, nothing happens here and the existing
 * InstallGate manual path stays exactly as it was. Never taps Cancel/Done/Open, never sends Back,
 * never retries, never auto-grants Accessibility.
 */
class ControllerAutoUpdateAccessibilityService : AccessibilityService() {
    private val logger = Logger.getLogger("ControllerAutoUpdate")
    private var guardStore: AutoUpdateGuardStore? = null
    private var ownLabel: String? = null
    private var installedVersionCode: Int = 0
    private var identityFetchedAtMs: Long = 0L
    private var lastSkipLogAtMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (guardStore == null) guardStore = AutoUpdateGuardStore(applicationContext)
        logger.info("auto_service connected package=$packageName")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val store = guardStore ?: return
        val eventPackage = event?.packageName?.toString().orEmpty()
        if (!AutoUpdateClickPolicy.isInstallerWindow(eventPackage)) return
        val root = rootInActiveWindow ?: return
        val rootPackage = root.packageName?.toString().orEmpty()
        if (!AutoUpdateClickPolicy.isInstallerWindow(rootPackage)) return

        refreshIdentity()
        val label = ownLabel
        if (label == null) {
            logger.warning("auto_click outcome=skip reason=own_label_unavailable")
            return
        }

        val nodePairs = collectSnapshots(root)
        val snapshots = nodePairs.map { it.first }
        val positiveIndex = InstallerNodeAnalyzer.findPositiveActionNode(snapshots)
        val dialogLabel = InstallerNodeAnalyzer.findAppLabelText(snapshots)
        val outcome =
            store.claimClick(
                expectedOwnLabel = label,
                installerWindowPackage = rootPackage,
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
                logger.info(
                    "auto_click outcome=${if (dispatched) "fired" else "fired_claim_click_failed"} " +
                        "package=$packageName",
                )
            }

            ClickOutcome.SKIP_NOT_ARMED, ClickOutcome.SKIP_WRONG_WINDOW, ClickOutcome.SKIP_LABEL_MISMATCH,
            ClickOutcome.SKIP_LABEL_UNVERIFIABLE, ClickOutcome.SKIP_ALREADY_CONSUMED,
            -> logSkipThrottled(outcome)

            ClickOutcome.SKIP_ALREADY_INSTALLED, ClickOutcome.SKIP_EXPIRED, ClickOutcome.SKIP_NO_POSITIVE_NODE ->
                logger.info("auto_click outcome=$outcome package=$packageName")
        }
    }

    override fun onInterrupt() {
        logger.warning("auto_service interrupted")
    }

    private fun logSkipThrottled(outcome: ClickOutcome) {
        val now = System.currentTimeMillis()
        if (now - lastSkipLogAtMs < SKIP_LOG_INTERVAL_MS) return
        lastSkipLogAtMs = now
        logger.info("auto_click outcome=$outcome package=$packageName")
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
            logger.warning("auto_click identity_fetch_failed error=${error.message}")
        }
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

    private companion object {
        const val IDENTITY_REFRESH_MS = 1_000L
        const val SKIP_LOG_INTERVAL_MS = 2_000L
        const val MAX_TREE_DEPTH = 30
        const val MAX_NODE_COUNT = 500
        const val CLICKABLE_ANCESTOR_HOPS = 4
    }
}
