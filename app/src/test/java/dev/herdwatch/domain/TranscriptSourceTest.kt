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
