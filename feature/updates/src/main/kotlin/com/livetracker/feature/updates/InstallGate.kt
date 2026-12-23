package com.livetracker.feature.updates

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * Single component owning the controller `canRequestPackageInstalls()` permission gate (Phase 2).
 *
 * Rules:
 * - Checked BEFORE download and immediately BEFORE install.
 * - Never nags on page open — triggered strictly when the user taps Update.
 * - Opens `ACTION_MANAGE_UNKNOWN_APP_SOURCES` with this app's package URI.
 * - Re-checks on return (`ON_RESUME`): auto-proceeds if granted; explicit blocked state if denied;
 *   never loops the prompt.
 */
class InstallGateState(
    private val context: Context,
    private val onPermissionEvent: (event: String) -> Unit,
) {
    var pendingAction: (() -> Unit)? by mutableStateOf(null)
        private set
    var showDialog: Boolean by mutableStateOf(false)
        private set
    var awaitingSettingsReturn: Boolean by mutableStateOf(false)
        private set
    var blockedMessage: String? by mutableStateOf(null)
        private set

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun requestThenRun(action: () -> Unit) {
        blockedMessage = null
        if (canInstall()) {
            onPermissionEvent("update_permission_granted")
            action()
        } else {
            onPermissionEvent("update_permission_prompted")
            pendingAction = action
            showDialog = true
        }
    }

    fun allowAndOpenSettings() {
        showDialog = false
        awaitingSettingsReturn = true
        val intent =
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        runCatching { context.startActivity(intent) }
            .onFailure {
                awaitingSettingsReturn = false
                pendingAction = null
                blockedMessage = "Could not open Install Unknown Apps settings."
                onPermissionEvent("update_permission_denied")
            }
    }

    fun dismissDialog() {
        showDialog = false
        pendingAction = null
        blockedMessage = "Install permission is required to update Trace."
        onPermissionEvent("update_permission_denied")
    }

    fun onHostResumed() {
        if (!awaitingSettingsReturn) return
        awaitingSettingsReturn = false
        val action = pendingAction
        pendingAction = null
        if (canInstall()) {
            blockedMessage = null
            onPermissionEvent("update_permission_granted")
            action?.invoke()
        } else {
            blockedMessage = "Install unknown apps permission is still disabled. Enable it in Settings to update."
            onPermissionEvent("update_permission_denied")
        }
    }
}

@Suppress("FunctionNaming")
@Composable
fun rememberInstallGate(onPermissionEvent: (event: String) -> Unit): InstallGateState {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val gate = remember(context) { InstallGateState(context, onPermissionEvent) }

    DisposableEffect(lifecycleOwner, gate) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    gate.onHostResumed()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (gate.showDialog) {
        AlertDialog(
            onDismissRequest = { gate.dismissDialog() },
            title = { Text("Allow app updates") },
            text = { Text("Trace needs permission to install updates from this app.") },
            confirmButton = {
                TextButton(onClick = { gate.allowAndOpenSettings() }) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = { gate.dismissDialog() }) {
                    Text("Not now")
                }
            },
        )
    }

    return gate
}
