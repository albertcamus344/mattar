package com.mattar.app.designsystem.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Curated 24dp Google Material Symbols Outlined & Filled (`fonts.google.com/icons`)
 * vector definitions for navigation tabs, app bars, search, settings, and PDF tools.
 */
object MaterialSymbols {
    /**
     * Google Material Symbol Outlined: `build` (Tools, FILL=0)
     * https://fonts.gstatic.com/render/v1/Material+Symbols+Outlined/24dp/build.kt?var=opsz,wght,FILL,GRAD@24,400,0,0
     */
    val Build: ImageVector by lazy {
        ImageVector.Builder(
            name = "build",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                fillAlpha = 1f,
                stroke = null,
                strokeAlpha = 1f,
                strokeLineWidth = 1f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Bevel,
                strokeLineMiter = 1f,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(17.15f, 20.7f)
                lineTo(11.1f, 14.6f)
                quadToRelative(-0.5f, 0.2f, -1.01f, 0.3f)
                quadTo(9.58f, 15f, 9f, 15f)
                quadTo(6.5f, 15f, 4.75f, 13.25f)
                reflectiveQuadTo(3f, 9f)
                quadTo(3f, 8.1f, 3.25f, 7.29f)
                reflectiveQuadTo(3.95f, 5.75f)
                lineTo(7.6f, 9.4f)
                lineTo(9.4f, 7.6f)
                lineTo(5.75f, 3.95f)
                quadTo(6.48f, 3.5f, 7.29f, 3.25f)
                reflectiveQuadTo(9f, 3f)
                quadToRelative(2.5f, 0f, 4.25f, 1.75f)
                reflectiveQuadTo(15f, 9f)
                quadToRelative(0f, 0.57f, -0.1f, 1.09f)
                reflectiveQuadTo(14.6f, 11.1f)
                lineToRelative(6.1f, 6.05f)
                quadToRelative(0.3f, 0.3f, 0.3f, 0.73f)
                reflectiveQuadTo(20.7f, 18.6f)
                lineToRelative(-2.1f, 2.1f)
                quadTo(18.3f, 21f, 17.88f, 21f)
                reflectiveQuadTo(17.15f, 20.7f)
                close()
                moveToRelative(0.72f, -2.13f)
                lineTo(18.55f, 17.9f)
                lineToRelative(-6.4f, -6.4f)
                quadTo(12.6f, 11f, 12.8f, 10.34f)
                reflectiveQuadTo(13f, 9f)
                quadTo(13f, 7.5f, 12.04f, 6.39f)
                reflectiveQuadTo(9.65f, 5.05f)
                lineTo(11.5f, 6.9f)
                quadToRelative(0.3f, 0.3f, 0.3f, 0.7f)
                reflectiveQuadTo(11.5f, 8.3f)
                lineTo(8.3f, 11.5f)
                quadTo(8f, 11.8f, 7.6f, 11.8f)
                reflectiveQuadTo(6.9f, 11.5f)
                lineTo(5.05f, 9.65f)
                quadToRelative(0.22f, 1.43f, 1.34f, 2.39f)
                reflectiveQuadTo(9f, 13f)
                quadToRelative(0.65f, 0f, 1.3f, -0.2f)
                reflectiveQuadToRelative(1.18f, -0.63f)
                lineToRelative(6.4f, 6.4f)
                close()
                moveTo(11.8f, 11.8f)
                close()
            }
        }.build()
    }

    /**
     * Google Material Symbol Filled: `build` (Tools Selected, FILL=1)
     */
    val BuildFilled: ImageVector by lazy {
        ImageVector.Builder(
            name = "build_filled",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                fillAlpha = 1f,
                stroke = null,
                strokeAlpha = 1f,
                strokeLineWidth = 1f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Bevel,
                strokeLineMiter = 1f,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(17.15f, 20.7f)
                lineTo(11.1f, 14.6f)
                quadToRelative(-0.5f, 0.2f, -1.01f, 0.3f)
                quadTo(9.58f, 15f, 9f, 15f)
                quadTo(6.5f, 15f, 4.75f, 13.25f)
                reflectiveQuadTo(3f, 9f)
                quadTo(3f, 8.1f, 3.25f, 7.29f)
                reflectiveQuadTo(3.95f, 5.75f)
                lineTo(7.6f, 9.4f)
                lineTo(9.4f, 7.6f)
                lineTo(5.75f, 3.95f)
                quadTo(6.48f, 3.5f, 7.29f, 3.25f)
                reflectiveQuadTo(9f, 3f)
                quadToRelative(2.5f, 0f, 4.25f, 1.75f)
                reflectiveQuadTo(15f, 9f)
                quadToRelative(0f, 0.57f, -0.1f, 1.09f)
                reflectiveQuadTo(14.6f, 11.1f)
                lineToRelative(6.1f, 6.05f)
                quadToRelative(0.3f, 0.3f, 0.3f, 0.73f)
                reflectiveQuadTo(20.7f, 18.6f)
                lineToRelative(-2.1f, 2.1f)
                quadTo(18.3f, 21f, 17.88f, 21f)
                reflectiveQuadTo(17.15f, 20.7f)
                close()
            }
        }.build()
    }

    /**
     * Google Material Symbol Outlined: `home` (Home, FILL=0)
     * https://fonts.gstatic.com/render/v1/Material+Symbols+Outlined/24dp/home.kt?var=opsz,wght,FILL,GRAD@24,400,0,0
     */
    val Home: ImageVector by lazy {
        ImageVector.Builder(
            name = "home",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                fillAlpha = 1f,
                stroke = null,
                strokeAlpha = 1f,
                strokeLineWidth = 1f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Bevel,
                strokeLineMiter = 1f,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(6f, 19f)
                horizontalLineTo(9f)
                verticalLineTo(13f)
                horizontalLineToRelative(6f)
                verticalLineToRelative(6f)
                horizontalLineToRelative(3f)
                verticalLineTo(10f)
                lineTo(12f, 5.5f)
                lineTo(6f, 10f)
                verticalLineToRelative(9f)
                close()
                moveTo(4f, 21f)
                verticalLineTo(9f)
                lineTo(12f, 3f)
                lineToRelative(8f, 6f)
                verticalLineTo(21f)
                horizontalLineTo(13f)
                verticalLineTo(15f)
                horizontalLineTo(11f)
                verticalLineToRelative(6f)
                horizontalLineTo(4f)
                close()
                moveToRelative(8f, -8.75f)
                close()
            }
        }.build()
    }

    /**
     * Google Material Symbol Filled: `home` (Home Selected, FILL=1)
     */
    val HomeFilled: ImageVector by lazy {
        ImageVector.Builder(
            name = "home_filled",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                fillAlpha = 1f,
                stroke = null,
                strokeAlpha = 1f,
                strokeLineWidth = 1f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Bevel,
                strokeLineMiter = 1f,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(4f, 21f)
                verticalLineTo(9f)
                lineTo(12f, 3f)
                lineToRelative(8f, 6f)
                verticalLineTo(21f)
                horizontalLineTo(14f)
                verticalLineTo(14f)
                horizontalLineTo(10f)
                verticalLineToRelative(7f)
                horizontalLineTo(4f)
                close()
            }
        }.build()
    }

    /**
     * Google Material Symbol Outlined: `folder` (Files, FILL=0)
     */
    val Folder: ImageVector by lazy {
        ImageVector.Builder(
            name = "folder",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                fillAlpha = 1f,
                stroke = null,
                strokeAlpha = 1f,
                strokeLineWidth = 1f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Bevel,
                strokeLineMiter = 1f,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(4f, 20f)
                quadTo(3.18f, 20f, 2.59f, 19.41f)
                reflectiveQuadTo(2f, 18f)
                verticalLineTo(6f)
                quadTo(2f, 5.18f, 2.59f, 4.59f)
                reflectiveQuadTo(4f, 4f)
                horizontalLineToRelative(6f)
                lineToRelative(2f, 2f)
                horizontalLineToRelative(8f)
                quadToRelative(0.83f, 0f, 1.41f, 0.59f)
                quadTo(22f, 7.18f, 22f, 8f)
                verticalLineTo(18f)
                quadToRelative(0f, 0.82f, -0.59f, 1.41f)
                reflectiveQuadTo(20f, 20f)
                horizontalLineTo(4f)
                close()
                moveTo(4f, 18f)
                horizontalLineTo(20f)
                verticalLineTo(8f)
                horizontalLineTo(11.18f)
                lineToRelative(-2f, -2f)
                horizontalLineTo(4f)
                verticalLineTo(18f)
                close()
                moveToRelative(0f, 0f)
                verticalLineTo(6f)
                verticalLineTo(8f)
                verticalLineTo(18f)
                close()
            }
        }.build()
    }

    /**
     * Google Material Symbol Filled: `folder` (Files Selected, FILL=1)
     */
    val FolderFilled: ImageVector by lazy {
        ImageVector.Builder(
            name = "folder_filled",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                fillAlpha = 1f,
                stroke = null,
                strokeAlpha = 1f,
                strokeLineWidth = 1f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Bevel,
                strokeLineMiter = 1f,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(4f, 20f)
                quadTo(3.18f, 20f, 2.59f, 19.41f)
                reflectiveQuadTo(2f, 18f)
                verticalLineTo(6f)
                quadTo(2f, 5.18f, 2.59f, 4.59f)
                reflectiveQuadTo(4f, 4f)
                horizontalLineToRelative(6f)
                lineToRelative(2f, 2f)
                horizontalLineToRelative(8f)
                quadToRelative(0.83f, 0f, 1.41f, 0.59f)
                quadTo(22f, 7.18f, 22f, 8f)
                verticalLineTo(18f)
                quadToRelative(0f, 0.82f, -0.59f, 1.41f)
                reflectiveQuadTo(20f, 20f)
                horizontalLineTo(4f)
                close()
            }
        }.build()
    }

    val Files: ImageVector
        get() = Folder

    val FilesFilled: ImageVector
        get() = FolderFilled

    /**
     * Google Material Symbol Outlined: `add_circle` (Create, FILL=0)
     * https://fonts.gstatic.com/render/v1/Material+Symbols+Outlined/24dp/add_circle.kt?var=opsz,wght,FILL,GRAD@24,400,0,0
     */
    val AddCircle: ImageVector by lazy {
        ImageVector.Builder(
            name = "add_circle",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                fillAlpha = 1f,
                stroke = null,
                strokeAlpha = 1f,
                strokeLineWidth = 1f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Bevel,
                strokeLineMiter = 1f,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(11f, 17f)
                horizontalLineToRelative(2f)
                verticalLineTo(13f)
                horizontalLineToRelative(4f)
                verticalLineTo(11f)
                horizontalLineTo(13f)
                verticalLineTo(7f)
                horizontalLineTo(11f)
                verticalLineToRelative(4f)
                horizontalLineTo(7f)
                verticalLineToRelative(2f)
                horizontalLineToRelative(4f)
                verticalLineToRelative(4f)
                close()
                moveToRelative(1f, 5f)
                quadTo(9.93f, 22f, 8.1f, 21.21f)
                quadTo(6.28f, 20.43f, 4.93f, 19.08f)
                quadTo(3.58f, 17.73f, 2.79f, 15.9f)
                reflectiveQuadTo(2f, 12f)
                quadTo(2f, 9.92f, 2.79f, 8.1f)
                quadTo(3.58f, 6.27f, 4.93f, 4.93f)
                quadTo(6.28f, 3.57f, 8.1f, 2.79f)
                quadTo(9.93f, 2f, 12f, 2f)
                reflectiveQuadToRelative(3.9f, 0.79f)
                reflectiveQuadToRelative(3.17f, 2.14f)
                quadToRelative(1.35f, 1.35f, 2.14f, 3.17f)
                quadTo(22f, 9.92f, 22f, 12f)
                reflectiveQuadToRelative(-0.79f, 3.9f)
                reflectiveQuadToRelative(-2.14f, 3.17f)
                quadToRelative(-1.35f, 1.35f, -3.17f, 2.14f)
                reflectiveQuadTo(12f, 22f)
                close()
                moveToRelative(0f, -2f)
                quadToRelative(3.35f, 0f, 5.68f, -2.32f)
                reflectiveQuadTo(20f, 12f)
                reflectiveQuadTo(17.68f, 6.32f)
                reflectiveQuadTo(12f, 4f)
                reflectiveQuadTo(6.33f, 6.32f)
                reflectiveQuadTo(4f, 12f)
                reflectiveQuadToRelative(2.33f, 5.68f)
                reflectiveQuadTo(12f, 20f)
                close()
                moveToRelative(0f, -8f)
                close()
            }
        }.build()
    }

    /**
     * Google Material Symbol Filled: `add_circle` (Create Selected, FILL=1)
     */
    val AddCircleFilled: ImageVector by lazy {
        ImageVector.Builder(
            name = "add_circle_filled",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                fillAlpha = 1f,
                stroke = null,
                strokeAlpha = 1f,
                strokeLineWidth = 1f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Bevel,
                strokeLineMiter = 1f,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(11f, 17f)
                horizontalLineToRelative(2f)
                verticalLineTo(13f)
                horizontalLineToRelative(4f)
                verticalLineTo(11f)
                horizontalLineTo(13f)
                verticalLineTo(7f)
                horizontalLineTo(11f)
                verticalLineToRelative(4f)
                horizontalLineTo(7f)
                verticalLineToRelative(2f)
                horizontalLineToRelative(4f)
                verticalLineToRelative(4f)
                close()
                moveToRelative(1f, 5f)
                quadTo(9.93f, 22f, 8.1f, 21.21f)
                quadTo(6.28f, 20.43f, 4.93f, 19.08f)
                quadTo(3.58f, 17.73f, 2.79f, 15.9f)
                reflectiveQuadTo(2f, 12f)
                quadTo(2f, 9.92f, 2.79f, 8.1f)
                quadTo(3.58f, 6.27f, 4.93f, 4.93f)
                quadTo(6.28f, 3.57f, 8.1f, 2.79f)
                quadTo(9.93f, 2f, 12f, 2f)
                reflectiveQuadToRelative(3.9f, 0.79f)
                reflectiveQuadToRelative(3.17f, 2.14f)
                quadToRelative(1.35f, 1.35f, 2.14f, 3.17f)
                quadTo(22f, 9.92f, 22f, 12f)
                reflectiveQuadToRelative(-0.79f, 3.9f)
                reflectiveQuadToRelative(-2.14f, 3.17f)
                quadToRelative(-1.35f, 1.35f, -3.17f, 2.14f)
                reflectiveQuadTo(12f, 22f)
                close()
            }
        }.build()
    }

    /**
     * Google Material Symbol Outlined: `search` (Search, FILL=0)
     * https://fonts.gstatic.com/render/v1/Material+Symbols+Outlined/24dp/search.kt?var=opsz,wght,FILL,GRAD@24,400,0,0
     */
    val Search: ImageVector by lazy {
        ImageVector.Builder(
            name = "search",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                fillAlpha = 1f,
                stroke = null,
                strokeAlpha = 1f,
                strokeLineWidth = 1f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Bevel,
                strokeLineMiter = 1f,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(19.6f, 21f)
                lineTo(13.3f, 14.7f)
                quadToRelative(-0.75f, 0.6f, -1.72f, 0.95f)
                reflectiveQuadTo(9.5f, 16f)
                quadTo(6.78f, 16f, 4.89f, 14.11f)
                quadTo(3f, 12.23f, 3f, 9.5f)
                quadTo(3f, 6.77f, 4.89f, 4.89f)
                reflectiveQuadTo(9.5f, 3f)
                reflectiveQuadToRelative(4.61f, 1.89f)
                reflectiveQuadTo(16f, 9.5f)
                quadToRelative(0f, 1.1f, -0.35f, 2.07f)
                reflectiveQuadTo(14.7f, 13.3f)
                lineTo(21f, 19.6f)
                lineTo(19.6f, 21f)
                close()
                moveTo(9.5f, 14f)
                quadToRelative(1.88f, 0f, 3.19f, -1.31f)
                reflectiveQuadTo(14f, 9.5f)
                reflectiveQuadTo(12.69f, 6.31f)
                reflectiveQuadTo(9.5f, 5f)
                reflectiveQuadTo(6.31f, 6.31f)
                reflectiveQuadTo(5f, 9.5f)
                reflectiveQuadToRelative(1.31f, 3.19f)
                reflectiveQuadTo(9.5f, 14f)
                close()
            }
        }.build()
    }

    /**
     * Google Material Symbol Outlined: `settings` (Settings, FILL=0)
     * https://fonts.gstatic.com/render/v1/Material+Symbols+Outlined/24dp/settings.kt?var=opsz,wght,FILL,GRAD@24,400,0,0
     */
    val Settings: ImageVector by lazy {
        ImageVector.Builder(
            name = "settings",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                fillAlpha = 1f,
                stroke = null,
                strokeAlpha = 1f,
                strokeLineWidth = 1f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Bevel,
                strokeLineMiter = 1f,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(9.25f, 22f)
                lineTo(8.85f, 18.8f)
                quadTo(8.53f, 18.68f, 8.24f, 18.5f)
                reflectiveQuadTo(7.68f, 18.13f)
                lineTo(4.7f, 19.38f)
                lineTo(1.95f, 14.63f)
                lineTo(4.53f, 12.68f)
                quadTo(4.5f, 12.5f, 4.5f, 12.34f)
                quadToRelative(0f, -0.16f, 0f, -0.34f)
                reflectiveQuadToRelative(0f, -0.34f)
                reflectiveQuadTo(4.53f, 11.33f)
                lineTo(1.95f, 9.38f)
                lineTo(4.7f, 4.63f)
                lineTo(7.68f, 5.88f)
                quadTo(7.95f, 5.68f, 8.25f, 5.5f)
                reflectiveQuadTo(8.85f, 5.2f)
                lineTo(9.25f, 2f)
                horizontalLineToRelative(5.5f)
                lineToRelative(0.4f, 3.2f)
                quadToRelative(0.33f, 0.13f, 0.61f, 0.3f)
                reflectiveQuadToRelative(0.56f, 0.38f)
                lineTo(19.3f, 4.63f)
                lineToRelative(2.75f, 4.75f)
                lineToRelative(-2.57f, 1.95f)
                quadToRelative(0.02f, 0.18f, 0.02f, 0.34f)
                reflectiveQuadToRelative(0f, 0.34f)
                reflectiveQuadToRelative(0f, 0.34f)
                reflectiveQuadToRelative(-0.05f, 0.34f)
                lineToRelative(2.57f, 1.95f)
                lineToRelative(-2.75f, 4.75f)
                lineTo(16.33f, 18.13f)
                quadToRelative(-0.27f, 0.2f, -0.57f, 0.38f)
                reflectiveQuadToRelative(-0.6f, 0.3f)
                lineTo(14.75f, 22f)
                horizontalLineTo(9.25f)
                close()
                moveTo(11f, 20f)
                horizontalLineToRelative(1.98f)
                lineToRelative(0.35f, -2.65f)
                quadToRelative(0.78f, -0.2f, 1.44f, -0.59f)
                reflectiveQuadToRelative(1.21f, -0.94f)
                lineToRelative(2.47f, 1.03f)
                lineToRelative(0.98f, -1.7f)
                lineTo(17.28f, 13.52f)
                quadToRelative(0.13f, -0.35f, 0.17f, -0.74f)
                reflectiveQuadTo(17.5f, 12f)
                reflectiveQuadTo(17.45f, 11.21f)
                quadTo(17.4f, 10.83f, 17.28f, 10.48f)
                lineTo(19.43f, 8.85f)
                lineTo(18.45f, 7.15f)
                lineTo(15.98f, 8.2f)
                quadTo(15.43f, 7.63f, 14.76f, 7.24f)
                reflectiveQuadTo(13.33f, 6.65f)
                lineTo(13f, 4f)
                horizontalLineTo(11.03f)
                lineTo(10.68f, 6.65f)
                quadTo(9.9f, 6.85f, 9.24f, 7.24f)
                reflectiveQuadTo(8.03f, 8.17f)
                lineTo(5.55f, 7.15f)
                lineTo(4.58f, 8.85f)
                lineToRelative(2.15f, 1.6f)
                quadTo(6.6f, 10.83f, 6.55f, 11.2f)
                reflectiveQuadTo(6.5f, 12f)
                quadToRelative(0f, 0.4f, 0.05f, 0.77f)
                reflectiveQuadToRelative(0.17f, 0.75f)
                lineTo(4.58f, 15.15f)
                lineToRelative(0.98f, 1.7f)
                lineTo(8.03f, 15.8f)
                quadToRelative(0.55f, 0.58f, 1.21f, 0.96f)
                reflectiveQuadToRelative(1.44f, 0.59f)
                lineTo(11f, 20f)
                close()
                moveToRelative(1.05f, -4.5f)
                quadToRelative(1.45f, 0f, 2.47f, -1.03f)
                reflectiveQuadTo(15.55f, 12f)
                reflectiveQuadTo(14.53f, 9.52f)
                reflectiveQuadTo(12.05f, 8.5f)
                quadToRelative(-1.47f, 0f, -2.49f, 1.02f)
                reflectiveQuadTo(8.55f, 12f)
                reflectiveQuadToRelative(1.01f, 2.47f)
                reflectiveQuadToRelative(2.49f, 1.03f)
                close()
                moveTo(12f, 12f)
                close()
            }
        }.build()
    }

    /**
     * Google Material Symbol: `auto_awesome_mosaic` / Page organizer icon
     */
    val PageOrganizer: ImageVector by lazy {
        ImageVector.Builder(
            name = "MaterialSymbolPageOrganizer",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(3f, 5f)
                verticalLineTo(19f)
                curveTo(3f, 20.1f, 3.89f, 21f, 5f, 21f)
                horizontalLineTo(11f)
                verticalLineTo(3f)
                horizontalLineTo(5f)
                curveTo(3.89f, 3f, 3f, 3.9f, 3f, 5f)
                close()
                moveTo(9f, 19f)
                horizontalLineTo(5f)
                verticalLineTo(5f)
                horizontalLineTo(9f)
                verticalLineTo(19f)
                close()
                moveTo(19f, 3f)
                horizontalLineTo(13f)
                verticalLineTo(11f)
                horizontalLineTo(21f)
                verticalLineTo(5f)
                curveTo(21f, 3.9f, 20.1f, 3f, 19f, 3f)
                close()
                moveTo(19f, 9f)
                horizontalLineTo(15f)
                verticalLineTo(5f)
                horizontalLineTo(19f)
                verticalLineTo(9f)
                close()
                moveTo(13f, 21f)
                horizontalLineTo(19f)
                curveTo(20.1f, 21f, 21f, 20.1f, 21f, 19f)
                verticalLineTo(13f)
                horizontalLineTo(13f)
                verticalLineTo(21f)
                close()
                moveTo(15f, 15f)
                horizontalLineTo(19f)
                verticalLineTo(19f)
                horizontalLineTo(15f)
                verticalLineTo(15f)
                close()
            }
        }.build()
    }

    /**
     * Google Material Symbol: `document_scanner` / OCR and camera scan icon
     */
    val DocumentScanner: ImageVector by lazy {
        ImageVector.Builder(
            name = "MaterialSymbolDocumentScanner",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(7f, 3f)
                horizontalLineTo(4f)
                verticalLineTo(6f)
                horizontalLineTo(2f)
                verticalLineTo(1f)
                horizontalLineTo(7f)
                verticalLineTo(3f)
                close()
                moveTo(22f, 6f)
                verticalLineTo(1f)
                horizontalLineTo(17f)
                verticalLineTo(3f)
                horizontalLineTo(20f)
                verticalLineTo(6f)
                horizontalLineTo(22f)
                close()
                moveTo(7f, 21f)
                horizontalLineTo(4f)
                verticalLineTo(18f)
                horizontalLineTo(2f)
                verticalLineTo(23f)
                horizontalLineTo(7f)
                verticalLineTo(21f)
                close()
                moveTo(20f, 18f)
                verticalLineTo(21f)
                horizontalLineTo(17f)
                verticalLineTo(23f)
                horizontalLineTo(22f)
                verticalLineTo(18f)
                horizontalLineTo(20f)
                close()
                moveTo(17f, 6f)
                horizontalLineTo(7f)
                curveTo(5.9f, 6f, 5f, 6.9f, 5f, 8f)
                verticalLineTo(16f)
                curveTo(5f, 17.1f, 5.9f, 18f, 7f, 18f)
                horizontalLineTo(17f)
                curveTo(18.1f, 18f, 19f, 17.1f, 19f, 16f)
                verticalLineTo(8f)
                curveTo(19f, 6.9f, 18.1f, 6f, 17f, 6f)
                close()
                moveTo(17f, 16f)
                horizontalLineTo(7f)
                verticalLineTo(8f)
                horizontalLineTo(17f)
                verticalLineTo(16f)
                close()
                moveTo(9f, 9f)
                horizontalLineTo(15f)
                verticalLineTo(11f)
                horizontalLineTo(9f)
                verticalLineTo(9f)
                close()
                moveTo(9f, 13f)
                horizontalLineTo(13f)
                verticalLineTo(15f)
                horizontalLineTo(9f)
                verticalLineTo(13f)
                close()
            }
        }.build()
    }

    /**
     * Google Material Symbol: `ink_pen` / Signature and markup icon
     */
    val InkPen: ImageVector by lazy {
        ImageVector.Builder(
            name = "MaterialSymbolInkPen",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(18.6f, 3.0f)
                curveTo(18.1f, 2.5f, 17.3f, 2.5f, 16.8f, 3.0f)
                lineTo(4.0f, 15.8f)
                verticalLineTo(20.0f)
                horizontalLineTo(8.2f)
                lineTo(21.0f, 7.2f)
                curveTo(21.5f, 6.7f, 21.5f, 5.9f, 21.0f, 5.4f)
                lineTo(18.6f, 3.0f)
                close()
                moveTo(7.4f, 18.0f)
                horizontalLineTo(6.0f)
                verticalLineTo(16.6f)
                lineTo(15.2f, 7.4f)
                lineTo(16.6f, 8.8f)
                lineTo(7.4f, 18.0f)
                close()
            }
        }.build()
    }

    /**
     * Google Material Symbol: `ink_eraser` / Redact Sensitive Content icon
     */
    val InkEraser: ImageVector by lazy {
        ImageVector.Builder(
            name = "MaterialSymbolInkEraser",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(16.24f, 3.56f)
                lineTo(21.19f, 8.5f)
                curveTo(21.97f, 9.29f, 21.97f, 10.55f, 21.19f, 11.34f)
                lineTo(11.6f, 20.93f)
                horizontalLineTo(18f)
                verticalLineTo(22.93f)
                horizontalLineTo(5.12f)
                lineTo(2.81f, 20.62f)
                curveTo(2.03f, 19.84f, 2.03f, 18.57f, 2.81f, 17.79f)
                lineTo(13.41f, 3.56f)
                curveTo(14.2f, 2.78f, 15.46f, 2.78f, 16.24f, 3.56f)
                close()
                moveTo(5.64f, 18.5f)
                lineTo(7.5f, 20.36f)
                lineTo(12.45f, 15.41f)
                lineTo(9.62f, 12.58f)
                lineTo(5.64f, 18.5f)
                close()
            }
        }.build()
    }

    /**
     * Text highlight marker with baseline bar (distinct from freehand Highlighter).
     */
    val TextHighlight: ImageVector by lazy {
        ImageVector.Builder(
            name = "MaterialSymbolTextHighlight",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.NonZero,
            ) {
                // Bottom highlight bar
                moveTo(3f, 19f)
                horizontalLineTo(21f)
                verticalLineTo(22f)
                horizontalLineTo(3f)
                verticalLineTo(19f)
                close()
                // Clean letter 'A' mark above the highlight bar
                moveTo(11f, 3f)
                horizontalLineTo(13f)
                lineTo(18.5f, 17f)
                horizontalLineTo(16.2f)
                lineTo(14.8f, 13.4f)
                horizontalLineTo(9.2f)
                lineTo(7.8f, 17f)
                horizontalLineTo(5.5f)
                lineTo(11f, 3f)
                close()
                moveTo(9.9f, 11.4f)
                horizontalLineTo(14.1f)
                lineTo(12f, 5.8f)
                lineTo(9.9f, 11.4f)
                close()
            }
        }.build()
    }

    /**
     * Text formatting toggle icon: uppercase 'A' above a horizontal slider with a thumb.
     */
    val TextFormatTune: ImageVector by lazy {
        ImageVector.Builder(
            name = "MaterialSymbolTextFormatTune",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.NonZero,
            ) {
                // Uppercase 'A' matching the height and weight of B/I/U/S glyphs
                moveTo(10.7f, 3f)
                horizontalLineTo(13.3f)
                lineTo(18.2f, 16.5f)
                horizontalLineTo(15.7f)
                lineTo(14.5f, 13.3f)
                horizontalLineTo(9.5f)
                lineTo(8.3f, 16.5f)
                horizontalLineTo(5.8f)
                close()
                moveTo(10.1f, 11.3f)
                horizontalLineTo(13.9f)
                lineTo(12f, 5.7f)
                close()
                // Underline bar matching FormatUnderlined weight
                moveTo(4f, 19f)
                horizontalLineTo(20f)
                verticalLineTo(21.2f)
                horizontalLineTo(4f)
                close()
            }
        }.build()
    }

    private fun materialSymbol(
        name: String,
        pathData: String,
        autoMirror: Boolean = false,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 960f,
        viewportHeight = 960f,
        autoMirror = autoMirror,
    ).apply {
        group(translationY = 960f) {
            addPath(
                pathData = addPathNodes(pathData),
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.NonZero,
            )
        }
    }.build()

    val Add: ImageVector by lazy {
        materialSymbol("add", "M440-440H200v-80h240v-240h80v240h240v80H520v240h-80v-240Z")
    }

    val AddAPhoto: ImageVector by lazy {
        materialSymbol("add_a_photo", "M440-440ZM120-120q-33 0-56.5-23.5T40-200v-480q0-33 23.5-56.5T120-760h126l74-80h240v80H355l-73 80H120v480h640v-360h80v360q0 33-23.5 56.5T760-120H120Zm640-560v-80h-80v-80h80v-80h80v80h80v80h-80v80h-80ZM440-260q75 0 127.5-52.5T620-440q0-75-52.5-127.5T440-620q-75 0-127.5 52.5T260-440q0 75 52.5 127.5T440-260Zm0-80q-42 0-71-29t-29-71q0-42 29-71t71-29q42 0 71 29t29 71q0 42-29 71t-71 29Z")
    }

    val AddPhotoAlternate: ImageVector by lazy {
        materialSymbol("add_photo_alternate", "M480-480ZM200-120q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h320v80H200v560h560v-320h80v320q0 33-23.5 56.5T760-120H200Zm40-160h480L570-480 450-320l-90-120-120 160Zm440-320v-80h-80v-80h80v-80h80v80h80v80h-80v80h-80Z")
    }

    val Approval: ImageVector by lazy {
        materialSymbol("approval", "M160-80v-240q0-33 23.5-56.5T240-400h480q33 0 56.5 23.5T800-320v240H160Zm80-160h480v-80H240v80Zm240-160L280-680q0-83 58.5-141.5T480-880q83 0 141.5 58.5T680-680L480-400Zm0-112 120-168q0-50-35-85t-85-35q-50 0-85 35t-35 85l120 168Zm0-144Z")
    }

    val ArrowBack: ImageVector by lazy {
        materialSymbol("arrow_back", "m313-440 224 224-57 56-320-320 320-320 57 56-224 224h487v80H313Z", autoMirror = true)
    }

    val ArrowDownward: ImageVector by lazy {
        materialSymbol("arrow_downward", "M440-800v487L216-537l-56 57 320 320 320-320-56-57-224 224v-487h-80Z")
    }

    val ArrowForward: ImageVector by lazy {
        materialSymbol("arrow_forward", "M647-440H160v-80h487L423-744l57-56 320 320-320 320-57-56 224-224Z", autoMirror = true)
    }

    val AutoAwesome: ImageVector by lazy {
        materialSymbol("auto_awesome", "m760-600-50-110-110-50 110-50 50-110 50 110 110 50-110 50-50 110Zm0 560-50-110-110-50 110-50 50-110 50 110 110 50-110 50-50 110ZM360-160 260-380 40-480l220-100 100-220 100 220 220 100-220 100-100 220Zm0-194 40-86 86-40-86-40-40-86-40 86-86 40 86 40 40 86Zm0-126Z")
    }

    val BrandingWatermark: ImageVector by lazy {
        materialSymbol("branding_watermark", "M400-280h360v-240H400v240ZM160-160q-33 0-56.5-23.5T80-240v-480q0-33 23.5-56.5T160-800h640q33 0 56.5 23.5T880-720v480q0 33-23.5 56.5T800-160H160Zm0-80h640v-480H160v480Zm0 0v-480 480Z", autoMirror = true)
    }

    val BugReport: ImageVector by lazy {
        materialSymbol("bug_report", "M480-120q-66 0-113-47t-47-113v-200q0-33 23.5-56.5T400-560h160q33 0 56.5 23.5T640-480v200q0 66-47 113t-113 47ZM200-320v-80h120v80H200Zm440 0v-80h120v80H640ZM200-520v-80h120v80H200Zm440 0v-80h120v80H640ZM400-640q0-33 23.5-56.5T480-720q33 0 56.5 23.5T560-640H400ZM480-200q33 0 56.5-23.5T560-280v-200H400v200q0 33 23.5 56.5T480-200Z")
    }

    val CallMerge: ImageVector by lazy {
        materialSymbol("call_merge", "m296-160-56-56 200-200v-269L337-582l-57-57 200-200 201 201-57 57-104-104v301L296-160Zm368 1L536-286l57-57 127 128-56 56Z", autoMirror = true)
    }

    val CallSplit: ImageVector by lazy {
        materialSymbol("call_split", "M440-160v-304L240-664v104h-80v-240h240v80H296l224 224v336h-80Zm154-376-58-58 128-126H560v-80h240v240h-80v-104L594-536Z", autoMirror = true)
    }

    val Category: ImageVector by lazy {
        materialSymbol("category", "m260-520 220-360 220 360H260ZM700-80q-75 0-127.5-52.5T520-260q0-75 52.5-127.5T700-440q75 0 127.5 52.5T880-260q0 75-52.5 127.5T700-80Zm-580-20v-320h320v320H120Zm580-60q42 0 71-29t29-71q0-42-29-71t-71-29q-42 0-71 29t-29 71q0 42 29 71t71 29Zm-500-20h160v-160H200v160Zm202-420h156l-78-126-78 126Zm78 0ZM360-340Zm340 80Z")
    }

    val Check: ImageVector by lazy {
        materialSymbol("check", "M382-240 154-468l57-57 171 171 367-367 57 57-424 424Z")
    }

    val CheckBox: ImageVector by lazy {
        materialSymbol("check_box", "m424-312 282-282-56-56-226 226-114-114-56 56 170 170ZM200-120q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h560q33 0 56.5 23.5T840-760v560q0 33-23.5 56.5T760-120H200Zm0-80h560v-560H200v560Zm0-560v560-560Z")
    }

    val CheckCircle: ImageVector by lazy {
        materialSymbol("check_circle", "m424-296 282-282-56-56-226 226-114-114-56 56 170 170Zm56 216q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 156T763-197q-54 54-127 85.5T480-80Zm0-80q134 0 227-93t93-227q0-134-93-227t-227-93q-134 0-227 93t-93 227q0 134 93 227t227 93Zm0-320Z")
    }

    val ChevronLeft: ImageVector by lazy {
        materialSymbol("chevron_left", "M560-240 320-480l240-240 56 56-184 184 184 184-56 56Z", autoMirror = true)
    }

    val ChevronRight: ImageVector by lazy {
        materialSymbol("chevron_right", "M504-480 320-664l56-56 240 240-240 240-56-56 184-184Z", autoMirror = true)
    }

    val CleaningServices: ImageVector by lazy {
        materialSymbol("cleaning_services", "M120-40v-280q0-83 58.5-141.5T320-520h40v-320q0-33 23.5-56.5T440-920h80q33 0 56.5 23.5T600-840v320h40q83 0 141.5 58.5T840-320v280H120Zm80-80h80v-120q0-17 11.5-28.5T320-280q17 0 28.5 11.5T360-240v120h80v-120q0-17 11.5-28.5T480-280q17 0 28.5 11.5T520-240v120h80v-120q0-17 11.5-28.5T640-280q17 0 28.5 11.5T680-240v120h80v-200q0-50-35-85t-85-35H320q-50 0-85 35t-35 85v200Zm320-400v-320h-80v320h80Zm0 0h-80 80Z")
    }

    val Close: ImageVector by lazy {
        materialSymbol("close", "m256-200-56-56 224-224-224-224 56-56 224 224 224-224 56 56-224 224 224 224-56 56-224-224-224 224Z")
    }

    val Compare: ImageVector by lazy {
        materialSymbol("compare", "M400-40v-80H200q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h200v-80h80v880h-80ZM200-240h200v-240L200-240Zm360 120v-360l200 240v-520H560v-80h200q33 0 56.5 23.5T840-760v560q0 33-23.5 56.5T760-120H560Z")
    }

    val Compress: ImageVector by lazy {
        materialSymbol("compress", "M160-400v-80h640v80H160Zm0-120v-80h640v80H160ZM440-80v-128l-64 64-56-56 160-160 160 160-56 56-64-62v126h-80Zm40-560L320-800l56-56 64 64v-128h80v128l64-64 56 56-160 160Z")
    }

    val ContentCopy: ImageVector by lazy {
        materialSymbol("content_copy", "M360-240q-33 0-56.5-23.5T280-320v-480q0-33 23.5-56.5T360-880h360q33 0 56.5 23.5T800-800v480q0 33-23.5 56.5T720-240H360Zm0-80h360v-480H360v480ZM200-80q-33 0-56.5-23.5T120-160v-560h80v560h440v80H200Zm160-240v-480 480Z")
    }

    val Crop: ImageVector by lazy {
        materialSymbol("crop", "M680-40v-160H280q-33 0-56.5-23.5T200-280v-400H40v-80h160v-160h80v640h640v80H760v160h-80Zm0-320v-320H360v-80h320q33 0 56.5 23.5T760-680v320h-80Z")
    }

    val CropSquare: ImageVector by lazy {
        materialSymbol("crop_square", "M200-120q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h560q33 0 56.5 23.5T840-760v560q0 33-23.5 56.5T760-120H200Zm0-80h560v-560H200v560Zm0 0v-560 560Z")
    }

    val DarkMode: ImageVector by lazy {
        materialSymbol("dark_mode", "M480-120q-150 0-255-105T120-480q0-150 105-255t255-105q14 0 27.5 1t26.5 3q-41 29-65.5 75.5T444-660q0 90 63 153t153 63q55 0 101-24.5t75-65.5q2 13 3 26.5t1 27.5q0 150-105 255T480-120Zm0-80q88 0 158-48.5T740-375q-20 5-40 8t-40 3q-123 0-209.5-86.5T364-660q0-20 3-40t8-40q-78 32-126.5 102T200-480q0 116 82 198t198 82Zm-10-270Z")
    }

    val DateRange: ImageVector by lazy {
        materialSymbol("date_range", "M291.5-411.5Q280-423 280-440t11.5-28.5Q303-480 320-480t28.5 11.5Q360-457 360-440t-11.5 28.5Q337-400 320-400t-28.5-11.5Zm160 0Q440-423 440-440t11.5-28.5Q463-480 480-480t28.5 11.5Q520-457 520-440t-11.5 28.5Q497-400 480-400t-28.5-11.5Zm160 0Q600-423 600-440t11.5-28.5Q623-480 640-480t28.5 11.5Q680-457 680-440t-11.5 28.5Q657-400 640-400t-28.5-11.5ZM200-80q-33 0-56.5-23.5T120-160v-560q0-33 23.5-56.5T200-800h40v-80h80v80h320v-80h80v80h40q33 0 56.5 23.5T840-720v560q0 33-23.5 56.5T760-80H200Zm0-80h560v-400H200v400Zm0-480h560v-80H200v80Zm0 0v-80 80Z")
    }

    val Delete: ImageVector by lazy {
        materialSymbol("delete", "M280-120q-33 0-56.5-23.5T200-200v-520h-40v-80h200v-40h240v40h200v80h-40v520q0 33-23.5 56.5T680-120H280Zm400-600H280v520h400v-520ZM360-280h80v-360h-80v360Zm160 0h80v-360h-80v360ZM280-720v520-520Z")
    }

    val Description: ImageVector by lazy {
        materialSymbol("description", "M320-240h320v-80H320v80Zm0-160h320v-80H320v80ZM240-80q-33 0-56.5-23.5T160-160v-640q0-33 23.5-56.5T240-880h320l240 240v480q0 33-23.5 56.5T720-80H240Zm280-520v-200H240v640h480v-440H520ZM240-800v200-200 640-640Z")
    }

    val Draw: ImageVector by lazy {
        materialSymbol("draw", "M160-120v-170l527-526q12-12 27-18t30-6q16 0 30.5 6t25.5 18l56 56q12 11 18 25.5t6 30.5q0 15-6 30t-18 27L330-120H160Zm80-80h56l393-392-28-29-29-28-392 393v56Zm560-503-57-57 57 57Zm-139 82-29-28 57 57-28-29ZM560-120q74 0 137-37t63-103q0-36-19-62t-51-45l-59 59q23 10 36 22t13 26q0 23-36.5 41.5T560-200q-17 0-28.5 11.5T520-160q0 17 11.5 28.5T560-120ZM183-426l60-60q-20-8-31.5-16.5T200-520q0-12 18-24t76-37q88-38 117-69t29-70q0-55-44-87.5T280-840q-45 0-80.5 16T145-785q-11 13-9 29t15 26q13 11 29 9t27-13q14-14 31-20t42-6q41 0 60.5 12t19.5 28q0 14-17.5 25.5T262-654q-80 35-111 63.5T120-520q0 32 17 54.5t46 39.5Z")
    }

    val DriveFileMove: ImageVector by lazy {
        materialSymbol("drive_file_move", "m488-400-65 65 56 56 161-161-161-161-56 56 65 65H320v80h168ZM160-160q-33 0-56.5-23.5T80-240v-480q0-33 23.5-56.5T160-800h240l80 80h320q33 0 56.5 23.5T880-640v400q0 33-23.5 56.5T800-160H160Zm0-80h640v-400H447l-80-80H160v480Zm0 0v-480 480Z", autoMirror = true)
    }

    val Edit: ImageVector by lazy {
        materialSymbol("edit", "M200-200h57l391-391-57-57-391 391v57Zm-80 80v-170l528-527q12-11 26.5-17t30.5-6q16 0 31 6t26 18l55 56q12 11 17.5 26t5.5 30q0 16-5.5 30.5T817-647L290-120H120Zm640-584-56-56 56 56Zm-141 85-28-29 57 57-29-28Z")
    }

    val EditNote: ImageVector by lazy {
        materialSymbol("edit_note", "M160-400v-80h280v80H160Zm0-160v-80h440v80H160Zm0-160v-80h440v80H160Zm360 560v-123l221-220q9-9 20-13t22-4q12 0 23 4.5t20 13.5l37 37q8 9 12.5 20t4.5 22q0 11-4 22.5T863-380L643-160H520Zm300-263-37-37 37 37ZM580-220h38l121-122-18-19-19-18-122 121v38Zm141-141-19-18 37 37-18-19Z")
    }

    val Error: ImageVector by lazy {
        materialSymbol("error", "M508.5-291.5Q520-303 520-320t-11.5-28.5Q497-360 480-360t-28.5 11.5Q440-337 440-320t11.5 28.5Q463-280 480-280t28.5-11.5ZM440-440h80v-240h-80v240Zm40 360q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 156T763-197q-54 54-127 85.5T480-80Zm0-80q134 0 227-93t93-227q0-134-93-227t-227-93q-134 0-227 93t-93 227q0 134 93 227t227 93Zm0-320Z")
    }

    val FindReplace: ImageVector by lazy {
        materialSymbol("find_replace", "M164-560q14-103 91.5-171.5T440-800q59 0 110.5 22.5T640-716v-84h80v240H480v-80h120q-29-36-69.5-58T440-720q-72 0-127 45.5T244-560h-80Zm620 440L608-296q-36 27-78.5 41.5T440-240q-59 0-110.5-22.5T240-324v84h-80v-240h240v80H280q29 36 69.5 58t90.5 22q72 0 127-45.5T636-480h80q-5 36-18 67.5T664-352l176 176-56 56Z")
    }

    val FitScreen: ImageVector by lazy {
        materialSymbol("fit_screen", "M800-600v-120H680v-80h120q33 0 56.5 23.5T880-720v120h-80Zm-720 0v-120q0-33 23.5-56.5T160-800h120v80H160v120H80Zm600 440v-80h120v-120h80v120q0 33-23.5 56.5T800-160H680Zm-520 0q-33 0-56.5-23.5T80-240v-120h80v120h120v80H160Zm80-160v-320h480v320H240Zm80-80h320v-160H320v160Zm0 0v-160 160Z")
    }

    val FlashAuto: ImageVector by lazy {
        materialSymbol("flash_auto", "m280-336 128-184H294l80-280H160v320h120v144ZM200-80v-320H80v-480h400l-80 280h160L200-80Zm80-400H160h120Zm305-40 135-360h64l137 360h-62l-32-92H679l-32 92h-62Zm112-144h110l-53-150h-2l-55 150Z")
    }

    val FlashOff: ImageVector by lazy {
        materialSymbol("flash_off", "M280-880h400l-80 280h160L643-431l-57-57 22-32h-54l-47-47 67-233H360v86l-80-80v-86ZM400-80v-320H280v-166L55-791l57-57 736 736-57 57-241-241L400-80Zm73-521Z")
    }

    val FlashOn: ImageVector by lazy {
        materialSymbol("flash_on", "m480-336 128-184H494l80-280H360v320h120v144ZM400-80v-320H280v-480h400l-80 280h160L400-80Zm80-400H360h120Z")
    }

    val Flip: ImageVector by lazy {
        materialSymbol("flip", "M360-120H200q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h160v80H200v560h160v80Zm80 80v-880h80v880h-80Zm160-80v-80h80v80h-80Zm0-640v-80h80v80h-80Zm160 640v-80h80q0 33-23.5 56.5T760-120Zm0-160v-80h80v80h-80Zm0-160v-80h80v80h-80Zm0-160v-80h80v80h-80Zm0-160v-80q33 0 56.5 23.5T840-760h-80Z")
    }

    val FolderOpen: ImageVector by lazy {
        materialSymbol("folder_open", "M160-160q-33 0-56.5-23.5T80-240v-480q0-33 23.5-56.5T160-800h240l80 80h320q33 0 56.5 23.5T880-640H447l-80-80H160v480l96-320h684L837-217q-8 26-29.5 41.5T760-160H160Zm84-80h516l72-240H316l-72 240Zm0 0 72-240-72 240Zm-84-400v-80 80Z")
    }

    val FontDownload: ImageVector by lazy {
        materialSymbol("font_download", "M256-240h84l44-122h192l44 122h84L522-720h-84L256-240Zm152-192 70-198h4l70 198H408ZM160-80q-33 0-56.5-23.5T80-160v-640q0-33 23.5-56.5T160-880h640q33 0 56.5 23.5T880-800v640q0 33-23.5 56.5T800-80H160Zm0-80h640v-640H160v640Zm0-640v640-640Z")
    }

    val FormatAlignCenter: ImageVector by lazy {
        materialSymbol("format_align_center", "M120-120v-80h720v80H120Zm160-160v-80h400v80H280ZM120-440v-80h720v80H120Zm160-160v-80h400v80H280ZM120-760v-80h720v80H120Z")
    }

    val FormatAlignJustify: ImageVector by lazy {
        materialSymbol("format_align_justify", "M120-120v-80h720v80H120Zm0-160v-80h720v80H120Zm0-160v-80h720v80H120Zm0-160v-80h720v80H120Zm0-160v-80h720v80H120Z")
    }

    val FormatAlignLeft: ImageVector by lazy {
        materialSymbol("format_align_left", "M120-120v-80h720v80H120Zm0-160v-80h480v80H120Zm0-160v-80h720v80H120Zm0-160v-80h480v80H120Zm0-160v-80h720v80H120Z", autoMirror = true)
    }

    val FormatAlignRight: ImageVector by lazy {
        materialSymbol("format_align_right", "M120-760v-80h720v80H120Zm240 160v-80h480v80H360ZM120-440v-80h720v80H120Zm240 160v-80h480v80H360ZM120-120v-80h720v80H120Z", autoMirror = true)
    }

    val FormatBold: ImageVector by lazy {
        materialSymbol("format_bold", "M272-200v-560h221q65 0 120 40t55 111q0 51-23 78.5T602-491q25 11 55.5 41t30.5 90q0 89-65 124.5T501-200H272Zm121-112h104q48 0 58.5-24.5T566-372q0-11-10.5-35.5T494-432H393v120Zm0-228h93q33 0 48-17t15-38q0-24-17-39t-44-15h-95v109Z")
    }

    val FormatItalic: ImageVector by lazy {
        materialSymbol("format_italic", "M200-200v-100h160l120-360H320v-100h400v100H580L460-300h140v100H200Z")
    }

    val FormatListBulleted: ImageVector by lazy {
        materialSymbol("format_list_bulleted", "M360-200v-80h480v80H360Zm0-240v-80h480v80H360Zm0-240v-80h480v80H360ZM200-160q-33 0-56.5-23.5T120-240q0-33 23.5-56.5T200-320q33 0 56.5 23.5T280-240q0 33-23.5 56.5T200-160Zm0-240q-33 0-56.5-23.5T120-480q0-33 23.5-56.5T200-560q33 0 56.5 23.5T280-480q0 33-23.5 56.5T200-400Zm-56.5-263.5Q120-687 120-720t23.5-56.5Q167-800 200-800t56.5 23.5Q280-753 280-720t-23.5 56.5Q233-640 200-640t-56.5-23.5Z", autoMirror = true)
    }

    val FormatStrikethrough: ImageVector by lazy {
        materialSymbol("format_strikethrough", "M80-400v-80h800v80H80Zm340-160v-120H200v-120h560v120H540v120H420Zm0 400v-160h120v160H420Z")
    }

    val FormatUnderlined: ImageVector by lazy {
        materialSymbol("format_underlined", "M200-120v-80h560v80H200Zm123-223q-56-63-56-167v-330h103v336q0 56 28 91t82 35q54 0 82-35t28-91v-336h103v330q0 104-56 167t-157 63q-101 0-157-63Z")
    }

    val Gesture: ImageVector by lazy {
        materialSymbol("gesture", "M554-120q-54 0-91-37t-37-89q0-76 61.5-137.5T641-460q-3-36-18-54.5T582-533q-30 0-65 25t-83 82q-78 93-114.5 121T241-277q-51 0-86-38t-35-92q0-54 23.5-110.5T223-653q19-26 28-44t9-29q0-7-2.5-10.5T250-740q-10 0-25 12.5T190-689l-70-71q32-39 65-59.5t65-20.5q46 0 78 32t32 80q0 29-15 64t-50 84q-38 54-56.5 95T220-413q0 17 5.5 26.5T241-377q10 0 17.5-5.5T286-409q13-14 31-34.5t44-50.5q63-75 114-107t107-32q67 0 110 45t49 123h99v100h-99q-8 112-58.5 178.5T554-120Zm2-100q32 0 54-36.5T640-358q-46 11-80 43.5T526-250q0 14 8 22t22 8Z")
    }

    val GridOn: ImageVector by lazy {
        materialSymbol("grid_on", "M200-120q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h560q33 0 56.5 23.5T840-760v560q0 33-23.5 56.5T760-120H200Zm0-80h133v-133H200v133Zm213 0h134v-133H413v133Zm214 0h133v-133H627v133ZM200-413h133v-134H200v134Zm213 0h134v-134H413v134Zm214 0h133v-134H627v134ZM200-627h133v-133H200v133Zm213 0h134v-133H413v133Zm214 0h133v-133H627v133Z")
    }

    val GridView: ImageVector by lazy {
        materialSymbol("grid_view", "M120-520v-320h320v320H120Zm0 400v-320h320v320H120Zm400-400v-320h320v320H520Zm0 400v-320h320v320H520ZM200-600h160v-160H200v160Zm400 0h160v-160H600v160Zm0 400h160v-160H600v160Zm-400 0h160v-160H200v160Zm400-400Zm0 240Zm-240 0Zm0-240Z")
    }

    val Highlight: ImageVector by lazy {
        materialSymbol("ink_highlighter", "M544-400 440-504 240-304l104 104 200-200Zm-47-161 104 104 199-199-104-104-199 199Zm-84-28 216 216-229 229q-24 24-56 24t-56-24l-2-2-26 26H60l126-126-2-2q-24-24-24-56t24-56l229-229Zm0 0 227-227q24-24 56-24t56 24l104 104q24 24 24 56t-24 56L629-373 413-589Z")
    }

    val HorizontalRule: ImageVector by lazy {
        materialSymbol("horizontal_rule", "M160-440v-80h640v80H160Z")
    }

    val Image: ImageVector by lazy {
        materialSymbol("image", "M200-120q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h560q33 0 56.5 23.5T840-760v560q0 33-23.5 56.5T760-120H200Zm0-80h560v-560H200v560Zm40-80h480L570-480 450-320l-90-120-120 160Zm-40 80v-560 560Z")
    }

    val Info: ImageVector by lazy {
        materialSymbol("info", "M440-280h80v-240h-80v240Zm68.5-331.5Q520-623 520-640t-11.5-28.5Q497-680 480-680t-28.5 11.5Q440-657 440-640t11.5 28.5Q463-600 480-600t28.5-11.5ZM480-80q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 156T763-197q-54 54-127 85.5T480-80Zm0-80q134 0 227-93t93-227q0-134-93-227t-227-93q-134 0-227 93t-93 227q0 134 93 227t227 93Zm0-320Z")
    }

    val Keyboard: ImageVector by lazy {
        materialSymbol("keyboard", "M160-200q-33 0-56.5-23.5T80-280v-400q0-33 23.5-56.5T160-760h640q33 0 56.5 23.5T880-680v400q0 33-23.5 56.5T800-200H160Zm0-80h640v-400H160v400Zm160-40h320v-80H320v80ZM200-440h80v-80h-80v80Zm120 0h80v-80h-80v80Zm120 0h80v-80h-80v80Zm120 0h80v-80h-80v80Zm120 0h80v-80h-80v80ZM200-560h80v-80h-80v80Zm120 0h80v-80h-80v80Zm120 0h80v-80h-80v80Zm120 0h80v-80h-80v80Zm120 0h80v-80h-80v80ZM160-280v-400 400Z")
    }

    val KeyboardArrowDown: ImageVector by lazy {
        materialSymbol("keyboard_arrow_down", "M480-344 240-584l56-56 184 184 184-184 56 56-240 240Z")
    }

    val KeyboardArrowRight: ImageVector by lazy {
        materialSymbol("keyboard_arrow_right", "M504-480 320-664l56-56 240 240-240 240-56-56 184-184Z", autoMirror = true)
    }

    val KeyboardArrowUp: ImageVector by lazy {
        materialSymbol("keyboard_arrow_up", "M480-528 296-344l-56-56 240-240 240 240-56 56-184-184Z")
    }

    val Layers: ImageVector by lazy {
        materialSymbol("layers", "M480-118 120-398l66-50 294 228 294-228 66 50-360 280Zm0-202L120-600l360-280 360 280-360 280Zm0-280Zm0 178 230-178-230-178-230 178 230 178Z")
    }

    val LightMode: ImageVector by lazy {
        materialSymbol("light_mode", "M565-395q35-35 35-85t-35-85q-35-35-85-35t-85 35q-35 35-35 85t35 85q35 35 85 35t85-35Zm-226.5 56.5Q280-397 280-480t58.5-141.5Q397-680 480-680t141.5 58.5Q680-563 680-480t-58.5 141.5Q563-280 480-280t-141.5-58.5ZM200-440H40v-80h160v80Zm720 0H760v-80h160v80ZM440-760v-160h80v160h-80Zm0 720v-160h80v160h-80ZM256-650l-101-97 57-59 96 100-52 56Zm492 496-97-101 53-55 101 97-57 59Zm-98-550 97-101 59 57-100 96-56-52ZM154-212l101-97 55 53-97 101-59-57Zm326-268Z")
    }

    val ListAlt: ImageVector by lazy {
        materialSymbol("list_alt", "M348.5-291.5Q360-303 360-320t-11.5-28.5Q337-360 320-360t-28.5 11.5Q280-337 280-320t11.5 28.5Q303-280 320-280t28.5-11.5Zm0-160Q360-463 360-480t-11.5-28.5Q337-520 320-520t-28.5 11.5Q280-497 280-480t11.5 28.5Q303-440 320-440t28.5-11.5Zm0-160Q360-623 360-640t-11.5-28.5Q337-680 320-680t-28.5 11.5Q280-657 280-640t11.5 28.5Q303-600 320-600t28.5-11.5ZM440-280h240v-80H440v80Zm0-160h240v-80H440v80Zm0-160h240v-80H440v80ZM200-120q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h560q33 0 56.5 23.5T840-760v560q0 33-23.5 56.5T760-120H200Zm0-80h560v-560H200v560Zm0-560v560-560Z", autoMirror = true)
    }

    val Lock: ImageVector by lazy {
        materialSymbol("lock", "M240-80q-33 0-56.5-23.5T160-160v-400q0-33 23.5-56.5T240-640h40v-80q0-83 58.5-141.5T480-920q83 0 141.5 58.5T680-720v80h40q33 0 56.5 23.5T800-560v400q0 33-23.5 56.5T720-80H240Zm0-80h480v-400H240v400Zm296.5-143.5Q560-327 560-360t-23.5-56.5Q513-440 480-440t-56.5 23.5Q400-393 400-360t23.5 56.5Q447-280 480-280t56.5-23.5ZM360-640h240v-80q0-50-35-85t-85-35q-50 0-85 35t-35 85v80ZM240-160v-400 400Z")
    }

    val LockOpen: ImageVector by lazy {
        materialSymbol("lock_open", "M240-640h360v-80q0-50-35-85t-85-35q-50 0-85 35t-35 85h-80q0-83 58.5-141.5T480-920q83 0 141.5 58.5T680-720v80h40q33 0 56.5 23.5T800-560v400q0 33-23.5 56.5T720-80H240q-33 0-56.5-23.5T160-160v-400q0-33 23.5-56.5T240-640Zm0 480h480v-400H240v400Zm296.5-143.5Q560-327 560-360t-23.5-56.5Q513-440 480-440t-56.5 23.5Q400-393 400-360t23.5 56.5Q447-280 480-280t56.5-23.5ZM240-160v-400 400Z")
    }

    val MergeType: ImageVector by lazy {
        materialSymbol("merge_type", "M664-160 440-384v-301L336-581l-57-57 201-201 200 200-57 57-103-103v269l200 200-56 56Zm-368 1-56-56 127-128 57 57-128 127Z", autoMirror = true)
    }

    val MoreVert: ImageVector by lazy {
        materialSymbol("more_vert", "M480-160q-33 0-56.5-23.5T400-240q0-33 23.5-56.5T480-320q33 0 56.5 23.5T560-240q0 33-23.5 56.5T480-160Zm0-240q-33 0-56.5-23.5T400-480q0-33 23.5-56.5T480-560q33 0 56.5 23.5T560-480q0 33-23.5 56.5T480-400Zm0-240q-33 0-56.5-23.5T400-720q0-33 23.5-56.5T480-800q33 0 56.5 23.5T560-720q0 33-23.5 56.5T480-640Z")
    }

    val NoteAdd: ImageVector by lazy {
        materialSymbol("note_add", "M440-240h80v-120h120v-80H520v-120h-80v120H320v80h120v120ZM240-80q-33 0-56.5-23.5T160-160v-640q0-33 23.5-56.5T240-880h320l240 240v480q0 33-23.5 56.5T720-80H240Zm280-520v-200H240v640h480v-440H520ZM240-800v200-200 640-640Z", autoMirror = true)
    }

    val OpenWith: ImageVector by lazy {
        materialSymbol("open_with", "M480-80 310-250l57-57 73 73v-166h80v165l72-73 58 58L480-80ZM250-310 80-480l169-169 57 57-72 72h166v80H235l73 72-58 58Zm460 0-57-57 73-73H560v-80h165l-73-72 58-58 170 170-170 170ZM440-560v-166l-73 73-57-57 170-170 170 170-57 57-73-73v166h-80Z")
    }

    val Palette: ImageVector by lazy {
        materialSymbol("palette", "M480-80q-82 0-155-31.5t-127.5-86Q143-252 111.5-325T80-480q0-83 32.5-156t88-127Q256-817 330-848.5T488-880q80 0 151 27.5t124.5 76q53.5 48.5 85 115T880-518q0 115-70 176.5T640-280h-74q-9 0-12.5 5t-3.5 11q0 12 15 34.5t15 51.5q0 50-27.5 74T480-80Zm0-400Zm-177 23q17-17 17-43t-17-43q-17-17-43-17t-43 17q-17 17-17 43t17 43q17 17 43 17t43-17Zm120-160q17-17 17-43t-17-43q-17-17-43-17t-43 17q-17 17-17 43t17 43q17 17 43 17t43-17Zm200 0q17-17 17-43t-17-43q-17-17-43-17t-43 17q-17 17-17 43t17 43q17 17 43 17t43-17Zm120 160q17-17 17-43t-17-43q-17-17-43-17t-43 17q-17 17-17 43t17 43q17 17 43 17t43-17ZM480-160q9 0 14.5-5t5.5-13q0-14-15-33t-15-57q0-42 29-67t71-25h70q66 0 113-38.5T800-518q0-121-92.5-201.5T488-800q-136 0-232 93t-96 227q0 133 93.5 226.5T480-160Z")
    }

    val PanToolAlt: ImageVector by lazy {
        materialSymbol("pan_tool_alt", "M398-120q-27 0-51.5-11.5T305-164L46-483l26-25q19-19 45-22t47 12l116 81v-403q0-17 11.5-28.5T320-880q17 0 28.5 11.5T360-840v557l-111-78 118 146q6 7 14 11t17 4h282q33 0 56.5-23.5T760-280v-280q0-17 11.5-28.5T800-600q17 0 28.5 11.5T840-560v280q0 66-47 113t-113 47H398Zm122-240Zm-80-80v-240q0-17 11.5-28.5T480-720q17 0 28.5 11.5T520-680v240h-80Zm160 0v-200q0-17 11.5-28.5T640-680q17 0 28.5 11.5T680-640v200h-80Z")
    }

    val PhotoFilter: ImageVector by lazy {
        materialSymbol("photo_filter", "M200-120q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h360v80H200v560h560v-360h80v360q0 33-23.5 56.5T760-120H200Zm280-200-50-110-110-50 110-50 50-110 50 110 110 50-110 50-50 110Zm200-240-38-82-82-38 82-38 38-82 38 82 82 38-82 38-38 82Z")
    }

    val PhotoLibrary: ImageVector by lazy {
        materialSymbol("photo_library", "M360-400h400L622-580l-92 120-62-80-108 140Zm-40 160q-33 0-56.5-23.5T240-320v-480q0-33 23.5-56.5T320-880h480q33 0 56.5 23.5T880-800v480q0 33-23.5 56.5T800-240H320Zm0-80h480v-480H320v480ZM160-80q-33 0-56.5-23.5T80-160v-560h80v560h560v80H160Zm160-720v480-480Z")
    }

    val PictureAsPdf: ImageVector by lazy {
        materialSymbol("picture_as_pdf", "M360-460h40v-80h40q17 0 28.5-11.5T480-580v-40q0-17-11.5-28.5T440-660h-80v200Zm40-120v-40h40v40h-40Zm120 120h80q17 0 28.5-11.5T640-500v-120q0-17-11.5-28.5T600-660h-80v200Zm40-40v-120h40v120h-40Zm120 40h40v-80h40v-40h-40v-40h40v-40h-80v200ZM320-240q-33 0-56.5-23.5T240-320v-480q0-33 23.5-56.5T320-880h480q33 0 56.5 23.5T880-800v480q0 33-23.5 56.5T800-240H320Zm0-80h480v-480H320v480ZM160-80q-33 0-56.5-23.5T80-160v-560h80v560h560v80H160Zm160-720v480-480Z")
    }

    val RadioButtonUnchecked: ImageVector by lazy {
        materialSymbol("radio_button_unchecked", "M480-80q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 156T763-197q-54 54-127 85.5T480-80Zm0-80q134 0 227-93t93-227q0-134-93-227t-227-93q-134 0-227 93t-93 227q0 134 93 227t227 93Z")
    }

    val Redo: ImageVector by lazy {
        materialSymbol("redo", "M396-200q-97 0-166.5-63T160-420q0-94 69.5-157T396-640h252L544-744l56-56 200 200-200 200-56-56 104-104H396q-63 0-109.5 40T240-420q0 60 46.5 100T396-280h284v80H396Z", autoMirror = true)
    }

    val Refresh: ImageVector by lazy {
        materialSymbol("refresh", "M480-160q-134 0-227-93t-93-227q0-134 93-227t227-93q69 0 132 28.5T720-690v-110h80v280H520v-80h168q-32-56-87.5-88T480-720q-100 0-170 70t-70 170q0 100 70 170t170 70q77 0 139-44t87-116h84q-28 106-114 173t-196 67Z")
    }

    val Remove: ImageVector by lazy {
        materialSymbol("remove", "M200-440v-80h560v80H200Z")
    }

    val RotateLeft: ImageVector by lazy {
        materialSymbol("rotate_left", "M440-80q-50-5-96-24.5T256-156l56-58q29 21 61.5 34t66.5 18v82Zm80 0v-82q104-15 172-93.5T760-438q0-117-81.5-198.5T480-718h-8l64 64-56 56-160-160 160-160 56 58-62 62h6q75 0 140.5 28.5t114 77q48.5 48.5 77 114T840-438q0 137-91 238.5T520-80ZM198-214q-32-42-51.5-88T122-398h82q5 34 18 66.5t34 61.5l-58 56Zm-76-264q6-51 25-98t51-86l58 56q-21 29-34 61.5T204-478h-82Z", autoMirror = true)
    }

    val RotateRight: ImageVector by lazy {
        materialSymbol("rotate_right", "M522-80v-82q34-5 66.5-18t61.5-34l56 58q-42 32-88 51.5T522-80Zm-80 0Q304-98 213-199.5T122-438q0-75 28.5-140.5t77-114q48.5-48.5 114-77T482-798h6l-62-62 56-58 160 160-160 160-56-56 64-64h-8q-117 0-198.5 81.5T202-438q0 104 68 182.5T442-162v82Zm322-134-58-56q21-29 34-61.5t18-66.5h82q-5 50-24.5 96T764-214Zm76-264h-82q-5-34-18-66.5T706-606l58-56q32 39 51 86t25 98Z", autoMirror = true)
    }

    val Security: ImageVector by lazy {
        materialSymbol("security", "M480-80q-139-35-229.5-159.5T160-516v-244l320-120 320 120v244q0 152-90.5 276.5T480-80Zm0-84q97-30 162-118.5T718-480H480v-315l-240 90v207q0 7 2 18h238v316Z")
    }

    val SelectAll: ImageVector by lazy {
        materialSymbol("select_all", "M280-280v-400h400v400H280Zm80-80h240v-240H360v240ZM200-200v80q-33 0-56.5-23.5T120-200h80Zm-80-80v-80h80v80h-80Zm0-160v-80h80v80h-80Zm0-160v-80h80v80h-80Zm80-160h-80q0-33 23.5-56.5T200-840v80Zm80 640v-80h80v80h-80Zm0-640v-80h80v80h-80Zm160 640v-80h80v80h-80Zm0-640v-80h80v80h-80Zm160 640v-80h80v80h-80Zm0-640v-80h80v80h-80Zm160 640v-80h80q0 33-23.5 56.5T760-120Zm0-160v-80h80v80h-80Zm0-160v-80h80v80h-80Zm0-160v-80h80v80h-80Zm0-160v-80q33 0 56.5 23.5T840-760h-80Z")
    }

    val Share: ImageVector by lazy {
        materialSymbol("share", "M680-80q-50 0-85-35t-35-85q0-6 3-28L282-392q-16 15-37 23.5t-45 8.5q-50 0-85-35t-35-85q0-50 35-85t85-35q24 0 45 8.5t37 23.5l281-164q-2-7-2.5-13.5T560-760q0-50 35-85t85-35q50 0 85 35t35 85q0 50-35 85t-85 35q-24 0-45-8.5T598-672L317-508q2 7 2.5 13.5t.5 14.5q0 8-.5 14.5T317-452l281 164q16-15 37-23.5t45-8.5q50 0 85 35t35 85q0 50-35 85t-85 35Zm0-80q17 0 28.5-11.5T720-200q0-17-11.5-28.5T680-240q-17 0-28.5 11.5T640-200q0 17 11.5 28.5T680-160ZM200-440q17 0 28.5-11.5T240-480q0-17-11.5-28.5T200-520q-17 0-28.5 11.5T160-480q0 17 11.5 28.5T200-440Zm508.5-291.5Q720-743 720-760t-11.5-28.5Q697-800 680-800t-28.5 11.5Q640-777 640-760t11.5 28.5Q663-720 680-720t28.5-11.5ZM680-200ZM200-480Zm480-280Z")
    }

    val Star: ImageVector by lazy {
        materialSymbol("star", "m354-287 126-76 126 77-33-144 111-96-146-13-58-136-58 135-146 13 111 97-33 143ZM233-120l65-281L80-590l288-25 112-265 112 265 288 25-218 189 65 281-247-149-247 149Zm247-350Z")
    }

    val StarFilled: ImageVector by lazy {
        materialSymbol("star_filled", "m233-120 65-281L80-590l288-25 112-265 112 265 288 25-218 189 65 281-247-149-247 149Z")
    }

    val StickyNote2: ImageVector by lazy {
        materialSymbol("sticky_note_2", "M200-200h360v-200h200v-360H200v560Zm0 80q-33 0-56.5-23.5T120-200v-560q0-33 23.5-56.5T200-840h560q33 0 56.5 23.5T840-760v400L600-120H200Zm80-280v-80h200v80H280Zm0-160v-80h400v80H280Zm-80 360v-560 560Z", autoMirror = true)
    }

    val Straighten: ImageVector by lazy {
        materialSymbol("straighten", "M160-240q-33 0-56.5-23.5T80-320v-320q0-33 23.5-56.5T160-720h640q33 0 56.5 23.5T880-640v320q0 33-23.5 56.5T800-240H160Zm0-80h640v-320H680v160h-80v-160h-80v160h-80v-160h-80v160h-80v-160H160v320Zm120-160h80-80Zm160 0h80-80Zm160 0h80-80Zm-120 0Z")
    }

    val SwapHoriz: ImageVector by lazy {
        materialSymbol("swap_horiz", "M280-160 80-360l200-200 56 57-103 103h287v80H233l103 103-56 57Zm400-240-56-57 103-103H440v-80h287L624-743l56-57 200 200-200 200Z")
    }

    val TextFields: ImageVector by lazy {
        materialSymbol("text_fields", "M280-160v-520H80v-120h520v120H400v520H280Zm360 0v-320H520v-120h360v120H760v320H640Z")
    }

    val TouchApp: ImageVector by lazy {
        materialSymbol("touch_app", "M419-80q-28 0-52.5-12T325-126L107-403l19-20q20-21 48-25t52 11l74 45v-328q0-17 11.5-28.5T340-760q17 0 29 11.5t12 28.5v472l-97-60 104 133q6 7 14 11t17 4h221q33 0 56.5-23.5T720-240v-160q0-17-11.5-28.5T680-440H461v-80h219q50 0 85 35t35 85v160q0 66-47 113T640-80H419ZM167-620q-13-22-20-47.5t-7-52.5q0-83 58.5-141.5T340-920q83 0 141.5 58.5T540-720q0 27-7 52.5T513-620l-69-40q8-14 12-28.5t4-31.5q0-50-35-85t-85-35q-50 0-85 35t-35 85q0 17 4 31.5t12 28.5l-69 40Zm335 280Z")
    }

    val TrendingFlat: ImageVector by lazy {
        materialSymbol("trending_flat", "m700-300-57-56 84-84H120v-80h607l-83-84 57-56 179 180-180 180Z", autoMirror = true)
    }

    val Tune: ImageVector by lazy {
        materialSymbol("tune", "M440-120v-240h80v80h320v80H520v80h-80Zm-320-80v-80h240v80H120Zm160-160v-80H120v-80h160v-80h80v240h-80Zm160-80v-80h400v80H440Zm160-160v-240h80v80h160v80H680v80h-80Zm-480-80v-80h400v80H120Z")
    }

    val Undo: ImageVector by lazy {
        materialSymbol("undo", "M280-200v-80h284q63 0 109.5-40T720-420q0-60-46.5-100T564-560H312l104 104-56 56-200-200 200-200 56 56-104 104h252q97 0 166.5 63T800-420q0 94-69.5 157T564-200H280Z", autoMirror = true)
    }

    val VerifiedUser: ImageVector by lazy {
        materialSymbol("verified_user", "m438-338 226-226-57-57-169 169-84-84-57 57 141 141Zm42 258q-139-35-229.5-159.5T160-516v-244l320-120 320 120v244q0 152-90.5 276.5T480-80Zm0-84q104-33 172-132t68-220v-189l-240-90-240 90v189q0 121 68 220t172 132Zm0-316Z")
    }

    val Visibility: ImageVector by lazy {
        materialSymbol("visibility", "M607.5-372.5Q660-425 660-500t-52.5-127.5Q555-680 480-680t-127.5 52.5Q300-575 300-500t52.5 127.5Q405-320 480-320t127.5-52.5Zm-204-51Q372-455 372-500t31.5-76.5Q435-608 480-608t76.5 31.5Q588-545 588-500t-31.5 76.5Q525-392 480-392t-76.5-31.5ZM214-281.5Q94-363 40-500q54-137 174-218.5T480-800q146 0 266 81.5T920-500q-54 137-174 218.5T480-200q-146 0-266-81.5ZM480-500Zm207.5 160.5Q782-399 832-500q-50-101-144.5-160.5T480-720q-113 0-207.5 59.5T128-500q50 101 144.5 160.5T480-280q113 0 207.5-59.5Z")
    }

    val VisibilityOff: ImageVector by lazy {
        materialSymbol("visibility_off", "m644-428-58-58q9-47-27-88t-93-32l-58-58q17-8 34.5-12t37.5-4q75 0 127.5 52.5T660-500q0 20-4 37.5T644-428Zm128 126-58-56q38-29 67.5-63.5T832-500q-50-101-143.5-160.5T480-720q-29 0-57 4t-55 12l-62-62q41-17 84-25.5t90-8.5q151 0 269 83.5T920-500q-23 59-60.5 109.5T772-302Zm20 246L624-222q-35 11-70.5 16.5T480-200q-151 0-269-83.5T40-500q21-53 53-98.5t73-81.5L56-792l56-56 736 736-56 56ZM222-624q-29 26-53 57t-41 67q50 101 143.5 160.5T480-280q20 0 39-2.5t39-5.5l-36-38q-11 3-21 4.5t-21 1.5q-75 0-127.5-52.5T300-500q0-11 1.5-21t4.5-21l-84-82Zm319 93Zm-151 75Z")
    }

    val Warning: ImageVector by lazy {
        materialSymbol("warning", "m40-120 440-760 440 760H40Zm138-80h604L480-720 178-200Zm330.5-51.5Q520-263 520-280t-11.5-28.5Q497-320 480-320t-28.5 11.5Q440-297 440-280t11.5 28.5Q463-240 480-240t28.5-11.5ZM440-360h80v-200h-80v200Zm40-100Z")
    }

    val Pause: ImageVector by lazy {
        materialSymbol("pause", "M520-200v-560h240v560H520Zm-320 0v-560h240v560H200Zm400-80h80v-400h-80v400Zm-320 0h80v-400h-80v400Zm0-400v400-400Zm320 0v400-400Z")
    }

    val PlayArrow: ImageVector by lazy {
        materialSymbol("play_arrow", "M320-200v-560l440 280-440 280Zm80-280Zm0 134 210-134-210-134v268Z")
    }

    val SkipNext: ImageVector by lazy {
        materialSymbol("skip_next", "M660-240v-480h80v480h-80Zm-440 0v-480l360 240-360 240Zm80-240Zm0 90 136-90-136-90v180Z")
    }

    val SkipPrevious: ImageVector by lazy {
        materialSymbol("skip_previous", "M220-240v-480h80v480h-80Zm520 0L380-480l360-240v480Zm-80-240Zm0 90v-180l-136 90 136 90Z")
    }

    val VolumeUp: ImageVector by lazy {
        materialSymbol("volume_up", "M560-131v-82q90-26 145-100t55-168q0-94-55-168T560-749v-82q124 28 202 125.5T840-481q0 127-78 224.5T560-131ZM120-360v-240h160l200-200v640L280-360H120Zm440 40v-322q47 22 73.5 66t26.5 96q0 51-26.5 94.5T560-320ZM400-606l-86 86H200v80h114l86 86v-252ZM300-480Z")
    }
}
