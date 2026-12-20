package com.livetracker.tracker

import android.app.Application
import android.util.Log
import com.livetracker.tracker.bg.BgGraph

/**
 * Headless tracker Application entrypoint (B1):
 * - Branches strictly on process name.
 * - Initializes manual DI BgGraph ONLY inside the :bg process.
 * - Zero UI init, zero notifications, zero SupabaseClient in the main process.
 */
class TrackerApplication : Application() {
    var bgGraph: BgGraph? = null
        private set

    override fun onCreate() {
        super.onCreate()
        val processName = getProcessName()
        if (processName.endsWith(BG_PROCESS_SUFFIX)) {
            Log.i(TAG, "Starting :bg process ($processName)")
            bgGraph = BgGraph(applicationContext)
        } else {
            Log.i(TAG, "Starting headless tracker main process ($processName); no UI or :bg init")
        }
    }

    companion object {
        private const val TAG = "TrackerApplication"
        private const val BG_PROCESS_SUFFIX = ":bg"
    }
}
