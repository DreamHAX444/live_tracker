package com.livetracker.feature.media

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.livetracker.core.designsystem.component.SyncingChip
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.media.AvSyncBandStatus
import com.livetracker.core.domain.media.MediaViewerMode
import com.livetracker.core.domain.media.SnapshotCadence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Suppress("FunctionNaming", "LongMethod")
@Composable
fun MediaScreen(
    state: MediaUiState,
    onSwitchMode: (MediaViewerMode) -> Unit,
    onSelectCadence: (SnapshotCadence) -> Unit,
    onRetryIce: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxSize().safeDrawingPadding(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(TraceTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceMd),
        ) {
            MediaHeader(
                deviceId = state.deviceId,
                connectionState = state.connectionState,
                onBack = onBack,
            )

            MediaPreviewBox(
                frameBytes = state.displayFrameBytes,
                connectionState = state.connectionState,
                ramSnapshotCapturedAtEpochMillis = state.ramSnapshotCapturedAtEpochMillis,
                modifier = Modifier.fillMaxWidth().weight(1f),
            )

            state.statusMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            state.errorMessage?.let { error ->
                Surface(
                    shape = RoundedCornerShape(TraceTokens.RadiusMd),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(TraceTokens.SpaceMd),
                    )
                }
            }

            if (state.avSyncOffsetMs != null && state.avSyncBandStatus != null) {
                val bandText =
                    when (state.avSyncBandStatus) {
                        AvSyncBandStatus.IN_BAND -> "A/V sync ${state.avSyncOffsetMs} ms (BT.1359 OK)"
                        AvSyncBandStatus.AUDIO_LEADING_OUT_OF_BAND ->
                            "A/V sync +${state.avSyncOffsetMs} ms (audio leading >45 ms)"
                        AvSyncBandStatus.AUDIO_LAGGING_OUT_OF_BAND ->
                            "A/V sync ${state.avSyncOffsetMs} ms (audio lagging <-125 ms)"
                    }
                Text(
                    text = bandText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm),
                modifier = Modifier.fillMaxWidth(),
            ) {
                SnapshotCadence.entries.forEach { cadence ->
                    FilterChip(
                        selected = state.snapshotCadence == cadence,
                        onClick = { onSelectCadence(cadence) },
                        label = { Text(cadence.label) },
                        modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget),
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedButton(
                    onClick = { onSwitchMode(MediaViewerMode.VIDEO_ONLY) },
                    modifier = Modifier.weight(1f).heightIn(min = TraceTokens.MinTouchTarget),
                ) {
                    Text("Camera only")
                }
                OutlinedButton(
                    onClick = { onSwitchMode(MediaViewerMode.AUDIO_ONLY) },
                    modifier = Modifier.weight(1f).heightIn(min = TraceTokens.MinTouchTarget),
                ) {
                    Text("Audio only")
                }
                OutlinedButton(
                    onClick = { onSwitchMode(MediaViewerMode.AUDIO_AND_VIDEO) },
                    modifier = Modifier.weight(1f).heightIn(min = TraceTokens.MinTouchTarget),
                ) {
                    Text("Both 480p")
                }
            }
            Button(
                onClick = onRetryIce,
                modifier = Modifier.fillMaxWidth().heightIn(min = TraceTokens.MinTouchTarget),
            ) {
                Text("Retry ICE")
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun MediaHeader(
    deviceId: String,
    connectionState: MediaConnectionState,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Media · $deviceId",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "STUN-only WebRTC · RAM-only snapshot fallback",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (connectionState == MediaConnectionState.LOADING_CACHE ||
            connectionState == MediaConnectionState.NEGOTIATING
        ) {
            SyncingChip()
        }
        Spacer(modifier = Modifier.padding(horizontal = TraceTokens.SpaceXs))
        OutlinedButton(
            onClick = onBack,
            modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget),
        ) {
            Text("Close")
        }
    }
}

@Suppress("FunctionNaming", "LongMethod")
@Composable
private fun MediaPreviewBox(
    frameBytes: ByteArray?,
    connectionState: MediaConnectionState,
    ramSnapshotCapturedAtEpochMillis: Long?,
    modifier: Modifier = Modifier,
) {
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(frameBytes) {
        bitmap =
            if (frameBytes == null) {
                null
            } else {
                withContext(Dispatchers.Default) {
                    BitmapFactory.decodeByteArray(frameBytes, 0, frameBytes.size)?.asImageBitmap()
                }
            }
    }
    val currentBitmap = bitmap
    Box(
        modifier =
            modifier
                .background(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(TraceTokens.RadiusMd),
                ),
        contentAlignment = Alignment.Center,
    ) {
        if (currentBitmap != null) {
            Image(
                bitmap = currentBitmap,
                contentDescription = "Latest camera preview frame",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
            if (ramSnapshotCapturedAtEpochMillis != null) {
                val ageSec =
                    ((System.currentTimeMillis() - ramSnapshotCapturedAtEpochMillis) / 1_000L)
                        .coerceAtLeast(0L)
                Surface(
                    shape = RoundedCornerShape(TraceTokens.RadiusMd),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(TraceTokens.SpaceSm),
                ) {
                    Text(
                        text = "Snapshot age ${ageSec}s",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text =
                        when (connectionState) {
                            MediaConnectionState.LOADING_CACHE -> "Loading cached preview…"
                            MediaConnectionState.NEGOTIATING -> "Waiting for live frame…"
                            MediaConnectionState.SNAPSHOT_FALLBACK -> "Snapshot fallback active (RAM-only)"
                            MediaConnectionState.CAP_REFUSED -> "Viewer limit reached"
                            MediaConnectionState.LIVE -> "Live stream connected"
                            MediaConnectionState.ERROR -> "Media unavailable"
                        },
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Max 2 video @480p / 4 audio · Zero paid TURN",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
