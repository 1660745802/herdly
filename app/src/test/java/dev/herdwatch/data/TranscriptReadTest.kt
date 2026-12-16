package dev.herdwatch.data

import dev.herdwatch.domain.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parsing of the header + bounded content produced by [dev.herdwatch.domain.TranscriptSource.readCommandFor]. */
class TranscriptReadTest {
    private val userRow = """{"type":"user","message":{"role":"user","content":"first"}}"""
    private val replyRow = """{"type":"assistant","message":{"role":"assistant","content":[{"type":"text","text":"second"}]}}"""
    private val thirdRow = """{"type":"user","message":{"role":"user","content":"third"}}"""

    @Test
    fun `a full read keeps the file cursor and reports whole when the window fits`() {
        val body = listOf(userRow, replyRow, thirdRow).joinToString("\n") + "\n"
        val out = "@@HERDWATCH\t${body.toByteArray().size}\tfull\t/tmp/a.jsonl\n$body"
        val transcript = HerdRepository.TranscriptReadParser.parse(out, "claude", 4096, "claude")!!
        assertEquals(3, transcript.turns.size)
        assertEquals(listOf(Turn.Kind.MESSAGE, Turn.Kind.REPLY, Turn.Kind.MESSAGE), transcript.turns.map { it.kind })
        assertEquals("/tmp/a.jsonl", transcript.filePath)
        assertEquals(body.toByteArray().size.toLong(), transcript.fileBytes)
        assertTrue(transcript.whole)
        assertFalse(transcript.delta)
    }

    @Test
    fun `a full read past the window is not whole`() {
        val body = userRow + "\n"
        val out = "@@HERDWATCH\t${body.toByteArray().size + 10_000}\tfull\t/tmp/a.jsonl\n$body"
        val transcript = HerdRepository.TranscriptReadParser.parse(out, "claude", 512, "claude")!!
        assertFalse(transcript.whole)
    }

    @Test
    fun `a delta read returns only the new turns`() {
        val body = thirdRow + "\n"
        val out = "@@HERDWATCH\t${100 + body.toByteArray().size}\tdelta\t/tmp/a.jsonl\n$body"
        val transcript = HerdRepository.TranscriptReadParser.parse(out, "claude", 4096, "claude")!!
        assertTrue(transcript.delta)
        assertFalse(transcript.whole)
        assertEquals(listOf("third"), transcript.turns.map { it.text })
        assertEquals(100L + body.toByteArray().size, transcript.fileBytes)
    }

    @Test
    fun `an empty delta means caught up rather than a failure`() {
        val out = "@@HERDWATCH\t100\tdelta\t/tmp/a.jsonl\n"
        val transcript = HerdRepository.TranscriptReadParser.parse(out, "claude", 4096, "claude")!!
        assertTrue(transcript.delta)
        assertTrue(transcript.turns.isEmpty())
        assertNull(transcript.failure)
        assertEquals(100L, transcript.fileBytes)
        assertEquals("/tmp/a.jsonl", transcript.filePath)
    }

    @Test
    fun `a half written final row is left for the next delta`() {
        val complete = "$userRow\n$replyRow\n"
        val partial = """{"type":"assistant","message":{"role":"assistant","content":"still typ"""
        val body = complete + partial
        val out = "@@HERDWATCH\t${body.toByteArray().size}\tfull\t/tmp/a.jsonl\n$body"
        val transcript = HerdRepository.TranscriptReadParser.parse(out, "claude", 4096, "claude")!!
        assertEquals(2, transcript.turns.size)
        assertEquals(complete.toByteArray().size.toLong(), transcript.fileBytes)

        // Once the row is complete the next delta starts at the cursor and reads the whole row.
        val finished = thirdRow + "\n"
        val cursor = transcript.fileBytes
        val next = "@@HERDWATCH\t${cursor + finished.toByteArray().size}\tdelta\t/tmp/a.jsonl\n$finished"
        val merged = HerdRepository.TranscriptReadParser.parse(next, "claude", 4096, "claude")!!
        assertEquals(listOf("third"), merged.turns.map { it.text })
        assertEquals(cursor + finished.toByteArray().size, merged.fileBytes)
    }

    @Test
    fun `a final complete row without a trailing newline is consumed`() {
        val body = "$userRow\n$replyRow"
        val out = "@@HERDWATCH\t${body.toByteArray().size}\tfull\t/tmp/a.jsonl\n$body"
        val transcript = HerdRepository.TranscriptReadParser.parse(out, "claude", 4096, "claude")!!
        assertEquals(2, transcript.turns.size)
        assertEquals(body.toByteArray().size.toLong(), transcript.fileBytes)
    }

    @Test
    fun `raw output without a header keeps the old whole-tail path`() {
        val out = "$userRow\n"
        assertNull(HerdRepository.TranscriptReadParser.parse(out, "claude", 4096, "claude"))
    }
}
