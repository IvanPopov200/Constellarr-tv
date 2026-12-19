package app.constellarr.tv.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TvFocusTest {

    @Test
    fun heroButtonAtTopDoesNotScrollDown() {
        val result = computeTopPinnedScrollDistance(
            offset = 520f,
            size = 88f,
            containerSize = 1080f,
            viewportHeight = 1080,
            beforeContentPadding = 0,
            firstItemOffset = 0,
            pinnedItemBounds = listOf(0 to 672),
            fallback = { 196f },
        )
        assertEquals(0f, result, 0.001f)
    }

    @Test
    fun returningToHeroScrollsAllTheWayBackToTop() {
        val result = computeTopPinnedScrollDistance(
            offset = 240f,
            size = 88f,
            containerSize = 1080f,
            viewportHeight = 1080,
            beforeContentPadding = 0,
            firstItemOffset = -280,
            pinnedItemBounds = listOf(-280 to 672),
            fallback = { -84f },
        )
        assertEquals(-280f, result, 0.001f)
    }

    @Test
    fun nonPinnedRowBelowHeroUsesPlatformPivotFallback() {
        val result = computeTopPinnedScrollDistance(
            offset = 720f,
            size = 228f,
            containerSize = 1080f,
            viewportHeight = 1080,
            beforeContentPadding = 0,
            firstItemOffset = 0,
            pinnedItemBounds = listOf(0 to 672),
            fallback = { 396f },
        )
        assertEquals(396f, result, 0.001f)
    }

    @Test
    fun nestedHorizontalRowUsesFallbackWhenContainerSizeDoesNotMatchViewportHeight() {
        val result = computeTopPinnedScrollDistance(
            offset = 320f,
            size = 308f,
            containerSize = 1776f,
            viewportHeight = 1080,
            beforeContentPadding = 0,
            firstItemOffset = 0,
            pinnedItemBounds = listOf(0 to 672),
            fallback = { -212f },
        )
        assertEquals(-212f, result, 0.001f)
    }

    @Test
    fun topPinnedTabsWithBeforeContentPaddingStayAtZero() {
        val result = computeTopPinnedScrollDistance(
            offset = 434f,
            size = 76f,
            containerSize = 1080f,
            viewportHeight = 1080,
            beforeContentPadding = 54,
            firstItemOffset = 0,
            pinnedItemBounds = listOf(380 to 76),
            fallback = { 110f },
        )
        assertEquals(0f, result, 0.001f)
    }
}
