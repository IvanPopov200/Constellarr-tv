package app.constellarr.tv.core.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

private val LocalPlatformBringIntoViewSpec = staticCompositionLocalOf<BringIntoViewSpec?> { null }

/**
 * Computes the vertical scroll adjustment for a TV LazyColumn whose topmost section (such as a
 * hero banner or page header + tab bar) should remain fully visible at offset 0 whenever focus
 * lands inside one of [pinnedTopKeys], rather than letting Android TV's default 30% pivot
 * specification scroll the top of the hero or page title off screen.
 */
internal fun computeTopPinnedScrollDistance(
    offset: Float,
    size: Float,
    containerSize: Float,
    viewportHeight: Int,
    beforeContentPadding: Int,
    firstItemOffset: Int?,
    pinnedItemBounds: List<Pair<Int, Int>>,
    fallback: () -> Float,
): Float {
    if (viewportHeight > 0 && abs(containerSize - viewportHeight.toFloat()) > 2f) {
        return fallback()
    }
    val topOffset = firstItemOffset ?: return fallback()
    val childStart = offset
    val childEnd = offset + size
    val inPinnedItem = pinnedItemBounds.any { (itemOffset, itemSize) ->
        val itemStart = (itemOffset + beforeContentPadding).toFloat()
        val itemEnd = itemStart + itemSize.toFloat()
        childStart >= itemStart - 2f && childEnd <= itemEnd + 2f
    }
    if (!inPinnedItem) {
        return fallback()
    }
    // Only pin to the top if the top of the list through the focused child fits in the viewport.
    val distanceFromListTop = childEnd - (topOffset + beforeContentPadding).toFloat()
    if (distanceFromListTop > containerSize) {
        return fallback()
    }
    return topOffset.toFloat()
}

@Composable
fun ProvideTvVerticalBringIntoViewSpec(
    listState: LazyListState,
    pinnedTopKeys: Set<Any>,
    content: @Composable () -> Unit,
) {
    val currentSpec = LocalBringIntoViewSpec.current
    val platformSpec = LocalPlatformBringIntoViewSpec.current ?: currentSpec
    val verticalSpec = remember(listState, pinnedTopKeys, platformSpec) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(
                offset: Float,
                size: Float,
                containerSize: Float,
            ): Float {
                val layoutInfo = listState.layoutInfo
                val visible = layoutInfo.visibleItemsInfo
                val firstItemOffset = visible.firstOrNull { it.index == 0 }?.offset
                val pinnedBounds = if (pinnedTopKeys.isEmpty()) {
                    emptyList()
                } else {
                    visible
                        .filter { it.key in pinnedTopKeys }
                        .map { it.offset to it.size }
                }
                return computeTopPinnedScrollDistance(
                    offset = offset,
                    size = size,
                    containerSize = containerSize,
                    viewportHeight = layoutInfo.viewportSize.height,
                    beforeContentPadding = layoutInfo.beforeContentPadding,
                    firstItemOffset = firstItemOffset,
                    pinnedItemBounds = pinnedBounds,
                    fallback = {
                        platformSpec.calculateScrollDistance(offset, size, containerSize)
                    },
                )
            }
        }
    }

    CompositionLocalProvider(
        LocalPlatformBringIntoViewSpec provides platformSpec,
        LocalBringIntoViewSpec provides verticalSpec,
        content = content,
    )
}

/**
 * Pins the focused row of a vertical list at a fixed position: the focused child's top always
 * lands [pivot] below the top of the list, so the rows move and the focus line stays put.
 * Nested rows keep the platform horizontal behaviour.
 */
@Composable
fun ProvideTvRowPivotBringIntoViewSpec(
    pivot: Dp,
    content: @Composable () -> Unit,
) {
    val currentSpec = LocalBringIntoViewSpec.current
    val platformSpec = LocalPlatformBringIntoViewSpec.current ?: currentSpec
    val density = LocalDensity.current
    val pivotPx = with(density) { pivot.toPx() }
    val verticalSpec = remember(pivotPx) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
                offset - pivotPx
        }
    }
    CompositionLocalProvider(
        LocalPlatformBringIntoViewSpec provides platformSpec,
        LocalBringIntoViewSpec provides verticalSpec,
        content = content,
    )
}

/**
 * Horizontal [LazyRow] built for 10-foot D-pad navigation:
 * - On first entry (vertically or from the rail), focus lands on the first item (index 0).
 * - Whenever focus moves within the row, that item index is remembered so returning to the row
 *   restores focus to the exact item previously selected—even if the row was recycled off-screen.
 * - Restores the unmodified platform [BringIntoViewSpec] so nested vertical top-pinning never
 *   interferes with horizontal row scrolling.
 */
@Composable
fun TvFocusLazyRow(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    content: LazyListScope.() -> Unit,
) {
    var lastFocusedIndex by rememberSaveable { mutableIntStateOf(0) }
    val entryFocusRequester = remember { FocusRequester() }
    var attachedTargetIndex by remember { mutableIntStateOf(-1) }
    var totalCount by remember { mutableIntStateOf(0) }
    val platformSpec = LocalPlatformBringIntoViewSpec.current ?: LocalBringIntoViewSpec.current

    val effectiveTarget = if (totalCount > 0) {
        lastFocusedIndex.coerceIn(0, totalCount - 1)
    } else {
        0
    }
    val fallbackRequester = if (attachedTargetIndex == effectiveTarget && attachedTargetIndex >= 0) {
        entryFocusRequester
    } else {
        FocusRequester.Default
    }

    CompositionLocalProvider(LocalBringIntoViewSpec provides platformSpec) {
        LazyRow(
            state = state,
            contentPadding = contentPadding,
            horizontalArrangement = horizontalArrangement,
            verticalAlignment = verticalAlignment,
            modifier = modifier
                .focusRestorer(fallback = fallbackRequester)
                .focusGroup(),
        ) {
            val wrapped = TvFocusLazyListScope(
                delegate = this,
                targetIndexProvider = {
                    val count = totalCount
                    if (count > 0) lastFocusedIndex.coerceIn(0, count - 1) else 0
                },
                entryFocusRequester = entryFocusRequester,
                onItemFocused = { index -> lastFocusedIndex = index },
                onTargetAttached = { index -> attachedTargetIndex = index },
                onTargetDetached = { index ->
                    if (attachedTargetIndex == index) {
                        attachedTargetIndex = -1
                    }
                },
            )
            wrapped.content()
            totalCount = wrapped.itemCount
        }
    }
}

private class TvFocusLazyListScope(
    private val delegate: LazyListScope,
    private val targetIndexProvider: () -> Int,
    private val entryFocusRequester: FocusRequester,
    private val onItemFocused: (Int) -> Unit,
    private val onTargetAttached: (Int) -> Unit,
    private val onTargetDetached: (Int) -> Unit,
) : LazyListScope {
    private var nextFlatIndex = 0
    val itemCount: Int get() = nextFlatIndex

    override fun item(
        key: Any?,
        contentType: Any?,
        content: @Composable LazyItemScope.() -> Unit,
    ) {
        val flatIndex = nextFlatIndex++
        val scope = this
        delegate.item(key = key, contentType = contentType) {
            TvFocusRowItemWrapper(
                flatIndex = flatIndex,
                targetIndex = scope.targetIndexProvider(),
                entryFocusRequester = scope.entryFocusRequester,
                onItemFocused = scope.onItemFocused,
                onTargetAttached = scope.onTargetAttached,
                onTargetDetached = scope.onTargetDetached,
            ) {
                content()
            }
        }
    }

    override fun items(
        count: Int,
        key: ((index: Int) -> Any)?,
        contentType: (index: Int) -> Any?,
        itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
    ) {
        val baseFlatIndex = nextFlatIndex
        nextFlatIndex += count
        val scope = this
        delegate.items(count = count, key = key, contentType = contentType) { localIndex ->
            val flatIndex = baseFlatIndex + localIndex
            TvFocusRowItemWrapper(
                flatIndex = flatIndex,
                targetIndex = scope.targetIndexProvider(),
                entryFocusRequester = scope.entryFocusRequester,
                onItemFocused = scope.onItemFocused,
                onTargetAttached = scope.onTargetAttached,
                onTargetDetached = scope.onTargetDetached,
            ) {
                itemContent(localIndex)
            }
        }
    }

    @Deprecated("Use the non deprecated overload", level = DeprecationLevel.HIDDEN)
    override fun item(key: Any?, content: @Composable LazyItemScope.() -> Unit) {
        item(key = key, contentType = null, content = content)
    }

    @Deprecated("Use the non deprecated overload", level = DeprecationLevel.HIDDEN)
    override fun items(
        count: Int,
        key: ((index: Int) -> Any)?,
        itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
    ) {
        items(count = count, key = key, contentType = { null }, itemContent = itemContent)
    }

    override fun stickyHeader(
        key: Any?,
        contentType: Any?,
        content: @Composable LazyItemScope.(Int) -> Unit,
    ) {
        val flatIndex = nextFlatIndex++
        val scope = this
        delegate.stickyHeader(key = key, contentType = contentType) { headerIndex ->
            TvFocusRowItemWrapper(
                flatIndex = flatIndex,
                targetIndex = scope.targetIndexProvider(),
                entryFocusRequester = scope.entryFocusRequester,
                onItemFocused = scope.onItemFocused,
                onTargetAttached = scope.onTargetAttached,
                onTargetDetached = scope.onTargetDetached,
            ) {
                content(headerIndex)
            }
        }
    }
}

@Composable
private fun TvFocusRowItemWrapper(
    flatIndex: Int,
    targetIndex: Int,
    entryFocusRequester: FocusRequester,
    onItemFocused: (Int) -> Unit,
    onTargetAttached: (Int) -> Unit,
    onTargetDetached: (Int) -> Unit,
    content: @Composable () -> Unit,
) {
    val isTarget = flatIndex == targetIndex
    if (isTarget) {
        DisposableEffect(entryFocusRequester, flatIndex) {
            onTargetAttached(flatIndex)
            onDispose { onTargetDetached(flatIndex) }
        }
    }
    Box(
        modifier = Modifier
            .onFocusChanged { state ->
                if (state.hasFocus) {
                    onItemFocused(flatIndex)
                }
            }
            .then(
                if (isTarget) {
                    Modifier.focusRequester(entryFocusRequester)
                } else {
                    Modifier
                },
            ),
    ) {
        content()
    }
}

/**
 * Non-lazy horizontal [Row] with first-item initial entry and per-row focus memory.
 * Attach [firstItemFocusRequester] to the first focusable child in [content].
 */
@Composable
fun TvFocusRow(
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    content: @Composable RowScope.(firstItemFocusRequester: FocusRequester) -> Unit,
) {
    val firstFocusRequester = remember { FocusRequester() }
    Row(
        modifier = modifier
            .focusRestorer(fallback = firstFocusRequester)
            .focusGroup(),
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = verticalAlignment,
    ) {
        content(firstFocusRequester)
    }
}
