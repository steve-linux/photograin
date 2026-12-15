// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.roundToInt

/** Width of the fade that hints at more content past an edge of a horizontal row. */
val ScrollFadeWidth: Dp = 32.dp

/**
 * Fades the content out towards an edge whenever the row can still scroll that way, so that
 * a row of tabs or chips that does not fit on screen reads as "there is more this way".
 *
 * [hiddenStart] and [hiddenEnd] return how many pixels of content are hidden past the start
 * and the end of the row: the fade grows with them up to [width], so it eases in as the row
 * leaves an edge and disappears when the edge is reached. Read in the draw phase only.
 *
 * Masks the content itself (not a coloured overlay), so it works on any background.
 */
fun Modifier.horizontalFadingEdges(
    hiddenStart: () -> Float,
    hiddenEnd: () -> Float,
    width: Dp = ScrollFadeWidth,
): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val fadePx = width.toPx()
        if (fadePx <= 0f || size.width <= 0f) return@drawWithContent
        val rtl = layoutDirection == LayoutDirection.Rtl
        val start = hiddenStart().coerceIn(0f, fadePx).coerceAtMost(size.width / 2f)
        val end = hiddenEnd().coerceIn(0f, fadePx).coerceAtMost(size.width / 2f)
        val left = if (rtl) end else start
        val right = if (rtl) start else end
        if (left > 0.5f) {
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Transparent,
                    1f to Color.Black,
                    startX = 0f,
                    endX = left,
                ),
                topLeft = Offset.Zero,
                size = size.copy(width = left),
                blendMode = BlendMode.DstIn,
            )
        }
        if (right > 0.5f) {
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Black,
                    1f to Color.Transparent,
                    startX = size.width - right,
                    endX = size.width,
                ),
                topLeft = Offset(size.width - right, 0f),
                size = size.copy(width = right),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/** [horizontalFadingEdges] driven by a [ScrollState]: the fade follows the scroll position. */
fun Modifier.horizontalFadingEdges(state: ScrollState, width: Dp = ScrollFadeWidth): Modifier =
    horizontalFadingEdges(
        hiddenStart = { state.value.toFloat() },
        hiddenEnd = { (state.maxValue - state.value).toFloat() },
        width = width,
    )

/** [horizontalFadingEdges] for a lazy row (or any [ScrollableState]): full fade while it can scroll. */
fun Modifier.horizontalFadingEdges(state: ScrollableState, width: Dp = ScrollFadeWidth): Modifier =
    horizontalFadingEdges(
        hiddenStart = { if (state.canScrollBackward) Float.MAX_VALUE else 0f },
        hiddenEnd = { if (state.canScrollForward) Float.MAX_VALUE else 0f },
        width = width,
    )

/**
 * Drop-in replacement for `horizontalScroll(state)` that also fades the edges with hidden
 * content. Use it in place of `horizontalScroll` on every row of tabs or chips that can overflow.
 */
fun Modifier.horizontalScrollWithHint(state: ScrollState, width: Dp = ScrollFadeWidth): Modifier =
    horizontalFadingEdges(state, width).horizontalScroll(state)

/** Same as [horizontalScrollWithHint] for a [LazyListState], for use on a `LazyRow` modifier. */
fun Modifier.lazyRowScrollHint(state: LazyListState, width: Dp = ScrollFadeWidth): Modifier =
    horizontalFadingEdges(state, width)

/**
 * Width for items of a scrolling row such that, when they do not all fit, the last visible one
 * is cut roughly in half: a clear sign that the row goes on. When they all fit they share the
 * width equally, so nothing is cut and nothing scrolls.
 *
 * [available] is the width of the row, [preferred] the width an item would ideally have,
 * [count] how many items there are.
 */
fun peekItemWidth(available: Dp, preferred: Dp, count: Int): Dp {
    if (count <= 0 || available <= 0.dp || available == Dp.Infinity) return preferred
    if (preferred * count <= available) return available / count
    // n whole items plus half of the next: pick n so the width stays closest to preferred.
    val whole = max(1, (available / preferred - 0.5f).roundToInt())
    return available / (whole + 0.5f)
}

/**
 * A horizontally scrolling row of equal-width items (tabs) that hints at the hidden ones: the
 * items are sized with [peekItemWidth] so the last visible one is cut in half, and the edges
 * fade while there is more to scroll. [content] receives the width each item should take.
 */
@Composable
fun PeekingTabRow(
    count: Int,
    modifier: Modifier = Modifier,
    rowModifier: Modifier = Modifier,
    preferredItemWidth: Dp = 112.dp,
    state: ScrollState = rememberScrollState(),
    /** false lays the items out without scrolling (and without hints), e.g. for weighted items. */
    scrollEnabled: Boolean = true,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    content: @Composable RowScope.(itemWidth: Dp) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val itemWidth = peekItemWidth(maxWidth, preferredItemWidth, count)
        Row(
            Modifier.fillMaxWidth()
                .then(if (scrollEnabled) Modifier.horizontalScrollWithHint(state) else Modifier)
                .then(rowModifier),
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = verticalAlignment,
        ) { content(itemWidth) }
    }
}

/**
 * A `LazyRow` whose edges fade while more items are hidden that way (see [horizontalFadingEdges]).
 * Same parameters as the `LazyRow` it wraps; use it for every horizontal strip that can overflow.
 */
@Composable
fun HintedLazyRow(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    content: LazyListScope.() -> Unit,
) {
    LazyRow(
        modifier = modifier.lazyRowScrollHint(state),
        state = state,
        contentPadding = contentPadding,
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = verticalAlignment,
        content = content,
    )
}
