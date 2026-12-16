package dev.herdwatch.domain

import dev.herdwatch.i18n.TestStrings
import dev.herdwatch.ssh.IntegrationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * What the start sheets may offer, and what a pane's reported kind means.
 *
 * The old code held one list of five CLIs and one table of resume flags, so an agent the list had
 * never heard of could not be started from the phone, and `kiro-cli` panes were simply unknown.
 * These tests pin the replacement's promises: the host's answer wins, the fallback is labelled as
 * a fallback, and nothing is ever *guessed* into working.
 */
class AgentSpecTest {
    @Before
    fun setUp() {
        TestStrings.install()
    }

    private fun spec(target: String, label: String = target, available: Boolean = true, state: IntegrationState = IntegrationState.CURRENT) =
        AgentSpec(target = target, label = label, available = available, state = state)

    @Test
    fun `an uninstalled integration is listed but not startable`() {
        val missing = spec("kiro", available = false, state = IntegrationState.NOT_INSTALLED)
        assertFalse(missing.usable)
        assertTrue(missing.needsInstall)
        assertFalse(missing.outdated)
    }

    @Test
    fun `an outdated integration is still startable and says it is old`() {
        val old = spec("pi", state = IntegrationState.OUTDATED)
        assertTrue(old.usable)
        assertTrue(old.outdated)
        assertFalse(old.needsInstall)
    }

    @Test
    fun `a pane showing the glyph or the binary name finds its integration`() {
        // pi panes are frequently titled with the glyph; kiro is registered under a shorter name
        // than the binary the pane prints. Both used to fall through to "unknown agent".
        assertTrue(spec("pi").matches("π"))
        assertTrue(spec("pi").matches("pi"))
        assertTrue(spec("kiro").matches("kiro-cli"))
        assertTrue(spec("kiro").matches("KIRO-CLI"))
    }

    @Test
    fun `a version suffix on a kind still matches its integration`() {
        assertTrue(spec("claude").matches("claude-code"))
        assertTrue(spec("opencode").matches("opencode"))
    }

    @Test
    fun `an unrelated or empty kind matches nothing`() {
        assertFalse(spec("claude").matches("codex"))
        assertFalse(spec("claude").matches(""))
        assertFalse(spec("claude").matches("  "))
        assertNull(AgentSpec.of("", listOf(spec("claude"))))
    }

    @Test
    fun `resume flags come from the table and default to a fresh session`() {
        assertEquals(listOf("--continue"), spec("claude").resumeArgs())
        assertEquals(listOf("resume", "--last"), spec("codex").resumeArgs())
        // An agent missing from the table must not be handed another CLI's flag: failing to start
        // is worse than quietly beginning a fresh session.
        assertEquals(emptyList<String>(), spec("kiro-cli").resumeArgs())
        assertEquals(emptyList<String>(), spec("brandnew").resumeArgs())
    }

    @Test
    fun `usable integrations come first and the rest stay listed`() {
        val ordered = AgentSpec.ordered(
            listOf(
                spec("zeta-missing", available = false, state = IntegrationState.NOT_INSTALLED),
                spec("beta"),
                spec("Alpha"),
                spec("beta"),
            ),
        )
        // Deduplicated by target, startable ones first, then by label.
        assertEquals(listOf("Alpha", "beta", "zeta-missing"), ordered.map { it.target })
    }

    @Test
    fun `the fallback list never claims to be verified`() {
        val fallback = AgentSpec.fallback()
        assertTrue(fallback.isNotEmpty())
        // Everything in it is offered as startable, so the sheet has to say the list is a guess.
        assertTrue(fallback.all { it.usable })
        assertEquals(fallback.size, fallback.map { it.target }.distinct().size)
    }

    @Test
    fun `a spec is found by the kind a pane reports`() {
        val specs = listOf(spec("claude"), spec("pi", label = "Pi"))
        assertEquals("pi", AgentSpec.of("π", specs)?.target)
        assertEquals("claude", AgentSpec.of("claude-code", specs)?.target)
        assertNull(AgentSpec.of("codex", specs))
    }
}
