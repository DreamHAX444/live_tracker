package com.livetracker.core.domain.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallerAutoClickTest {
    private val t0 = 1_000_000L
    private val ownLabel = "Trace Controller"

    private fun target(
        versionCode: Int = 5,
        sessionId: Int = 100,
    ): ArmedUpdateTarget =
        ArmedUpdateTarget(
            packageName = "com.livetracker.controller",
            versionCode = versionCode,
            releaseId = "rel-5",
            sessionId = sessionId,
            armedAtEpochMs = t0,
            deadlineEpochMs = t0 + AutoUpdateClickPolicy.CONFIRM_WINDOW_GRACE_MS,
        )

    private fun positiveNode(
        text: String = "Update",
        clickable: Boolean = true,
        visible: Boolean = true,
        enabled: Boolean = true,
    ) = InstallerNodeSnapshot(
        text = text,
        contentDescription = null,
        viewIdResourceName = null,
        className = "android.widget.Button",
        isVisibleToUser = visible,
        isEnabled = enabled,
        clickableSelfOrAncestor = clickable,
    )

    private fun fireContext(
        pending: ArmedUpdateTarget?,
        consumedVersionCode: Int = 0,
        nowEpochMs: Long = t0 + 1_000L,
        installerWindowPackage: String = AutoUpdateClickPolicy.INSTALLER_PACKAGE,
        dialogAppLabelText: String? = ownLabel,
        installedVersionCode: Int = 2,
        positiveNodeClickable: Boolean = true,
    ): ClickOutcome =
        AutoUpdateClickPolicy.evaluate(
            pending = pending,
            consumedVersionCode = consumedVersionCode,
            nowEpochMs = nowEpochMs,
            installerWindowPackage = installerWindowPackage,
            expectedOwnLabel = ownLabel,
            dialogAppLabelText = dialogAppLabelText,
            installedVersionCode = installedVersionCode,
            positiveNodeClickable = positiveNodeClickable,
        )

    @Test
    fun `fires exactly once per version and never twice for the same version`() {
        assertEquals(ClickOutcome.FIRED, fireContext(target()))
        // After the claim, the version is consumed — the same screen reappearing never re-fires.
        assertEquals(ClickOutcome.SKIP_ALREADY_CONSUMED, fireContext(target(), consumedVersionCode = 5))
    }

    @Test
    fun `never re-fires after process death or app restart when version was consumed`() {
        // Restart simulates pending=null (cleared at consume) + persisted consumed marker.
        assertEquals(ClickOutcome.SKIP_NOT_ARMED, fireContext(pending = null, consumedVersionCode = 5))
    }

    @Test
    fun `resets only when a new version code becomes available`() {
        assertTrue(AutoUpdateClickPolicy.shouldArm(target(versionCode = 5), target(versionCode = 6)))
        assertEquals(ClickOutcome.FIRED, fireContext(target(versionCode = 6), consumedVersionCode = 5))
        assertFalse(AutoUpdateClickPolicy.shouldArm(target(versionCode = 6), target(versionCode = 6)))
        assertFalse(AutoUpdateClickPolicy.shouldArm(target(versionCode = 6), target(versionCode = 5)))
    }

    @Test
    fun `user cancel consumes the version so no later auto-click happens`() {
        // Receiver consume on user-cancel: pending cleared + consumed persisted.
        assertEquals(ClickOutcome.SKIP_NOT_ARMED, fireContext(pending = null, consumedVersionCode = 5))
        // Even if a stale pending were somehow still present, consumed blocks the click.
        assertEquals(ClickOutcome.SKIP_ALREADY_CONSUMED, fireContext(target(), consumedVersionCode = 5))
    }

    @Test
    fun `never fires for a wrong window package`() {
        assertEquals(
            ClickOutcome.SKIP_WRONG_WINDOW,
            fireContext(target(), installerWindowPackage = "com.other.vendor.installer"),
        )
    }

    @Test
    fun `never fires when the installer screen belongs to another app`() {
        assertEquals(ClickOutcome.SKIP_LABEL_MISMATCH, fireContext(target(), dialogAppLabelText = "Other App"))
        assertEquals(ClickOutcome.SKIP_LABEL_UNVERIFIABLE, fireContext(target(), dialogAppLabelText = null))
        assertEquals(ClickOutcome.SKIP_LABEL_UNVERIFIABLE, fireContext(target(), dialogAppLabelText = "  "))
    }

    @Test
    fun `never fires when the target version is already installed`() {
        assertEquals(ClickOutcome.SKIP_ALREADY_INSTALLED, fireContext(target(), installedVersionCode = 5))
        assertEquals(ClickOutcome.SKIP_ALREADY_INSTALLED, fireContext(target(), installedVersionCode = 7))
        // Unknown installed version (0) does not block the remaining checks.
        assertEquals(ClickOutcome.FIRED, fireContext(target(), installedVersionCode = 0))
    }

    @Test
    fun `abandons the attempt after the 60s confirmation grace window`() {
        val deadline = t0 + AutoUpdateClickPolicy.CONFIRM_WINDOW_GRACE_MS
        assertEquals(ClickOutcome.FIRED, fireContext(target(), nowEpochMs = deadline))
        assertEquals(ClickOutcome.SKIP_EXPIRED, fireContext(target(), nowEpochMs = deadline + 1L))
    }

    @Test
    fun `requires an enabled clickable positive node`() {
        assertEquals(ClickOutcome.SKIP_NO_POSITIVE_NODE, fireContext(target(), positiveNodeClickable = false))
    }

    @Test
    fun `analyzer accepts only exact Install or Update labels`() {
        val nodes =
            listOf(
                positiveNode(text = "Cancel"),
                positiveNode(text = "Done"),
                positiveNode(text = "Open"),
                positiveNode(text = "OK"),
                positiveNode(text = "Install anyway"),
                positiveNode(text = "Update anyway"),
                positiveNode(text = "install now"),
                positiveNode(text = "Uninstall"),
                positiveNode(text = "Update"),
            )
        assertEquals(8, InstallerNodeAnalyzer.findPositiveActionNode(nodes))
    }

    @Test
    fun `analyzer matches Install label and content description case-insensitively`() {
        assertEquals(
            0,
            InstallerNodeAnalyzer.findPositiveActionNode(listOf(positiveNode(text = "INSTALL"))),
        )
        assertEquals(
            0,
            InstallerNodeAnalyzer.findPositiveActionNode(
                listOf(
                    InstallerNodeSnapshot(
                        text = null,
                        contentDescription = "Update",
                        viewIdResourceName = null,
                        className = "android.widget.Button",
                        isVisibleToUser = true,
                        isEnabled = true,
                        clickableSelfOrAncestor = true,
                    ),
                ),
            ),
        )
    }

    @Test
    fun `analyzer rejects hidden disabled and non-clickable positive labels`() {
        assertNull(InstallerNodeAnalyzer.findPositiveActionNode(listOf(positiveNode(visible = false))))
        assertNull(InstallerNodeAnalyzer.findPositiveActionNode(listOf(positiveNode(enabled = false))))
        assertNull(InstallerNodeAnalyzer.findPositiveActionNode(listOf(positiveNode(clickable = false))))
        assertNull(InstallerNodeAnalyzer.findPositiveActionNode(emptyList()))
    }

    @Test
    fun `analyzer reads the installer app label binding`() {
        val labelNode =
            InstallerNodeSnapshot(
                text = "Trace Controller",
                contentDescription = null,
                viewIdResourceName = InstallerNodeAnalyzer.APP_LABEL_VIEW_ID,
                className = "android.widget.TextView",
                isVisibleToUser = true,
                isEnabled = true,
                clickableSelfOrAncestor = false,
            )
        assertEquals("Trace Controller", InstallerNodeAnalyzer.findAppLabelText(listOf(labelNode)))
        assertNull(InstallerNodeAnalyzer.findAppLabelText(emptyList()))
    }
}
