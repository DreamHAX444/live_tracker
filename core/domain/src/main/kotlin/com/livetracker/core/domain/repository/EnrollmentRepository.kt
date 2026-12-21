package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.EnrollmentRequest
import com.livetracker.core.domain.model.EnrollmentRequestResult
import com.livetracker.core.domain.model.EnrollmentStatusResult
import com.livetracker.core.domain.model.EnrollmentWindow

interface EnrollmentRepository {
    suspend fun listWindows(): AppResult<List<EnrollmentWindow>> = AppResult.Success(emptyList())

    suspend fun listRequests(): AppResult<List<EnrollmentRequest>> = AppResult.Success(emptyList())

    suspend fun openWindow(
        durationSeconds: Int = 600,
        maxDevices: Int = 1,
    ): AppResult<EnrollmentWindow>

    suspend fun closeWindow(windowId: String): AppResult<Unit>

    suspend fun requestEnrollment(
        pubkeySha256: String,
        manufacturer: String?,
        model: String?,
        osVersion: String?,
        appVersionCode: Int?,
    ): AppResult<EnrollmentRequestResult>

    suspend fun getMyStatus(): AppResult<EnrollmentStatusResult>

    suspend fun approveRequest(
        requestId: String,
        label: String,
        rebindDeviceId: String? = null,
    ): AppResult<String>

    suspend fun rejectRequest(requestId: String): AppResult<Unit>
}
