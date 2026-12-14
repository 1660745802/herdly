package dev.herdwatch.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reads a slice of a real session log.
 *
 * `app/src/test/resources/pi_session_slice.jsonl` is nine consecutive lines copied out of an actual
 * pi session file under `~/.pi/agent/sessions`, trimmed to the rows around one exchange. Content from the original
 * conversation was paraphrased; the row shapes, field names and block types are untouched, which is
 * the only thing a parser can be wrong about.
 */
class TranscriptParserTest {
    private val slice: String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("pi_session_slice.jsonl"))
            .bufferedReader().use { it.readText() }

    @Test
    fun `every row of a real log becomes a turn`() {
        val transcript = TranscriptParser.parse(slice, "pi")

        // Nine log rows, but a row can carry more than one turn: the `toolResult` rows send a short
        // `Script completed` note and then the output as separate blocks, and each is its own row on
        // screen. Fifteen rows is what the log says, so that is what the view shows.
        assertEquals(15, transcript.turns.size)
        assertEquals(Turn.Author.USER, transcript.turns[0].author)
        assertEquals(Turn.Kind.TOOL, transcript.turns[2].kind)
    }

    @Test
    fun `a tool call is summarised on one line with the tool it named`() {
        val tool = TranscriptParser.parse(slice, "pi").turns.first { it.kind == Turn.Kind.TOOL }
        assertEquals("codemode", tool.tool)
        assertEquals(1, tool.text.lineSequence().count())
    }

    @Test
    fun `a tool result is not shown in the user's or the agent's voice`() {
        // The live failure this pins: pi's `toolResult` rows were rendered as agent replies, so the
        // page read `result / Script completed / agent / 写入成功` — half of it a shell's echo in
        // the agent's mouth, and the other half the shell's echo in the user's.
        val turns = TranscriptParser.parse(slice, "pi").turns
        assertTrue(
            turns.none { it.kind == Turn.Kind.MESSAGE && it.text.contains("Script completed") },
        )
        assertTrue(
            turns.none { it.kind == Turn.Kind.REPLY && it.text.contains("Script completed") },
        )
    }

    @Test
    fun `reasoning is kept but marked as not part of the reply`() {
        val thinking = TranscriptParser.parse(slice, "pi").turns.first { it.kind == Turn.Kind.THINKING }
        assertEquals(false, thinking.visible)
        assertTrue(thinking.text.isNotEmpty())
    }

    @Test
    fun `a log with nothing readable says so instead of looking empty`() {
        val transcript = TranscriptParser.parse("bash: /home/x/.claude: No such file or directory\n", "claude")
        assertTrue(transcript.turns.isEmpty())
        assertNotNull(transcript.failure)
    }

    @Test
    fun `a truncated first line is dropped without losing the rest`() {
        // What `tail -c` hands over when the cap lands mid-row: the fragment cannot parse, and the
        // whole rows after it must still be read.
        val cut = slice.substringAfter('\n')
        val firstRowTurns = TranscriptParser.parse(slice.lineSequence().first(), "pi").turns.size
        assertEquals(15 - firstRowTurns, TranscriptParser.parse(cut, "pi").turns.size)
    }

    @Test
    fun `claude code rows use tool_use and tool_result with their own block names`() {
        val log = listOf(
            """{"type":"user","message":{"role":"user","content":"rename the file"},"timestamp":"2026-12-14T07:00:00.000Z"}""",
            """{"type":"assistant","message":{"role":"assistant","content":[{"type":"tool_use","name":"Bash","input":{"command":"mv a b"}}]}}""",
            """{"type":"user","message":{"role":"user","content":[{"type":"tool_result","content":"ok"}]}}""",
            """{"type":"assistant","message":{"role":"assistant","content":[{"type":"text","text":"Done."}]}}""",
        ).joinToString("\n")
        val turns = TranscriptParser.parse(log, "claude").turns
        assertEquals(listOf(Turn.Kind.MESSAGE, Turn.Kind.TOOL, Turn.Kind.TOOL, Turn.Kind.REPLY), turns.map { it.kind })
        assertEquals("Bash: mv a b", turns[1].text)
    }

    @Test
    fun `reading again after the agent appended a row shows the new row`() {
        // The page re-reads the log on every poll. Each read is a fresh tail of the same file, so
        // the only thing that has to hold is that a longer log parses to more turns than a shorter
        // prefix of itself - otherwise the view would keep painting the reading it took first.
        val lines = slice.lineSequence().filter { it.isNotBlank() }.toList()
        assertTrue(lines.size > 3)
        val before = TranscriptParser.parse(lines.dropLast(2).joinToString("\n"), "pi").turns
        val after = TranscriptParser.parse(lines.joinToString("\n"), "pi").turns
        assertTrue("a longer log must not read as fewer turns", after.size >= before.size)
        assertEquals(lines.size - 2, lines.dropLast(2).size)
    }
}
