@file:Suppress("MatchingDeclarationName")

package com.livetracker.feature.updates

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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.model.AppRelease

private const val SHA_PREVIEW_LEN = 16

/**
 * Owner-only Updates screen (C8).
 * Stock PackageInstaller self-update + driving tracker updates from signed `app_releases`.
 */
@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
@Composable
fun UpdatesScreen(
    state: UpdatesUiState,
    onRefresh: () -> Unit,
    onInstallControllerRelease: (AppRelease) -> Unit,
    onSendTrackerUpdate: (deviceId: String, AppRelease) -> Unit,
    onDismissBanner: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier.fillMaxSize().safeDrawingPadding()) {
        if (!state.isOwner) {
            Column(
                modifier = Modifier.fillMaxSize().padding(TraceTokens.SpaceLg),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Access denied", style = MaterialTheme.typography.titleLarge)
                Spacer(modifier = Modifier.height(TraceTokens.SpaceSm))
                Text("Updates are available to the owner account only.")
                Spacer(modifier = Modifier.height(TraceTokens.SpaceMd))
                Button(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Back to Map")
                }
            }
            return@Surface
        }

        val latestTrackerRelease = state.trackerReleases.firstOrNull()
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(TraceTokens.SpaceMd),
            verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceMd),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("← Map")
                    }
                    Text("Updates (Owner)", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = onRefresh, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Refresh")
                    }
                }
            }

            if (state.isLoading || state.isInstallingSelf) {
                item {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            state.errorMessage?.let { msg ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(TraceTokens.SpaceMd),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(msg, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = onDismissBanner) { Text("Dismiss") }
                        }
                    }
                }
            }
            state.statusMessage?.let { msg ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(TraceTokens.SpaceMd),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(msg, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = onDismissBanner) { Text("Dismiss") }
                        }
                    }
                }
            }

            item {
                Text(
                    "Controller Self-Update (GitHub Releases + ReleaseVerifier)",
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            if (state.controllerReleases.isEmpty() && !state.isLoading) {
                item { Text("No controller releases published yet.", style = MaterialTheme.typography.bodySmall) }
            } else {
                items(state.controllerReleases, key = { it.id }) { release ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(TraceTokens.SpaceMd),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                "${release.versionName} (v${release.versionCode})",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                "SHA-256: ${release.sha256.take(SHA_PREVIEW_LEN)}…",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Button(
                                onClick = { onInstallControllerRelease(release) },
                                enabled = !state.isInstallingSelf,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(if (state.isInstallingSelf) "Verifying…" else "Download, Verify & Install")
                            }
                        }
                    }
                }
            }

            item {
                Text("Tracker Fleet Updates", style = MaterialTheme.typography.titleSmall)
            }
            if (state.devices.isEmpty() && !state.isLoading) {
                item { Text("No enrolled tracker devices.", style = MaterialTheme.typography.bodySmall) }
            } else {
                items(state.devices, key = { it.id }) { device ->
                    val status = state.trackerStatuses[device.id]
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(TraceTokens.SpaceMd),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(device.label, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Installed: v${status?.installedVersionCode ?: device.appVersionCode ?: "?"} · " +
                                    "Status: ${status?.status?.wireValue ?: "none"}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            status?.errorDetail?.takeIf { it.isNotBlank() }?.let { err ->
                                Text(
                                    err,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            if (latestTrackerRelease != null) {
                                Button(
                                    onClick = { onSendTrackerUpdate(device.id, latestTrackerRelease) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(
                                        "Push ${latestTrackerRelease.versionName} " +
                                            "(v${latestTrackerRelease.versionCode})",
                                    )
                                }
                            } else {
                                Text(
                                    "No tracker release published in app_releases.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
