package com.example.ui.components

/**
 * Safe visible window for a candle series that may still be loading.
 * Empty input returns an empty window; non-empty input never creates an
 * invalid coerceIn range and always keeps indices within the list.
 */
internal data class CandleWindow(
    val visibleCount: Int,
    val maxOffset: Int,
    val startIndex: Int,
    val endIndex: Int
)

internal fun calculateCandleWindow(
    candleCount: Int,
    requestedVisible: Int,
    requestedOffset: Int
): CandleWindow {
    if (candleCount <= 0) return CandleWindow(0, 0, 0, 0)

    val maxVisible = minOf(90, candleCount)
    val minVisible = minOf(18, maxVisible)
    val visible = requestedVisible.coerceIn(minVisible, maxVisible)
    val maxOffset = (candleCount - visible).coerceAtLeast(0)
    val offset = requestedOffset.coerceIn(0, maxOffset)
    val end = candleCount - offset
    val start = (end - visible).coerceAtLeast(0)

    return CandleWindow(visible, maxOffset, start, end)
}
