package dev.herdwatch.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalSessionReducerTest {
    @Test
    fun `queued printable input is visible before transport receipt`() {
        val initial = TerminalSessionState(rows = dev.herdwatch.domain.TerminalGrid.parse("prompt> "))
        val queued = TerminalSessionReducer.reduce(
            initial,
            TerminalEvent.InputQueued(PendingInput(1L, "hello", 10L)),
        )

        assertEquals("prompt> hello", queued.rows.single().runs.single().text)
        assertEquals(1, queued.pendingInputs.size)
        assertEquals(null, queued.lastReceipt)
    }

    @Test
    fun `control bytes are tracked but not invented as visible glyphs`() {
        val initial = TerminalSessionState(rows = dev.herdwatch.domain.TerminalGrid.parse("prompt> "))
        val queued = TerminalSessionReducer.reduce(
            initial,
            TerminalEvent.InputQueued(PendingInput(2L, "\u001B[A", 10L)),
        )

        assertEquals("prompt> ", queued.rows.single().runs.single().text)
        assertEquals(1, queued.pendingInputs.size)
    }

    @Test
    fun `older snapshot cannot overwrite newer content`() {
        val newer = TerminalSessionReducer.reduce(
            TerminalSessionState(),
            TerminalEvent.Snapshot("new", revision = 8L),
        )
        val unchanged = TerminalSessionReducer.reduce(
            newer,
            TerminalEvent.Snapshot("old", revision = 7L),
        )

        assertEquals("new", unchanged.rows.single().runs.single().text)
        assertEquals(8L, unchanged.revision)
    }

    @Test
    fun `history reports exhausted only when host returns less than requested`() {
        val loading = TerminalSessionReducer.reduce(
            TerminalSessionState(),
            TerminalEvent.HistoryLoading(100),
        )
        val done = TerminalSessionReducer.reduce(
            loading,
            TerminalEvent.Snapshot("one\ntwo", revision = 1L, isHistoryRead = true, requestedRows = 100),
        )

        assertTrue(done.history is TerminalHistoryState.Exhausted)
    }

    @Test
    fun `moving away from tail preserves unseen output until following resumes`() {
        val initial = TerminalSessionState(
            rows = dev.herdwatch.domain.TerminalGrid.parse("one\ntwo"),
            following = false,
            unseenOutput = 0,
        )
        val away = TerminalSessionReducer.reduce(
            initial,
            TerminalEvent.Snapshot("one\ntwo\nthree", revision = 1L),
        )
        assertEquals(1, away.unseenOutput)

        val tail = TerminalSessionReducer.reduce(
            away,
            TerminalEvent.FollowChanged(following = true, firstVisibleRow = 0),
        )
        assertEquals(0, tail.unseenOutput)
    }

    @Test
    fun `backspace and enter change the screen the way a terminal would`() {
        val initial = TerminalSessionState(rows = dev.herdwatch.domain.TerminalGrid.parse("prompt> abc"))
        val backspace = TerminalSessionReducer.reduce(initial, TerminalEvent.Keystroke("\u007F"))
        assertEquals("prompt> ab", backspace.rows.single().runs.single().text)

        val enter = TerminalSessionReducer.reduce(backspace, TerminalEvent.Keystroke("\r"))
        assertEquals(2, enter.rows.size)
        assertEquals("", enter.rows.last().runs.joinToString("") { it.text })
    }

    @Test
    fun `an escape sequence never invents text on screen`() {
        val initial = TerminalSessionState(rows = dev.herdwatch.domain.TerminalGrid.parse("prompt> "))
        val after = TerminalSessionReducer.reduce(initial, TerminalEvent.Keystroke("\u001B[Z"))
        assertEquals("prompt> ", after.rows.single().runs.single().text)
    }

    @Test
    fun `input receipt clears pending item and describes refusal`() {
        val queued = TerminalSessionReducer.reduce(
            TerminalSessionState(),
            TerminalEvent.InputQueued(PendingInput(3L, "x", 10L)),
        )
        val refused = TerminalSessionReducer.reduce(
            queued,
            TerminalEvent.InputRefused(3L, "read-only"),
        )

        assertTrue(refused.pendingInputs.isEmpty())
        assertEquals(InputReceipt.Refused(3L, "read-only"), refused.lastReceipt)
    }
}
