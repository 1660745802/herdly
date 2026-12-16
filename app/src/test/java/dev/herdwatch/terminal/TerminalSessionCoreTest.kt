package dev.herdwatch.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalSessionCoreTest {
    @Test
    fun `late live bytes from an older generation never mutate the current screen`() {
        val core = TerminalSessionCore(cols = 20, rows = 4)
        core.attach("pane-a")
        val firstGeneration = core.state().generation
        core.onLiveBytes(firstGeneration, "first".toByteArray())

        core.attach("pane-b")
        val secondGeneration = core.state().generation
        val before = core.state()
        core.onLiveBytes(firstGeneration, "stale".toByteArray())

        assertEquals(secondGeneration, core.state().generation)
        assertEquals(before, core.state())
        assertNull(core.state().liveSnapshot)
    }

    @Test
    fun `pane snapshot is fallback only and is never replayed through the live VT parser`() {
        val core = TerminalSessionCore(cols = 20, rows = 4)
        core.attach("pane-a")
        val generation = core.state().generation

        core.onPaneSnapshot(
            generation = generation,
            text = "\u001B[2Jrendered snapshot",
            revision = 10L,
            requestedLines = 100,
            truncated = false,
            loadedAt = 20L,
        )

        assertNull(core.state().liveSnapshot)
        assertTrue(core.state().source is TerminalSourceState.PaneSnapshot)
        assertEquals("\u001B[2Jrendered snapshot", core.state().historyWindow.text)

        core.onLiveBytes(generation, "live".toByteArray())
        val live = core.state().liveSnapshot
        assertNotNull(live)
        assertTrue(core.state().source is TerminalSourceState.Live)
        assertEquals("live", live!!.lines.takeLast(4).joinToString("\n") { line -> line.runs.joinToString("") { it.text }.trimEnd() }.trim())
    }

    @Test
    fun `older pane snapshot cannot replace a newer history window`() {
        val core = TerminalSessionCore()
        core.attach("pane-a")
        val generation = core.state().generation

        core.onPaneSnapshot(generation, "new", 8L, 100, false, 10L)
        val newer = core.state().historyWindow
        core.onPaneSnapshot(generation, "old", 7L, 200, false, 11L)

        assertEquals(newer, core.state().historyWindow)
    }

    @Test
    fun `history exhaustion is based on host window metadata rather than row delta`() {
        val core = TerminalSessionCore()
        core.attach("pane-a")
        val generation = core.state().generation

        core.historyLoading(100)
        core.onPaneSnapshot(generation, "one\ntwo", 1L, 100, false, 10L)

        assertTrue(core.state().history is TerminalHistoryLoadState.Exhausted)
        assertEquals(2, core.state().historyWindow.receivedLines)
        assertEquals(100, core.state().historyWindow.requestedLines)
    }

    @Test
    fun `truncated history is never declared exhausted even when fewer lines arrive`() {
        val core = TerminalSessionCore()
        core.attach("pane-a")
        val generation = core.state().generation

        core.onPaneSnapshot(generation, "one\ntwo", 1L, 100, true, 10L)

        assertTrue(core.state().history is TerminalHistoryLoadState.Idle)
        assertTrue(core.state().historyWindow.truncated)
    }

    @Test
    fun `reading older output accumulates unseen output until follow resumes`() {
        val core = TerminalSessionCore(cols = 20, rows = 4)
        core.attach("pane-a")
        val generation = core.state().generation
        core.setFollowIntent(FollowIntent.READING_OLDER)

        core.onLiveBytes(generation, "one".toByteArray())
        core.onLiveBytes(generation, "two".toByteArray())
        assertEquals(2, core.state().viewport.unseenOutput)

        core.setFollowIntent(FollowIntent.FOLLOWING)
        assertEquals(0, core.state().viewport.unseenOutput)
    }

    @Test
    fun `input is queued only while this generation owns the pane`() {
        val core = TerminalSessionCore()
        core.attach("pane-a")
        val generation = core.state().generation
        val intent = TerminalInputIntent(
            id = 1L,
            generation = generation,
            bytes = "hello".toByteArray(),
            kind = InputKind.TEXT,
            submittedAt = 10L,
        )

        core.queueInput(intent)
        assertTrue(core.state().input.pending.isEmpty())

        core.setOwnership(InputOwnership.OWNED)
        core.queueInput(intent)
        assertEquals(listOf(intent), core.state().input.pending)

        core.attach("pane-b")
        core.queueInput(intent)
        assertTrue(core.state().input.pending.isEmpty())
    }

    @Test
    fun `late input receipt cannot clear the current generation`() {
        val core = TerminalSessionCore()
        core.attach("pane-a")
        val firstGeneration = core.state().generation
        core.setOwnership(InputOwnership.OWNED)
        core.queueInput(
            TerminalInputIntent(1L, firstGeneration, "a".toByteArray(), InputKind.TEXT, 1L),
        )

        core.attach("pane-b")
        val secondGeneration = core.state().generation
        core.setOwnership(InputOwnership.OWNED)
        val current = TerminalInputIntent(2L, secondGeneration, "b".toByteArray(), InputKind.TEXT, 2L)
        core.queueInput(current)

        core.inputReceipt(TerminalInputReceipt.Accepted(1L, firstGeneration))
        assertEquals(listOf(current), core.state().input.pending)
        assertNull(core.state().input.lastReceipt)
    }

    @Test
    fun `remote echoed is distinct from transport accepted`() {
        val core = TerminalSessionCore()
        core.attach("pane-a")
        val generation = core.state().generation
        core.setOwnership(InputOwnership.OWNED)
        val intent = TerminalInputIntent(3L, generation, "x".toByteArray(), InputKind.TEXT, 3L)
        core.queueInput(intent)

        core.inputReceipt(TerminalInputReceipt.Accepted(3L, generation))
        assertTrue(core.state().input.lastReceipt is TerminalInputReceipt.Accepted)
        assertFalse(core.state().input.pending.contains(intent))

        core.inputReceipt(TerminalInputReceipt.RemoteEchoed(3L, generation))
        assertTrue(core.state().input.lastReceipt is TerminalInputReceipt.RemoteEchoed)
    }

    @Test
    fun `deferred live bytes publish one snapshot per flush`() {
        val core = TerminalSessionCore(cols = 20, rows = 4)
        core.attach("pane-a")
        val generation = core.state().generation

        core.onLiveBytes(generation, "a".toByteArray(), deferSnapshot = true)
        assertNull(core.state().liveSnapshot)

        core.onLiveBytes(generation, "b".toByteArray(), deferSnapshot = true)
        val flushed = core.flushLive(generation)
        val snapshot = flushed.liveSnapshot
        assertNotNull(snapshot)
        val text = snapshot!!.lines.joinToString("\n") { line ->
            line.runs.joinToString("") { it.text }.trimEnd()
        }
        assertTrue(text.contains("ab"))
        assertTrue(flushed.source is TerminalSourceState.Live)
        val revision = snapshot.revision

        val again = core.flushLive(generation)
        assertEquals(revision, again.liveSnapshot?.revision)
    }
}
