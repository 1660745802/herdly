package dev.herdwatch.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import kotlin.math.ceil
import dev.herdwatch.domain.CellStyle
import dev.herdwatch.domain.GridRow
import dev.herdwatch.domain.GridRun
import dev.herdwatch.domain.GridSelection
import dev.herdwatch.domain.TerminalGrid
import dev.herdwatch.term.VtSnapshot
import dev.herdwatch.term.VtLine
import dev.herdwatch.ui.design.DsMono
import dev.herdwatch.ui.theme.TerminalTokens

/**
 * Draws a pane's rows as a terminal grid instead of as a column of Text.
 *
 * Why a canvas at all: a Compose `Text` lays a row out with the *text* engine, which has no notion
 * that column 80 is column 80 — a wide glyph, a combining mark, or a font whose wide advance is not
 * exactly twice its ASCII advance shifts every column after it. On a phone that shows up exactly
 * where it hurts: an `ls -l` stops lining up, a box stops closing, and a long build line is clipped
 * with no way to reach the rest. Drawing from [dev.herdwatch.domain.TerminalGrid] cell positions
 * means the geometry the reader sees is the geometry that was measured, at any font size, and a
 * horizontal pan reveals the whole row.
 *
 * Painting rules that matter:
 * - The cell advance is measured once from a long run of glyphs. A single-glyph measurement rounds
 *   to whole pixels, and that error compounds over the 200 columns of a build log.
 * - Text is positioned by the font's baseline, and every row's baseline comes from the same
 *   measurement, so descenders never overlap the row below.
 * - Only rows intersecting the viewport are drawn: a 12 000-line history costs the same as a
 *   screenful.
 * - A run is clipped to the viewport before it is measured. Laying out a 4 000-character minified
 *   line to throw most of it away is the difference between a smooth pan and a stutter.
 */
@Composable
internal fun TerminalCanvas(
    text: String,
    /** Rows the caller already parsed off the main thread; when set [text] is not parsed here. */
    preParsedRows: List<GridRow>? = null,
    tokens: TerminalTokens,
    /** Live VT snapshot; when present it is the sole source of styled terminal rows. */
    snapshot: VtSnapshot? = null,
    fontSize: Float,
    modifier: Modifier = Modifier,
    /** Vertical position in rows: whole rows plus a fraction, so a drag moves without snapping. */
    scrollRows: Float = 0f,
    /**
     * A vertical drag asks for a new row position; the page owns the value.
     *
     * A terminal is scrolled more than anything else in this app, and a canvas has no scrollable
     * container to attach one to: the grid paints the rows the page hands it, so the page is the
     * only one that can move them. Without this the grid was a picture of a terminal — readable
     * while the tail happened to be the part you wanted, and immovable otherwise.
     */
    onScrollRows: ((Float) -> Unit)? = null,
    /** True while the reader is following the tail; drawn as a hairline so the state is visible. */
    following: Boolean = true,
    onScanner: (GlyphScanner) -> Unit = {},
    /**
     * Whether the grid takes the whole height it is given.
     *
     * True for a live stream, whose content is the bottom of a screen that keeps being repainted
     * and must line up with the pane it mirrors. False for a re-laid-out reading, which is a
     * transcript: a transcript shorter than the page starts at the top of it, the way it would in
     * any terminal — filling the page pressed the last lines against the composer and left a wall
     * of black above them.
     */
    fill: Boolean = true,
    onMaxScrollRows: (Float) -> Unit = {},
    onTap: ((col: Int, row: Int) -> Unit)? = null,
    onDoubleTap: (() -> Unit)? = null,
    /**
     * Called when the amount of content hidden to the left or right of the viewport changes, so
     * the page can show where it is. A pan gesture nobody can see is a pan gesture nobody finds.
     */
    onHorizontalOverflow: (left: Int, right: Int, visible: Int) -> Unit = { _, _, _ -> },
    /** Visible row indices (0 = top of the viewport) whose text is cut off on that side. */
    onRowsCut: (left: List<Int>, right: List<Int>, rowsOnScreen: Int) -> Unit = { _, _, _ -> },
    /**
     * The widest grid this pane is allowed to lay out, in columns; 0 means "however wide the host's
     * rows are". A host pads every row out to the pane's width, and a 190-column pane whose agent
     * only ever drew 60 columns should not make the reader pan 130 empty cells to find the end of a
     * sentence.
     */
    columnsCap: Int = 0,
    /**
     * Re-lay prose rows to the columns this phone shows, instead of asking the reader to pan.
     *
     * The pane's rows are as wide as the host's terminal, which on a phone is several screens.
     * Wrapping the prose is what makes the page readable at a glance; figures (rules, boxes,
     * tables) keep their own width, because folding them destroys the alignment that made them a
     * figure in the first place.
     */
    /**
     * Open on the rightmost columns instead of the leftmost.
     *
     * Only for a pane laid out at its own width, where the reader is looking for the end of a line
     * and a left-aligned first paint would hide it. A re-flowed page has nothing off the right edge:
     * its lines were wrapped to the viewport, so landing there shows the wrong half of every line
     * and the first thing a reader saw was text that started mid-word.
     */
    scrollToEnd: Boolean = false,
    /** Bumped by the page to jump the horizontal viewport to column zero. */
    horizontalReset: Int = 0,
    /** Bumped by the page to jump the horizontal viewport to the right edge. */
    horizontalEnd: Int = 0,
    /**
     * Wrap each prose line to the phone's width instead of laying it out at the host's column count.
     *
     * This is the difference between showing a person the text and showing them a window onto
     * somebody else's terminal. A pane is 100–230 columns because the host's terminal is wide; a
     * phone is about 40. Shrinking the type until 230 columns fit lands at six points, where the
     * rows overlap — so the only honest options are panning or wrapping, and a reader wants to read.
     *
     * Rows the pane drew as a figure (`framed`: rules, boxes, tables, diffs) keep their own width:
     * a table folded at the screen edge is worse than a table you scroll, because the columns stop
     * lining up with their headings.
     */
    wrapProse: Boolean = false,
    /**
     * Empty rows kept below the oldest visible line, so the newest line is never flush against
     * whatever the page floats at the bottom of this canvas.
     *
     * This is padding on the content, not on the viewport: reserving the space outside the canvas
     * shrinks the height the row count is derived from, and the page then loses a whole row off the
     * top — a fix that hides the bottom edge by eating the top one. Adding rows here costs nothing
     * when the content already overflows, and keeps the last line whole when it does not.
     */
    bottomGapRows: Int = 0,
    /**
     * The highlighted range, in absolute (row, column) cells, or null when nothing is selected.
     *
     * A selectable terminal has to be told what is selected, not asked to remember it: the pane is
     * re-read every few seconds and the rows under a selection can be replaced wholesale, so the
     * owner of the selection is also the only one that can republish it.
     */
    selection: GridSelection? = null,
    /**
     * A long press inside the grid, in absolute cell coordinates. The page uses it to start a
     * selection at the glyph the reader actually put their finger on.
     */
    onLongPress: ((col: Int, row: Int) -> Unit)? = null,
    /**
     * A selection drag, in absolute cell coordinates. Called continuously while the finger moves so
     * the range follows it, which is what makes a phone selection feel like one.
     */
    onSelectDrag: ((col: Int, row: Int) -> Unit)? = null,
    /**
     * Text represented by [selection] in the grid that is actually being drawn.
     *
     * This intentionally lives at the renderer boundary: when prose reflow is enabled, displayed row
     * numbers no longer match the raw `pane.read` rows. Extracting from the raw snapshot would copy
     * different text from what the reader highlighted on screen.
     */
    onSelectionText: (String) -> Unit = {},
    /** Case-insensitive search query to highlight inline across rendered rows. */
    searchQuery: String = "",
    /** Currently focused rendered row index for [searchQuery], highlighted more strongly. */
    activeSearchRow: Int = -1,
) {
    val density = LocalDensity.current
    var lastRows by remember { mutableStateOf(emptyList<GridRow>()) }
    val measurer = rememberTextMeasurer(cacheSize = 512)
    val requestedMetrics = remember(fontSize, measurer, density) {
        GridMetrics.measure(fontSize, measurer, density)
    }
    // Parsing 12 000 rows is milliseconds of work, but it used to run inside the frame that carried
    // the new snapshot: every three seconds the grid was cleared, re-parsed and painted, and the
    // page blinked. The parse is now derived frame-delayed (a frame of latency nobody can see) and
    // the previous grid stays on screen until the next one exists, so a poll never shows a gap.
    val fallbackParsed = remember { mutableStateOf(emptyList<GridRow>()) }
    LaunchedEffect(text, preParsedRows) {
        if (preParsedRows == null) {
            fallbackParsed.value = withContext(Dispatchers.Default) { TerminalGrid.parse(text) }
        }
    }
    val parsed = preParsedRows ?: fallbackParsed.value
    val liveRows = remember(snapshot) { snapshot?.lines?.map(::gridRowFromVt).orEmpty() }
    // A blank snapshot keeps the previous grid: `pane.read` legitimately returns nothing while a
    // full-screen program repaints, and replacing the screen with nothing is exactly the blink.
    // Once raw VT is available, it wins even when its current screen is blank: blank is a valid
    // terminal state (clear screen), not permission to resurrect a stale rendered snapshot.
    // The live VT snapshot is the current screen, not the host's scrollback. After a history
    // read `pane.read` can hold hundreds of older rows that the live screen never carries; letting
    // the 22-row live snapshot win hid that history and left the page with nothing to scroll.
    // Prefer the live screen only when it is at least as tall as the rendered history; otherwise
    // the rendered text is the better picture of the pane.
    val rawRows = if (snapshot != null && liveRows.size >= parsed.size) liveRows else parsed.ifEmpty { lastRows }
    // Remembered, not assigned during composition: a write to state while composing is a recomposition
    // loop the lint rule is right to reject.
    LaunchedEffect(rawRows) { if (rawRows.isNotEmpty()) lastRows = rawRows }

    BoxWithConstraints(
        // Height is asked for with `fillMaxHeight` rather than `fillMaxSize` when [fill] is on, and
        // `wrapContentHeight` when it is off. Making the canvas itself only as tall as its own rows
        // is not enough — the box it lives in is `weight(1f)`, so a short transcript sat at the
        // BOTTOM of a full-height well with a wall of black above it. A terminal draws its first
        // line at the top edge; this is what makes a three-line pane look like one.
        modifier.then(
            if (fill) Modifier.fillMaxSize()
            else Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top),
        ).padding(horizontal = 6.dp),
    ) {
        val viewportWidthPx = with(density) { maxWidth.toPx() }
        val viewportHeightPx = with(density) { maxHeight.toPx() }
        val hScroll = rememberScrollState()
        // A raw terminal keeps the host's column layout; shrinking the type is what makes that
        // layout fit a phone instead of cutting it into horizontal slices. When prose wrapping is
        // enabled, keep the user's chosen font size so wide rules/tables never crush body text to
        // 7sp.
        val fittedFontSize = remember(fontSize, columnsCap, wrapProse, viewportWidthPx, requestedMetrics) {
            if (wrapProse || columnsCap <= 0 || viewportWidthPx <= 0f) {
                fontSize
            } else {
                val target = columnsCap.coerceAtLeast(1).toFloat()
                val cellForTarget = viewportWidthPx / target
                val scale = cellForTarget / requestedMetrics.cellWidth.coerceAtLeast(1f)
                (fontSize * scale).coerceIn(minOf(fontSize, 7f), fontSize)
            }
        }
        val metrics = remember(fittedFontSize, measurer, density) {
            GridMetrics.measure(fittedFontSize, measurer, density)
        }
        val columnsOnScreen = (viewportWidthPx / metrics.cellWidth).toInt().coerceAtLeast(20)
        val rowsOnScreen = (viewportHeightPx / metrics.rowHeight).toInt().coerceAtLeast(1)
        // Wrap prose to what the phone shows. Figures keep their own width; the grid then scrolls
        // sideways for them alone, which is the one case where panning says the truth — a table is
        // laid out in columns and must not be folded.
        val rows = remember(rawRows, columnsOnScreen, wrapProse) {
            // `columnsOnScreen` is already the count of half-width cells the phone can show: the
            // viewport width divided by one cell. Halving it again (an earlier attempt, meant to
            // stop a CJK banner splitting) folded every line at half the width the phone has, so a
            // 47-cell shell prompt became two rows and `AGENT_os_perf_test.md` became `…test.m` +
            // `d`. `reflow` already measures each character in cells, so it needs cells, not a
            // character estimate.
            if (wrapProse) TerminalGrid.reflow(rawRows, columnsOnScreen.coerceAtLeast(12)) else rawRows
        }
        LaunchedEffect(selection, rows) {
            onSelectionText(selection?.text(rows).orEmpty())
        }
        val widest = remember(rows) { rows.maxOfOrNull { it.cells } ?: 0 }
        // The most this content can scroll to, in rows. The page owns the scroll position, so it
        // needs the ceiling to know when "following the tail" has been reached; derived here because
        // only the renderer knows the measured row height.
        val maxScrollRows = (rows.size + bottomGapRows - rowsOnScreen).coerceAtLeast(0).toFloat()
        LaunchedEffect(maxScrollRows) { onMaxScrollRows(maxScrollRows) }
        // Announced before the scanner below: the page follows the tail by asking the scanner how
        // many rows exist, and on the frame the content first arrives that scanner had not been
        // reported yet — so the follow was computed against a null scanner, fell back to the old
        // ceiling, and left the newest row cut in half at the bottom of the screen. One nullable
        // fact reported a frame late is a whole row of output lost.
        LaunchedEffect(rows, columnsOnScreen, rowsOnScreen, metrics) {
            onScanner(GlyphScanner(rows, metrics, columnsOnScreen, rowsOnScreen))
        }
        // A cap below what the viewport already shows would force a horizontal scroll to see the
        // right edge of the screen, so the viewport is always the floor.
        // A cap never widens the grid beyond the content, and never narrows it below one phone
        // screen: the cap exists to drop the host's padding, not to add columns nobody drew.
        val capped = if (columnsCap > 0) minOf(columnsCap, widest) else widest
        val columns = maxOf(capped, columnsOnScreen)

        val gridWidth = with(density) { (metrics.cellWidth * columns).toDp() }

        // The real content is 111 columns wide and a portrait phone shows about 40 of them, so most
        // of every row lives off-screen. Report the hidden counts whenever they change; the page
        // turns them into an edge cue, because a grid that silently runs off the side reads as a
        // grid that was cut.
        //
        // Opening on the right edge is what a phone reader wants — the end of a line is where the
        // answer is — but it is done through the scroll state, not by asking to be scrolled to a
        // value that depends on that same state: `maxValue` is only known after a layout pass, and
        // reading it in the first one produced zero. Width in pixels minus viewport in pixels is the
        // honest figure, and it is right on the frame the content first exists.
        var landedRight by remember { mutableStateOf(false) }
        LaunchedEffect(scrollToEnd) { landedRight = false }
        LaunchedEffect(scrollToEnd, columns, columnsOnScreen) {
            // The left edge is the default and needs no effect: a page that wants to open at column
            // zero simply leaves the scroll state alone. What used to go wrong is the reverse — the
            // effect ran once for an agent page and `landedRight` then stayed true for the life of
            // the canvas, so turning the switch afterwards left the reader stuck on the right edge.
            if (!scrollToEnd || landedRight) return@LaunchedEffect
            if (columns <= columnsOnScreen) return@LaunchedEffect
            val target = metrics.cellWidth * columns - viewportWidthPx
            if (target > 0f) {
                landedRight = true
                hScroll.scrollTo(target.toInt())
            }
        }
        // The other direction of the same switch: a page that asks for column zero and is parked
        // somewhere else gets moved back, once, rather than being left where the previous mode put it.
        LaunchedEffect(scrollToEnd, columnsOnScreen) {
            if (scrollToEnd || columnsOnScreen <= 0) return@LaunchedEffect
            if (hScroll.value > 0) hScroll.scrollTo(0)
        }
        LaunchedEffect(horizontalReset) {
            if (horizontalReset > 0) hScroll.scrollTo(0)
        }
        LaunchedEffect(horizontalEnd) {
            if (horizontalEnd > 0) hScroll.scrollTo(hScroll.maxValue)
        }
        val firstVisibleColumn = (hScroll.value / metrics.cellWidth).toInt().coerceAtLeast(0)
        val leftHidden = firstVisibleColumn.coerceAtMost(columns)
        val rightHidden = (columns - leftHidden - columnsOnScreen).coerceAtLeast(0)
        // Which rows are actually cut off, not just whether any are. The page used to draw one cue
        // pinned to the middle of the screen, so it pointed at whichever row happened to be at the
        // halfway mark — often a blank one — instead of at the rows whose text continues. The
        // scan is over the visible rows only, so its cost is bounded by the viewport.
        val topRow = scrollRows.toInt()
        // A row is cut on the left when its first span starts before the visible window; spans are
        // in reading order, so the first one is the leftmost thing drawn. On the right, `cells` is
        // the row's full width, which is the last column any span reaches. Both are computed from
        // the scroll POSITION, floor included: using only the whole-row index left the row that is
        // half scrolled off the top still counted as visible, and it is the one whose cue landed in
        // the wrong place.
        val rowsCutLeft = remember(rows, firstVisibleColumn, topRow, rowsOnScreen) {
            val visible = rows.drop(topRow).take(rowsOnScreen)
            visible.indices.filter { i -> (visible[i].runs.firstOrNull()?.col ?: Int.MAX_VALUE) < firstVisibleColumn }
        }
        val rowsCutRight = remember(rows, firstVisibleColumn, topRow, rowsOnScreen, columnsOnScreen) {
            val end = firstVisibleColumn + columnsOnScreen
            val visible = rows.drop(topRow).take(rowsOnScreen)
            visible.indices.filter { i -> visible[i].cells > end }
        }
        LaunchedEffect(leftHidden, rightHidden, columnsOnScreen, columns) {
            onHorizontalOverflow(leftHidden, rightHidden, minOf(columnsOnScreen, columns))
        }
        LaunchedEffect(rowsCutLeft, rowsCutRight) {
            onRowsCut(rowsCutLeft, rowsCutRight, rowsOnScreen)
        }

        val scanner = remember(rows, metrics, columnsOnScreen, rowsOnScreen) {
            GlyphScanner(rows, metrics, columnsOnScreen, rowsOnScreen)
        }

        // Two detectors, in this order: the vertical drag swallows a drag before the tap detector
        // can turn the end of a scroll into a tap, which used to type into the pane whenever the
        // reader stopped a flick over the grid. A drag moves by the finger's own distance in rows,
        // so the content tracks the thumb instead of jumping a row per event.
        //
        // The detector key is only the metrics: the callbacks, row position and ceiling change on
        // every recomposition, and keying on them restarted the detector mid-gesture. The values
        // are read through updated state instead, so a drag survives the recomposition it causes.
        val currentScrollRows by rememberUpdatedState(scrollRows)
        val currentMaxScrollRows by rememberUpdatedState(maxScrollRows)
        val currentOnScrollRows by rememberUpdatedState(onScrollRows)
        val currentOnTap by rememberUpdatedState(onTap)
        val currentOnDoubleTap by rememberUpdatedState(onDoubleTap)
        val currentOnLongPress by rememberUpdatedState(onLongPress)
        val currentOnSelectDrag by rememberUpdatedState(onSelectDrag)
        val dragModifier = if (onScrollRows != null) {
            Modifier.pointerInput(metrics) {
                val rowPx = metrics.rowHeight
                val decay = splineBasedDecay<Float>(this)
                coroutineScope {
                    var fling: Job? = null
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        fling?.cancel()
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        // The finger's own distance, one row per row of height: the previous
                        // `* 20f` multiplier made the content run away from the thumb.
                        var pos = currentScrollRows
                        var dragged = false
                        val slop = awaitVerticalTouchSlopOrCancellation(down.id) { change, over ->
                            change.consume()
                            pos = (pos - over / rowPx).coerceIn(0f, currentMaxScrollRows)
                            currentOnScrollRows?.invoke(pos)
                            dragged = true
                        }
                        if (slop != null && dragged) {
                            tracker.addPosition(slop.uptimeMillis, slop.position)
                            val finished = verticalDrag(slop.id) { change ->
                                change.consume()
                                tracker.addPosition(change.uptimeMillis, change.position)
                                pos = (pos - change.positionChange().y / rowPx).coerceIn(0f, currentMaxScrollRows)
                                currentOnScrollRows?.invoke(pos)
                            }
                            if (finished) {
                                val v = -tracker.calculateVelocity().y
                                if (kotlin.math.abs(v) > 200f) {
                                    fling = launch {
                                        var last = 0f
                                        AnimationState(initialValue = 0f, initialVelocity = v).animateDecay(decay) {
                                            val delta = (value - last) / rowPx
                                            last = value
                                            pos = (pos + delta).coerceIn(0f, currentMaxScrollRows)
                                            currentOnScrollRows?.invoke(pos)
                                            if (pos <= 0f || pos >= currentMaxScrollRows) cancelAnimation()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Modifier
        }
        val tapModifier = if (onTap != null || onDoubleTap != null) {
            Modifier.pointerInput(metrics) {
                detectTapGestures(
                    onTap = { offset ->
                        val col = ((offset.x + hScroll.value) / metrics.cellWidth).toInt()
                        val row = (offset.y / metrics.rowHeight + currentScrollRows).toInt()
                        currentOnTap?.invoke(col.coerceAtLeast(0), row.coerceAtLeast(0))
                    },
                    onDoubleTap = { currentOnDoubleTap?.invoke() },
                )
            }
        } else {
            Modifier
        }
        // A long press starts a selection and keeps the finger: every move after it extends the
        // range instead of scrolling, which is the one gesture in a terminal that must not also
        // pan the screen. `detectDragGesturesAfterLongPress` is exactly that shape, so it is tried
        // before the scroll detector and only exists when the page allows selecting.
        val selectModifier = if (onLongPress != null) {
            Modifier.pointerInput(metrics) {
                fun cellAt(offset: Offset): Pair<Int, Int> {
                    val col = ((offset.x + hScroll.value) / metrics.cellWidth).toInt()
                    val row = (offset.y / metrics.rowHeight + currentScrollRows).toInt()
                    return col.coerceAtLeast(0) to row.coerceAtLeast(0)
                }
                detectDragGesturesAfterLongPress(
                    onDragStart = { offset -> cellAt(offset).let { (c, r) -> currentOnLongPress?.invoke(c, r) } },
                    onDrag = { change, _ -> change.consume(); cellAt(change.position).let { (c, r) -> currentOnSelectDrag?.invoke(c, r) } },
                )
            }
        } else {
            Modifier
        }
        val gestureModifier = selectModifier.then(dragModifier).then(tapModifier)

        // The gestures wrap the scroller, not the other way round. A scrollable container consumes
        // vertical drags as soon as it is an ancestor of the pointer, so a drag detector placed
        // inside it never saw a finger move up or down at all.
        //
        // The background is painted for the whole viewport, not just the grid. The grid is as wide
        // as its longest row, so a pane whose output is narrower than the screen left the page's
        // own surface showing through at both edges — two vertical bands of a different black,
        // reading as a frame the content does not fill. A terminal is a rectangle of one colour.
        Box(
            Modifier
                .fillMaxSize()
                .background(tokens.background)
                .then(gestureModifier)
                .horizontalScroll(hScroll),
        ) {
            Canvas(Modifier.width(gridWidth).fillMaxSize()) {
                drawGrid(
                    rows = rows,
                    tokens = tokens,
                    metrics = metrics,
                    measurer = measurer,
                    scrollRows = scrollRows,
                    following = following,
                    viewportHeight = viewportHeightPx,
                    rowsOnScreen = rowsOnScreen,
                    selection = selection,
                    bottomGapRows = bottomGapRows,
                    searchQuery = searchQuery,
                    activeSearchRow = activeSearchRow,
                )
            }
        }
    }
}

/**
 * The measured cell: width, row height and the baseline offset inside a row.
 *
 * Shared by the painter and the hit-tester. Two measurements of the same font would put a tap on a
 * different cell than the glyph the reader aimed at.
 */
internal data class GridMetrics(
    val cellWidth: Float,
    val rowHeight: Float,
    val baseline: Float,
    /** The size the grid was measured at; the painter must draw with this exact size. */
    val fontSize: Float,
) {
    companion object {
        private const val PROBE = "MMMMMMMMMMWWWWWWWWWWiiiiiiiiiiiiiiii"

        fun measure(fontSize: Float, measurer: TextMeasurer, density: Density): GridMetrics {
            val sp = fontSize.sp
            val style = TextStyle(fontFamily = DsMono, fontSize = sp)
            val layout = measurer.measure(PROBE, style)
            val cellWidth = (layout.size.width.toFloat() / PROBE.length).coerceAtLeast(1f)
            val lineHeightPx = with(density) { sp.toPx() } * ROW_HEIGHT_RATIO
            // Baseline one ascender below the row top: the font's ascent is what puts glyph tops on
            // the row line, and `1.3 x size` is the same leading the SSH page's text style uses.
            val baseline = lineHeightPx * BASELINE_RATIO
            return GridMetrics(
                cellWidth = cellWidth,
                rowHeight = lineHeightPx,
                baseline = baseline,
                fontSize = fontSize,
            )
        }

        /** Leading: the SSH page draws at `size x 1.3`, and a grid that disagrees reads as cramped. */
        const val ROW_HEIGHT_RATIO = 1.3f

        /** Where the baseline sits inside the row, as a fraction of its height. */
        const val BASELINE_RATIO = 0.78f
    }
}

/**
 * Turns rows back into text the way the reader sees them.
 *
 * "Copy what is on screen" must not be a second, differently-wrapped rendering of the same rows:
 * the copy would then disagree with the paint, which is the failure this whole renderer exists to
 * remove. So it reads from the same [GridRow] the painter draws and cuts at the same column.
 */
internal class GlyphScanner(
    private val rows: List<GridRow>,
    private val metrics: GridMetrics,
    val columnsOnScreen: Int,
    /** How many rows the viewport holds; the page needs it to reveal a row at the top. */
    val rowsOnScreen: Int = 0,
) {

    /** One row's height in pixels, so a row index can become a scroll position. */
    fun rowHeightPx(): Int = metrics.rowHeight.toInt().coerceAtLeast(1)
    fun visibleText(fromRow: Int, count: Int): String {
        if (rows.isEmpty() || count <= 0) return ""
        val start = fromRow.coerceIn(0, rows.lastIndex)
        val end = (start + count).coerceAtMost(rows.size)
        return rows.subList(start, end).joinToString("\n") { clipped(it) }
    }

    /**
     * The last row with something on it, or null for an all-blank screen.
     *
     * The page uses this to know what "the bottom" means. `pane.read` returns the whole viewport,
     * and a pane whose content does not fill it ends in padding rows: scrolling to the end of the
     * list put the reader under every line instead of on the last one, and on the agent pages it
     * also parked the newest output in the bottom third with empty space beneath it.
     *
     * Background colour alone does not count as content. The CLIs draw full-width panels behind
     * their own layout, so "has a background" is true of rows that read as blank to a person.
     */
    /** How many rows the read returned; the page treats the end of them as the pane's bottom. */
    val rowCount: Int get() = rows.size

    /** Indices of rendered rows matching [query] (case-insensitive), aligned with the drawn grid. */
    fun matchingRows(query: String): List<Int> {
        if (query.isBlank() || rows.isEmpty()) return emptyList()
        val hits = ArrayList<Int>()
        for (i in rows.indices) {
            if (rowPlainText(rows[i]).contains(query, ignoreCase = true)) hits += i
        }
        return hits
    }

    private fun clipped(row: GridRow): String {
        val sb = StringBuilder()
        for (run in row.runs) {
            if (run.col >= columnsOnScreen) break
            // A wide glyph straddling the edge is dropped whole: half a character pastes as
            // mojibake, which reads to the recipient as corruption rather than a crop.
            if (run.col + run.cells > columnsOnScreen) break
            sb.append(run.text)
        }
        return sb.toString().trimEnd()
    }
}

internal fun gridRowFromVt(line: VtLine): GridRow {
    var col = 0
    val runs = ArrayList<GridRun>(line.runs.size)
    for (run in line.runs) {
        val cells = run.text.codePoints().toArray().sumOf { dev.herdwatch.term.VtScreen.charWidth(it) }
        if (cells > 0 && run.text.isNotEmpty()) {
            runs += GridRun(
                col = col,
                cells = cells,
                text = run.text,
                style = CellStyle(
                    fg = run.fg,
                    bg = run.bg,
                    bold = run.bold,
                    dim = run.dim,
                    italic = run.italic,
                    underline = run.underline,
                    inverse = run.inverse,
                ),
            )
        }
        col += cells
    }
    return GridRow(cells = col, runs = runs, framed = false)
}

private fun DrawScope.drawGrid(
    rows: List<GridRow>,
    tokens: TerminalTokens,
    metrics: GridMetrics,
    measurer: TextMeasurer,
    scrollRows: Float,
    following: Boolean,
    viewportHeight: Float,
    rowsOnScreen: Int,
    selection: GridSelection? = null,
    bottomGapRows: Int = 0,
    searchQuery: String = "",
    activeSearchRow: Int = -1,
) {
    val rowHeight = metrics.rowHeight
    val firstRow = scrollRows.toInt().coerceAtLeast(0)
    // A pane whose content is shorter than the viewport starts at its own first line, the way a
    // terminal does, instead of hanging the text off the bottom edge and leaving the top of the
    // frame blank. `shortContent` used to be SUBTRACTED from the offset, which pushed a short
    // pane's rows down by the unused height — a one-line shell prompt landed at the bottom of the
    // viewport under a full screen of black, the exact opposite of what this was for. The rows
    // are drawn from the top and the page's own background takes the rest.
    val offsetPx = (scrollRows - firstRow) * rowHeight
    val visible = rowsOnScreen + 1

    for (i in 0 until visible) {
        val abs = firstRow + i
        val row = rows.getOrNull(abs) ?: break
        val top = i * rowHeight - offsetPx
        val baseline = top + metrics.baseline
        drawRowBackgrounds(row, tokens, metrics, top)
        if (searchQuery.isNotBlank()) {
            val hits = rowMatchCells(row, searchQuery)
            if (hits.isNotEmpty()) {
                val active = abs == activeSearchRow
                val tint = if (active) tokens.accent.copy(alpha = 0.48f) else tokens.accent.copy(alpha = 0.22f)
                for (range in hits) {
                    val span = (range.last - range.first + 1).coerceAtLeast(1)
                    drawRect(
                        color = tint,
                        topLeft = Offset(range.first * metrics.cellWidth, top),
                        size = Size(span * metrics.cellWidth, rowHeight),
                    )
                }
            }
        }
        drawRowText(row, tokens, metrics, measurer, baseline, top)
        if (selection != null) {
            // The highlight is drawn after the glyphs so it reads as a mark ON the text rather than
            // the pane's own background colour, which a run's SGR can very well be.
            for ((from, to) in selection.cellsOn(abs)) {
                drawRect(
                    color = tokens.accent.copy(alpha = 0.30f),
                    topLeft = Offset(from * metrics.cellWidth, top),
                    size = Size((to - from) * metrics.cellWidth, rowHeight),
                )
            }
        }
    }

    if (!following && rows.isNotEmpty()) {
        // A hairline at the top while the reader is away from the tail: the page can then keep
        // receiving output without moving the screen, and still says so.
        drawRect(
            color = tokens.muted,
            topLeft = Offset.Zero,
            size = Size(size.width, 2f),
        )
    }
}

private fun DrawScope.drawRowBackgrounds(
    row: GridRow,
    tokens: TerminalTokens,
    metrics: GridMetrics,
    top: Float,
) {
    for (run in row.runs) {
        val colour = run.paint(tokens).background ?: continue
        drawRect(
            color = colour,
            topLeft = Offset(run.col * metrics.cellWidth, top),
            size = Size(run.cells * metrics.cellWidth, metrics.rowHeight),
        )
    }
}

private fun DrawScope.drawRowText(
    row: GridRow,
    tokens: TerminalTokens,
    metrics: GridMetrics,
    measurer: TextMeasurer,
    baseline: Float,
    rowTop: Float,
) {
    // Each run is anchored to the column the grid says it starts at, never to a running pen:
    // background and selection are painted at `run.col * cellWidth`, and a pen that drifts by a
    // wide glyph or a fallback font's advance left the text permanently ahead of its own
    // highlight. Anchor here, clip to the run's own cells, and the geometry is shared by both.
    for (run in row.runs) {
        if (run.text.isEmpty()) continue
        val paint = run.paint(tokens)
        val layout = measurer.measure(
            text = run.text,
            style = TextStyle(
                fontFamily = DsMono,
                fontSize = metrics.fontSize.sp,
                fontWeight = if (paint.bold) FontWeight.Bold else FontWeight.Normal,
                fontStyle = if (paint.italic) FontStyle.Italic else FontStyle.Normal,
                textDecoration = if (paint.underline) TextDecoration.Underline else null,
            ),
            maxLines = 1,
            softWrap = false,
        )
        val startX = run.col * metrics.cellWidth
        val cellsWidth = run.cells * metrics.cellWidth
        val topLeft = Offset(startX, baseline - layout.firstBaseline)
        if (layout.size.width > cellsWidth + 0.5f) {
            // A fallback glyph wider than the cell table claimed must not bleed into the next
            // run: trim it at this run's own boundary instead of shifting every later run.
            clipRect(
                left = startX,
                top = rowTop - metrics.rowHeight,
                right = startX + cellsWidth,
                bottom = rowTop + metrics.rowHeight * 2f,
            ) {
                drawText(textLayoutResult = layout, color = paint.ink, topLeft = topLeft)
            }
        } else {
            drawText(textLayoutResult = layout, color = paint.ink, topLeft = topLeft)
        }
    }
}

/** A run's resolved look: the colours SGR asked for, after inverse and the legibility floor. */
private class ResolvedRun(
    val ink: Color,
    val background: Color?,
    val bold: Boolean,
    val italic: Boolean,
    val underline: Boolean,
)

/** Joins a rendered row's runs preserving column gaps with spaces so search indices align to cells. */
private fun rowPlainText(row: GridRow): String {
    if (row.runs.isEmpty()) return ""
    val sb = StringBuilder()
    var col = 0
    for (run in row.runs) {
        while (col < run.col) {
            sb.append(' ')
            col++
        }
        sb.append(run.text)
        col = run.col + run.cells
    }
    return sb.toString()
}

/** Maps every case-insensitive occurrence of [query] in [row] to its exact inclusive cell range. */
internal fun rowMatchCells(row: GridRow, query: String): List<IntRange> {
    if (query.isBlank() || row.runs.isEmpty()) return emptyList()
    val sb = StringBuilder()
    val charCols = ArrayList<Int>()
    val charWidths = ArrayList<Int>()
    var col = 0
    for (run in row.runs) {
        while (col < run.col) {
            sb.append(' ')
            charCols += col
            charWidths += 1
            col++
        }
        var runCol = run.col
        var idx = 0
        while (idx < run.text.length) {
            val cp = run.text.codePointAt(idx)
            val count = Character.charCount(cp)
            val width = dev.herdwatch.term.VtScreen.charWidth(cp)
            for (k in 0 until count) {
                sb.append(run.text[idx + k])
                charCols += runCol
                charWidths += if (k == 0) width else 0
            }
            runCol += width
            idx += count
        }
        col = maxOf(col, run.col + run.cells)
    }
    val plain = sb.toString()
    val ranges = ArrayList<IntRange>()
    var start = 0
    while (start <= plain.length - query.length) {
        val hit = plain.indexOf(query, start, ignoreCase = true)
        if (hit < 0) break
        val endIdx = (hit + query.length - 1).coerceAtMost(charCols.lastIndex)
        val fromCol = charCols[hit]
        val toCol = (charCols[endIdx] + charWidths[endIdx] - 1).coerceAtLeast(fromCol)
        ranges += fromCol..toCol
        start = hit + query.length
    }
    return ranges
}

/**
 * Resolves one run against the terminal's own colours.
 *
 * Reuses [xtermColor] and [ensureContrast] from the live renderer rather than a second palette: two
 * maps for the same escape sequence would drift, and the pane page would show a different red than
 * the SSH page for the same program.
 */
private fun dev.herdwatch.domain.GridRun.paint(tokens: TerminalTokens): ResolvedRun {
    val style: CellStyle = style
    val fgColour = style.fg?.let { xtermColor(it, tokens.text) } ?: tokens.text
    val bgColour = style.bg?.let { xtermColor(it, tokens.background) }
    val ink0 = if (style.inverse) (bgColour ?: tokens.background) else fgColour
    val bg0 = if (style.inverse) fgColour else bgColour
    val trueColour = (style.fg?.let { it and 0x01000000 != 0 } == true) ||
        (style.bg?.let { it and 0x01000000 != 0 } == true)
    // Truecolor is the program's exact RGB choice: leave it alone. Indexed colours still get the
    // minimum-contrast floor because the host palette is unknown and dark-theme assumptions vary.
    val ink = if (trueColour) ink0 else ensureContrast(ink0, bg0 ?: tokens.background)
    return ResolvedRun(
        ink = if (style.dim) ink.copy(alpha = 0.7f) else ink,
        background = bg0,
        bold = style.bold,
        italic = style.italic,
        underline = style.underline,
    )
}
