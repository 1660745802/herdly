package dev.herdwatch.domain

/**
 * Keeps older terminal rows across tail-only polls.
 *
 * A quiet poll asks for the last few thousand rows, while a history read may already have brought
 * back a wider window. Replacing the screen text with the narrow poll threw the older rows away and
 * pulled the reader back to the tail. The fresh read is still authoritative for the tail (spinner
 * updates, new output), so we locate where its prefix starts in the previous text and splice it
 * there. If the new screen shares no substantial run with the old one (a cleared pane, a different
 * full-screen program), the fresh text replaces it instead of carrying stale rows forward.
 */
object PaneHistory {
    private val WINDOW_SIZES = intArrayOf(48, 24, 12, 6)

    fun merge(
        previous: String,
        fresher: String,
        maxLines: Int = TerminalGrid.MAX_ROWS,
    ): String {
        if (fresher.isBlank()) return previous
        val bare = toLines(fresher)
        if (previous.isBlank()) return cap(bare, maxLines).joinToString("\n")

        val old = toLines(previous)
        // A wider read is already a superset; replacing is both cheaper and safer than guessing
        // where an older prefix would belong.
        if (bare.size > old.size) return cap(bare, maxLines).joinToString("\n")

        val anchor = findStart(old, bare) ?: return cap(bare, maxLines).joinToString("\n")
        if (anchor <= 0) return cap(bare, maxLines).joinToString("\n")

        val merged = ArrayList<String>(anchor + bare.size)
        merged.addAll(old.subList(0, anchor))
        merged.addAll(bare)
        return cap(merged, maxLines).joinToString("\n")
    }

    /**
     * The index in [old] where [fresh] begins, or null when the two do not overlap.
     *
     * Tries a few positions at the head of [fresh] because the topmost lines can refresh (a status
     * line) even while the rest of the tail is the same screen.
     */
    private fun findStart(old: List<String>, fresh: List<String>): Int? {
        val maxOffset = minOf(24, fresh.size - 1).coerceAtLeast(0)
        for (size in WINDOW_SIZES) {
            if (size > fresh.size) continue
            for (offset in 0..maxOffset) {
                if (offset + size > fresh.size) break
                val window = fresh.subList(offset, offset + size)
                // A window of blank rows says nothing about identity.
                // A prompt or a rule line repeats across unrelated screens; demand real shared text.
                if (window.count { it.isNotBlank() } < 3) continue
                var found = -1
                for (start in old.size - size downTo 0) {
                    if (matches(old, start, window)) {
                        found = start
                        break
                    }
                }
                val anchor = found - offset
                if (found >= 0 && anchor in 0..old.size) return anchor
            }
        }
        return null
    }

    private fun matches(old: List<String>, start: Int, window: List<String>): Boolean {
        for (i in window.indices) {
            if (old[start + i] != window[i]) return false
        }
        return true
    }

    private fun toLines(text: String): List<String> =
        text.removeSuffix("\n").split('\n')

    private fun cap(lines: List<String>, maxLines: Int): List<String> {
        if (maxLines <= 0 || lines.size <= maxLines) return lines
        return lines.subList(lines.size - maxLines, lines.size)
    }
}
