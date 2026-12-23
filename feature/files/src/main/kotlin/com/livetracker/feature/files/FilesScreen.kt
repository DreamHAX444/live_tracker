package com.livetracker.feature.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.files.FileTransferPolicy

@Suppress("FunctionNaming", "LongMethod")
@Composable
fun FilesScreen(
    state: FilesUiState,
    onDownload: (RemoteFileItem) -> Unit,
    onSendToDevice: (RemoteFileItem) -> Unit,
    onRemoteDelete: (RemoteFileItem) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit = onLoadMore,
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Files · ${state.deviceId}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "LAN → DataChannel → <=45 MB Ephemeral / >45 MB Drive relay",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(
                    onClick = onBack,
                    modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget),
                ) {
                    Text("Close")
                }
            }

            state.activeTransfer?.let { transfer ->
                Surface(
                    shape = RoundedCornerShape(TraceTokens.RadiusMd),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(TraceTokens.SpaceMd)) {
                        Text(
                            text = "${transfer.fileName} · ${transfer.tier.displayLabel}",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(
                            text = transfer.message ?: transfer.state.name,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            state.statusMessage?.let { status ->
                Surface(
                    shape = RoundedCornerShape(TraceTokens.RadiusMd),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(TraceTokens.SpaceMd),
                    )
                }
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

            if (state.isLoading && state.items.isEmpty()) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator()
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Loading files…",
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
            } else if (state.items.isEmpty() && state.errorMessage != null) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "Could not load files",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = onRetry,
                        modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget),
                    ) {
                        Text("Retry")
                    }
                }
            } else if (state.items.isEmpty()) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "No files found on this device",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Note: remote tracker browsing is not wired yet (local view only).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm),
                ) {
                    items(state.items, key = { it.id }) { item ->
                        FileRowCard(
                            item = item,
                            isOwner = state.isOwner,
                            lanReachable = state.lanReachable,
                            dataChannelReady = state.dataChannelReady,
                            onDownload = { onDownload(item) },
                            onSendToDevice = { onSendToDevice(item) },
                            onRemoteDelete = { onRemoteDelete(item) },
                        )
                    }
                    if (state.hasMore) {
                        item {
                            Button(
                                onClick = onLoadMore,
                                modifier = Modifier.fillMaxWidth().heightIn(min = TraceTokens.MinTouchTarget),
                            ) {
                                Text("Load more (50/page)")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun FileRowCard(
    item: RemoteFileItem,
    isOwner: Boolean,
    lanReachable: Boolean,
    dataChannelReady: Boolean,
    onDownload: () -> Unit,
    onSendToDevice: () -> Unit,
    onRemoteDelete: () -> Unit,
) {
    val tier = FileTransferPolicy.selectTransportTier(item.sizeBytes, lanReachable, dataChannelReady)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(TraceTokens.SpaceMd)) {
            Text(text = item.name, style = MaterialTheme.typography.titleSmall)
            Text(
                text = "${item.sizeBytes} B · ${tier.displayLabel}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(TraceTokens.SpaceSm)) {
                OutlinedButton(
                    onClick = onDownload,
                    modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget),
                ) {
                    Text("Download")
                }
                OutlinedButton(
                    onClick = onSendToDevice,
                    modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget),
                ) {
                    Text("Send")
                }
                if (isOwner) {
                    OutlinedButton(
                        onClick = onRemoteDelete,
                        modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget),
                    ) {
                        Text("Delete")
                    }
                }
            }
        }
    }
}
