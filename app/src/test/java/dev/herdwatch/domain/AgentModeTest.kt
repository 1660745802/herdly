package dev.herdwatch.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The mode chip is only worth having if it is never wrong: a page that claims "accept edits" while
 * the agent is asking permission is worse than a page that says nothing.
 */
class AgentModeTest {

    @Test
    fun `the footer under the input names the mode`() {
        val screen = listOf(
            "⏵⏵ accept edits on (shift+tab to cycle)",
            "",
        )
        assertEquals(AgentMode.ACCEPT_EDITS, detectAgentMode(screen))
    }

    @Test
    fun `plan mode is its own state`() {
        assertEquals(AgentMode.PLAN, detectAgentMode(listOf("", "⏸ plan mode on (shift+tab to cycle)")))
    }

    @Test
    fun `bypass permissions is its own state`() {
        assertEquals(AgentMode.BYPASS, detectAgentMode(listOf("⏵⏵ bypass permissions on (shift+tab to cycle)")))
    }

    @Test
    fun `prose about a mode is not the mode`() {
        val screen = listOf(
            "I will now work in plan mode on the parser, then ask before editing.",
            "$ pytest -q",
            "118 passed",
        )
        assertNull(detectAgentMode(screen))
    }

    @Test
    fun `a mode word far up the transcript is ignored`() {
        val transcript = List(30) { "line $it of the answer" } + listOf(
            "⏵⏵ accept edits on (shift+tab to cycle)",
        ) + List(30) { "later $it" }
        assertNull(detectAgentMode(transcript))
    }

    @Test
    fun `a bare phrase without the marker is not a state line`() {
        assertNull(detectAgentMode(listOf("accept edits on")))
        assertNull(detectAgentMode(listOf("plan mode on")))
    }

    @Test
    fun `a screen with nothing to say returns nothing`() {
        assertNull(detectAgentMode(emptyList()))
        assertNull(detectAgentMode(listOf("", "   ", "\t")))
        assertNull(detectAgentMode(listOf("demo@fixture:~$ ls")))
    }

    @Test
    fun `truecolour ansi escapes on the mode line do not hide bypass permissions`() {
        // Real Claude Code footers carry 24-bit SGR escapes that push raw string length past 80.
        val styled = "\u001B[38;2;255;107;107m\u001B[1m⏵⏵ \u001B[38;2;255;139;134mbypass permissions on\u001B[0m \u001B[38;2;154;163;178m(shift+tab to cycle)\u001B[0m"
        assertTrue(styled.length > 80)
        assertEquals(AgentMode.BYPASS, detectAgentMode(listOf(styled)))
    }
}
