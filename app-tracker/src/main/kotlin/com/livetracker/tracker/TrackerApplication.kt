package com.livetracker.tracker

import android.app.Application
import android.util.Log
import androidx.work.Configuration
import com.google.firebase.FirebaseApp
import com.livetracker.tracker.bg.BgGraph
import com.livetracker.tracker.bg.location.OutboxSyncWorker
import com.livetracker.tracker.bg.telemetry.HeartbeatCheckInWorker

/**
 * Headless tracker Application entrypoint (B1):
 * - Branches strictly on process name.
 * - Initializes manual DI BgGraph ONLY inside the :bg process.
 * - Configures WorkManager to run in :bg via Configuration.Provider (on-demand init).
 * - Zero UI init, zero notifications, zero SupabaseClient in the main process.
 */
class TrackerApplication :
    Application(),
    Configuration.Provider {
    var bgGraph: BgGraph? = null
        private set

    override val workManagerConfiguration: Configuration
        get() =
            Configuration
                .Builder()
                .setDefaultProcessName("$packageName$BG_PROCESS_SUFFIX")
                .build()

    override fun onCreate() {
        super.onCreate()
        val processName = getProcessName()
        if (processName.endsWith(BG_PROCESS_SUFFIX)) {
            Log.i(TAG, "Starting :bg process ($processName)")
            com.livetracker.tracker.bg.forensics.CrashReporter.install(applicationContext)
            if (FirebaseApp.getApps(applicationContext).isEmpty()) {
                val app = FirebaseApp.initializeApp(applicationContext)
                Log.i(TAG, "Initialized FirebaseApp in :bg (ok=${app != null})")
            }
            bgGraph = BgGraph(applicationContext)
            bgGraph?.liveLocationCoordinator?.startLocationToggleMonitoring()
            // Keep periodic 15-min check-in & outbox sync always registered whenever :bg starts.
            HeartbeatCheckInWorker.schedulePeriodicCheckIn(applicationContext)
            OutboxSyncWorker.schedulePeriodicCheckIn(applicationContext)
            HeartbeatCheckInWorker.enqueueOneTime(applicationContext)
        } else {
            Log.i(TAG, "Starting headless tracker main process ($processName); no UI or :bg init")
        }
    }

    companion object {
        private const val TAG = "TrackerApplication"
        private const val BG_PROCESS_SUFFIX = ":bg"
    }
}
