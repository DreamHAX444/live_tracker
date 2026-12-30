package com.livetracker.feature.map

import com.livetracker.core.designsystem.theme.LocalSettingsColors
import com.livetracker.core.designsystem.theme.SettingsTokens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Lightweight zero-dependency avatar fetcher & memory cache for `avatar_url` sign-in snapshots.
 * Falls back cleanly to initials when offline, missing, or fetch fails (logs failure per spec).
 */
internal object AvatarImageCache {
    private val logger = Logger.getLogger("AvatarImageCache")
    private val bitmaps = ConcurrentHashMap<String, Bitmap>()
    private const val TIMEOUT_MS = 6_000

    fun peek(url: String): Bitmap? = bitmaps[url]

    suspend fun load(url: String): Bitmap? {
        bitmaps[url]?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val conn =
                    (URL(url).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = TIMEOUT_MS
                        readTimeout = TIMEOUT_MS
                    }
                try {
                    if (conn.responseCode !in 200..299) {
                        error("HTTP ${conn.responseCode}")
                    }
                    val bmp = conn.inputStream.use { BitmapFactory.decodeStream(it) }
                    if (bmp != null) {
                        bitmaps[url] = bmp
                    }
                    bmp
                } finally {
                    conn.disconnect()
                }
            }.onFailure { err ->
                logger.log(Level.WARNING, "Avatar load failed for $url; using initials fallback", err)
            }.getOrNull()
        }
    }

    fun initialsFor(
        displayName: String?,
        email: String?,
    ): String {
        val source = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: email?.substringBefore('@')?.trim().orEmpty()
        if (source.isEmpty()) return "?"
        val parts = source.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return if (parts.size >= 2) {
            "${parts.first().first()}${parts.last().first()}".uppercase()
        } else {
            source.take(2).uppercase()
        }
    }
}

@Suppress("FunctionNaming")
@Composable
internal fun UserAvatar(
    avatarUrl: String?,
    displayName: String?,
    email: String?,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSettingsColors.current
    var bitmap by remember(avatarUrl) { mutableStateOf(avatarUrl?.let(AvatarImageCache::peek)) }
    LaunchedEffect(avatarUrl) {
        if (!avatarUrl.isNullOrBlank() && bitmap == null) {
            bitmap = AvatarImageCache.load(avatarUrl)
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .size(size)
                .clip(CircleShape)
                .background(colors.surfaceElevated)
                .border(SettingsTokens.HairlineWidth, colors.hairlineBorder, CircleShape),
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = "User avatar",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = AvatarImageCache.initialsFor(displayName, email),
                color = colors.textPrimary,
                fontSize = (size.value * 0.36f).sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
