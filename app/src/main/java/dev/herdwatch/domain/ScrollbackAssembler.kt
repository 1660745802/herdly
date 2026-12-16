package dev.herdwatch.domain

/**
 * Splices a `pane.read visible` page onto the older end of the rows we already hold.
 *
 * The host reports scroll offsets from the bottom, so a page at [offset] with [pageLines] rows
 * covers distances `[offset, offset + pageLines.size)`: the last row is the row at distance
 * `offset`, the first row is the oldest (largest) distance. Rows at distances >= `held.size` are
 * new; the rest must agree with the top of [held], which is the check that catches the pane having
 * moved between pages.
 *
 * Returns null when the overlap disagrees (the pane changed or reflowed while paging), so the
 * caller can retry instead of stitching two unrelated screens together.
 */
object ScrollbackAssembler {
    fun prepend(held: List<String>, pageLines: List<String>, offset: Int): List<String>? {
        if (pageLines.isEmpty()) return held
        val newCount = offset + pageLines.size - held.size
        if (newCount <= 0) return held
        val overlapCount = pageLines.size - newCount
        if (overlapCount > 0) {
            if (held.size < overlapCount) return null
            if (pageLines.subList(newCount, pageLines.size) != held.subList(0, overlapCount)) return null
        }
        val merged = ArrayList<String>(held.size + newCount)
        merged.addAll(pageLines.subList(0, newCount))
        merged.addAll(held)
        return merged
    }

    fun lines(text: String): List<String> =
        if (text.isEmpty()) emptyList() else text.removeSuffix("\n").split('\n')
}
