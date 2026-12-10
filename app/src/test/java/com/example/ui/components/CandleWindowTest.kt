package com.example.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class CandleWindowTest {
    @Test fun emptyInputReturnsEmptyWindow() {
        assertEquals(CandleWindow(0, 0, 0, 0), calculateCandleWindow(0, 42, 0))
    }

    @Test fun oneCandleDoesNotCreateInvalidRange() {
        assertEquals(CandleWindow(1, 0, 0, 1), calculateCandleWindow(1, 42, 0))
    }

    @Test fun fewerThanMinimumUsesAvailableCount() {
        val result = calculateCandleWindow(17, 42, 100)
        assertEquals(CandleWindow(17, 0, 0, 17), result)
    }

    @Test fun normalSeriesClampsVisibleAndOffset() {
        assertEquals(CandleWindow(42, 58, 0, 42), calculateCandleWindow(100, 42, 100))
    }

    @Test fun largeSeriesCapsVisibleAtNinety() {
        assertEquals(CandleWindow(90, 10, 0, 90), calculateCandleWindow(100, 120, 100))
    }
}
