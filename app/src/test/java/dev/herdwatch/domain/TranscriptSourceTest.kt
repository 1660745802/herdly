package dev.herdwatch.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one-line shell command that reads a session log.
 *
 * Two things must hold and neither is visible on a phone when it breaks: the log path must be quoted
 * (a project directory name contains spaces, parentheses and backslashes — Claude Code's project
 * slugs are built from the cwd, so they inherit every character in it), and a cap that lands
 * mid-file must keep the NEWEST rows, not the oldest.
 */
class TranscriptSourceTest {

    @Test
    fun `a path source is read tail-first under the byte cap`() {
        val command = TranscriptSource.commandFor(
            TranscriptSource.Ref("agent", "path", "/var/lib/agent/sessions/sample.jsonl"),
            cwd = null,
            maxBytes = 1000,
        )!!
        assertTrue(command, command.startsWith("tail -c 1000 -- "))
        assertTrue(command, command.contains("'/var/lib/agent/sessions/sample.jsonl'"))
    }

    @Test
    fun `a claude id is looked up in the project directory first, then anywhere`() {
        val command = TranscriptSource.commandFor(
            TranscriptSource.Ref("claude", "id", "session-0001"),
            cwd = "/work/sample_project",
            maxBytes = 2048,
        )!!
        assertTrue(command, command.contains("\"${'$'}HOME/.claude/projects\"/'-work-sample_project'/'session-0001.jsonl'"))
        assertTrue(command.contains("find"))
        assertTrue(command.contains("session-0001"))
    }

    @Test
    fun `codex and pi session ids resolve under their home session directories`() {
        val codex = TranscriptSource.commandFor(
            TranscriptSource.Ref("codex", "id", "019c-abc"),
            cwd = "/work",
            maxBytes = 4096,
        )!!
        assertTrue(codex, codex.contains("\"${'$'}HOME/.codex/sessions\""))
        assertTrue(codex, codex.contains("'rollout-*019c-abc*.jsonl'"))
        assertTrue(codex, codex.contains("tail -c 4096"))

        val pi = TranscriptSource.commandFor(
            TranscriptSource.Ref("pi", "id", "pi-123"),
            cwd = "/work",
            maxBytes = 4096,
        )!!
        assertTrue(pi, pi.contains("\"${'$'}HOME/.pi/agent/sessions\""))
        assertTrue(pi, pi.contains("'*pi-123*.jsonl'"))
    }

    @Test
    fun `a project slug is the cwd with its path separators and dots flattened`() {
        // Underscores survive: Claude Code only rewrites the separators and the dots, and the
        // earlier expectation here was my guess, not its behaviour.
        assertEquals("-srv-sample_project", TranscriptSource.slugFor("/srv/sample_project"))
        assertEquals("-opt-demo-app", TranscriptSource.slugFor("/opt/demo/app/"))
        assertEquals("-opt-demo-app-1-2", TranscriptSource.slugFor("/opt/demo.app.1.2"))
        assertEquals("-data-performance-test", TranscriptSource.slugForDots("/data/performance_test"))
        // A slug is a directory name, so it must not smuggle a separator back in.
        val awkward = TranscriptSource.slugFor("/media/sf robot/x (1)")
        assertFalse(awkward, awkward.contains('/'))
    }

    @Test
    fun `incremental read commands carry a cursor and a header marker`() {
        val command = TranscriptSource.readCommandFor(
            TranscriptSource.Ref("claude", "id", "session-0001"),
            cwd = "/work/sample_project",
            maxBytes = 2048,
            agentKind = "claude",
            afterPath = "/home/u/.claude/projects/-work-sample_project/session-0001.jsonl",
            afterBytes = 1234L,
        )!!
        assertTrue(command, command.contains("@@HERDWATCH"))
        assertTrue(command, command.contains("wc -c"))
        assertTrue(command, command.contains("mode=delta"))
        // The cursor is spliced as a literal: `$((afterBytes + 1))` would read an unset shell
        // variable (0) and make every delta read start at byte 1.
        assertTrue(command, command.contains("start=1235\n"))
        assertFalse(command, command.contains("afterBytes"))
        assertTrue(command, command.contains("tail -c +\"\$start\""))
        assertTrue(command, command.contains("head -c \$((s - start + 1))"))
        assertTrue(command, command.contains("'/home/u/.claude/projects/-work-sample_project/session-0001.jsonl'"))
    }

    @Test
    fun `a missing session ref falls back to the newest log for that CLI`() {
        val claude = TranscriptSource.readCommandFor(null, "/work/demo", 1024, "claude")!!
        assertTrue(claude, claude.contains("ls -t"))
        assertTrue(claude, claude.contains("-name '*.jsonl'"))
        assertTrue(claude, claude.contains("-work-demo"))

        val pi = TranscriptSource.readCommandFor(null, null, 1024, "pi")!!
        assertTrue(pi, pi.contains(".pi/agent/sessions"))
        assertTrue(pi, pi.contains("ls -t"))

        // A shell pane has no agent log to fall back to.
        assertEquals(null, TranscriptSource.readCommandFor(null, null, 1024, "shell"))
    }

    @Test
    fun `an explicit path read never searches other files as a fallback`() {
        val command = TranscriptSource.readCommandFor(
            TranscriptSource.Ref("claude", "path", "/tmp/one log.jsonl"),
            cwd = "/work",
            maxBytes = 512,
            agentKind = "claude",
        )!!
        assertTrue(command, command.contains("printf '%s\\n' '/tmp/one log.jsonl'"))
        assertFalse(command, command.contains("-name"))
        assertFalse(command, command.contains("mode=delta"))
    }

    @Test
    fun `a value that could break out of the command is quoted, not trusted`() {
        val command = TranscriptSource.commandFor(
            TranscriptSource.Ref("claude", "id", "x'; rm -rf ~; echo '"),
            cwd = "/tmp",
            maxBytes = 10,
        )!!
        // Every apostrophe in the id is spliced the way a shell requires — quote, backslash, quote,
        // quote — so the injected `; rm -rf ~;` stays inside one string and never becomes a word.
        val spliced = "'" + "\\" + "''"
        assertTrue(command, command.contains("'x" + spliced + "; rm -rf ~; echo " + spliced + ".jsonl'"))
    }
}
