package dev.herdwatch.domain

import dev.herdwatch.model.AgentStatus
import dev.herdwatch.model.HerdPane
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Naming shell panes so a reader can tell siblings apart.
 *
 * A tab of shells in one project had three rows called `base` and two called `hyper`: the pane id
 * was the only thing that differed, and it is the least meaningful string on the row.
 */
class PaneNamesTest {

    private fun pane(id: String, cwd: String?, title: String = "shell: ~") = HerdPane(
        id = id,
        terminalId = id,
        workspaceId = "w1",
        tabId = "w1:t1",
        title = title,
        agentKind = null,
        status = AgentStatus.from("idle"),
        revision = 1,
        cwd = cwd,
        restoreError = null,
        sessionKind = null,
        sessionValue = null,
    )

    private fun namesOf(vararg panes: HerdPane): Map<String, String> = PaneNames.of(panes.toList())

    @Test
    fun `an already unique last segment is not lengthened`() {
        val names = namesOf(
            pane("w1:p1", "/workspace/demo"),
            pane("w1:p2", "/workspace/analytics"),
        )
        assertEquals("demo", names["w1:p1"])
        assertEquals("analytics", names["w1:p2"])
    }

    @Test
    fun `siblings differing only by a middle segment grow to the distinguishing depth`() {
        // Two panes whose last two segments are identical and whose third differs.
        val names = namesOf(
            pane("w1:pA", "/workspace/demo/frameworks/base"),
            pane("w1:pB", "/workspace/demo/miui/frameworks/base"),
        )
        // `frameworks/base` is a suffix of both paths, so it would still read as the same row.
        assertEquals("demo/frameworks/base", names["w1:pA"])
        assertEquals("miui/frameworks/base", names["w1:pB"])
    }

    @Test
    fun `only the rows that collide grow`() {
        val names = namesOf(
            pane("w1:pA", "/workspace/demo/frameworks/base"),
            pane("w1:pB", "/workspace/demo/miui/frameworks/base"),
            pane("w1:pC", "/workspace/demo/external/sqlite"),
        )
        assertEquals("demo/frameworks/base", names["w1:pA"])
        assertEquals("miui/frameworks/base", names["w1:pB"])
        assertEquals("sqlite", names["w1:pC"])
    }

    @Test
    fun `three base rows in one tab all come out distinct`() {
        val names = namesOf(
            pane("w1:p1", "/workspace/demo/frameworks/base"),
            pane("w1:p2", "/workspace/demo/miui/frameworks/base"),
            pane("w1:p3", "/workspace/demo/frameworks/native/base"),
        )
        assertEquals(3, names.values.toSet().size)
    }

    @Test
    fun `panes in the very same directory fall back to their ids`() {
        // Nothing in a path can separate these, so printing the same path twice would only pretend
        // the rows differ. The id is the one thing that does differ, and it is what the row shows.
        val names = namesOf(
            pane("w1:p1", "/workspace/demo"),
            pane("w1:pK", "/workspace/demo"),
        )
        assertEquals("w1:p1", names["w1:p1"])
        assertEquals("w1:pK", names["w1:pK"])
    }

    @Test
    fun `a name stops at four segments even when the paths agree further back`() {
        val names = namesOf(
            pane("w1:p1", "/one/two/three/four/five/six/base"),
            pane("w1:p2", "/other/two/three/four/five/six/base"),
        )
        // Four is the cap, so these two still read alike; the id beside the name is what differs.
        assertEquals("w1:p1", names["w1:p1"])
        assertEquals("w1:p2", names["w1:p2"])
    }

    @Test
    fun `a pane with no cwd falls back to its title`() {
        val names = namesOf(
            pane("w1:p1", null, title = "build"),
            pane("w1:p2", "/workspace/demo"),
        )
        assertEquals("build", names["w1:p1"])
        assertEquals("demo", names["w1:p2"])
    }

    @Test
    fun `a pane with neither cwd nor title falls back to its id`() {
        val names = namesOf(pane("w1:p1", null, title = "  "))
        assertEquals("w1:p1", names["w1:p1"])
    }

    @Test
    fun `the root directory is no name at all`() {
        val names = namesOf(
            pane("w1:p1", "/", title = "scratch"),
            pane("w1:p2", "/workspace/demo"),
        )
        assertEquals("scratch", names["w1:p1"])
        assertEquals("demo", names["w1:p2"])
    }

    @Test
    fun `a trailing slash does not change the name`() {
        assertEquals("demo", namesOf(pane("w1:p1", "/workspace/demo/"))["w1:p1"])
    }

    @Test
    fun `no panes means no names`() {
        assertEquals(emptyMap<String, String>(), PaneNames.of(emptyList()))
    }
}
