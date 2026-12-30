package com.livetracker.controller.update

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Non-exported receiver for Controller `PackageInstaller` session results (C8).
 * Handles `STATUS_PENDING_USER_ACTION` confirmation intents, success, and logged failures.
 * Terminal outcomes (success / failure / user cancel) consume the one-shot auto-click guard so
 * the same version can never auto-click twice.
 */
class ControllerInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val guardStore = AutoUpdateGuardStore(context)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    }
                if (confirmIntent != null) {
                    launchConfirmation(context, confirmIntent)
                } else {
                    logger.warning("PackageInstaller returned STATUS_PENDING_USER_ACTION without EXTRA_INTENT.")
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                logger.info("Controller self-update succeeded.")
                guardStore.consumePendingBySession(sessionId, "install_success")
            }

            else -> {
                logger.warning("Controller self-update failed (status=$status, message=$message).")
                guardStore.consumePendingBySession(sessionId, "install_failed_or_cancelled")
            }
        }
    }

    private fun launchConfirmation(
        context: Context,
        confirmIntent: Intent,
    ) {
        try {
            confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(confirmIntent)
        } catch (error: ActivityNotFoundException) {
            logger.log(Level.WARNING, "No activity available to handle update confirmation intent", error)
        } catch (error: SecurityException) {
            logger.log(Level.WARNING, "SecurityException launching update confirmation intent", error)
        }
    }

    companion object {
        private val logger: Logger = Logger.getLogger("ControllerInstallResultReceiver")
    }
}
