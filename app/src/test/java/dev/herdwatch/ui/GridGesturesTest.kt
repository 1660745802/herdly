package dev.herdwatch.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Gesture arithmetic, tested without a device.
 *
 * A drag that sends the wrong arrow is invisible in a screenshot and slow to reproduce by hand, so
 * the rules live in pure functions: one axis locked early, whole steps only, direction by sign.
 */
class GridGesturesTest {

    private val step = 20f

    @Test
    fun `a drag shorter than one step has no axis yet`() {
        assertNull(lockedAxis(dx = 5f, dy = 4f, step = step))
    }

    @Test
    fun `the larger travel owns the axis`() {
        assertEquals('x', lockedAxis(dx = 25f, dy = 10f, step = step))
        assertEquals('y', lockedAxis(dx = 10f, dy = 25f, step = step))
        assertEquals('x', lockedAxis(dx = -25f, dy = 10f, step = step))
    }

    @Test
    fun `travel is quantised into whole steps`() {
        // 65px at 20px per step is three arrows; the leftover 5px is part of the fourth only when
        // the finger keeps going, which is why the count is recomputed from total travel.
        assertEquals(3, arrowsFor('x', travelled = 65f, step = step))
        assertEquals(0, arrowsFor('x', travelled = 19f, step = step))
        assertEquals(3, arrowsFor('y', travelled = -65f, step = step))
    }

    @Test
    fun `direction follows the sign on the locked axis`() {
        assertEquals("right", arrowFor('x', 30f))
        assertEquals("left", arrowFor('x', -30f))
        assertEquals("down", arrowFor('y', 30f))
        assertEquals("up", arrowFor('y', -30f))
    }

    @Test
    fun `a zero step cannot divide by zero`() {
        assertNull(lockedAxis(dx = 100f, dy = 100f, step = 0f))
        assertEquals(0, arrowsFor('x', travelled = 100f, step = 0f))
    }
}
