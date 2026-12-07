package dev.herdwatch.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The control channel speaks Herdr's own JSON dialect
 * (`TerminalControlCommand` in `src/client/terminal_sessions.rs`): one object per line, `text` and
 * `bytes` mutually exclusive, `bytes` standard base64. A wrong key name is not a compile error at
 * the far end — the CLI prints an error and the keystroke is silently lost — so the shapes are
 * pinned here instead of being left to the device check.
 */
class PaneControlEncodingTest {

    @Test
    fun textInputKeepsTheTypeAndTheText() {
        assertEquals(
            "{\"type\":\"terminal.input\",\"text\":\"ls -la\"}",
            controlInputLine("ls -la"),
        )
    }

    @Test
    fun textInputEscapesQuotesAndControlCharacters() {
        // A pasted command can contain anything; a raw newline would split one command into two
        // malformed lines and the CLI would drop both.
        assertEquals(
            "{\"type\":\"terminal.input\",\"text\":\"a\\\"b\\\\c\\nd\\u0001\"}",
            controlInputLine("a\"b\\c\nd\u0001"),
        )
    }

    @Test
    fun bytesInputIsStandardBase64() {
        // Enter is CR, not LF: a PTY treats 0x0d as the Return key.
        assertEquals(
            "{\"type\":\"terminal.input\",\"bytes\":\"DQ==\"}",
            controlInputBytesLine(byteArrayOf(13)),
        )
        // Shift+Tab is ESC [ Z, the sequence the key strip sends.
        assertEquals(
            "{\"type\":\"terminal.input\",\"bytes\":\"G1ta\"}",
            controlInputBytesLine("\u001b[Z".toByteArray(Charsets.UTF_8)),
        )
    }

    @Test
    fun resizeCarriesTheViewportWeActuallyDrew() {
        assertEquals(
            "{\"type\":\"terminal.resize\",\"cols\":72,\"rows\":28," +
                "\"cell_width_px\":0,\"cell_height_px\":0}",
            controlResizeLine(72, 28, 0, 0),
        )
    }

    @Test
    fun scrollNamesTheDirectionAndCount() {
        assertEquals(
            "{\"type\":\"terminal.scroll\",\"direction\":\"up\",\"lines\":12}",
            controlScrollLine("up", 12),
        )
        // Anything that is not "up" must not invent a third direction the CLI rejects.
        assertEquals(
            "{\"type\":\"terminal.scroll\",\"direction\":\"down\",\"lines\":3}",
            controlScrollLine("sideways", 3),
        )
    }

    @Test
    fun releaseIsItsOwnCommand() {
        assertEquals("{\"type\":\"terminal.release\"}", CONTROL_RELEASE_LINE)
        assertFalse(CONTROL_RELEASE_LINE.contains("text"))
        assertTrue(CONTROL_RELEASE_LINE.startsWith("{\"type\":"))
    }
}
