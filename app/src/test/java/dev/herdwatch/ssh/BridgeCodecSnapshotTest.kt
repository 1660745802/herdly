package dev.herdwatch.ssh

import dev.herdwatch.model.AgentStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A representative bridge snapshot parsed by the client.
 *
 * The fixture deliberately models three tabs, eight panes, and one agent. `panes` is the full pane
 * list and `agents` is a subset of it, so a client that derives one from the other reports the wrong
 * count and an empty shell that is not empty.
 */
class BridgeCodecSnapshotTest {
    private val body: JsonObject = run {
        val text = checkNotNull(javaClass.classLoader?.getResourceAsStream("snapshots/herdr-0.9.5-ubuntu.json"))
            .bufferedReader().use { it.readText() }
        Json.parseToJsonElement(text) as JsonObject
    }

    private val snapshot = BridgeCodec.parseSnapshot(body, "synthetic-host", "synthetic-os")

    @Test
    fun `every pane the host reports reaches the structure, including the ones with no agent`() {
        // The recording has eight panes in this workspace and exactly one agent. Deriving the pane
        // list from the agent list drops seven of them, which is what made the structure page
        // disagree with `herdr` itself.
        assertEquals(8, snapshot.structure.panes.size)
        assertEquals(3, snapshot.structure.tabs.size)
        assertEquals(1, snapshot.structure.workspaces.size)
        assertEquals(1, snapshot.agents.size)
    }

    @Test
    fun `a pane with no agent has no agent kind`() {
        val withAgent = snapshot.structure.panes.single { it.agentKind != null }
        assertEquals("workspace-demo:p-agent", withAgent.id)
        assertEquals("pi", withAgent.agentKind)
        val plain = snapshot.structure.panes.filter { it.agentKind == null }
        assertEquals(7, plain.size)
        // Not "unknown": a pane with nothing running is the only thing the start-agent sheet may
        // offer, and `unknown` is reserved for a status the host reported but this client does not
        // understand.
        assertTrue(plain.all { it.agentKind == null })
    }

    @Test
    fun `tab labels come from the host, not from their number`() {
        assertEquals(setOf("main", "project", "3"), snapshot.structure.tabs.map { it.label }.toSet())
    }

    @Test
    fun `a client that does not know a status keeps it distinguishable`() {
        // Seven of the eight panes report `unknown`; collapsing that into `idle` would make an
        // occupied shell look startable.
        val plain = snapshot.structure.panes.filter { it.agentKind == null }
        assertTrue(plain.all { it.status == AgentStatus.UNKNOWN })
    }

    @Test
    fun `the agent row takes its label from the terminal title, since the host sends no name`() {
        // Herdr hosts send `terminal_title_stripped` ("pi - demo") and never `name`; a client that
        // insists on `name` would show the bare kind for every agent.
        val agent = snapshot.agents.single()
        assertEquals("pi - demo", agent.name)
        assertEquals("pi", agent.kind)
    }

    @Test
    fun `the snapshot is not silently empty when wrapped the way the bridge wraps it`() {
        // The bridge answers {"type":"session_snapshot","snapshot":{...}}, not the bare body this
        // test feeds in. Both must parse, and the wrapped one must not yield zero rows.
        val wrapped = JsonObject(mapOf("snapshot" to body, "type" to body["type"]!!))
        val parsed = BridgeCodec.parseSnapshot(wrapped, "synthetic-host", "synthetic-os")
        assertEquals(snapshot.structure.panes.size, parsed.structure.panes.size)
        assertEquals(snapshot.agents.size, parsed.agents.size)
    }
}
