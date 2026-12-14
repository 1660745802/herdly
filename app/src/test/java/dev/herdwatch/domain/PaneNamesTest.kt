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

    private fun pane(id: String, cwd: String?, title: String = "user@host: ~") = HerdPane(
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
            pane("w1:p1", "/srv/hyper"),
            pane("w1:p2", "/srv/analytics"),
        )
        assertEquals("hyper", names["w1:p1"])
        assertEquals("analytics", names["w1:p2"])
    }

    @Test
    fun `siblings differing only by a middle segment grow to the distinguishing depth`() {
        // Two panes whose last two segments are identical and whose third differs.
        val names = namesOf(
            pane("w1:pA", "/srv/hyper/frameworks/base"),
            pane("w1:pB", "/srv/hyper/miui/frameworks/base"),
        )
        // `frameworks/base` is a suffix of both paths, so it would still read as the same row.
        assertEquals("hyper/frameworks/base", names["w1:pA"])
        assertEquals("miui/frameworks/base", names["w1:pB"])
    }

    @Test
    fun `only the rows that collide grow`() {
        val names = namesOf(
            pane("w1:pA", "/srv/hyper/frameworks/base"),
            pane("w1:pB", "/srv/hyper/miui/frameworks/base"),
            pane("w1:pC", "/srv/hyper/external/sqlite"),
        )
        assertEquals("hyper/frameworks/base", names["w1:pA"])
        assertEquals("miui/frameworks/base", names["w1:pB"])
        assertEquals("sqlite", names["w1:pC"])
    }

    @Test
    fun `three base rows in one tab all come out distinct`() {
        val names = namesOf(
            pane("w1:p1", "/srv/hyper/frameworks/base"),
            pane("w1:p2", "/srv/hyper/miui/frameworks/base"),
            pane("w1:p3", "/srv/hyper/frameworks/native/base"),
        )
        assertEquals(3, names.values.toSet().size)
    }

    @Test
    fun `panes in the very same directory get the whole path and stay identical`() {
        // Nothing in a path can separate these; the row's pane id remains the only difference,
        // and this test exists so that limit is written down rather than discovered later.
        val names = namesOf(
            pane("w1:p1", "/srv/hyper"),
            pane("w1:pK", "/srv/hyper"),
        )
        assertEquals("srv/hyper", names["w1:p1"])
        assertEquals("srv/hyper", names["w1:pK"])
    }

    @Test
    fun `a name stops at four segments even when the paths agree further back`() {
        val names = namesOf(
            pane("w1:p1", "/one/two/three/four/five/six/base"),
            pane("w1:p2", "/other/two/three/four/five/six/base"),
        )
        assertEquals("four/five/six/base", names["w1:p1"])
        assertEquals("four/five/six/base", names["w1:p2"])
    }

    @Test
    fun `a pane with no cwd falls back to its title`() {
        val names = namesOf(
            pane("w1:p1", null, title = "build"),
            pane("w1:p2", "/srv/hyper"),
        )
        assertEquals("build", names["w1:p1"])
        assertEquals("hyper", names["w1:p2"])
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
            pane("w1:p2", "/srv/hyper"),
        )
        assertEquals("scratch", names["w1:p1"])
        assertEquals("hyper", names["w1:p2"])
    }

    @Test
    fun `a trailing slash does not change the name`() {
        assertEquals("hyper", namesOf(pane("w1:p1", "/srv/hyper/"))["w1:p1"])
    }

    @Test
    fun `no panes means no names`() {
        assertEquals(emptyMap<String, String>(), PaneNames.of(emptyList()))
    }
}
