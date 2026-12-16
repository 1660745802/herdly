package dev.herdwatch.ui

/**
 * Drops the padding that fills a captured screen line out to the full terminal width.
 *
 * A pane snapshot is a rectangle: every row carries trailing spaces (often with a background
 * colour) up to the remote 120-column width. On a phone those spaces are the difference between
 * text that wraps naturally and text that looks double-spaced and half-empty. Escape sequences are
 * preserved, so colour survives the trim.
 */
fun trimTrailingSpaces(text: String): String {
    if (text.isEmpty()) return text
    return text.lineSequence().joinToString("\n") { line -> trimLine(line) }
}

/** Removes trailing padding and any escape tail from one line, keeping everything before it. */
private fun trimLine(line: String): String {
    var end = line.length
    while (end > 0) {
        val ch = line[end - 1]
        if (ch == ' ' || ch == '\t' || ch == '\r') {
            end--
            continue
        }
        // An escape sequence that only sets style carries no visible content.
        if (ch.isLetter() || ch == 'm') {
            var start = end - 1
            while (start > 0 && (line[start - 1].isDigit() || line[start - 1] in ";:?[")) start--
            if (start > 0 && line[start - 1].code == 0x1B) {
                end = start - 1
                continue
            }
        }
        break
    }
    return line.substring(0, end)
}

/**
 * Same input, no styling: what the screen says, with the control sequences gone.
 *
 * Used by the "fold decorations" reading mode, which judges a line by its characters — an escape
 * code inside a box-drawing rule would otherwise look like content.
 */
fun stripAnsi(text: String): String {
    if (text.indexOf(Csi.ESC) < 0) return text
    return buildString(text.length) {
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            if (ch != Csi.ESC) {
                append(ch)
                index++
                continue
            }
            when (text.getOrNull(index + 1)) {
                '[' -> {
                    val end = skipCsi(text, index)
                    index = if (end < text.length) end + 1 else end
                }
                ']' -> index = skipOsc(text, index)
                null -> index = text.length
                else -> index += 2
            }
        }
    }
}

/**
 * Escape vocabulary shared by both renderers. Written as code points so no literal in this file has
 * to contain a raw control character.
 */
private object Csi {
    const val ESC = '\u001b'

    const val BEL = 0x07
    const val ST_BACKSLASH = 0x5C
    const val PARAM_END = 0x6D // 'm'
}

/** Index of the byte that ends a CSI sequence (its final character), starting at [escapeIndex]. */
private fun skipCsi(text: String, escapeIndex: Int): Int {
    var end = escapeIndex + 2
    while (end < text.length) {
        val at = text[end]
        if (at.isDigit() || at in ";:?<>=!") end++ else break
    }
    return end
}

/** Index just past an OSC string (ESC ] … BEL, or ESC ] … ESC \), starting at [escapeIndex]. */
private fun skipOsc(text: String, escapeIndex: Int): Int {
    var end = escapeIndex + 2
    while (end < text.length) {
        val at = text[end].code
        if (at == Csi.BEL) return end + 1
        if (at == Csi.ESC.code && text.getOrNull(end + 1)?.code == Csi.ST_BACKSLASH) return end + 2
        end++
    }
    return text.length
}

