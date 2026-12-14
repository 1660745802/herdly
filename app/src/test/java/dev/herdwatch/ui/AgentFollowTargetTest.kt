package dev.herdwatch.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Where the page puts the list when it follows a live pane.
 *
 * The defect this covers was total and silent: the page asked to scroll to row 108 of a 31-row grid,
 * the canvas drew nothing outside its own rows, and a working agent's terminal was a black screen
 * with a key bar under it. Nothing threw and nothing logged; only the pixels showed it. So the
 * arithmetic and the ordering rule are pinned here, where a device is not needed to see them fail.
 */
class AgentFollowTargetTest {

    @Test
    fun `the follow lands on the last screen the pane can show`() {
        // 31 rows, 28 fit, so rows 2..29 are the last screen: row 2 is the first one to show.
        assertEquals(2 * 54, followTargetPx(rowCount = 31, rowsOnScreen = 28, rowHeightPx = 54, maxValue = 4000, followCeiling = 4000))
    }

    @Test
    fun `a pane shorter than the screen does not scroll at all`() {
        assertEquals(0, followTargetPx(rowCount = 10, rowsOnScreen = 28, rowHeightPx = 54, maxValue = 0, followCeiling = 0))
    }

    @Test
    fun `content that grew is not followed until the list has been measured against it`() {
        // Last poll's ceiling says 31 rows fit in 162 px of scroll. This poll's grid needs 1620. A
        // list measured at 162 would clamp a request for 1620 and then report itself as scrolled
        // past the end; the follow must wait for the measurement instead.
        assertNull(followTargetPx(rowCount = 31, rowsOnScreen = 28, rowHeightPx = 54, maxValue = 100, followCeiling = 162))
    }

    @Test
    fun `a stale ceiling is used only before the canvas has drawn`() {
        assertEquals(777, followTargetPx(rowCount = null, rowsOnScreen = 28, rowHeightPx = 54, maxValue = 900, followCeiling = 777))
    }

    @Test
    fun `waiting returns nothing rather than a value the list would clamp`() {
        // The caller keeps the list where it is on null. Returning the ceiling instead would look
        // identical here and hide a future regression that scrolled while waiting.
        val whileWaiting = followTargetPx(rowCount = 31, rowsOnScreen = 28, rowHeightPx = 54, maxValue = 100, followCeiling = 100)
        assertNull(whileWaiting)
    }
}
