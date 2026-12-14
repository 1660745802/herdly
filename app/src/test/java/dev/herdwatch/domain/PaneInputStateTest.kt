package dev.herdwatch.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The input-ownership state and the control bytes the key strip sends.
 *
 * Both are decided in pure code because both have been wrong in ways a screenshot hides: a chip
 * that says "控制中" while nothing reaches the pane, and an Esc key routed through a name the
 * bridge did not have while its neighbours went down as bytes.
 */
class PaneInputStateTest {

    @Test
    fun `a takeover request in flight is not yet control`() {
        assertFalse(PaneInput.REQUESTING.controls)
        assertTrue(PaneInput.OURS.controls)
        assertFalse(PaneInput.VIEW.controls)
    }

    @Test
    fun `every failure lands on view`() {
        // An established takeover whose stream dropped and a refused request both mean the same
        // thing to the user: this phone is not typing into the pane.
        assertEquals(PaneInput.VIEW, PaneInput.OURS.afterFailure())
        assertEquals(PaneInput.VIEW, PaneInput.REQUESTING.afterFailure())
        assertEquals(PaneInput.VIEW, PaneInput.VIEW.afterFailure())
    }

    @Test
    fun `asking for control twice does not invent a fourth state`() {
        assertEquals(PaneInput.OURS, PaneInput.of(takeover = true))
        assertEquals(PaneInput.VIEW, PaneInput.of(takeover = false))
    }

    @Test
    fun `control keys carry the exact bytes a pty expects`() {
        assertEquals(27, ControlKey.ESCAPE.bytes.single().code)
        assertEquals(9, ControlKey.TAB.bytes.single().code)
        assertEquals(127, ControlKey.BACKSPACE.bytes.single().code)
        assertEquals(13, ControlKey.ENTER.bytes.single().code)
        assertEquals(3, ControlKey.CTRL_C.bytes.single().code)
        assertEquals(4, ControlKey.CTRL_D.bytes.single().code)
        assertEquals("\u001B[Z", ControlKey.SHIFT_TAB.bytes)
        assertEquals("\u001B[A", ControlKey.UP.bytes)
        assertEquals("\u001B[D", ControlKey.LEFT.bytes)
    }

    @Test
    fun `control letters are their alphabet position`() {
        assertEquals(1, ControlKey.ctrl('a')!!.single().code)
        assertEquals(3, ControlKey.ctrl('c')!!.single().code)
        assertEquals(4, ControlKey.ctrl('D')!!.single().code)
        assertEquals(26, ControlKey.ctrl('z')!!.single().code)
    }

    @Test
    fun `a non letter has no control code and is refused rather than guessed`() {
        assertNull(ControlKey.ctrl('1'))
        assertNull(ControlKey.ctrl('['))
        assertNull(ControlKey.ctrl(' '))
    }
}
