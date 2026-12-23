@file:Suppress("TooManyFunctions")

package com.livetracker.feature.map

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.livetracker.core.common.IsoTimeParser
import com.livetracker.core.domain.model.Device
import com.livetracker.core.domain.model.DevicePermissions
import com.livetracker.core.domain.model.TrackerPermissionPosture
import com.livetracker.core.domain.model.UserProfile
import com.livetracker.core.domain.model.UserRole
import com.livetracker.core.domain.repository.PermissionFlag
import com.livetracker.core.navigation.ControllerRoute
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.logging.Logger

private val settingsUiLogger = Logger.getLogger("UserSettingsArea")

/**
 * Shared scaffold for every User Settings destination (Profile, Theme, Check for Updates, Users, User Detail).
 * Strictly reads tokens from [LocalSettingsColors] and [SettingsTokens] — zero hard-coded colors.
 * Displays the settings-local bottom bar ONLY for owner (Profile | Users); hidden for normal users.
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
internal fun SettingsScaffold(
    title: String,
    activeRoute: ControllerRoute,
    isOwner: Boolean,
    showBottomBar: Boolean,
    onBack: () -> Unit,
    onSelectTab: (ControllerRoute) -> Unit,
    trailingAction: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val colors = LocalSettingsColors.current
    BackHandler(onBack = onBack)

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(colors.background)
                .statusBarsPadding(),
    ) {
        // Minimal shared top bar
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = SettingsTokens.SpaceSm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier
                        .size(SettingsTokens.MinTouchTarget)
                        .clip(CircleShape)
                        .clickable(onClick = onBack),
            ) {
                Icon(
                    imageVector = HomeIcons.ChevronLeft,
                    contentDescription = "Back",
                    tint = colors.textPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(modifier = Modifier.width(SettingsTokens.SpaceXs))
            Text(
                text = title,
                color = colors.textPrimary,
                style = SettingsTokens.TitleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            trailingAction?.invoke()
        }
        HorizontalDivider(color = colors.divider)

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            content()
        }

        // Settings-local owner-only bottom bar (NEVER on map; hidden when only 1 tab exists for normal user).
        if (showBottomBar && isOwner) {
            HorizontalDivider(color = colors.divider)
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .navigationBarsPadding()
                        .padding(horizontal = SettingsTokens.SpaceLg, vertical = SettingsTokens.SpaceSm),
                horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceMd),
            ) {
                SettingsBottomTab(
                    label = "Profile",
                    selected = activeRoute == ControllerRoute.Profile,
                    onClick = { onSelectTab(ControllerRoute.Profile) },
                    modifier = Modifier.weight(1f),
                )
                SettingsBottomTab(
                    label = "Users",
                    selected = activeRoute == ControllerRoute.Users || activeRoute is ControllerRoute.UserDetails,
                    onClick = { onSelectTab(ControllerRoute.Users) },
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            Spacer(modifier = Modifier.navigationBarsPadding())
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun SettingsBottomTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSettingsColors.current
    Surface(
        shape = RoundedCornerShape(SettingsTokens.RadiusPill),
        color = if (selected) colors.accent else Color.Transparent,
        border = if (colors.isPitchBlack && !selected) BorderStroke(SettingsTokens.HairlineWidth, colors.hairlineBorder) else null,
        modifier =
            modifier
                .heightIn(min = SettingsTokens.MinTouchTarget)
                .clip(RoundedCornerShape(SettingsTokens.RadiusPill))
                .clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                color = if (selected) colors.onAccent else colors.textSecondary,
                style = SettingsTokens.TitleSmall,
            )
        }
    }
}

/**
 * Profile page — exact locked row order (§1.2):
 * 1. Header (large avatar + display name + email)
 * 2. Role (re-read from `public.profiles`; explicit loading state; fail-closed)
 * 3. Member since (Auth `created_at` or fallback `profiles.created_at`)
 * 4. App version
 * 5. Theme
 * 6. Check for Updates
 * 7. Diagnostics (owner-only, via SettingsSectionEntry registry)
 * 8. Logout (both roles)
 */
@Suppress("FunctionNaming", "LongParameterList", "LongMethod")
@Composable
internal fun ProfileScreen(
    uiState: UserSettingsUiState,
    sections: List<SettingsSectionEntry>,
    themeMode: AppThemeMode,
    sirenEnabled: Boolean = true,
    onToggleSirenEnabled: (Boolean) -> Unit = {},
    onOpenTheme: () -> Unit,
    onOpenUpdatesSummary: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenUsers: () -> Unit,
    onConfirmLogout: () -> Unit,
    onBackToMap: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    var showLogoutDialog by remember { mutableStateOf(false) }

    val displayName =
        uiState.authAccount?.fullName
            ?: uiState.profile?.displayName
            ?: uiState.authAccount?.email
            ?: uiState.profile?.email
            ?: "Signed-in account"
    val email = uiState.authAccount?.email ?: uiState.profile?.email ?: "No email available"
    val avatarUrl = uiState.authAccount?.avatarUrl
    val memberSinceRaw = uiState.authAccount?.createdAtIso ?: uiState.profile?.createdAtIso
    val memberSinceText = formatMemberSince(memberSinceRaw)
    val roleText =
        when {
            uiState.isLoadingRole -> "Checking…"
            uiState.profile?.role == UserRole.OWNER -> "Owner"
            else -> "User"
        }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            containerColor = colors.surface,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text("Log out?", style = SettingsTokens.TitleMedium) },
            text = {
                Text(
                    "This clears your session, cached fleet data, and PIN on this device. " +
                        "Any active wake lease is released. Your theme choice is kept.",
                    style = SettingsTokens.BodyMedium,
                )
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) {
                    Text("Cancel", color = colors.textSecondary)
                }
            },
            confirmButton = {
                Surface(
                    shape = RoundedCornerShape(SettingsTokens.RadiusPill),
                    color = colors.destructive,
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(SettingsTokens.RadiusPill))
                            .clickable {
                                showLogoutDialog = false
                                onConfirmLogout()
                            },
                ) {
                    Text(
                        text = "Log out",
                        color = colors.onAccent,
                        style = SettingsTokens.TitleSmall,
                        modifier = Modifier.padding(horizontal = SettingsTokens.SpaceLg, vertical = 10.dp),
                    )
                }
            },
        )
    }

    SettingsScaffold(
        title = "Profile",
        activeRoute = ControllerRoute.Profile,
        isOwner = uiState.isOwner,
        showBottomBar = !uiState.isLoadingRole && uiState.isOwner,
        onBack = onBackToMap,
        onSelectTab = { target ->
            if (target == ControllerRoute.Users) onOpenUsers()
        },
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(SettingsTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceMd),
        ) {
            // 1. Header card
            SettingsSectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(SettingsTokens.SpaceLg),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    UserAvatar(
                        avatarUrl = avatarUrl,
                        displayName = displayName,
                        email = email,
                        size = SettingsTokens.AvatarLarge,
                    )
                    Spacer(modifier = Modifier.width(SettingsTokens.SpaceLg))
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = displayName,
                            color = colors.textPrimary,
                            style = SettingsTokens.TitleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = email,
                            color = colors.textSecondary,
                            style = SettingsTokens.BodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (uiState.roleError != null) {
                Text(
                    text = uiState.roleError,
                    color = colors.statusWarning,
                    style = SettingsTokens.BodySmall,
                    modifier = Modifier.padding(horizontal = SettingsTokens.SpaceXs),
                )
            }

            // 2. Role, 3. Member since, 4. App version
            SettingsSectionCard {
                SettingsInfoRow(
                    label = "Role",
                    value = roleText,
                    isLoading = uiState.isLoadingRole,
                )
                HorizontalDivider(color = colors.divider)
                SettingsInfoRow(label = "Member since", value = memberSinceText)
                HorizontalDivider(color = colors.divider)
                SettingsInfoRow(label = "App version", value = uiState.appVersionLabel)
            }

            // 5. Theme, 6. Check for Updates, 7. Diagnostics (owner-only), 8. Logout (from registry)
            val visibleSections = sections.filter { !it.ownerOnly || (!uiState.isLoadingRole && uiState.isOwner) }
            SettingsSectionCard {
                visibleSections.forEachIndexed { idx, entry ->
                    if (idx > 0) HorizontalDivider(color = colors.divider)
                    when (entry.id) {
                        "theme" ->
                            SettingsActionRow(
                                label = entry.title,
                                trailingText = themeMode.displayName,
                                onClick = onOpenTheme,
                            )
                        "siren" ->
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = SettingsTokens.SpaceLg, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.title,
                                        color = colors.textPrimary,
                                        style = SettingsTokens.BodyMedium,
                                    )
                                    Text(
                                        text = "Sound alarm if location turns off mid-wake",
                                        color = colors.textSecondary,
                                        style = SettingsTokens.BodySmall,
                                    )
                                }
                                Switch(
                                    checked = sirenEnabled,
                                    onCheckedChange = onToggleSirenEnabled,
                                    colors =
                                        SwitchDefaults.colors(
                                            checkedThumbColor = colors.onAccent,
                                            checkedTrackColor = colors.accent,
                                            uncheckedThumbColor = colors.textTertiary,
                                            uncheckedTrackColor = colors.surfaceElevated,
                                        ),
                                )
                            }
                        "updates" ->
                            SettingsActionRow(
                                label = entry.title,
                                trailingText =
                                    when (uiState.updatesSummary.controllerStatus) {
                                        VersionCheckStatus.UP_TO_DATE -> "Up to date"
                                        VersionCheckStatus.UPDATE_AVAILABLE -> "Available"
                                        VersionCheckStatus.UNKNOWN -> ""
                                    },
                                onClick = onOpenUpdatesSummary,
                            )
                        "diagnostics" ->
                            SettingsActionRow(
                                label = entry.title,
                                onClick = onOpenDiagnostics,
                            )
                        "logout" ->
                            SettingsActionRow(
                                label = entry.title,
                                labelColor = colors.destructive,
                                showChevron = false,
                                onClick = { showLogoutDialog = true },
                            )
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
internal fun ThemePickerScreen(
    selectedTheme: AppThemeMode,
    onSelectTheme: (AppThemeMode) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    SettingsScaffold(
        title = "Theme",
        activeRoute = ControllerRoute.ThemeSettings,
        isOwner = false,
        showBottomBar = false,
        onBack = onBack,
        onSelectTab = {},
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(SettingsTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceMd),
        ) {
            Text(
                text = "Applies immediately across the app and map on this device only. Stored locally.",
                color = colors.textSecondary,
                style = SettingsTokens.BodySmall,
            )
            SettingsSectionCard {
                AppThemeMode.entries.forEachIndexed { idx, mode ->
                    if (idx > 0) HorizontalDivider(color = colors.divider)
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 64.dp)
                                .clickable { onSelectTheme(mode) }
                                .padding(horizontal = SettingsTokens.SpaceLg, vertical = SettingsTokens.SpaceMd),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selectedTheme == mode,
                            onClick = { onSelectTheme(mode) },
                            colors =
                                RadioButtonDefaults.colors(
                                    selectedColor = colors.accent,
                                    unselectedColor = colors.textTertiary,
                                ),
                        )
                        Spacer(modifier = Modifier.width(SettingsTokens.SpaceMd))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = mode.displayName,
                                color = colors.textPrimary,
                                style = SettingsTokens.TitleSmall,
                            )
                            Text(
                                text = mode.subtitle,
                                color = colors.textSecondary,
                                style = SettingsTokens.BodySmall,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
internal fun OwnerUsersListScreen(
    uiState: UserSettingsUiState,
    onSelectUser: (String) -> Unit,
    onOpenProfile: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    SettingsScaffold(
        title = "Users",
        activeRoute = ControllerRoute.Users,
        isOwner = uiState.isOwner,
        showBottomBar = uiState.isOwner,
        onBack = onBack,
        onSelectTab = { target -> if (target == ControllerRoute.Profile) onOpenProfile() },
    ) {
        when {
            uiState.isLoadingUsers ->
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = colors.accent)
                }
            uiState.usersError != null ->
                Box(modifier = Modifier.fillMaxSize().padding(SettingsTokens.SpaceLg), contentAlignment = Alignment.Center) {
                    Text(uiState.usersError, color = colors.statusWarning, style = SettingsTokens.BodyMedium)
                }
            uiState.users.isEmpty() ->
                Box(modifier = Modifier.fillMaxSize().padding(SettingsTokens.SpaceLg), contentAlignment = Alignment.Center) {
                    Text("No users found.", color = colors.textSecondary, style = SettingsTokens.BodyMedium)
                }
            else ->
                Column(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(SettingsTokens.SpaceLg),
                    verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceMd),
                ) {
                    if (uiState.users.size == 1 && uiState.users.first().profile.role == UserRole.OWNER) {
                        Text(
                            "You are the only user signed in right now. Other users appear after first Google sign-in.",
                            color = colors.textSecondary,
                            style = SettingsTokens.BodySmall,
                        )
                    }
                    SettingsSectionCard {
                        uiState.users.forEachIndexed { idx, item ->
                            if (idx > 0) HorizontalDivider(color = colors.divider)
                            val roleLabel = if (item.profile.role == UserRole.OWNER) "Owner" else "User"
                            val countText =
                                if (item.assignedDeviceCount == 1) "1 device" else "${item.assignedDeviceCount} devices"
                            SettingsSummaryRow(
                                title = item.profile.displayName ?: item.profile.email ?: item.profile.id,
                                subtitle = "${item.profile.email ?: "—"} · $roleLabel",
                                status = countText,
                                statusColor = colors.textSecondary,
                                onClick = { onSelectUser(item.profile.id) },
                            )
                        }
                    }
                }
        }
    }
}

@Suppress("FunctionNaming", "LongMethod", "LongParameterList")
@Composable
internal fun OwnerUserDetailScreen(
    user: UserProfile,
    assignedDevices: List<UserDeviceDetailRow>,
    unassignedDevices: List<Device>,
    nowEpochMillis: Long,
    updatingPermissionKey: String? = null,
    mutatingDeviceAssignmentKey: String? = null,
    permissionWriteError: String? = null,
    onAssignDevice: (deviceId: String) -> Unit = {},
    onUnassignDevice: (deviceId: String) -> Unit = {},
    onTogglePermission: (deviceId: String, flag: PermissionFlag, enabled: Boolean) -> Unit = { _, _, _ -> },
    onDismissError: () -> Unit = {},
    onBack: () -> Unit,
    onOpenProfile: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    val isTargetOwner = user.role == UserRole.OWNER
    val roleLabel = if (isTargetOwner) "Owner" else "User"
    var pendingUnassignDevice by remember { mutableStateOf<Device?>(null) }

    pendingUnassignDevice?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingUnassignDevice = null },
            containerColor = colors.surfaceElevated,
            title = { Text("Unassign device?", color = colors.textPrimary) },
            text = {
                Text(
                    "Remove \"${target.label}\" from ${user.displayName ?: user.email ?: "this user"}? " +
                        "Re-assigning later starts from view-only defaults.",
                    color = colors.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val id = target.id
                        pendingUnassignDevice = null
                        onUnassignDevice(id)
                    },
                ) {
                    Text("Unassign", color = colors.destructive)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUnassignDevice = null }) {
                    Text("Cancel", color = colors.textSecondary)
                }
            },
        )
    }

    SettingsScaffold(
        title = user.displayName ?: user.email ?: "User",
        activeRoute = ControllerRoute.UserDetails(user.id),
        isOwner = true,
        showBottomBar = true,
        onBack = onBack,
        onSelectTab = { target -> if (target == ControllerRoute.Profile) onOpenProfile() },
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(SettingsTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceMd),
        ) {
            permissionWriteError?.let { err ->
                SettingsSectionCard {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(SettingsTokens.SpaceMd),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = err,
                            color = colors.statusWarning,
                            style = SettingsTokens.BodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onDismissError) {
                            Text("Dismiss", color = colors.textSecondary)
                        }
                    }
                }
            }

            SettingsSectionCard {
                SettingsInfoRow(label = "Email", value = user.email ?: "—")
                HorizontalDivider(color = colors.divider)
                SettingsInfoRow(label = "Role", value = roleLabel)
            }

            if (isTargetOwner) {
                SettingsSectionCard {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(SettingsTokens.SpaceLg),
                        verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceXs),
                    ) {
                        Text(
                            text = "Owner — full access",
                            color = colors.textPrimary,
                            style = SettingsTokens.TitleSmall,
                        )
                        Text(
                            text = "The owner bypasses per-device assignments and always has full access.",
                            color = colors.textSecondary,
                            style = SettingsTokens.BodySmall,
                        )
                        Spacer(modifier = Modifier.height(SettingsTokens.SpaceXs))
                        PermissionFlag.entries.forEach { flag ->
                            PermissionToggleRow(
                                label = flag.label,
                                checked = true,
                                enabled = false,
                                onCheckedChange = {},
                            )
                        }
                    }
                }
                return@Column
            }

            // 1. Assigned devices
            Text("ASSIGNED DEVICES", color = colors.textTertiary, style = SettingsTokens.LabelSmall)
            if (assignedDevices.isEmpty()) {
                SettingsSectionCard {
                    Text(
                        "0 devices assigned.",
                        color = colors.textSecondary,
                        style = SettingsTokens.BodyMedium,
                        modifier = Modifier.padding(SettingsTokens.SpaceLg),
                    )
                }
            } else {
                assignedDevices.forEach { row ->
                    val assignKey = "${user.id}:${row.device.id}"
                    val isMutating = mutatingDeviceAssignmentKey == assignKey
                    SettingsSectionCard {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(SettingsTokens.SpaceLg),
                            verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceXs),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = row.device.label,
                                        color = colors.textPrimary,
                                        style = SettingsTokens.TitleSmall,
                                    )
                                    val ageLabel =
                                        if (row.snapshotReceivedAtIso != null) {
                                            "reported ${formatIsoRelativeAge(row.snapshotReceivedAtIso, nowEpochMillis)}"
                                        } else {
                                            "reported never"
                                        }
                                    Text(
                                        text = if (row.isStale) "$ageLabel (stale)" else ageLabel,
                                        color = if (row.isStale) colors.statusWarning else colors.textSecondary,
                                        style = SettingsTokens.BodySmall,
                                    )
                                }
                                TextButton(
                                    onClick = { pendingUnassignDevice = row.device },
                                    enabled = !isMutating,
                                ) {
                                    Text(
                                        text = if (isMutating) "Removing…" else "Unassign",
                                        color = colors.destructive,
                                    )
                                }
                            }

                            row.permissions?.let { userPerms ->
                                val metaParts =
                                    listOfNotNull(
                                        userPerms.grantedBy?.takeIf { it.isNotBlank() }?.let { "Granted by ${it.take(8)}" },
                                        userPerms.updatedAtIso?.let { "updated ${formatIsoRelativeAge(it, nowEpochMillis)}" },
                                    )
                                if (metaParts.isNotEmpty()) {
                                    Text(
                                        text = metaParts.joinToString(" · "),
                                        color = colors.textTertiary,
                                        style = SettingsTokens.BodySmall,
                                    )
                                }
                                Spacer(modifier = Modifier.height(SettingsTokens.SpaceXs))
                                Text(
                                    "What this user can do",
                                    color = colors.textTertiary,
                                    style = SettingsTokens.LabelSmall,
                                )
                                PermissionFlag.entries.forEach { flag ->
                                    val flagKey = "${user.id}:${row.device.id}:${flag.wireColumn}"
                                    val checked = userPermValue(userPerms, flag)
                                    PermissionToggleRow(
                                        label = flag.label,
                                        checked = checked,
                                        enabled = updatingPermissionKey != flagKey && !isMutating,
                                        onCheckedChange = { newVal ->
                                            onTogglePermission(row.device.id, flag, newVal)
                                        },
                                    )
                                }
                            }

                            HorizontalDivider(
                                color = colors.divider,
                                modifier = Modifier.padding(vertical = SettingsTokens.SpaceXs),
                            )

                            Text(
                                "Tracker permissions on device (read-only)",
                                color = colors.textTertiary,
                                style = SettingsTokens.LabelSmall,
                            )
                            // Note: "notifications" is intentionally omitted (tracker has zero-notifications rule).
                            val permMap = row.forensics?.permissions.orEmpty()
                            TrackerPermissionPosture.REQUIRED_KEYS.forEach { key ->
                                val stateText =
                                    when (permMap[key]) {
                                        true -> "Granted"
                                        false -> "Missing"
                                        null -> "Unknown"
                                    }
                                SettingsInfoRow(
                                    label = prettyPermLabel(key),
                                    value = stateText,
                                    compact = true,
                                )
                            }
                        }
                    }
                }
            }

            // 2. Unassigned devices
            Text("UNASSIGNED DEVICES", color = colors.textTertiary, style = SettingsTokens.LabelSmall)
            if (unassignedDevices.isEmpty()) {
                SettingsSectionCard {
                    Text(
                        "No unassigned devices.",
                        color = colors.textSecondary,
                        style = SettingsTokens.BodyMedium,
                        modifier = Modifier.padding(SettingsTokens.SpaceLg),
                    )
                }
            } else {
                SettingsSectionCard {
                    unassignedDevices.forEachIndexed { idx, dev ->
                        if (idx > 0) HorizontalDivider(color = colors.divider)
                        val assignKey = "${user.id}:${dev.id}"
                        val isAssigning = mutatingDeviceAssignmentKey == assignKey
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = SettingsTokens.RowMinHeight)
                                    .padding(horizontal = SettingsTokens.SpaceLg),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = dev.label,
                                color = colors.textPrimary,
                                style = SettingsTokens.BodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { onAssignDevice(dev.id) },
                                enabled = !isAssigning,
                            ) {
                                Text(
                                    text = if (isAssigning) "Assigning…" else "Assign",
                                    color = colors.accent,
                                )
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
private fun PermissionToggleRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = LocalSettingsColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = if (enabled) colors.textPrimary else colors.textTertiary,
            style = SettingsTokens.BodySmall,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors =
                SwitchDefaults.colors(
                    checkedThumbColor = colors.onAccent,
                    checkedTrackColor = colors.accent,
                    uncheckedThumbColor = colors.textTertiary,
                    uncheckedTrackColor = colors.surfaceElevated,
                ),
        )
    }
}

private fun userPermValue(
    p: DevicePermissions,
    flag: PermissionFlag,
): Boolean =
    when (flag) {
        PermissionFlag.VIEW_LIVE -> p.canViewLive
        PermissionFlag.VIEW_TRAIL -> p.canViewTrail
        PermissionFlag.MEDIA_VIDEO -> p.canMediaVideo
        PermissionFlag.MEDIA_AUDIO -> p.canMediaAudio
        PermissionFlag.FILES -> p.canFiles
        PermissionFlag.COMMANDS -> p.canCommands
        PermissionFlag.GEOFENCES -> p.canGeofences
    }

@Suppress("FunctionNaming")
@Composable
private fun SettingsSectionCard(content: @Composable () -> Unit) {
    val colors = LocalSettingsColors.current
    Surface(
        shape = RoundedCornerShape(SettingsTokens.RadiusLg),
        color = colors.surface,
        border = BorderStroke(SettingsTokens.HairlineWidth, colors.hairlineBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column { content() }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun SettingsInfoRow(
    label: String,
    value: String,
    isLoading: Boolean = false,
    compact: Boolean = false,
) {
    val colors = LocalSettingsColors.current
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = if (compact) 32.dp else SettingsTokens.RowMinHeight)
                .padding(
                    horizontal = if (compact) 0.dp else SettingsTokens.SpaceLg,
                    vertical = if (compact) 2.dp else 0.dp,
                ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = colors.textSecondary,
            style = if (compact) SettingsTokens.BodySmall else SettingsTokens.BodyMedium,
            modifier = Modifier.weight(1f),
        )
        if (isLoading) {
            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.6.dp, color = colors.accent)
        } else {
            AnimatedContent(
                targetState = value,
                transitionSpec = {
                    val spec = HomeMotion.standardTween(HomeMotion.DUR_SHORT_4, reducedMotion)
                    fadeIn(spec) togetherWith fadeOut(spec)
                },
                label = "settings_val_$label",
            ) { v ->
                Text(
                    text = v,
                    color = colors.textPrimary,
                    style = (if (compact) SettingsTokens.BodySmall else SettingsTokens.BodyMedium).copy(fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun SettingsActionRow(
    label: String,
    trailingText: String = "",
    labelColor: Color? = null,
    showChevron: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = SettingsTokens.RowMinHeight)
                .clickable(onClick = onClick)
                .padding(horizontal = SettingsTokens.SpaceLg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = labelColor ?: colors.textPrimary,
            style = SettingsTokens.BodyMedium.copy(fontWeight = FontWeight.Medium),
            modifier = Modifier.weight(1f),
        )
        if (trailingText.isNotEmpty()) {
            Text(
                text = trailingText,
                color = colors.textSecondary,
                style = SettingsTokens.BodySmall,
            )
            if (showChevron) Spacer(modifier = Modifier.width(SettingsTokens.SpaceSm))
        }
        if (showChevron) {
            Text("›", color = colors.textTertiary, fontSize = 18.sp)
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun SettingsSummaryRow(
    title: String,
    subtitle: String,
    status: String,
    statusColor: Color,
    onClick: () -> Unit,
) {
    val colors = LocalSettingsColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .clickable(onClick = onClick)
                .padding(horizontal = SettingsTokens.SpaceLg, vertical = SettingsTokens.SpaceMd),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                color = colors.textPrimary,
                style = SettingsTokens.TitleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = colors.textSecondary,
                style = SettingsTokens.BodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(SettingsTokens.SpaceSm))
        Text(
            text = status,
            color = statusColor,
            style = SettingsTokens.BodySmall.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

@Composable
private fun versionStatusColor(status: VersionCheckStatus): Color {
    val colors = LocalSettingsColors.current
    return when (status) {
        VersionCheckStatus.UP_TO_DATE -> colors.statusPositive
        VersionCheckStatus.UPDATE_AVAILABLE -> colors.statusWarning
        VersionCheckStatus.UNKNOWN -> colors.statusMuted
    }
}

private fun prettyPermLabel(key: String): String =
    when (key) {
        TrackerPermissionPosture.KEY_ACCURATE_LOCATION -> "Accurate location"
        TrackerPermissionPosture.KEY_BG_LOCATION -> "Background location"
        TrackerPermissionPosture.KEY_CAMERA -> "Camera"
        TrackerPermissionPosture.KEY_MIC -> "Microphone"
        TrackerPermissionPosture.KEY_BATTERY_OPT_EXEMPT -> "Battery unrestricted"
        TrackerPermissionPosture.KEY_EXACT_ALARM -> "Exact alarm"
        TrackerPermissionPosture.KEY_INSTALL_PACKAGES -> "Install packages"
        TrackerPermissionPosture.KEY_ALL_FILES_ACCESS -> "All files access"
        else -> key
    }

private fun formatUserActionPermissions(p: DevicePermissions): List<Pair<String, Boolean>> =
    listOf(
        "View live location" to p.canViewLive,
        "View trail" to p.canViewTrail,
        "Camera stream" to p.canMediaVideo,
        "Microphone stream" to p.canMediaAudio,
        "Browse files" to p.canFiles,
        "Send commands" to p.canCommands,
        "Geofences" to p.canGeofences,
    )

private fun formatMemberSince(iso: String?): String {
    if (iso.isNullOrBlank()) return "Unknown"
    val ms = IsoTimeParser.parseEpochMillis(iso, settingsUiLogger) ?: return "Unknown"
    return DateTimeFormatter
        .ofPattern("d MMM yyyy", Locale.US)
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(ms))
}

private fun formatClockTime(iso: String): String {
    val ms = IsoTimeParser.parseEpochMillis(iso, settingsUiLogger) ?: return "unknown"
    return DateTimeFormatter
        .ofPattern("HH:mm", Locale.US)
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(ms))
}
