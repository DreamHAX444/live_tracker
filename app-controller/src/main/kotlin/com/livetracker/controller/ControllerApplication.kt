package com.livetracker.controller

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

/**
 * Controller app entry point (C2/C7).
 * Strictly zero fleet-data prefetch here — all fleet reads happen after PIN/biometric unlock.
 */
@HiltAndroidApp
class ControllerApplication : Application()
