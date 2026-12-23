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
    private const val MAX_OFFSET = 64
    private const val TAIL_WINDOW = 512

    fun merge(
        previous: String,
        fresher: String,
        maxLines: Int = TerminalGrid.MAX_ROWS,
    ): String {
        if (fresher.isBlank()) return previous
        val bare = toLines(fresher)
        if (previous.isBlank()) return cap(bare, maxLines).joinToString("\n")

        val old = toLines(previous)
        // A wider read that actually contains the previous buffer is authoritative. A wider
        // read that does NOT contain it (a scrollback page from a different window of the same
        // pane) must still be spliced, not used to throw away older rows.
        if (bare.size >= old.size && endsWith(bare, old)) {
            return cap(bare, maxLines).joinToString("\n")
        }
        if (old.size > bare.size && endsWith(old, bare)) {
            // The fresh tail is already the newest part of the loaded history.
            return cap(old, maxLines).joinToString("\n")
        }

        val anchor = findStart(old, bare) ?: findTailAnchor(old, bare)
        if (anchor == null) {
            // No substantial overlap anywhere: a cleared pane or a different full-screen program.
            return cap(bare, maxLines).joinToString("\n")
        }
        if (anchor <= 0) return cap(bare, maxLines).joinToString("\n")
        if (anchor >= old.size) return cap(bare, maxLines).joinToString("\n")

        val merged = ArrayList<String>(anchor + bare.size)
        merged.addAll(old.subList(0, anchor))
        merged.addAll(bare)
        return cap(merged, maxLines).joinToString("\n")
    }

    private fun endsWith(longer: List<String>, suffix: List<String>): Boolean {
        if (suffix.size > longer.size) return false
        val start = longer.size - suffix.size
        for (i in suffix.indices) {
            if (longer[start + i] != suffix[i]) return false
        }
        return true
    }

    /**
     * Aligns the two buffers from the bottom when the top of the fresh screen was redrawn.
     *
     * A TUI can repaint its header/status rows every poll while the bottom of the screen stays
     * the same. The head-anchored search misses those, and replacing the whole buffer threw away
     * every older row that had been loaded. Using the common suffix keeps the old prefix and lets
     * the fresh screen replace only the rows it owns.
     */
    private fun findTailAnchor(old: List<String>, fresh: List<String>): Int? {
        val limit = minOf(old.size, fresh.size, TAIL_WINDOW)
        var k = 0
        while (k < limit && old[old.size - 1 - k] == fresh[fresh.size - 1 - k]) k++
        if (k == 0) return null
        val window = fresh.subList(fresh.size - k, fresh.size)
        if (window.count { it.isNotBlank() } < 3) return null
        val oldIndex = old.size - k
        val freshIndex = fresh.size - k
        val anchor = oldIndex - freshIndex
        // If the fresh read is longer than the old one, the overlap starts before the old
        // buffer's beginning. The rows before the shared suffix are real old history: keep them
        // and splice the whole fresh buffer after that prefix instead of dropping the prefix.
        return if (anchor >= 0) anchor else oldIndex
    }

    /**
     * The index in [old] where [fresh] begins, or null when the two do not overlap.
     *
     * Tries a few positions at the head of [fresh] because the topmost lines can refresh (a status
     * line) even while the rest of the tail is the same screen.
     */
    private fun findStart(old: List<String>, fresh: List<String>): Int? {
        val maxOffset = minOf(MAX_OFFSET, fresh.size - 1).coerceAtLeast(0)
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
                if (found >= 0) {
                    // When fresh matches a substantial interior block of old at an earlier index
                    // than its own offset (found < offset), fresh already extends further back than
                    // old (e.g. a wider history read whose top row repainted). Returning 0 replaces
                    // old with fresh instead of falling through to findTailAnchor and duplicating.
                    if (anchor < 0) return 0
                    if (anchor <= old.size) return anchor
                }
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
