package com.livetracker.feature.auth

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.livetracker.core.common.AppError
import com.livetracker.core.common.AppResult
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.logging.Level
import java.util.logging.Logger

data class GoogleSignInToken(
    val idToken: String,
    val rawNonce: String,
)

/**
 * Google Sign-In via Android Credential Manager ONLY (C7).
 * Zero email/password UI. Sends SHA-256(nonce) to Google and rawNonce to Supabase Auth.
 */
class GoogleCredentialSignIn {
    suspend fun requestGoogleIdToken(
        activity: Activity,
        webClientId: String,
    ): AppResult<GoogleSignInToken> {
        if (webClientId.isBlank()) {
            return AppResult.Failure(
                AppError.Validation(
                    "GOOGLE_WEB_CLIENT_ID",
                    "Google Sign-In is not configured (missing GOOGLE_WEB_CLIENT_ID in local.properties)",
                ),
            )
        }

        val rawNonce = generateNonce()
        val hashedNonce = sha256Hex(rawNonce)
        val googleOption =
            GetGoogleIdOption
                .Builder()
                .setServerClientId(webClientId)
                .setFilterByAuthorizedAccounts(false)
                .setNonce(hashedNonce)
                .build()
        val request =
            GetCredentialRequest
                .Builder()
                .addCredentialOption(googleOption)
                .build()

        return try {
            val response = CredentialManager.create(activity).getCredential(activity, request)
            val credential = response.credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                val googleCredential = GoogleIdTokenCredential.createFrom(credential.data)
                AppResult.Success(GoogleSignInToken(googleCredential.idToken, rawNonce))
            } else {
                AppResult.Failure(AppError.Validation("credential", "Unsupported credential type returned"))
            }
        } catch (cancelled: GetCredentialCancellationException) {
            logger.log(Level.INFO, "Google Sign-In cancelled by user", cancelled)
            AppResult.Failure(AppError.Validation("signIn", "Sign-in cancelled"))
        } catch (error: GoogleIdTokenParsingException) {
            logger.log(Level.WARNING, "Failed to parse Google ID token", error)
            AppResult.Failure(AppError.Unknown(error))
        } catch (error: GetCredentialException) {
            logger.log(Level.WARNING, "Credential Manager sign-in failed", error)
            AppResult.Failure(AppError.Unknown(error))
        }
    }

    private fun generateNonce(): String {
        val bytes = ByteArray(NONCE_BYTES).also(secureRandom::nextBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
    }

    companion object {
        private const val NONCE_BYTES = 32
        private val secureRandom = SecureRandom()
        private val logger: Logger = Logger.getLogger("GoogleCredentialSignIn")
    }
}
