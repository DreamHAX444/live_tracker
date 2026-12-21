package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.ControllerInstallation

interface DiagnosticsInventoryRepository {
    suspend fun listInstallations(): AppResult<List<ControllerInstallation>>

    suspend fun revokeInstallation(controllerId: String): AppResult<Unit>
}
