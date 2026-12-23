@file:Suppress("TooManyFunctions")

package com.livetracker.feature.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Crisp 24dp vector icon set matching home-screen-full-final.webp strokes.
 * Zero extra icon-pack dependency required.
 */
internal object HomeIcons {
    private val WhiteStroke = SolidColor(Color.White)

    private fun strokedIcon(
        name: String,
        strokeWidth: Float = 1.9f,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector =
        ImageVector
            .Builder(
                name = name,
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
            ).apply(block)
            .build()

    val Shield: ImageVector by lazy {
        strokedIcon("Shield") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f)
                lineTo(19f, 6f)
                verticalLineTo(11.5f)
                curveTo(19f, 16f, 15.8f, 19.6f, 12f, 21f)
                curveTo(8.2f, 19.6f, 5f, 16f, 5f, 11.5f)
                verticalLineTo(6f)
                close()
            }
        }
    }

    val SettingsGear: ImageVector by lazy {
        strokedIcon("SettingsGear") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 15f)
                curveTo(13.66f, 15f, 15f, 13.66f, 15f, 12f)
                curveTo(15f, 10.34f, 13.66f, 9f, 12f, 9f)
                curveTo(10.34f, 9f, 9f, 10.34f, 9f, 12f)
                curveTo(9f, 13.66f, 10.34f, 15f, 12f, 15f)
                close()
            }
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(19.4f, 15f)
                lineTo(20.9f, 16.2f)
                lineTo(19.1f, 19.3f)
                lineTo(17.2f, 18.6f)
                curveTo(16.6f, 19f, 15.9f, 19.4f, 15.2f, 19.7f)
                lineTo(14.8f, 21.7f)
                horizontalLineTo(11.2f)
                lineTo(10.8f, 19.7f)
                curveTo(10.1f, 19.4f, 9.4f, 19f, 8.8f, 18.6f)
                lineTo(6.9f, 19.3f)
                lineTo(5.1f, 16.2f)
                lineTo(6.6f, 15f)
                curveTo(6.5f, 14.3f, 6.5f, 13.6f, 6.5f, 12f)
                curveTo(6.5f, 11.4f, 6.5f, 10.7f, 6.6f, 10f)
                lineTo(5.1f, 8.8f)
                lineTo(6.9f, 5.7f)
                lineTo(8.8f, 6.4f)
                curveTo(9.4f, 6f, 10.1f, 5.6f, 10.8f, 5.3f)
                lineTo(11.2f, 3.3f)
                horizontalLineTo(14.8f)
                lineTo(15.2f, 5.3f)
                curveTo(15.9f, 5.6f, 16.6f, 6f, 17.2f, 6.4f)
                lineTo(19.1f, 5.7f)
                lineTo(20.9f, 8.8f)
                lineTo(19.4f, 10f)
                curveTo(19.5f, 10.7f, 19.5f, 11.4f, 19.5f, 12f)
                curveTo(19.5f, 12.6f, 19.5f, 14.3f, 19.4f, 15f)
                close()
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        strokedIcon("ChevronDown") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 9f)
                lineTo(12f, 15f)
                lineTo(18f, 9f)
            }
        }
    }

    val ChevronLeft: ImageVector by lazy {
        strokedIcon("ChevronLeft") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(15f, 6f)
                lineTo(9f, 12f)
                lineTo(15f, 18f)
            }
        }
    }

    val MoreVert: ImageVector by lazy {
        strokedIcon("MoreVert") {
            path(fill = WhiteStroke) {
                moveTo(12f, 6.5f)
                curveTo(12.83f, 6.5f, 13.5f, 5.83f, 13.5f, 5f)
                curveTo(13.5f, 4.17f, 12.83f, 3.5f, 12f, 3.5f)
                curveTo(11.17f, 3.5f, 10.5f, 4.17f, 10.5f, 5f)
                curveTo(10.5f, 5.83f, 11.17f, 6.5f, 12f, 6.5f)
                close()
                moveTo(12f, 13.5f)
                curveTo(12.83f, 13.5f, 13.5f, 12.83f, 13.5f, 12f)
                curveTo(13.5f, 11.17f, 12.83f, 10.5f, 12f, 10.5f)
                curveTo(11.17f, 10.5f, 10.5f, 11.17f, 10.5f, 12f)
                curveTo(10.5f, 12.83f, 11.17f, 13.5f, 12f, 13.5f)
                close()
                moveTo(12f, 20.5f)
                curveTo(12.83f, 20.5f, 13.5f, 19.83f, 13.5f, 19f)
                curveTo(13.5f, 18.17f, 12.83f, 17.5f, 12f, 17.5f)
                curveTo(11.17f, 17.5f, 10.5f, 18.17f, 10.5f, 19f)
                curveTo(10.5f, 19.83f, 11.17f, 20.5f, 12f, 20.5f)
                close()
            }
        }
    }

    val LocationOff: ImageVector by lazy {
        strokedIcon("LocationOff") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 21f)
                curveTo(12f, 21f, 6f, 14.9f, 6f, 10f)
                curveTo(6f, 6.69f, 8.69f, 4f, 12f, 4f)
                curveTo(15.31f, 4f, 18f, 6.69f, 18f, 10f)
                curveTo(18f, 11.4f, 17.5f, 12.9f, 16.7f, 14.4f)
                moveTo(3f, 3f)
                lineTo(21f, 21f)
            }
        }
    }

    val Wifi: ImageVector by lazy {
        strokedIcon("Wifi") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(3f, 9f)
                curveTo(8.2f, 4.5f, 15.8f, 4.5f, 21f, 9f)
                moveTo(6.5f, 12.5f)
                curveTo(9.8f, 9.5f, 14.2f, 9.5f, 17.5f, 12.5f)
                moveTo(9.8f, 16f)
                curveTo(11.1f, 14.8f, 12.9f, 14.8f, 14.2f, 16f)
            }
            path(fill = WhiteStroke) {
                moveTo(12f, 19.6f)
                curveTo(12.77f, 19.6f, 13.4f, 18.97f, 13.4f, 18.2f)
                curveTo(13.4f, 17.43f, 12.77f, 16.8f, 12f, 16.8f)
                curveTo(11.23f, 16.8f, 10.6f, 17.43f, 10.6f, 18.2f)
                curveTo(10.6f, 18.97f, 11.23f, 19.6f, 12f, 19.6f)
                close()
            }
        }
    }

    val CellSignal: ImageVector by lazy {
        strokedIcon("CellSignal") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(5f, 19f)
                verticalLineTo(16f)
                moveTo(10f, 19f)
                verticalLineTo(13f)
                moveTo(15f, 19f)
                verticalLineTo(9.5f)
                moveTo(20f, 19f)
                verticalLineTo(6f)
            }
        }
    }

    val Bolt: ImageVector by lazy {
        strokedIcon("Bolt") {
            path(fill = WhiteStroke) {
                moveTo(13f, 2f)
                lineTo(5f, 13.5f)
                horizontalLineTo(11.2f)
                lineTo(10.2f, 22f)
                lineTo(19f, 10.5f)
                horizontalLineTo(12.6f)
                close()
            }
        }
    }

    val LocationPin: ImageVector by lazy {
        strokedIcon("LocationPin") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 21f)
                curveTo(12f, 21f, 18.5f, 14.8f, 18.5f, 10f)
                curveTo(18.5f, 6.41f, 15.59f, 3.5f, 12f, 3.5f)
                curveTo(8.41f, 3.5f, 5.5f, 6.41f, 5.5f, 10f)
                curveTo(5.5f, 14.8f, 12f, 21f, 12f, 21f)
                close()
                moveTo(12f, 12.2f)
                curveTo(13.22f, 12.2f, 14.2f, 11.22f, 14.2f, 10f)
                curveTo(14.2f, 8.78f, 13.22f, 7.8f, 12f, 7.8f)
                curveTo(10.78f, 7.8f, 9.8f, 8.78f, 9.8f, 10f)
                curveTo(9.8f, 11.22f, 10.78f, 12.2f, 12f, 12.2f)
                close()
            }
        }
    }

    val Copy: ImageVector by lazy {
        strokedIcon("Copy") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 9f)
                horizontalLineTo(19f)
                verticalLineTo(20f)
                horizontalLineTo(9f)
                close()
                moveTo(6f, 15f)
                horizontalLineTo(5f)
                verticalLineTo(4f)
                horizontalLineTo(15f)
                verticalLineTo(5.5f)
            }
        }
    }

    val Check: ImageVector by lazy {
        strokedIcon("Check") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5f, 12.5f)
                lineTo(9.5f, 17f)
                lineTo(19f, 7.5f)
            }
        }
    }

    val Close: ImageVector by lazy {
        strokedIcon("Close") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(6f, 6f)
                lineTo(18f, 18f)
                moveTo(18f, 6f)
                lineTo(6f, 18f)
            }
        }
    }

    val Crosshair: ImageVector by lazy {
        strokedIcon("Crosshair") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(12f, 18.5f)
                curveTo(15.59f, 18.5f, 18.5f, 15.59f, 18.5f, 12f)
                curveTo(18.5f, 8.41f, 15.59f, 5.5f, 12f, 5.5f)
                curveTo(8.41f, 5.5f, 5.5f, 8.41f, 5.5f, 12f)
                curveTo(5.5f, 15.59f, 8.41f, 18.5f, 12f, 18.5f)
                close()
                moveTo(12f, 2.5f)
                verticalLineTo(6.5f)
                moveTo(12f, 17.5f)
                verticalLineTo(21.5f)
                moveTo(2.5f, 12f)
                horizontalLineTo(6.5f)
                moveTo(17.5f, 12f)
                horizontalLineTo(21.5f)
            }
            path(fill = WhiteStroke) {
                moveTo(12f, 13.5f)
                curveTo(12.83f, 13.5f, 13.5f, 12.83f, 13.5f, 12f)
                curveTo(13.5f, 11.17f, 12.83f, 10.5f, 12f, 10.5f)
                curveTo(11.17f, 10.5f, 10.5f, 11.17f, 10.5f, 12f)
                curveTo(10.5f, 12.83f, 11.17f, 13.5f, 12f, 13.5f)
                close()
            }
        }
    }

    val Satellite: ImageVector by lazy {
        strokedIcon("Satellite") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(13f, 7f)
                lineTo(17f, 11f)
                lineTo(11f, 17f)
                lineTo(7f, 13f)
                close()
                moveTo(17f, 7f)
                lineTo(20.5f, 3.5f)
                lineTo(22f, 5f)
                lineTo(18.5f, 8.5f)
                moveTo(7f, 17f)
                lineTo(3.5f, 20.5f)
                lineTo(2f, 19f)
                lineTo(5.5f, 15.5f)
                moveTo(5f, 8f)
                curveTo(6.3f, 6.2f, 8f, 5.2f, 10f, 5f)
                moveTo(19f, 16f)
                curveTo(17.7f, 17.8f, 16f, 18.8f, 14f, 19f)
            }
        }
    }

    val Compass: ImageVector by lazy {
        strokedIcon("Compass") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 20.5f)
                curveTo(16.69f, 20.5f, 20.5f, 16.69f, 20.5f, 12f)
                curveTo(20.5f, 7.31f, 16.69f, 3.5f, 12f, 3.5f)
                curveTo(7.31f, 3.5f, 3.5f, 7.31f, 3.5f, 12f)
                curveTo(3.5f, 16.69f, 7.31f, 20.5f, 12f, 20.5f)
                close()
                moveTo(15.6f, 8.4f)
                lineTo(13.6f, 13.6f)
                lineTo(8.4f, 15.6f)
                lineTo(10.4f, 10.4f)
                close()
            }
        }
    }

    val Mic: ImageVector by lazy {
        strokedIcon("Mic") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3.5f)
                curveTo(13.66f, 3.5f, 15f, 4.84f, 15f, 6.5f)
                verticalLineTo(11f)
                curveTo(15f, 12.66f, 13.66f, 14f, 12f, 14f)
                curveTo(10.34f, 14f, 9f, 12.66f, 9f, 11f)
                verticalLineTo(6.5f)
                curveTo(9f, 4.84f, 10.34f, 3.5f, 12f, 3.5f)
                close()
                moveTo(6.5f, 11f)
                curveTo(6.5f, 14.04f, 8.96f, 16.5f, 12f, 16.5f)
                curveTo(15.04f, 16.5f, 17.5f, 14.04f, 17.5f, 11f)
                moveTo(12f, 16.5f)
                verticalLineTo(20.5f)
                moveTo(9f, 20.5f)
                horizontalLineTo(15f)
            }
        }
    }

    val VideoCamera: ImageVector by lazy {
        strokedIcon("VideoCamera") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3.5f, 7f)
                horizontalLineTo(14.5f)
                verticalLineTo(17f)
                horizontalLineTo(3.5f)
                close()
                moveTo(14.5f, 10.5f)
                lineTo(20.5f, 7.5f)
                verticalLineTo(16.5f)
                lineTo(14.5f, 13.5f)
            }
        }
    }

    val Folder: ImageVector by lazy {
        strokedIcon("Folder") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3.5f, 6.5f)
                horizontalLineTo(9.5f)
                lineTo(11.5f, 8.5f)
                horizontalLineTo(20.5f)
                verticalLineTo(18f)
                horizontalLineTo(3.5f)
                close()
            }
        }
    }

    val RouteTrail: ImageVector by lazy {
        strokedIcon("RouteTrail") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6.5f, 8f)
                curveTo(7.6f, 8f, 8.5f, 7.1f, 8.5f, 6f)
                curveTo(8.5f, 4.9f, 7.6f, 4f, 6.5f, 4f)
                curveTo(5.4f, 4f, 4.5f, 4.9f, 4.5f, 6f)
                curveTo(4.5f, 7.1f, 5.4f, 8f, 6.5f, 8f)
                close()
                moveTo(17.5f, 20f)
                curveTo(18.6f, 20f, 19.5f, 19.1f, 19.5f, 18f)
                curveTo(19.5f, 16.9f, 18.6f, 16f, 17.5f, 16f)
                curveTo(16.4f, 16f, 15.5f, 16.9f, 15.5f, 18f)
                curveTo(15.5f, 19.1f, 16.4f, 20f, 17.5f, 20f)
                close()
                moveTo(8.5f, 6f)
                horizontalLineTo(14f)
                curveTo(16f, 6f, 16f, 9f, 14f, 10f)
                lineTo(10f, 14f)
                curveTo(8f, 15f, 8f, 18f, 10f, 18f)
                horizontalLineTo(15.5f)
            }
        }
    }

    val NavigationArrow: ImageVector by lazy {
        strokedIcon("NavigationArrow") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(20f, 4f)
                lineTo(3.5f, 10.5f)
                lineTo(11f, 13f)
                lineTo(13.5f, 20.5f)
                close()
            }
        }
    }

    val Moon: ImageVector by lazy {
        strokedIcon("Moon") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(19.5f, 14.5f)
                curveTo(18.1f, 15.1f, 16.5f, 15.3f, 14.9f, 14.9f)
                curveTo(11.3f, 14f, 9f, 10.4f, 9.9f, 6.8f)
                curveTo(10.2f, 5.5f, 10.8f, 4.4f, 11.7f, 3.6f)
                curveTo(7.4f, 3.9f, 4f, 7.5f, 4f, 11.9f)
                curveTo(4f, 16.6f, 7.8f, 20.4f, 12.5f, 20.4f)
                curveTo(15.9f, 20.4f, 18.8f, 18.2f, 19.9f, 15.2f)
                close()
            }
        }
    }

    val SunWake: ImageVector by lazy {
        strokedIcon("SunWake") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(12f, 16f)
                curveTo(14.21f, 16f, 16f, 14.21f, 16f, 12f)
                curveTo(16f, 9.79f, 14.21f, 8f, 12f, 8f)
                curveTo(9.79f, 8f, 8f, 9.79f, 8f, 12f)
                curveTo(8f, 14.21f, 9.79f, 16f, 12f, 16f)
                close()
                moveTo(12f, 3f)
                verticalLineTo(5f)
                moveTo(12f, 19f)
                verticalLineTo(21f)
                moveTo(3f, 12f)
                horizontalLineTo(5f)
                moveTo(19f, 12f)
                horizontalLineTo(21f)
                moveTo(5.6f, 5.6f)
                lineTo(7f, 7f)
                moveTo(17f, 17f)
                lineTo(18.4f, 18.4f)
                moveTo(18.4f, 5.6f)
                lineTo(17f, 7f)
                moveTo(7f, 17f)
                lineTo(5.6f, 18.4f)
            }
        }
    }

    val Pencil: ImageVector by lazy {
        strokedIcon("Pencil") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 20f)
                lineTo(8.5f, 19f)
                lineTo(19.2f, 8.3f)
                lineTo(15.7f, 4.8f)
                lineTo(5f, 15.5f)
                close()
                moveTo(13.5f, 7f)
                lineTo(17f, 10.5f)
            }
        }
    }

    val Trash: ImageVector by lazy {
        strokedIcon("Trash") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4.5f, 6.5f)
                horizontalLineTo(19.5f)
                moveTo(9f, 6.5f)
                verticalLineTo(4f)
                horizontalLineTo(15f)
                verticalLineTo(6.5f)
                moveTo(6.5f, 6.5f)
                lineTo(7.5f, 20f)
                horizontalLineTo(16.5f)
                lineTo(17.5f, 6.5f)
                moveTo(10f, 10.5f)
                verticalLineTo(16.5f)
                moveTo(14f, 10.5f)
                verticalLineTo(16.5f)
            }
        }
    }

    val Clock: ImageVector by lazy {
        strokedIcon("Clock") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(12f, 20.5f)
                curveTo(16.69f, 20.5f, 20.5f, 16.69f, 20.5f, 12f)
                curveTo(20.5f, 7.31f, 16.69f, 3.5f, 12f, 3.5f)
                curveTo(7.31f, 3.5f, 3.5f, 7.31f, 3.5f, 12f)
                curveTo(3.5f, 16.69f, 7.31f, 20.5f, 12f, 20.5f)
                close()
                moveTo(12f, 7f)
                verticalLineTo(12f)
                lineTo(15.5f, 14f)
            }
        }
    }

    val Heartbeat: ImageVector by lazy {
        strokedIcon("Heartbeat") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 12f)
                horizontalLineTo(7f)
                lineTo(9.5f, 6.5f)
                lineTo(13.5f, 17.5f)
                lineTo(16f, 12f)
                horizontalLineTo(21f)
            }
        }
    }

    val SpeedGauge: ImageVector by lazy {
        strokedIcon("SpeedGauge") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(5f, 17.5f)
                curveTo(3.7f, 15.9f, 3f, 13.9f, 3f, 11.8f)
                curveTo(3f, 6.9f, 7f, 3f, 12f, 3f)
                curveTo(17f, 3f, 21f, 6.9f, 21f, 11.8f)
                curveTo(21f, 13.9f, 20.3f, 15.9f, 19f, 17.5f)
                moveTo(12f, 13f)
                lineTo(16f, 8.5f)
            }
        }
    }

    val Altitude: ImageVector by lazy {
        strokedIcon("Altitude") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 19f)
                lineTo(9.5f, 8f)
                lineTo(14f, 15f)
                lineTo(16.5f, 11.5f)
                lineTo(21f, 19f)
                close()
            }
        }
    }

    val Phone: ImageVector by lazy {
        strokedIcon("Phone") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7f, 3f)
                horizontalLineTo(17f)
                verticalLineTo(21f)
                horizontalLineTo(7f)
                close()
                moveTo(10.5f, 18f)
                horizontalLineTo(13.5f)
            }
        }
    }

    val Info: ImageVector by lazy {
        strokedIcon("Info") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(12f, 20.5f)
                curveTo(16.69f, 20.5f, 20.5f, 16.69f, 20.5f, 12f)
                curveTo(20.5f, 7.31f, 16.69f, 3.5f, 12f, 3.5f)
                curveTo(7.31f, 3.5f, 3.5f, 7.31f, 3.5f, 12f)
                curveTo(3.5f, 16.69f, 7.31f, 20.5f, 12f, 20.5f)
                close()
                moveTo(12f, 11f)
                verticalLineTo(16f)
                moveTo(12f, 8f)
                verticalLineTo(8.2f)
            }
        }
    }

    val BatteryOutline: ImageVector by lazy {
        strokedIcon("BatteryOutline") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 8f)
                horizontalLineTo(19f)
                verticalLineTo(16f)
                horizontalLineTo(3f)
                close()
                moveTo(21f, 10.5f)
                verticalLineTo(13.5f)
            }
        }
    }

    val Calendar: ImageVector by lazy {
        strokedIcon("Calendar") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 6f)
                horizontalLineTo(20f)
                verticalLineTo(20f)
                horizontalLineTo(4f)
                close()
                moveTo(4f, 10f)
                horizontalLineTo(20f)
                moveTo(8f, 3.5f)
                verticalLineTo(6f)
                moveTo(16f, 3.5f)
                verticalLineTo(6f)
            }
        }
    }

    val AddressHome: ImageVector by lazy {
        strokedIcon("AddressHome") {
            path(
                stroke = WhiteStroke,
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3.5f, 11f)
                lineTo(12f, 4f)
                lineTo(20.5f, 11f)
                moveTo(6f, 10f)
                verticalLineTo(20f)
                horizontalLineTo(18f)
                verticalLineTo(10f)
            }
        }
    }
}
