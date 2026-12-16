package dev.herdwatch.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Direct typing on a controlled pane, tested without a device.
 *
 * One pure rule carries the feature: which IME payloads are literal text. Everything else must go
 * as bytes, or a DEL would be "typed" as a character.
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

}
