package dev.herdwatch.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shapes agents actually write into a reply.
 *
 * Markdown without a renderer is what a terminal shows: `**bold**` with the stars, `| a | b |` with
 * the pipes. This covers the constructs that appear in every other reply — a fence, a heading, a
 * list, a table — and the one rule that matters when a construct is not recognised: it stays
 * literal rather than being half-rendered.
 */
class ProseMarkdownTest {

    @Test
    fun `a fenced block keeps its language and its inner lines verbatim`() {
        val blocks = ProseMarkdown.parse("before\n```kotlin\nval a = 1\n\nval b = 2\n```\nafter")
        val code = blocks.filterIsInstance<ProseBlock.Code>().single()
        assertEquals("kotlin", code.language)
        assertEquals("val a = 1\n\nval b = 2", code.text)
        assertEquals(2, blocks.filterIsInstance<ProseBlock.Lines>().size)
    }

    @Test
    fun `an unclosed fence runs to the end, as it does while the agent is still writing`() {
        val code = ProseMarkdown.parse("```\nstill going").filterIsInstance<ProseBlock.Code>().single()
        assertEquals("still going", code.text)
        assertEquals(null, code.language)
    }

    @Test
    fun `headings are their own block and keep their level`() {
        val heading = ProseMarkdown.parse("## What changed\nbody").first()
        assertEquals(ProseBlock.LineKind.HEADING, (heading as ProseBlock.Lines).kind)
        assertEquals("What changed", heading.items.single())
    }

    @Test
    fun `consecutive bullets are one list and a sub-bullet joins its parent`() {
        val block = ProseMarkdown.parse("- one\n- two\n  continued\n\n- three").filterIsInstance<ProseBlock.Lines>().first()
        assertEquals(ProseBlock.LineKind.ITEM, block.kind)
        assertEquals(listOf("one", "two\ncontinued"), block.items)
    }

    @Test
    fun `a numbered list keeps the numbers the agent wrote`() {
        val block = ProseMarkdown.parse("3. third\n1. first").filterIsInstance<ProseBlock.Lines>().single()
        assertTrue(block.ordered)
        assertEquals(listOf("3. third", "1. first"), block.items)
    }

    @Test
    fun `a table is read as columns, not as pipes`() {
        val table = ProseMarkdown.parse(
            "| item | time |\n|---|--:|\n| parse | 12ms |\n| render | 8ms |",
        ).filterIsInstance<ProseBlock.Table>().single()
        assertEquals(listOf("item", "time"), table.header)
        assertEquals(listOf(listOf("parse", "12ms"), listOf("render", "8ms")), table.rows)
        assertEquals("lr", table.align)
    }

    @Test
    fun `a row of pipes inside a paragraph is not mistaken for a table`() {
        val blocks = ProseMarkdown.parse("use a | b to mean or\nbut this is prose")
        assertTrue(blocks.none { it is ProseBlock.Table })
    }

    @Test
    fun `prose hard-wrapped by the agent is rejoined and left to the layout to break`() {
        // pi wraps its own replies at the terminal width, and a log read on a phone is narrower than
        // that width was. Keeping the original breaks would put a short ragged line every 80 chars
        // and fight the screen it is being read on.
        val wrapped = "first half of a sentence" + "\n" + "second half"
        val block = ProseMarkdown.parse(wrapped).filterIsInstance<ProseBlock.Lines>().single()
        assertEquals(listOf("first half of a sentence second half"), block.items)
    }

    @Test
    fun `a bold table cell shows its text, not its markers`() {
        val table = ProseMarkdown.parse("| **章节** | 内容 |" + "\n" + "|---|---|" + "\n" + "| **一、问题** | ok |")
            .filterIsInstance<ProseBlock.Table>().single()
        assertEquals(listOf("章节", "内容"), table.header)
        assertEquals(listOf(listOf("一、问题", "ok")), table.rows)
    }

    @Test
    fun `a horizontal rule is a rule`() {
        assertTrue(ProseMarkdown.parse("a\n\n---\n\nb").any { it is ProseBlock.Rule })
    }
}
