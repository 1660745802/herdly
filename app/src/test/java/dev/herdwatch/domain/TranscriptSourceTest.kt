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
            TranscriptSource.Ref("pi", "path", "/home/u/.pi/agent/sessions/--mnt--/a.jsonl"),
            cwd = null,
            maxBytes = 1000,
        )!!
        assertTrue(command, command.startsWith("tail -c 1000 -- "))
        assertTrue(command, command.contains("'/home/u/.pi/agent/sessions/--mnt--/a.jsonl'"))
    }

    @Test
    fun `a claude id is looked up in the project directory first, then anywhere`() {
        val command = TranscriptSource.commandFor(
            TranscriptSource.Ref("claude", "id", "97aa4c42-0a61-4c9e-a394-da28d3d31c77"),
            cwd = "/data/performance_test",
            maxBytes = 2048,
        )!!
        assertTrue(command, command.contains("\"${'$'}HOME/.claude/projects\"/'-data-performance_test'/'97aa4c42-0a61-4c9e-a394-da28d3d31c77.jsonl'"))
        assertTrue(command.contains("find"))
        assertTrue(command.contains("97aa4c42-0a61-4c9e-a394-da28d3d31c77"))
    }

    @Test
    fun `a project slug is the cwd with its path separators and dots flattened`() {
        // Underscores survive: Claude Code only rewrites the separators and the dots, and the
        // earlier expectation here was my guess, not its behaviour.
        assertEquals("-data-performance_test", TranscriptSource.slugFor("/data/performance_test"))
        assertEquals("-mnt-data-hyper", TranscriptSource.slugFor("/mnt/data/hyper/"))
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
