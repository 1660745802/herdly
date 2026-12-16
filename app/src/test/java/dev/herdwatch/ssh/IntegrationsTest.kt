package dev.herdwatch.ssh

import dev.herdwatch.i18n.TestStrings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The capability layer decides which optional features the app offers, so its failure modes are
 * the ones worth pinning: an unknown word must never read as "fine", and an unreadable list must
 * never read as an empty but convincing one.
 */
class IntegrationsTest {
    @Before
    fun setUp() {
        TestStrings.install()
    }

    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `an unknown integration state is not treated as current`() {
        // A bridge that grows a fourth state must not make the app claim a CLI is installed.
        assertEquals(IntegrationState.OUTDATED, IntegrationState.of("brand_new_state"))
        assertEquals(IntegrationState.OUTDATED, IntegrationState.of(null))
        assertEquals(IntegrationState.CURRENT, IntegrationState.of("current"))
        assertEquals(IntegrationState.NOT_INSTALLED, IntegrationState.of("not_installed"))
    }

    @Test
    fun `a listed integration is usable only when installed and available`() {
        val rows = """
            {"integrations":[
              {"target":"pi","label":"Pi","command":"pi","available":true,"state":"current"},
              {"target":"claude","label":"Claude Code","command":"claude","available":false,"state":"not_installed"},
              {"target":"kiro","label":"Kiro CLI","command":"kiro-cli","available":true,"state":"outdated"}
            ]}
        """.trimIndent()
        val result = IntegrationsResult.parse(obj(rows))
        assertTrue(result is IntegrationsResult.Listed)
        val list = (result as IntegrationsResult.Listed).integrations
        assertEquals(3, list.size)
        assertTrue(list[0].usable)
        assertFalse(list[1].usable)
        // Outdated is still startable — it exists on the host, it is just not the newest build.
        assertTrue(list[2].usable)
        assertEquals("kiro-cli", list[2].command)
    }

    @Test
    fun `a row without a target is skipped rather than defaulted`() {
        val rows = """{"integrations":[
            {"label":"mystery","command":"x","available":true,"state":"current"},
            {"target":"pi","label":"Pi","command":"pi","available":true,"state":"current"}
        ]}"""
        val list = (IntegrationsResult.parse(obj(rows)) as IntegrationsResult.Listed).integrations
        assertEquals(1, list.size)
        assertEquals("pi", list.single().target)
    }

    @Test
    fun `an empty or malformed list reports why instead of showing nothing`() {
        val empty = IntegrationsResult.parse(obj("""{"integrations":[]}"""))
        val malformed = IntegrationsResult.parse(obj("""{"nope":true}"""))
        val allSkipped = IntegrationsResult.parse(obj("""{"integrations":[{"label":"x"}]}"""))
        assertTrue(empty is IntegrationsResult.Unavailable)
        assertTrue(malformed is IntegrationsResult.Unavailable)
        assertTrue(allSkipped is IntegrationsResult.Unavailable)
    }

    @Test
    fun `a label falls back to the target so a row is never nameless`() {
        val list = (IntegrationsResult.parse(
            obj("""{"integrations":[{"target":"omp","command":"omp","available":true,"state":"current"}]}"""),
        ) as IntegrationsResult.Listed).integrations
        assertEquals("omp", list.single().label)
    }

}
