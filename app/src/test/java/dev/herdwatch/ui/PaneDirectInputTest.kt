package dev.herdwatch.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Direct typing on a controlled pane, tested without a device.
 *
 * Two pure rules carry the feature: which IME payloads are literal text (everything else must go
 * as bytes, or a DEL would be "typed" as a character), and when a tap is the second of a pair
 * (the first raises the keyboard, the pair is Tab — confusing them breaks both gestures).
 */
class PaneDirectInputTest {

    @Test
    fun `printable payloads are literal text`() {
        assertTrue(paneInputIsPlainText("ls -la"))
        assertTrue(paneInputIsPlainText("你好"))
        assertTrue(paneInputIsPlainText("h"))
        // Space is printable: it must be typed, not sent as a control byte.
        assertTrue(paneInputIsPlainText(" "))
    }

    @Test
    fun `control sequences are bytes, never typed characters`() {
        assertFalse(paneInputIsPlainText("\u007f")) // DEL: backspace
        assertFalse(paneInputIsPlainText("\r")) // Enter
        assertFalse(paneInputIsPlainText("\u001b[A")) // arrow up
        assertFalse(paneInputIsPlainText("\u0003")) // Ctrl-C
        // A payload that mixes text with a control character is not plain either: sending it as
        // text would type the control byte as a glyph.
        assertFalse(paneInputIsPlainText("ls\r"))
    }

    @Test
    fun `an empty payload is not text`() {
        // Nothing to type; the byte path drops it too, so no empty write reaches the stream.
        assertFalse(paneInputIsPlainText(""))
    }

    @Test
    fun `a quick nearby tap completes the pair`() {
        assertTrue(isSecondTap(nowMillis = 1_000L, lastAtMillis = 800L, dx = 2f, dy = 2f, stepPx = 20f))
        // The boundary counts: exactly at the window and exactly one step away is still a pair.
        assertTrue(isSecondTap(nowMillis = 1_320L, lastAtMillis = 1_000L, dx = 20f, dy = 0f, stepPx = 20f))
    }

    @Test
    fun `a slow or distant tap starts a new pair`() {
        assertFalse(isSecondTap(nowMillis = 1_400L, lastAtMillis = 1_000L, dx = 0f, dy = 0f, stepPx = 20f))
        assertFalse(isSecondTap(nowMillis = 1_100L, lastAtMillis = 1_000L, dx = 30f, dy = 0f, stepPx = 20f))
        // Distance is radial, not per-axis: 15+15 is more than one 20px step.
        assertFalse(isSecondTap(nowMillis = 1_100L, lastAtMillis = 1_000L, dx = 15f, dy = 15f, stepPx = 20f))
    }

    @Test
    fun `the first tap ever is never a pair`() {
        // LastTap starts at 0; a wall-clock timestamp must not pair with the epoch.
        assertFalse(isSecondTap(nowMillis = System.currentTimeMillis(), lastAtMillis = 0L, dx = 0f, dy = 0f, stepPx = 20f))
    }

    @Test
    fun `a cleared pair cannot chain into a triple`() {
        // After a double tap the tracker resets to 0, so the third tap opens the keyboard again
        // instead of sending a second Tab.
        assertEquals(0L, LastTap().at)
        assertFalse(isSecondTap(nowMillis = 1_100L, lastAtMillis = 0L, dx = 0f, dy = 0f, stepPx = 20f))
    }
}
