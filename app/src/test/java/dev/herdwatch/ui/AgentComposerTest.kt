package dev.herdwatch.ui

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull

class AgentComposerTest {
    @Test
    fun chatComposerGrowsToFourLinesButShellStaysOne() {
        assertEquals(4, composerMaxLines(paneOnly = false))
        assertEquals(1, composerMaxLines(paneOnly = true))
    }

    @Test
    fun keyBarKeepsTwoRowsWithoutKeyboardAndOneWithIt() {
        assertEquals(2, keyBarRows(typing = false, compact = false, composerLines = 4))
        assertEquals(1, keyBarRows(typing = true, compact = false, composerLines = 4))
        assertEquals(1, keyBarRows(typing = true, compact = true, composerLines = 1))
    }

    @Test
    fun keyBarYieldsToATallDraftOnAShortScreen() {
        assertEquals(0, keyBarRows(typing = true, compact = true, composerLines = 3))
        assertEquals(0, keyBarRows(typing = true, compact = true, composerLines = 4))
    }

    @Test
    fun menuIsReadFromTheTextThatIsDrawn() {
        val live = "Choose:\n❯ 1. Yes\n  2. No"
        assertNotNull(parseScreenMenu(live))
        assertNull(parseScreenMenu("plain output"))
    }
}
