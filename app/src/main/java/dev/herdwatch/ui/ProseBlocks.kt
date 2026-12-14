package dev.herdwatch.ui

/**
 * Splits an agent's reply into blocks a phone can actually show.
 *
 * The alternative — `AnnotatedString` with bold spans for `**` — was tried and thrown away: a
 * heading, a list and a table each need their own line height, their own spacing, and in the table's
 * case their own scrolling. Spans cannot do that; blocks can.
 *
 * Markdown is read the way agents actually write it, which is narrower than CommonMark: fenced code,
 * headings, bullet and numbered lists, pipe tables, quotes, rules, and inline emphasis/code/links. A
 * construct that is not recognised stays literal text, because a half-rendered `| a | b |` is worse
 * than the pipes it started with.
 */
internal sealed interface ProseBlock {
    /** A run of lines that flow together: paragraphs, the items of one list, one heading. */
    data class Lines(val kind: LineKind, val items: List<String>, val ordered: Boolean = false) : ProseBlock

    /** A fenced block. [language] is whatever the fence said, for the header row. */
    data class Code(val text: String, val language: String? = null) : ProseBlock

    /** The first row is the header. [align] is `l`, `c` or `r` per column. */
    data class Table(val header: List<String>, val rows: List<List<String>>, val align: String) : ProseBlock

    data class Rule(val text: String? = null) : ProseBlock

    enum class LineKind { HEADING, PARAGRAPH, ITEM, QUOTE }
}

internal object ProseMarkdown {

    fun parse(text: String): List<ProseBlock> {
        val blocks = ArrayList<ProseBlock>()
        val lines = text.lines()
        var i = 0
        val paragraph = StringBuilder()
        val items = ArrayList<String>()
        var listOrdered = false
        var quote = StringBuilder()

        fun flushParagraph() {
            if (paragraph.isNotEmpty()) {
                blocks += ProseBlock.Lines(ProseBlock.LineKind.PARAGRAPH, listOf(paragraph.toString().trim()))
                paragraph.clear()
            }
        }
        fun flushItems() {
            if (items.isNotEmpty()) {
                blocks += ProseBlock.Lines(ProseBlock.LineKind.ITEM, items.toList(), listOrdered)
                items.clear()
            }
        }
        fun flushQuote() {
            if (quote.isNotEmpty()) {
                blocks += ProseBlock.Lines(ProseBlock.LineKind.QUOTE, listOf(quote.toString().trim()))
                quote.clear()
            }
        }
        fun flushAll() {
            flushParagraph(); flushItems(); flushQuote()
        }

        while (i < lines.size) {
            val raw = lines[i]
            val line = raw.trimEnd()

            // A fence opens until its matching closing fence; an unclosed one runs to the end of the
            // reply, which is what the CLI itself shows while the agent is still writing.
            if (line.trimStart().startsWith("```")) {
                flushAll()
                val language = line.trim().removePrefix("```").trim().ifBlank { null }
                val body = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                    if (body.isNotEmpty()) body.append('\n')
                    body.append(lines[i])
                    i++
                }
                if (i < lines.size) i++ // the closing fence
                blocks += ProseBlock.Code(body.toString(), language)
                continue
            }

            if (line.isBlank()) {
                flushAll()
                i++
                continue
            }

            if (isTableHeader(lines, i)) {
                flushAll()
                val header = cells(lines[i])
                val align = alignmentRow(lines[i + 1], header.size)
                val rows = ArrayList<List<String>>()
                i += 2
                while (i < lines.size && lines[i].contains('|') && lines[i].isNotBlank()) {
                    rows += cells(lines[i])
                    i++
                }
                blocks += ProseBlock.Table(header, rows, align)
                continue
            }

            // A borderless table: the row before a lone dashed rule is the header, and the rule is
            // the separator. Without this the pair collapses into one over-long paragraph line.
            if (i > 0 && looksLikeBorderlessHeader(lines[i - 1], line) && blocks.isNotEmpty()) {
                val last = blocks.last()
                if (last is ProseBlock.Lines && last.kind == ProseBlock.LineKind.PARAGRAPH) {
                    blocks.removeAt(blocks.lastIndex)
                    val header = cells(lines[i - 1])
                    val rows = ArrayList<List<String>>()
                    val width = header.size
                    i++
                    while (i < lines.size && lines[i].contains('|') && lines[i].isNotBlank() && !isAllDashes(lines[i])) {
                        // A row of the same table may be missing its last empty cell; pad rather than
                        // shift every value one column left.
                        rows += cells(lines[i]).let { it + List((width - it.size).coerceAtLeast(0)) { "" } }
                        i++
                    }
                    blocks += ProseBlock.Table(header, rows, "l".repeat(width))
                    continue
                }
            }

            val heading = HEADING.matchEntire(line)
            if (heading != null) {
                flushAll()
                blocks += ProseBlock.Lines(
                    ProseBlock.LineKind.HEADING,
                    listOf(heading.groupValues[2].trim()),
                )
                i++
                continue
            }

            if (RULE.matches(line.trim())) {
                flushAll()
                blocks += ProseBlock.Rule()
                i++
                continue
            }

            val bullet = BULLET.matchEntire(line)
            if (bullet != null) {
                flushParagraph(); flushQuote()
                if (items.isNotEmpty() && listOrdered) flushItems()
                listOrdered = false
                items += bullet.groupValues[1]
                i++
                continue
            }
            val numbered = NUMBERED.matchEntire(line)
            if (numbered != null) {
                flushParagraph(); flushQuote()
                if (items.isNotEmpty() && !listOrdered) flushItems()
                listOrdered = true
                // The number is kept: a reply that says "do 3, then 1" must not be renumbered.
                items += numbered.groupValues[1] + ". " + numbered.groupValues[2]
                i++
                continue
            }

            if (line.trimStart().startsWith(">")) {
                flushParagraph(); flushItems()
                if (quote.isNotEmpty()) quote.append('\n')
                quote.append(line.trimStart().removePrefix(">").trimStart())
                i++
                continue
            }

            // An indented continuation of the current list item, as agents write multi-line bullets.
            if (items.isNotEmpty() && (raw.startsWith("  ") || raw.startsWith('\t'))) {
                items[items.lastIndex] = items.last() + "\n" + line.trim()
                i++
                continue
            }

            // A paragraph is one thought. An agent that hard-wraps its own prose at the terminal
            // width (pi does) hands over a break every 80 characters, and a log read on a phone is
            // narrower than that width was: keeping those breaks makes every line break early and
            // leaves a ragged margin the reader has to re-read around. The layout re-breaks it.
            flushItems(); flushQuote()
            if (paragraph.isNotEmpty()) paragraph.append(' ')
            paragraph.append(line.trimStart())
            i++
        }
        flushAll()
        return blocks
    }

    /** A separator row made only of dashes, pipes and colons — the other half of a borderless table. */
    private fun isAllDashes(line: String): Boolean =
        line.isNotBlank() && line.all { it == '|' || it == '-' || it == ':' || it.isWhitespace() } &&
            line.any { it == '-' }

    /**
     * A dashed line under a line-shaped row means the agent drew a table with no header row.
     *
     * Seen live in a pi reply: `章节 | 内容` followed by `------- | -------`. The first column was read
     * as `章节 | 内容` — one cell holding the separator — and the second column never existed, so a
     * two-column table rendered as a single stubborn line. Per the markdown rules a header and its
     * separator cannot have different cell counts, so this line is a row plus a rule, not a header.
     */
    private fun looksLikeBorderlessHeader(previous: String, separator: String): Boolean {
        if (!separator.contains('|') || !separator.contains('-')) return false
        if (SEPARATOR.matches(separator)) return false
        return cells(previous).size > 1 && cells(separator).size == 1 && isAllDashes(separator)
    }

    private val HEADING = Regex("""^(#{1,6})\s+(.+)$""")
    private val RULE = Regex("""^([-*_])(\s*\1){2,}$""")
    private val BULLET = Regex("""^\s*[-*+]\s+(.*)$""")
    private val NUMBERED = Regex("""^\s*(\d{1,3})[.)]\s+(.*)$""")

    /** `| a | b |` split into cells, with the optional edge pipes removed. */
    private fun cells(line: String): List<String> {
        var body = line.trim()
        if (body.startsWith("|")) body = body.substring(1)
        if (body.endsWith("|")) body = body.dropLast(1)
        // A pipe inside inline code belongs to the code, not the table.
        return body.split(Regex("""(?<!`)\|(?!`)""")).map { it.trim().let(::unwrapCell) }
    }

    /**
     * A cell the agent wrapped in bold markers.
     *
     * Seen live: a pi reply wrote its header cells as `**CCB 评审内容要点**（表格）`, and the reader saw
     * the asterisks — inside a table cell there is no room to argue about weight, and the text the
     * agent meant is the text without them.
     */
    private fun unwrapCell(cell: String): String =
        // A cell has one weight and one style, so emphasis inside it cannot be shown by contrast —
        // it can only show up as its own punctuation. The markers are therefore removed wherever
        // they wrap a whole phrase, not merely the two ends of the cell.
        cell.replace(Regex("""\*\*(.+?)\*\*"""), "$1").replace(Regex("""__(.+?)__"""), "$1").trim()

    private fun isTableHeader(lines: List<String>, at: Int): Boolean {
        if (at + 1 >= lines.size) return false
        if (!lines[at].contains('|')) return false
        val separator = lines[at + 1].trim()
        if (!separator.contains('|') && !separator.contains('-')) return false
        return SEPARATOR.matches(separator) && cells(separator).isNotEmpty()
    }

    private val SEPARATOR = Regex("""^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?$""")

    /** `l`/`c`/`r` per column, taken from the `:---:` markers; `l` when unspecified. */
    private fun alignmentRow(line: String, columns: Int): String {
        val marks = cells(line).map { cell ->
            when {
                cell.startsWith(":") && cell.endsWith(":") -> 'c'
                cell.endsWith(":") -> 'r'
                else -> 'l'
            }
        }
        return buildString {
            for (index in 0 until columns) append(marks.getOrElse(index) { 'l' })
        }
    }
}
