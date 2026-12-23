package dev.herdwatch.term

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class VtScreenTest {

    private fun screen(
        cols: Int = 20,
        rows: Int = 5,
        scrollback: Int = 2000,
    ) = VtScreen(cols = cols, rows = rows, maxScrollback = scrollback)

    private fun VtScreen.feedText(text: String) = feed(text.toByteArray(Charsets.UTF_8))

    private fun VtSnapshot.visible(row: Int): String =
        lines[scrollbackCount + row].runs.joinToString("") { it.text }.trimEnd()

    private fun VtSnapshot.line(index: Int): String =
        lines[index].runs.joinToString("") { it.text }.trimEnd()

    private fun VtSnapshot.screen(): List<String> = (0 until rows).map { visible(it) }

    private fun VtScreen.renderedRows(): List<String> = snapshot().lines
        .map { line -> line.runs.joinToString("") { it.text }.trimEnd() }
        .filter { it.isNotEmpty() }

    private fun VtScreen.joinedRows(): String = snapshot().lines
        .joinToString("") { line -> line.runs.joinToString("") { it.text } }
        .trimEnd()

    @Test
    fun `plain text and CRLF move to the next line`() {
        val vt = screen()
        vt.feedText("hello\r\nworld")

        val snapshot = vt.snapshot()
        assertEquals("hello", snapshot.visible(0))
        assertEquals("world", snapshot.visible(1))
        assertEquals(1, snapshot.cursorRow)
        assertEquals(5, snapshot.cursorCol)
        assertEquals(0, snapshot.scrollbackCount)
        assertTrue(snapshot.revision > 0)
    }

    @Test
    fun `utf8 split across feed chunks is decoded once`() {
        val vt = screen()
        val bytes = "中文ok".toByteArray(Charsets.UTF_8)
        // Split in the middle of the first 3-byte character and of the second one.
        vt.feed(bytes, 1)
        vt.feed(bytes.copyOfRange(1, bytes.size), bytes.size - 1)

        val snapshot = vt.snapshot()
        assertEquals("中文ok", snapshot.visible(0))
        assertEquals(6, snapshot.cursorCol)
    }

    @Test
    fun `invalid and overlong utf8 are replaced without creating controls`() {
        val vt = screen(cols = 12, rows = 2)
        vt.feed(byteArrayOf(0xC0.toByte(), 0x80.toByte(), 'A'.code.toByte()))
        vt.feed(byteArrayOf(0xE0.toByte(), 0x80.toByte(), 0x80.toByte(), 'B'.code.toByte()))

        val text = vt.snapshot().visible(0)
        assertTrue(text.endsWith("A���B"))
        assertEquals(7, vt.snapshot().cursorCol)
    }

    @Test
    fun `cjk occupies two cells and the second is a continuation`() {
        val vt = screen()
        vt.feedText("中文A")

        val snapshot = vt.snapshot()
        val runs = snapshot.lines[snapshot.scrollbackCount].runs
        // The continuation cells contribute no text: three glyphs, four cells.
        assertEquals("中文A", runs.joinToString("") { it.text }.trimEnd())
        assertEquals(5, snapshot.cursorCol)
    }

    @Test
    fun `combining marks attach to the previous cell`() {
        val vt = screen()
        vt.feedText("e\u0301x")

        val snapshot = vt.snapshot()
        assertEquals("e\u0301x", snapshot.visible(0))
        assertEquals(2, snapshot.cursorCol)
    }

    @Test
    fun `sgr colours 256 and truecolour and reset`() {
        val vt = screen()
        vt.feedText("\u001b[31mred\u001b[0m\u001b[38;5;196mhot\u001b[48;5;21mbg\u001b[0m\u001b[38;2;255;136;0mrgb\u001b[0mplain")

        val runs = vt.snapshot().lines[vt.snapshot().scrollbackCount].runs
        assertEquals("red", runs[0].text)
        assertEquals(1, runs[0].fg)
        assertEquals("hot", runs[1].text)
        assertEquals(196, runs[1].fg)
        assertEquals(21, runs[2].bg)
        assertEquals("rgb", runs[3].text)
        assertEquals(0x1000000 or 0xFF8800, runs[3].fg)
        assertEquals("plain", runs[4].text.trimEnd())
        assertNull(runs[4].fg)
        assertNull(runs[4].bg)
    }

    @Test
    fun `sgr attributes toggle with bold italic underline inverse`() {
        val vt = screen()
        vt.feedText("\u001b[1;3;4;7mstyled\u001b[22;23;24;27mnormal")

        val runs = vt.snapshot().lines[vt.snapshot().scrollbackCount].runs
        assertTrue(runs[0].bold)
        assertTrue(runs[0].italic)
        assertTrue(runs[0].underline)
        assertTrue(runs[0].inverse)
        assertEquals("normal", runs[1].text.trimEnd())
        assertFalse(runs[1].bold)
        assertFalse(runs[1].italic)
        assertFalse(runs[1].underline)
        assertFalse(runs[1].inverse)
    }

    @Test
    fun `cup and ed el position and erase`() {
        val vt = screen(cols = 10, rows = 4)
        vt.feedText("abcdefghij")
        vt.feedText("\u001b[2;1Hsecond")
        vt.feedText("\u001b[2;4H") // row 2, column 4
        vt.feedText("\u001b[K") // erase to end of line

        var snapshot = vt.snapshot()
        assertEquals("sec", snapshot.visible(1))
        assertEquals("", snapshot.visible(1).drop(3))

        vt.feedText("\u001b[1;1H\u001b[2J") // ED 2 clears everything
        snapshot = vt.snapshot()
        assertTrue(snapshot.screen().all { it.isEmpty() })
        assertEquals(0, snapshot.cursorRow)
        assertEquals(0, snapshot.cursorCol)
    }

    @Test
    fun `erase line modes and erase chars`() {
        val vt = screen(cols = 8, rows = 2)
        vt.feedText("abcdefgh")
        vt.feedText("\u001b[1;2H\u001b[2X") // erase b and c
        assertEquals("a  defgh", vt.snapshot().line(0))

        vt.feedText("\u001b[1;4H\u001b[1K") // erase start..cursor inclusive
        assertEquals("    efgh", vt.snapshot().line(0))

        vt.feedText("\u001b[1;1H\u001b[2K")
        assertEquals("", vt.snapshot().visible(0))
    }

    @Test
    fun `insert and delete characters and lines`() {
        val vt = screen(cols = 8, rows = 3)
        vt.feedText("one\r\ntwo\r\nthree")
        vt.feedText("\u001b[1;1H\u001b[2P") // delete "on"
        assertEquals("e", vt.snapshot().visible(0))
        vt.feedText("\u001b[1;1H\u001b[2@") // insert two blanks
        assertEquals("  e", vt.snapshot().visible(0))

        vt.feedText("\u001b[2;1H\u001b[L") // insert one blank line at row 2
        var snapshot = vt.snapshot()
        assertEquals("  e", snapshot.visible(0))
        assertEquals("", snapshot.visible(1))
        assertEquals("two", snapshot.visible(2))

        vt.feedText("\u001b[2;1H\u001b[M") // delete it again
        snapshot = vt.snapshot()
        assertEquals("two", snapshot.visible(1))
        assertEquals("", snapshot.visible(2))
    }

    @Test
    fun `autowrap wraps at the last column with deferred wrap`() {
        val vt = screen(cols = 5, rows = 3)
        vt.feedText("abcde")

        var snapshot = vt.snapshot()
        assertEquals("abcde", snapshot.visible(0))
        assertEquals(0, snapshot.cursorRow)
        assertEquals(4, snapshot.cursorCol) // deferred: still on the last cell

        vt.feedText("f")
        snapshot = vt.snapshot()
        assertEquals("abcde", snapshot.visible(0))
        assertEquals("f", snapshot.visible(1))
        assertEquals(1, snapshot.cursorRow)
        assertEquals(1, snapshot.cursorCol)
    }

    @Test
    fun `decawn off keeps writing in the last column`() {
        val vt = screen(cols = 5, rows = 3)
        vt.feedText("\u001b[?7labcdefg")

        val snapshot = vt.snapshot()
        assertEquals("abcdg", snapshot.visible(0))
        assertEquals("", snapshot.visible(1))
        assertEquals(0, snapshot.cursorRow)
    }

    @Test
    fun `scrolling pushes the top line into scrollback and the cap holds`() {
        val vt = screen(cols = 6, rows = 2, scrollback = 2)
        vt.feedText("1\r\n2\r\n3\r\n4\r\n5")

        var snapshot = vt.snapshot()
        assertEquals(2, snapshot.scrollbackCount)
        assertEquals("2", snapshot.line(0))
        assertEquals("3", snapshot.line(1))
        assertEquals("4", snapshot.visible(0))
        assertEquals("5", snapshot.visible(1))
    }

    @Test
    fun `alternate screen hides the primary buffer and restores it`() {
        val vt = screen(cols = 10, rows = 3)
        vt.feedText("primary")
        vt.feedText("\u001b[?1049h")

        var snapshot = vt.snapshot()
        assertTrue(snapshot.alternateScreen)
        assertTrue(snapshot.visible(0).isEmpty())

        vt.feedText("alt")
        assertEquals("alt", vt.snapshot().visible(0))

        vt.feedText("\u001b[?1049l")
        snapshot = vt.snapshot()
        assertFalse(snapshot.alternateScreen)
        assertEquals("primary", snapshot.visible(0))
        assertEquals(0, snapshot.cursorRow) // cursor restored with the screen
        assertEquals(7, snapshot.cursorCol)
    }

    @Test
    fun `osc title sequences are swallowed`() {
        val vt = screen()
        vt.feedText("\u001b]0;my title\u0007ok")
        vt.feedText("\u001b]2;another\u001b\\done")

        val snapshot = vt.snapshot()
        assertEquals("okdone", snapshot.visible(0))
        assertEquals(0, snapshot.scrollbackCount)
    }

    @Test
    fun `resize keeps content and shrinking rows feeds scrollback`() {
        val vt = screen(cols = 10, rows = 3)
        vt.feedText("aaa\r\nbbb\r\nccc")

        vt.resize(6, 5)
        var snapshot = vt.snapshot()
        assertEquals(6, snapshot.cols)
        assertEquals(5, snapshot.rows)
        assertEquals("aaa", snapshot.visible(0))
        assertEquals("", snapshot.visible(4))
        assertEquals(0, snapshot.scrollbackCount)

        val shrink = screen(cols = 10, rows = 3)
        shrink.feedText("aaa\r\nbbb\r\nccc")
        shrink.resize(10, 2)
        snapshot = shrink.snapshot()
        assertEquals(1, snapshot.scrollbackCount)
        assertEquals("aaa", snapshot.line(0))
        assertEquals("bbb", snapshot.visible(0))
        assertEquals("ccc", snapshot.visible(1))
    }

    @Test
    fun `cursor visibility and application cursor keys follow dec modes`() {
        val vt = screen()
        assertTrue(vt.snapshot().cursorVisible)
        assertFalse(vt.snapshot().applicationCursorKeys)

        vt.feedText("\u001b[?25l\u001b[?1h")
        assertFalse(vt.snapshot().cursorVisible)
        assertTrue(vt.snapshot().applicationCursorKeys)

        vt.feedText("\u001b[?25h\u001b[?1l")
        assertTrue(vt.snapshot().cursorVisible)
        assertFalse(vt.snapshot().applicationCursorKeys)
    }

    @Test
    fun `csi device attributes query does not reset the screen`() {
        val vt = screen(cols = 10, rows = 2)
        vt.feedText("hello\u001b[c!")

        assertEquals("hello!", vt.snapshot().visible(0))
    }

    @Test
    fun `overlong csi and excess params are swallowed and parsing recovers`() {
        val vt = screen(cols = 20, rows = 2)
        val atParamLimit = List(32) { "1" }.joinToString(";")
        vt.feedText("\u001b[${atParamLimit}mbefore")
        vt.feedText("\u001b[" + "1;".repeat(40) + "31mafter")
        vt.feedText("\u001b[" + "1".repeat(300) + "mend")
        vt.feedText("\u001b[" + "1".repeat(256) + "Xtail")

        assertEquals("beforeafterendtail", vt.snapshot().visible(0))
    }

    @Test
    fun `csi recovery controls win at the length boundary`() {
        val vt = screen(cols = 20, rows = 2)
        val boundary = "1".repeat(256)

        vt.feedText("\u001b[$boundary\u001b[31mred")
        var runs = vt.snapshot().lines[vt.snapshot().scrollbackCount].runs
        assertEquals("red", runs.joinToString("") { it.text }.trimEnd())
        assertEquals(1, runs.first { it.text.contains("red") }.fg)

        vt.feedText("\r\u001b[2K\u001b[$boundary\u0018plain")
        assertEquals("plain", vt.snapshot().visible(0))
    }

    @Test
    fun `origin mode positions and moves the cursor inside the scroll region`() {
        val vt = screen(cols = 10, rows = 6)
        vt.feedText("\u001b[2;5r\u001b[?6h\u001b[1;1HX")
        assertEquals("X", vt.snapshot().visible(1))

        vt.feedText("\u001b[99B!")
        assertEquals("!", vt.snapshot().visible(4).drop(1))

        vt.feedText("\u001b[?6l\u001b[1;1HY")
        assertEquals("Y", vt.snapshot().visible(0))
    }

    @Test
    fun `cursor is rendered as inverse only while visible`() {
        val vt = screen(cols = 5, rows = 2)
        vt.feedText("a")

        var line = vt.snapshot().lines[0]
        assertTrue(line.runs.any { it.inverse && it.text.contains(' ') })

        vt.feedText("\u001b[?25l")
        line = vt.snapshot().lines[0]
        assertFalse(line.runs.any { it.inverse })
    }

    @Test
    fun `scroll region confines line feeds`() {
        val vt = screen(cols = 4, rows = 4)
        vt.feedText("1\r\n2\r\n3\r\n4")
        vt.feedText("\u001b[2;3r\u001b[3;1H") // region rows 2..3, cursor at row 3
        vt.feedText("\n5")

        val snapshot = vt.snapshot()
        assertEquals("1", snapshot.visible(0))
        assertEquals("3", snapshot.visible(1))
        assertEquals("5", snapshot.visible(2))
        assertEquals("4", snapshot.visible(3))
        assertEquals(0, snapshot.scrollbackCount)
    }

    @Test
    fun `esc seven and eight save and restore the cursor`() {
        val vt = screen(cols = 10, rows = 4)
        vt.feedText("\u001b7")
        vt.feedText("\u001b[3;5Hmoved")
        vt.feedText("\u001b8!")

        val snapshot = vt.snapshot()
        assertEquals("moved", snapshot.visible(2).trim())
        assertEquals("!", snapshot.visible(0))
        assertEquals(0, snapshot.cursorRow)
        assertEquals(1, snapshot.cursorCol)
    }

    @Test
    fun `csi split across chunks is parsed once`() {
        val vt = screen(cols = 10, rows = 3)
        vt.feedText("\u001b[3")
        vt.feedText("1mred")

        val runs = vt.snapshot().lines[vt.snapshot().scrollbackCount].runs
        assertEquals("red", runs[0].text)
        assertEquals(1, runs[0].fg)
    }

    @Test
    fun `dec 2004 toggles the bracketed paste flag`() {
        val vt = screen()
        assertFalse(vt.snapshot().bracketedPaste)

        vt.feedText("\u001b[?2004h")
        assertTrue(vt.snapshot().bracketedPaste)

        vt.feedText("\u001b[?2004l")
        assertFalse(vt.snapshot().bracketedPaste)
    }

    @Test
    fun `bracketed paste markers are swallowed instead of drawn`() {
        val vt = screen(cols = 20, rows = 4)
        vt.feedText("\u001b[?2004h")
        // Exactly the bytes the client wraps around a multi-line clipboard paste.
        vt.feedText("\u001b[200~echo hi\u001b[201~")

        val snapshot = vt.snapshot()
        assertEquals("echo hi", snapshot.visible(0))
        assertEquals(7, snapshot.cursorCol)
        assertEquals(0, snapshot.scrollbackCount)
        assertTrue(snapshot.bracketedPaste)
        assertFalse(snapshot.screen().any { it.contains("200") || it.contains("201") })
    }

    @Test
    fun `osc 2 sets the window title and bel ends it`() {
        val vt = screen(cols = 20, rows = 4)
        assertNull(vt.snapshot().title)

        vt.feedText("\u001B]2;vim model.py\u0007")

        assertEquals("vim model.py", vt.snapshot().title)
        // The sequence itself must never reach the grid.
        assertEquals(0, vt.snapshot().scrollbackCount)
    }

    @Test
    fun `osc 2 also ends with st and osc 1 does not set a title`() {
        val vt = screen(cols = 20, rows = 4)
        vt.feedText("\u001B]0;tmux: work\u001B\\")
        vt.feedText("\u001B]1;icon-only\u0007")

        assertEquals("tmux: work", vt.snapshot().title)
    }

    @Test
    fun `bel increments a counter instead of drawing anything`() {
        val vt = screen(cols = 20, rows = 4)
        assertEquals(0L, vt.snapshot().bellCount)

        vt.feedText("\u0007")
        vt.feedText("hi\u0007")

        assertEquals(2L, vt.snapshot().bellCount)
        assertEquals("hi", vt.snapshot().visible(0))
    }

    @Test
    fun `large feed stays consistent`() {
        val vt = screen(cols = 40, rows = 10, scrollback = 50)
        val line = "0123456789abcdefghij\r\n"
        repeat(2_000) { vt.feedText(line) }

        val snapshot = vt.snapshot()
        assertEquals(50, snapshot.scrollbackCount)
        assertEquals(50 + 10, snapshot.lines.size)
        assertTrue(snapshot.visible(0).startsWith("0123456789"))
    }

    // ------------------------------------------------------------------ OSC 7501 program status

    private fun b64(text: String): String =
        Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    @Test
    fun `program status working reports its progress and never reaches the grid`() {
        val vt = screen(cols = 20, rows = 4)
        vt.feedText("\u001B]7501;state=working:app=claude-code:progress=40\u0007")

        val snapshot = vt.snapshot()
        assertEquals("working", snapshot.status?.state)
        assertEquals(40, snapshot.status?.progress)
        assertEquals("claude-code", snapshot.status?.app)
        assertEquals("", snapshot.visible(0))
        assertEquals(0, snapshot.cursorCol)
    }

    @Test
    fun `program status blocked keeps kind and decodes base64 message and title`() {
        val vt = screen(cols = 30, rows = 4)
        vt.feedText(
            "\u001B]7501;state=blocked:kind=permission:id=a/b:msg=${b64("Allow the edit?\n")}" +
                ":title=${b64("改配置文件")}\u001B\\",
        )

        val status = vt.snapshot().status
        assertEquals("blocked", status?.state)
        assertEquals("permission", status?.kind)
        assertEquals("a/b", status?.id)
        assertEquals("Allow the edit?", status?.message)
        assertEquals("改配置文件", status?.title)
        // ST terminates the sequence just like BEL, and nothing of it is drawn.
        assertEquals("", vt.snapshot().visible(0))
    }

    @Test
    fun `program status clear removes the record`() {
        val vt = screen(cols = 20, rows = 4)
        vt.feedText("\u001B]7501;state=working\u0007")
        assertEquals("working", vt.snapshot().status?.state)

        vt.feedText("\u001B]7501;state=clear\u0007")

        val snapshot = vt.snapshot()
        assertNull(snapshot.status)
        // Clear leaves `working`, so it ends the turn like any other non-working state.
        assertEquals(1L, snapshot.turn)
    }

    @Test
    fun `turn increments only when leaving working`() {
        val vt = screen(cols = 20, rows = 4)
        assertEquals(0L, vt.snapshot().turn)

        vt.feedText("\u001B]7501;state=working\u0007")
        assertEquals(0L, vt.snapshot().turn)

        // Still working: progress updates are not new turns.
        vt.feedText("\u001B]7501;state=working:progress=70\u0007")
        assertEquals(0L, vt.snapshot().turn)

        vt.feedText("\u001B]7501;state=blocked:kind=question\u0007")
        assertEquals(1L, vt.snapshot().turn)

        // idle to done is not a turn boundary.
        vt.feedText("\u001B]7501;state=done\u0007")
        assertEquals(1L, vt.snapshot().turn)

        vt.feedText("\u001B]7501;state=working\u0007")
        vt.feedText("\u001B]7501;state=idle\u0007")
        assertEquals(2L, vt.snapshot().turn)
    }

    @Test
    fun `unknown state words are kept verbatim`() {
        val vt = screen(cols = 20, rows = 4)
        vt.feedText("\u001B]7501;state=reviewing:app=herdr\u0007")

        val snapshot = vt.snapshot()
        assertEquals("reviewing", snapshot.status?.state)
        assertEquals("herdr", snapshot.status?.app)
    }

    @Test
    fun `program status split across feed calls is parsed once`() {
        val vt = screen(cols = 20, rows = 4)
        vt.feedText("\u001B]75")
        vt.feedText("01;state=wo")
        vt.feedText("rking:progress=15\u0007")

        val snapshot = vt.snapshot()
        assertEquals("working", snapshot.status?.state)
        assertEquals(15, snapshot.status?.progress)
        assertEquals("", snapshot.visible(0))
    }

    @Test
    fun `state query is ignored without touching the record`() {
        val vt = screen(cols = 20, rows = 4)
        vt.feedText("\u001B]7501;state=blocked:kind=auth\u0007")
        vt.feedText("\u001B]7501;state=?\u0007")

        val snapshot = vt.snapshot()
        assertEquals("blocked", snapshot.status?.state)
        assertEquals("auth", snapshot.status?.kind)
        assertEquals(0L, snapshot.turn)
        assertEquals("", snapshot.visible(0))
    }

    @Test
    fun `malformed program status keeps the previous record`() {
        val vt = screen(cols = 20, rows = 4)
        vt.feedText("\u001B]7501;state=idle\u0007")
        vt.feedText("\u001B]7501;kind=permission\u0007")
        vt.feedText("\u001B]7501;state=working:title=not-base64!!\u0007")

        val snapshot = vt.snapshot()
        assertEquals("working", snapshot.status?.state)
        assertNull(snapshot.status?.title)
    }

    @Test
    fun `snapshot reuses unchanged row renders and invalidates edited rows`() {
        val vt = screen(cols = 10, rows = 3)
        vt.feedText("one\r\ntwo\r\nthree")
        val first = vt.snapshot()
        // Cursor sits on row 2, so rows 0 and 1 went through the per-row cache.
        vt.feedText("\u001b[2;1HX\u001b[3;1H")
        val second = vt.snapshot()
        assertSame(first.lines[0], second.lines[0])
        assertEquals("Xwo", second.visible(1))
        val third = vt.snapshot()
        assertSame(second.lines[1], third.lines[1])
    }

    @Test
    fun `plain lines round-trip into scrollback at the new width`() {
        val source = screen(cols = 10, rows = 3, scrollback = 4)
        source.feedText("one\r\ntwo\r\nthree\r\nfour\r\nfive")
        val lines = source.plainLines()
        assertTrue(lines.contains("one"))
        assertTrue(lines.contains("five"))

        val restored = screen(cols = 4, rows = 2, scrollback = 4)
        restored.restoreScrollback(listOf("old1", "中文字"))
        val snapshot = restored.snapshot()
        assertEquals(2, snapshot.scrollbackCount)
        assertEquals("old1", snapshot.line(0))
        // A wide line wider than the restored width is clipped cleanly at the edge.
        assertEquals("中文", snapshot.line(1))
        assertEquals(listOf("old1", "中文"), restored.plainLines().take(2))
    }

    @Test
    fun `resize keeps real spaces on soft-wrapped rows`() {
        val vt = screen(cols = 6, rows = 3)
        vt.feedText("abc   defgh")
        vt.resize(4, 3)
        assertEquals("abc   defgh", vt.joinedRows())
    }

    @Test
    fun `erasing a wrapped row clears its wrap flag`() {
        val vt = screen(cols = 5, rows = 3)
        vt.feedText("abcdef")
        vt.feedText("\u001b[1;1H\u001b[2KXYZ")
        vt.resize(3, 3)
        assertEquals(listOf("XYZ", "f"), vt.renderedRows())
    }

    @Test
    fun `resize to width one keeps a wide glyph instead of splitting it`() {
        val vt = screen(cols = 3, rows = 3)
        vt.feedText("中")
        vt.resize(1, 3)
        assertEquals(listOf("中"), vt.renderedRows())
    }

    @Test
    fun `resize reflows wide characters without splitting them`() {
        val vt = screen(cols = 6, rows = 3)
        vt.feedText("ab中cd")
        assertEquals("ab中cd", vt.snapshot().visible(0))

        vt.resize(4, 3)
        assertEquals(listOf("ab中", "cd"), vt.renderedRows())

        vt.resize(2, 3)
        assertEquals(listOf("ab", "中", "cd"), vt.renderedRows())
    }

    @Test
    fun `resize keeps content below the cursor when rows shrink`() {
        val vt = screen(cols = 10, rows = 6)
        vt.feedText("top\u001b[6;1Hfooter\u001b[1;1H")
        vt.resize(10, 3)
        assertTrue(vt.renderedRows().contains("footer"))
    }

    @Test
    fun `resize with a deferred wrap keeps the cursor after the text`() {
        val vt = screen(cols = 5, rows = 3)
        vt.feedText("abcde")
        vt.resize(10, 3)
        val snapshot = vt.snapshot()
        assertEquals(0, snapshot.cursorRow)
        assertEquals(5, snapshot.cursorCol)
    }

    @Test
    fun `colon-separated sgr handles truecolour and underline subparams without resetting`() {
        val vt = screen(cols = 20, rows = 3)
        vt.feedText("\u001b[1;38:2::255:128:64;4:3mA\u001b[4:0mB")
        val runs = vt.snapshot().lines[0].runs
        assertEquals("A", runs[0].text)
        assertTrue(runs[0].bold)
        assertTrue(runs[0].underline)
        assertEquals(VtScreen.TRUE_COLOR_FLAG or (255 shl 16) or (128 shl 8) or 64, runs[0].fg)
        // `4:0m` turns underline off while keeping bold and foreground color intact.
        assertEquals("B", runs[1].text)
        assertTrue(runs[1].bold)
        assertFalse(runs[1].underline)
        assertEquals(runs[0].fg, runs[1].fg)
    }

    @Test
    fun `private csi prefix like modifyOtherKeys does not corrupt sgr`() {
        val vt = screen(cols = 10, rows = 2)
        vt.feedText("\u001b[31m\u001b[>4;2mX")
        val run = vt.snapshot().lines[0].runs.first()
        assertEquals("X", run.text.trim())
        assertEquals(1, run.fg)
        assertFalse(run.underline)
        assertFalse(run.dim)
    }

    @Test
    fun `osc 2 preserves supplementary emoji characters in window title`() {
        val vt = screen(cols = 20, rows = 2)
        vt.feedText("\u001b]2;🚀 build\u0007")
        assertEquals("🚀 build", vt.snapshot().title)
    }

    @Test
    fun `combining marks per cell are capped`() {
        val vt = screen(cols = 10, rows = 2)
        vt.feedText("a" + "\u0301".repeat(64))
        val text = vt.snapshot().visible(0)
        assertEquals(1 + VtScreen.MAX_COMBINING, text.codePointCount(0, text.length))
    }

    @Test
    fun `insert and delete chars clean split wide characters`() {
        val vt = screen(cols = 6, rows = 2)
        vt.feedText("中文字") // cols 0-1, 2-3, 4-5
        vt.feedText("\u001b[1;2H\u001b[1@") // insert 1 char on continuation half of '中'
        val afterInsert = vt.snapshot().visible(0)
        assertFalse("orphaned leading half must be cleared", afterInsert.contains('中'))
        assertFalse("right-clipped wide char must be cleared", afterInsert.contains('字'))
        assertTrue(afterInsert.contains('文'))

        val vt2 = screen(cols = 6, rows = 2)
        vt2.feedText("中文ab")
        vt2.feedText("\u001b[1;1H\u001b[1P") // delete first half of '中'
        assertEquals("文ab", vt2.snapshot().visible(0).trim())
    }

    @Test
    fun `exiting alternate screen resets scroll region and origin mode`() {
        val vt = screen(cols = 10, rows = 4)
        vt.feedText("a\r\nb\r\nc\r\nd")
        vt.feedText("\u001b[?1049h\u001b[2;3r\u001b[?6h")
        vt.feedText("\u001b[?1049l\u001b[1;1H")
        assertEquals(0, vt.snapshot().cursorRow)
    }

    @Test
    fun `restoreScrollback bumps snapshot revision`() {
        val vt = screen(cols = 10, rows = 2, scrollback = 10)
        val before = vt.snapshot().revision
        vt.restoreScrollback(listOf("saved line"))
        assertTrue(vt.snapshot().revision > before)
    }
}
