package dev.herdwatch.domain

import dev.herdwatch.i18n.TestStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Reads a synthetic session-log slice. The fixture preserves representative row shapes, field names,
 * and block types without depending on a real agent session or host.
 */
class TranscriptParserTest {
    @Before
    fun installStrings() {
        TestStrings.install()
    }
    private val slice: String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("pi_session_slice.jsonl"))
            .bufferedReader().use { it.readText() }

    @Test
    fun `every row of a real log becomes a turn`() {
        val transcript = TranscriptParser.parse(slice, "pi")

        // Every row of the synthetic slice becomes an on-screen turn — the reading messages, the
        // thinking notes, the tool calls, both halves of each `toolResult`, and the two replies.
        // Pinned to the fixture's own shape: whoever edits the slice updates this number beside it.
        assertEquals(8, transcript.turns.size)
        assertEquals(Turn.Author.USER, transcript.turns[0].author)
        assertEquals(Turn.Kind.TOOL, transcript.turns[2].kind)
    }

    @Test
    fun `the slash-command preamble is not shown as something the person said`() {
        // Claude Code writes a caveat-only row before every slash command. It is a note to the
        // model; as a turn it read as a user bubble full of markup.
        val log = buildString {
            appendLine("""{"type":"user","timestamp":"2026-01-01T00:00:00Z","message":{"role":"user","content":"<local-command-caveat>note to the model</local-command-caveat>"}}""")
            appendLine("""{"type":"user","timestamp":"2026-01-01T00:00:01Z","message":{"role":"user","content":"<command-name>/model</command-name>\n<command-message>model</command-message>"}}""")
        }
        val turns = TranscriptParser.parse(log, "claude").turns
        assertEquals(listOf("/model"), turns.map { it.text })
    }

    @Test
    fun `a tool call is summarised on one line with the tool it named`() {
        val tool = TranscriptParser.parse(slice, "pi").turns.first { it.kind == Turn.Kind.TOOL }
        assertEquals("ReportReader", tool.tool)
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
        val transcript = TranscriptParser.parse("bash: /workspace/.agent: No such file or directory\n", "claude")
        assertTrue(transcript.turns.isEmpty())
        assertNotNull(transcript.failure)
    }

    @Test
    fun `a log of housekeeping rows says how many rows it could not read`() {
        // The shape a real Claude Code session file has before anything was said in it: the rows
        // are well-formed JSON, they are just not conversation. "No readable conversation" and
        // "nothing here at all" are different facts and the reader needs the right one.
        val log = listOf(
            """{"type":"mode","mode":"normal","sessionId":"s-1"}""",
            """{"type":"permission-mode","permissionMode":"auto","sessionId":"s-1"}""",
            """{"type":"last-prompt","leafUuid":"u-1","sessionId":"s-1"}""",
            """{"type":"cost-state","sessionId":"s-1","totalCostUSD":0}""",
        ).joinToString("\n")
        val transcript = TranscriptParser.parse(log, "s-1")
        assertTrue(transcript.turns.isEmpty())
        assertEquals("日志有 4 行，但没有一行是能读的对话。", transcript.failure)
    }

    @Test
    fun `a log with no rows at all is not blamed on unreadable rows`() {
        val transcript = TranscriptParser.parse("", "s-1")
        assertTrue(transcript.turns.isEmpty())
        assertEquals("日志是空的：这个会话还没有任何内容。", transcript.failure)
    }

    @Test
    fun `a truncated first line is dropped without losing the rest`() {
        // What `tail -c` hands over when the cap lands mid-row: the fragment cannot parse, and the
        // nine whole rows after it must still be read as turns.
        val cut = slice.substringAfter('\n')
        assertEquals(7, TranscriptParser.parse(cut, "pi").turns.size)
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
    fun `codex rollouts project envelope messages, commands and replies`() {
        val log = listOf(
            """{"timestamp":"2026-12-16T07:00:00.000Z","type":"session_meta","payload":{"id":"s-1","cwd":"/work"}}""",
            """{"timestamp":"2026-12-16T07:00:01.000Z","type":"event_msg","payload":{"type":"item_completed","item":{"type":"UserMessage","content":[{"type":"Text","text":"list the files"}]}}}""",
            """{"timestamp":"2026-12-16T07:00:02.000Z","type":"event_msg","payload":{"type":"item_completed","item":{"type":"CommandExecution","command":["ls","-la"],"aggregated_output":"total 0","exit_code":0}}}""",
            """{"timestamp":"2026-12-16T07:00:03.000Z","type":"event_msg","payload":{"type":"item_completed","item":{"type":"AgentMessage","content":[{"type":"Text","text":"Empty directory."}]}}}""",
        ).joinToString("\n")
        val turns = TranscriptParser.parse(log, "s-1", agent = "codex").turns
        assertEquals(listOf(Turn.Kind.MESSAGE, Turn.Kind.TOOL, Turn.Kind.REPLY), turns.map { it.kind })
        assertEquals("list the files", turns[0].text)
        assertEquals("bash", turns[1].tool)
        assertTrue(turns[1].text.contains("ls -la"))
        assertTrue(turns[1].text.contains("total 0"))
        assertEquals("Empty directory.", turns[2].text)
    }

    @Test
    fun `codex response items are accepted as an older rollout shape`() {
        val log = listOf(
            """{"timestamp":"2026-12-16T07:00:00.000Z","type":"response_item","payload":{"type":"message","role":"user","content":[{"type":"input_text","text":"hello"}]}}""",
            """{"timestamp":"2026-12-16T07:00:01.000Z","type":"response_item","payload":{"type":"function_call","name":"shell","arguments":"{\"command\":\"pwd\"}"}}""",
            """{"timestamp":"2026-12-16T07:00:02.000Z","type":"response_item","payload":{"type":"message","role":"assistant","content":[{"type":"output_text","text":"hi"}]}}""",
        ).joinToString("\n")
        val turns = TranscriptParser.parse(log, "s-1", agent = "codex").turns
        assertEquals(listOf(Turn.Kind.MESSAGE, Turn.Kind.TOOL, Turn.Kind.REPLY), turns.map { it.kind })
        assertEquals("shell: pwd", turns[1].text)
    }

    @Test
    fun `opencode whole-json transcripts are read, including tool parts`() {
        val log = """{"messages":[
            {"type":"user","text":"open the file","time":{"created":1000}},
            {"type":"assistant","content":[
                {"type":"text","text":"I will read it."},
                {"type":"tool","name":"read","state":{"input":{"path":"a.txt"},"content":[{"type":"text","text":"file body"}]}}
            ],"time":{"created":2000}}
        ]}"""
        val turns = TranscriptParser.parse(log, "s-1", agent = "opencode").turns
        assertEquals(listOf(Turn.Kind.MESSAGE, Turn.Kind.TOOL, Turn.Kind.REPLY), turns.map { it.kind })
        assertEquals("open the file", turns[0].text)
        assertEquals("read", turns[1].tool)
        assertTrue(turns[1].text.contains("file body"))
        assertEquals("I will read it.", turns[2].text)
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
    }

    @Test
    fun `json null fields are ignored rather than rendered as literal null text`() {
        val log = listOf(
            """{"type":"user","timestamp":null,"message":{"role":"user","content":null}}""",
            """{"type":"assistant","timestamp":null,"message":{"role":"assistant","content":[{"type":"text","text":null},{"type":"text","text":"real reply"}]}}""",
        ).joinToString("\n")
        val turns = TranscriptParser.parse(log, "claude").turns
        assertEquals(1, turns.size)
        assertEquals("real reply", turns.single().text)
        assertEquals(null, turns.single().at)
    }
}
