package com.livetracker.core.domain.repository

import com.livetracker.core.common.AppResult
import com.livetracker.core.domain.model.UserProfile

/**
 * Reads the authenticated user's profile row from public.profiles.
 * Role MUST come from profiles.role (never user_metadata).
 */
interface ProfileRepository {
    suspend fun getCurrentProfile(userId: String): AppResult<UserProfile?>
}
