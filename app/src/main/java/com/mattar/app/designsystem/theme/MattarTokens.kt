package com.mattar.app.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared corner and spacing tokens for segmented grouped cards
 * (Settings, Tools, Create, and Global Search).
 */
object MattarSegmentedGroupDefaults {
    val OuterCorner: Dp = 24.dp
    val InnerCorner: Dp = 6.dp
    val Gap: Dp = 2.dp
}

/** Position of an item inside a segmented grouped card stack. */
enum class SegmentedGroupPosition {
    Single,
    Top,
    Middle,
    Bottom,
}

/** Computes the [SegmentedGroupPosition] for an item at [index] in a group of [count] items. */
fun segmentedGroupPosition(index: Int, count: Int): SegmentedGroupPosition = when {
    count <= 1 -> SegmentedGroupPosition.Single
    index <= 0 -> SegmentedGroupPosition.Top
    index >= count - 1 -> SegmentedGroupPosition.Bottom
    else -> SegmentedGroupPosition.Middle
}

/** Returns the shared rounded corner geometry for a segmented group item at [position]. */
fun segmentedGroupItemShape(
    position: SegmentedGroupPosition,
    outer: Dp = MattarSegmentedGroupDefaults.OuterCorner,
    inner: Dp = MattarSegmentedGroupDefaults.InnerCorner,
): RoundedCornerShape = when (position) {
    SegmentedGroupPosition.Single -> RoundedCornerShape(outer)
    SegmentedGroupPosition.Top -> RoundedCornerShape(
        topStart = outer,
        topEnd = outer,
        bottomStart = inner,
        bottomEnd = inner,
    )
    SegmentedGroupPosition.Middle -> RoundedCornerShape(inner)
    SegmentedGroupPosition.Bottom -> RoundedCornerShape(
        topStart = inner,
        topEnd = inner,
        bottomStart = outer,
        bottomEnd = outer,
    )
}

/** Returns the shared rounded corner geometry for item [index] of [count] in a segmented group. */
fun segmentedGroupItemShape(
    index: Int,
    count: Int,
    outer: Dp = MattarSegmentedGroupDefaults.OuterCorner,
    inner: Dp = MattarSegmentedGroupDefaults.InnerCorner,
): RoundedCornerShape = segmentedGroupItemShape(
    position = segmentedGroupPosition(index = index, count = count),
    outer = outer,
    inner = inner,
)

/** Named ARGB color swatch token shared across viewer and editor annotation tools. */
@Immutable
data class MattarColorSwatch(
    val argb: Int,
    val label: String,
)

/**
 * Unified annotation, markup, and text color swatch palettes shared across Draw, Shapes,
 * Highlighter, Sign, Sticky Notes, and Text formatting overlays.
 */
object MattarEditorSwatches {
    val Ink: Int = 0xFF1A1A1E.toInt()
    val White: Int = 0xFFFFFFFF.toInt()
    val Blue: Int = 0xFF1D4ED8.toInt()
    val Red: Int = 0xFFDC2626.toInt()
    val Green: Int = 0xFF15803D.toInt()
    val Purple: Int = 0xFF7C3AED.toInt()
    val Orange: Int = 0xFFEA580C.toInt()

    /** Primary ink/pen/shape swatch palette. */
    val penPalette: List<MattarColorSwatch> = listOf(
        MattarColorSwatch(Ink, "Black"),
        MattarColorSwatch(Blue, "Blue"),
        MattarColorSwatch(Red, "Red"),
        MattarColorSwatch(Green, "Green"),
        MattarColorSwatch(Purple, "Purple"),
        MattarColorSwatch(Orange, "Orange"),
    )

    /** Text foreground swatch palette. */
    val textPalette: List<MattarColorSwatch> = listOf(
        MattarColorSwatch(Ink, "Ink"),
        MattarColorSwatch(Blue, "Blue"),
        MattarColorSwatch(Red, "Red"),
        MattarColorSwatch(Green, "Green"),
        MattarColorSwatch(Purple, "Purple"),
    )

    /** Signature ink swatch palette. */
    val signaturePalette: List<MattarColorSwatch> = listOf(
        MattarColorSwatch(Ink, "Black"),
        MattarColorSwatch(Blue, "Blue"),
        MattarColorSwatch(Red, "Red"),
        MattarColorSwatch(Green, "Green"),
    )

    /** Pastel highlighter and text-markup swatch palette. */
    val highlighterPalette: List<MattarColorSwatch> = listOf(
        MattarColorSwatch(0xFFFFEB3B.toInt(), "Yellow"),
        MattarColorSwatch(0xFF69F0AE.toInt(), "Mint"),
        MattarColorSwatch(0xFF40C4FF.toInt(), "Sky"),
        MattarColorSwatch(0xFFFF80AB.toInt(), "Pink"),
        MattarColorSwatch(0xFFFFAB40.toInt(), "Orange"),
        MattarColorSwatch(0xFFEA80FC.toInt(), "Lavender"),
    )

    /** Soft text background highlight swatches (`null` represents no highlight fill). */
    val textHighlightFillPalette: List<Pair<Int?, String>> = listOf(
        null to "None",
        0xFFFFF59D.toInt() to "Yellow",
        0xFFB9F6CA.toInt() to "Mint",
        0xFFB3E5FC.toInt() to "Sky",
        0xFFF8BBD0.toInt() to "Pink",
        0xFFE1BEE7.toInt() to "Lavender",
    )

    /** Sticky note swatch palette. */
    val stickyNotePalette: List<MattarColorSwatch> = listOf(
        MattarColorSwatch(0xFFFBBF24.toInt(), "Amber"),
        MattarColorSwatch(0xFF67B7F7.toInt(), "Sky Blue"),
        MattarColorSwatch(0xFF34D399.toInt(), "Emerald"),
        MattarColorSwatch(0xFFFB7185.toInt(), "Rose"),
        MattarColorSwatch(0xFFFFB95D.toInt(), "Ochre"),
    )
}
