package com.livetracker.feature.map

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Geometry-only layout tokens for the home/map screen.
 * All colors come strictly from [SettingsTokens] / [LocalSettingsColors] (single canonical token file).
 */
internal object HomeDimens {
    val SideMargin: Dp = 16.dp
    val CardBottomMargin: Dp = 16.dp
    val CardPadding: Dp = 14.dp
    val CardSectionGap: Dp = 10.dp
    val CardRadius: Dp = 20.dp

    val BannerTopGap: Dp = 8.dp
    val SelectorRowTopOffset: Dp = 8.dp // Directly under status-bar/cutout insets (banner removed)
    val SelectorRowHeight: Dp = 52.dp

    val TopIconCircleSize: Dp = 48.dp
    val PillHeight: Dp = 52.dp
    val PillHorizontalPadding: Dp = 16.dp
    val PillDotSize: Dp = 8.dp
    val StatusDotSize: Dp = 10.dp

    val LocationRowHeight: Dp = 36.dp
    val TileHeight: Dp = 48.dp
    val TileGap: Dp = 4.dp
    val TileRadius: Dp = 10.dp
    val TilePadding: Dp = 4.dp

    val ActionButtonSize: Dp = 48.dp
    val ActionButtonCompactSize: Dp = 40.dp
    val ActionGap: Dp = 12.dp
    val ActionGapCompact: Dp = 6.dp
    val ActionPillHeight: Dp = 48.dp
    val ActionPillRadius: Dp = 24.dp

    val DragHandleWidth: Dp = 32.dp
    val DragHandleHeight: Dp = 4.dp
    val SheetDetentThresholdDp: Dp = 56.dp
    val SheetFlingVelocityDpPerSec: Float = 125f

    val MinTouchTarget: Dp = 48.dp
}
