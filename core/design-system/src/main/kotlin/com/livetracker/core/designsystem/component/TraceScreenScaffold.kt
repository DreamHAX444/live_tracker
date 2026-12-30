@file:Suppress("MatchingDeclarationName")

package com.livetracker.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.livetracker.core.designsystem.theme.LocalSettingsColors
import com.livetracker.core.designsystem.theme.SettingsTokens

/**
 * Single canonical inset & layout scaffold for all non-map Controller screens
 * (Profile, Theme, Users, User Detail, Diagnostics List, Diagnostics Detail, Check for Updates).
 *
 * Guarantees:
 * - EXACTLY ONE top inset: `WindowInsets.statusBars.union(WindowInsets.displayCutout)` so headers
 *   are ALWAYS fully below the status bar and display cutout — even in immersive/hidden-bar mode.
 * - Fixed non-scrolling 56.dp top bar with consistent horizontal padding and divider.
 * - EXACTLY ONE bottom inset: `navigationBarsPadding()` (never double-stacked with `safeDrawingPadding()`).
 * - Strictly reads colors and typography from [LocalSettingsColors] / [SettingsTokens].
 */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
fun TraceScreenScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    backContentDescription: String = "Back",
    backIcon: (@Composable () -> Unit)? = null,
    trailingAction: (@Composable () -> Unit)? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val colors = LocalSettingsColors.current
    Column(
        modifier =
            modifier
                .fillMaxSize()
                .background(colors.background)
                .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout)),
    ) {
        // Fixed 56.dp header bar — identical across every sub-page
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
                        .clickable(onClick = onBack)
                        .semantics { contentDescription = backContentDescription },
            ) {
                if (backIcon != null) {
                    backIcon()
                } else {
                    Text(
                        text = "‹",
                        color = colors.textPrimary,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Light,
                    )
                }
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

        if (bottomBar != null) {
            HorizontalDivider(color = colors.divider)
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .navigationBarsPadding(),
            ) {
                bottomBar()
            }
        } else {
            Spacer(modifier = Modifier.navigationBarsPadding())
        }
    }
}

/** Canonical card surface used across all Trace Controller screens. */
@Suppress("FunctionNaming")
@Composable
fun TraceCard(
    modifier: Modifier = Modifier,
    contentPadding: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colors = LocalSettingsColors.current
    Surface(
        shape = RoundedCornerShape(SettingsTokens.RadiusLg),
        color = colors.surface,
        border = BorderStroke(SettingsTokens.HairlineWidth, colors.hairlineBorder),
        modifier = modifier.fillMaxWidth(),
    ) {
        if (contentPadding) {
            Column(
                modifier = Modifier.padding(SettingsTokens.SpaceLg),
                verticalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceSm),
            ) {
                content()
            }
        } else {
            Column { content() }
        }
    }
}

/** Canonical uppercase section header. */
@Suppress("FunctionNaming")
@Composable
fun TraceSectionHeader(
    text: String,
    modifier: Modifier = Modifier,
    trailingText: String? = null,
    trailingColor: Color? = null,
) {
    val colors = LocalSettingsColors.current
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = SettingsTokens.SpaceXs),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = SettingsTokens.LabelSmall,
            color = colors.textTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!trailingText.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(SettingsTokens.SpaceSm))
            Text(
                text = trailingText,
                style = SettingsTokens.LabelSmall,
                color = trailingColor ?: colors.textSecondary,
                maxLines = 1,
            )
        }
    }
}

/** Canonical label/value row — clean wrapping, consistent alignment and weights. */
@Suppress("FunctionNaming")
@Composable
fun TraceKeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
    isWaiting: Boolean = value == "waiting",
) {
    val colors = LocalSettingsColors.current
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(SettingsTokens.SpaceMd),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = SettingsTokens.BodySmall,
            color = colors.textSecondary,
            modifier = Modifier.weight(0.42f),
        )
        Text(
            text = value,
            style = SettingsTokens.BodySmall.copy(fontWeight = if (isWaiting) FontWeight.Normal else FontWeight.Medium),
            color = valueColor ?: if (isWaiting) colors.textTertiary else colors.textPrimary,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(0.58f),
        )
    }
}

/** Canonical empty/waiting state inside a card. */
@Suppress("FunctionNaming")
@Composable
fun TraceEmptyStateText(
    text: String,
    modifier: Modifier = Modifier,
    isWaiting: Boolean = text == "waiting",
) {
    val colors = LocalSettingsColors.current
    Text(
        text = text,
        style = SettingsTokens.BodySmall,
        color = if (isWaiting) colors.textTertiary else colors.textSecondary,
        modifier = modifier,
    )
}
