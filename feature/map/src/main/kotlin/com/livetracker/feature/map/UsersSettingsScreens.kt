@file:Suppress("MatchingDeclarationName")

package com.livetracker.feature.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.livetracker.core.designsystem.theme.TraceTokens
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.domain.model.UserRole

/**
 * Users list reached via 3-dot drawer -> Users (C1).
 * Strictly two roles: Owner and User (zero admin, zero Manager).
 */
@Suppress("FunctionNaming")
@Composable
fun UsersListScreen(
    activeUser: UserProfile,
    onBack: () -> Unit,
    onOpenUserDetails: (String) -> Unit,
) {
    val roleLabel = if (activeUser.role == UserRole.OWNER) "Owner" else "User"
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(TraceTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceMd),
        ) {
            TextButton(onClick = onBack, modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget)) {
                Text("← Back to Map")
            }
            Text(text = "Users", style = MaterialTheme.typography.headlineSmall)
            Text(
                text = "Tap a user to open User Details (all settings live there).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = TraceTokens.MinTouchTarget)
                        .clickable { onOpenUserDetails(activeUser.id) }
                        .padding(vertical = TraceTokens.SpaceSm),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = activeUser.displayName ?: activeUser.email ?: "Signed-in account",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    activeUser.email?.let { email ->
                        Text(
                            text = email,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = roleLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/**
 * Single settings home: 3-dot drawer -> Users -> User Details (C1 binding rule).
 */
@Suppress("FunctionNaming")
@Composable
fun UserDetailsSettingsScreen(
    activeUser: UserProfile,
    settings: ControllerSettings,
    onMapStyleChange: (MapStyleOption) -> Unit,
    onDistanceUnitChange: (DistanceUnit) -> Unit,
    onLocationOffAlertsChange: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val roleLabel = if (activeUser.role == UserRole.OWNER) "Owner" else "User"
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(TraceTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(TraceTokens.SpaceMd),
        ) {
            TextButton(onClick = onBack, modifier = Modifier.heightIn(min = TraceTokens.MinTouchTarget)) {
                Text("← Back to Users")
            }
            Text(text = "User Details & Settings", style = MaterialTheme.typography.headlineSmall)
            Text(
                text = "${activeUser.displayName ?: activeUser.email ?: activeUser.id} · Role: $roleLabel",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()

            Text(text = "Map Style (Free, no API key)", style = MaterialTheme.typography.titleSmall)
            MapStyleSelector(selected = settings.mapStyle, onSelect = onMapStyleChange)

            HorizontalDivider()

            Text(text = "Distance Units", style = MaterialTheme.typography.titleSmall)
            DistanceUnitSelector(selected = settings.distanceUnit, onSelect = onDistanceUnitChange)

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = TraceTokens.MinTouchTarget),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Show location-off banner alerts",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Switch(
                    checked = settings.locationOffAlertsEnabled,
                    onCheckedChange = onLocationOffAlertsChange,
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun MapStyleSelector(
    selected: MapStyleOption,
    onSelect: (MapStyleOption) -> Unit,
) {
    MapStyleOption.entries.forEach { option ->
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = TraceTokens.MinTouchTarget)
                    .clickable { onSelect(option) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected == option, onClick = { onSelect(option) })
            Text(text = option.displayName, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun DistanceUnitSelector(
    selected: DistanceUnit,
    onSelect: (DistanceUnit) -> Unit,
) {
    DistanceUnit.entries.forEach { unit ->
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = TraceTokens.MinTouchTarget)
                    .clickable { onSelect(unit) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected == unit, onClick = { onSelect(unit) })
            Text(text = unit.displayName, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
