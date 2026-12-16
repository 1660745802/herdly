package dev.herdwatch.ssh

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Which string becomes an agent's name when the host sends no `name` at all.
 *
 * Most CLIs set a terminal title and it is the best name a row has: `π - build`, `Claude Code`.
 * Some never do, and then the title is whatever the shell left there — a login prompt, which
 * names the machine rather than the agent.
 */
class BridgeCodecAgentNameTest {

    private fun body(kind: String, title: String) = Json.parseToJsonElement(
        """
        {"agents":[{"pane_id":"w1:p1","tab_id":"w1:t1","workspace_id":"w1",
          "agent":"$kind","agent_status":"idle","terminal_title_stripped":"$title"}],
         "panes":[],"workspaces":[],"tabs":[]}
        """.trimIndent(),
    ).jsonObject

    private fun nameOf(kind: String, title: String): String =
        BridgeCodec.parseSnapshot(body(kind, title), "host-1", "host").agents.single().name

    @Test
    fun `a shell prompt reported as a title is replaced by the agent kind`() {
        assertEquals("kiro", nameOf("kiro", "user@host: ~/some-project"))
        assertEquals("kiro", nameOf("kiro", "user@host"))
    }

    @Test
    fun `a real agent title survives untouched`() {
        assertEquals("π - build", nameOf("pi", "π - build"))
        assertEquals("Claude Code", nameOf("claude", "Claude Code"))
    }

    @Test
    fun `a title that merely mentions an at sign is not mistaken for a prompt`() {
        // An email address or a scoped package name must not be rewritten on a guess.
        assertEquals("person@example.invalid work", nameOf("claude", "person@example.invalid work"))
        assertNotEquals("claude", nameOf("claude", "person@example.invalid work"))
    }

    @Test
    fun `a blank title falls back to the kind rather than to an empty row`() {
        assertEquals("pi", nameOf("pi", "   "))
    }
}
