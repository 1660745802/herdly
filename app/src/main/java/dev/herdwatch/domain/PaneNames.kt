package dev.herdwatch.domain

import dev.herdwatch.model.HerdPane

/**
 * Names for shell panes that tell siblings apart.
 *
 * A shell pane has no agent name, so its row used the last directory of its cwd. On a real host
 * (ubuntu, 2026-12-14) that produced three rows called `base` and two called `hyper` in one
 * workspace — five panes, two names, and the only thing distinguishing them was a pane id like
 * `pA`, which is the least meaningful string on the row. The path below the name was already
 * printed, but it ellipsised from the right, so the part that differed (`miui/` in one, nothing
 * in the other) was exactly the part that got cut.
 *
 * So the name grows just far enough into the path to be a suffix no sibling shares, and stops.
 * `…/hyper/frameworks/base` and `…/hyper/miui/frameworks/base` become `hyper/frameworks/base` and
 * `miui/frameworks/base`: the first needs one more segment because `frameworks/base` is a suffix of
 * both, the second does not, and a row that was already unique gains nothing at all.
 */
object PaneNames {

    /**
     * How many trailing path segments a name may take.
     *
     * Past this the name stops growing even if a sibling still agrees with it, because a row has
     * room for a name, not for a path. Two panes that agree this far back stay identical, and the
     * pane id printed beside the name is what tells them apart.
     */
    private const val MAX_SEGMENTS = 4

    /**
     * @param panes the panes of ONE tab. Siblings are judged inside a tab, because the group
     *   heading already says which tab these are — `base` in `project` and `base` in `main` are
     *   not a collision the reader needs the row to resolve.
     * @return pane id -> name, for every pane given. Panes with no cwd fall back to their title.
     */
    fun of(panes: List<HerdPane>): Map<String, String> {
        if (panes.isEmpty()) return emptyMap()
        val segments = panes.associate { pane -> pane.id to split(pane.cwd) }
        val taken = mutableMapOf<String, Int>()
        for (pane in panes) {
            val parts = segments[pane.id].orEmpty()
            if (parts.isEmpty()) continue
            // Grow one segment at a time until no other pane in the tab ends with the same tail.
            var depth = 1
            while (depth < parts.size && depth < MAX_SEGMENTS && collides(panes, segments, pane.id, parts, depth)) {
                depth++
            }
            // Still indistinguishable at the depth a row can afford: two panes in the same directory
            // have no different name to give, and the caller's id is the truth. A path repeated
            // verbatim on both rows only pretends the rows differ.
            if (collides(panes, segments, pane.id, parts, depth)) continue
            taken[pane.id] = depth
        }
        return panes.associate { pane ->
            val parts = segments[pane.id].orEmpty()
            val depth = taken[pane.id]
            pane.id to when {
                // No path is no name, but a path that could not be told apart is worse than an id:
                // the title would be the same string on both rows again.
                parts.isEmpty() -> pane.title.ifBlank { pane.id }
                depth == null -> pane.id
                else -> parts.takeLast(depth).joinToString("/")
            }
        }
    }

    /** True when some OTHER pane in the tab would produce the same tail of [depth] segments. */
    private fun collides(
        panes: List<HerdPane>,
        segments: Map<String, List<String>>,
        id: String,
        parts: List<String>,
        depth: Int,
    ): Boolean {
        val tail = parts.takeLast(depth)
        return panes.any { other ->
            other.id != id &&
                segments[other.id]?.takeLast(depth) == tail
        }
    }

    /** `/a/b/c/` -> [a, b, c]; a blank or root path yields an empty list. */
    private fun split(cwd: String?): List<String> =
        cwd?.split('/')?.filter { it.isNotBlank() }.orEmpty()
}
