package com.livetracker.feature.map

import com.livetracker.core.designsystem.theme.LocalSettingsColors

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Centered M3 Rename dialog matching §6 (pencil icon, outlined field with cursor at end,
 * spring clear X, crossfaded Save enabled/disabled).
 */
@Suppress("FunctionNaming")
@Composable
internal fun HomeRenameDeviceDialog(
    visible: Boolean,
    currentName: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    var fieldValue by remember(currentName, visible) {
        mutableStateOf(
            TextFieldValue(
                text = currentName,
                selection = TextRange(currentName.length),
            ),
        )
    }

    DialogFrame(visible = visible, onDismiss = onDismiss) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = HomeIcons.Pencil,
                    contentDescription = null,
                    tint = LocalSettingsColors.current.textPrimary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Rename device",
                    color = LocalSettingsColors.current.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            OutlinedTextField(
                value = fieldValue,
                onValueChange = { fieldValue = it },
                label = { Text("Device name") },
                singleLine = true,
                trailingIcon = {
                    AnimatedVisibility(
                        visible = fieldValue.text.isNotEmpty(),
                        enter =
                            if (reducedMotion) {
                                fadeIn(tween(HomeMotion.DUR_REDUCED_CROSSFADE))
                            } else {
                                scaleIn(initialScale = 0.5f, animationSpec = HomeMotion.MorphSpring) +
                                    fadeIn(tween(HomeMotion.DUR_SHORT_3))
                            },
                        exit =
                            if (reducedMotion) {
                                fadeOut(tween(HomeMotion.DUR_REDUCED_CROSSFADE))
                            } else {
                                scaleOut(targetScale = 0.5f, animationSpec = tween(HomeMotion.DUR_SHORT_3)) +
                                    fadeOut(tween(HomeMotion.DUR_SHORT_3))
                            },
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier =
                                Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) {
                                        fieldValue = TextFieldValue("")
                                    },
                        ) {
                            Icon(
                                imageVector = HomeIcons.Close,
                                contentDescription = "Clear name",
                                tint = LocalSettingsColors.current.textSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                },
                colors =
                    OutlinedTextFieldDefaults.colors(
                        focusedTextColor = LocalSettingsColors.current.textPrimary,
                        unfocusedTextColor = LocalSettingsColors.current.textPrimary,
                        focusedBorderColor = LocalSettingsColors.current.accent,
                        unfocusedBorderColor = LocalSettingsColors.current.outlineNeutral,
                        focusedLabelColor = LocalSettingsColors.current.accent,
                        unfocusedLabelColor = LocalSettingsColors.current.textSecondary,
                        cursorColor = LocalSettingsColors.current.accent,
                    ),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) {
                    Text(text = "Cancel", color = LocalSettingsColors.current.textSecondary, fontSize = 14.sp)
                }
                Spacer(modifier = Modifier.width(8.dp))
                val canSave = fieldValue.text.trim().isNotEmpty()
                val saveBg by animateColorAsState(
                    targetValue = if (canSave) LocalSettingsColors.current.accent else LocalSettingsColors.current.surfaceElevated,
                    animationSpec = tween(if (reducedMotion) HomeMotion.DUR_REDUCED_CROSSFADE else HomeMotion.DUR_SHORT_3),
                    label = "rename_save_bg",
                )
                val saveTextColor by animateColorAsState(
                    targetValue = if (canSave) LocalSettingsColors.current.textPrimary else LocalSettingsColors.current.textTertiary,
                    animationSpec = tween(if (reducedMotion) HomeMotion.DUR_REDUCED_CROSSFADE else HomeMotion.DUR_SHORT_3),
                    label = "rename_save_fg",
                )
                val saveInteraction = remember { MutableInteractionSource() }
                Surface(
                    shape = CircleShape,
                    color = saveBg,
                    modifier =
                        Modifier
                            .height(40.dp)
                            .homePressScale(saveInteraction, pressedScale = 0.94f, enabled = canSave)
                            .clip(CircleShape)
                            .clickable(
                                enabled = canSave,
                                interactionSource = saveInteraction,
                                indication = ripple(color = Color.White.copy(alpha = 0.2f)),
                                role = Role.Button,
                                onClick = { onSave(fieldValue.text.trim()) },
                            ),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    ) {
                        Text(
                            text = "Save",
                            color = saveTextColor,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Centered M3 Remove confirmation dialog matching §6 (red trash icon circle, confirm copy,
 * Cancel + filled red Remove button).
 */
@Suppress("FunctionNaming")
@Composable
internal fun HomeRemoveDeviceDialog(
    visible: Boolean,
    deviceName: String,
    onDismiss: () -> Unit,
    onConfirmRemove: () -> Unit,
) {
    DialogFrame(visible = visible, onDismiss = onDismiss) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier
                        .size(44.dp)
                        .background(LocalSettingsColors.current.destructiveCircleBg, CircleShape),
            ) {
                Icon(
                    imageVector = HomeIcons.Trash,
                    contentDescription = null,
                    tint = LocalSettingsColors.current.destructive,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                text = "Remove device?",
                color = LocalSettingsColors.current.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "This will remove $deviceName from your fleet. Its location history and settings will be deleted. This can't be undone.",
                color = LocalSettingsColors.current.textSecondary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) {
                    Text(text = "Cancel", color = LocalSettingsColors.current.textSecondary, fontSize = 14.sp)
                }
                Spacer(modifier = Modifier.width(8.dp))
                val removeInteraction = remember { MutableInteractionSource() }
                Surface(
                    shape = CircleShape,
                    color = LocalSettingsColors.current.destructive,
                    modifier =
                        Modifier
                            .height(40.dp)
                            .homePressScale(removeInteraction, pressedScale = 0.94f)
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = removeInteraction,
                                indication = ripple(color = Color.White.copy(alpha = 0.2f)),
                                role = Role.Button,
                                onClick = onConfirmRemove,
                            ),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    ) {
                        Text(
                            text = "Remove",
                            color = LocalSettingsColors.current.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

@Suppress("FunctionNaming")
@Composable
private fun DialogFrame(
    visible: Boolean,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val reducedMotion = LocalMotionPrefs.current.reducedMotion
    if (visible) {
        BackHandler(onBack = onDismiss)
    }
    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(HomeMotion.enterTween(HomeMotion.DUR_STANDARD_DECEL, reducedMotion)),
            exit = fadeOut(HomeMotion.exitTween(HomeMotion.DUR_EMPHASIZED_ACCEL, reducedMotion)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(LocalSettingsColors.current.scrim)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss,
                        ),
            )
        }
        AnimatedVisibility(
            visible = visible,
            enter =
                if (reducedMotion) {
                    fadeIn(HomeMotion.enterTween(reducedMotion = true))
                } else {
                    scaleIn(
                        initialScale = 0.9f,
                        animationSpec = HomeMotion.enterTween(HomeMotion.DUR_STANDARD_DECEL),
                    ) + fadeIn(HomeMotion.enterTween(HomeMotion.DUR_STANDARD_DECEL))
                },
            exit =
                if (reducedMotion) {
                    fadeOut(HomeMotion.exitTween(reducedMotion = true))
                } else {
                    scaleOut(
                        targetScale = 0.95f,
                        animationSpec = HomeMotion.exitTween(HomeMotion.DUR_EMPHASIZED_ACCEL),
                    ) + fadeOut(HomeMotion.exitTween(HomeMotion.DUR_EMPHASIZED_ACCEL))
                },
            modifier =
                Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = LocalSettingsColors.current.background,
                border = BorderStroke(1.dp, LocalSettingsColors.current.hairlineBorder),
                shadowElevation = 16.dp,
                modifier = Modifier.widthIn(min = 280.dp, max = 380.dp),
            ) {
                content()
            }
        }
    }
}
