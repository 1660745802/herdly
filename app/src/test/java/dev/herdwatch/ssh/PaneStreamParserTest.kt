package dev.herdwatch.ssh

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

/**
 * The observe protocol's field names are not documented, so these cases are the contract the stream
 * tolerates: a known shape works, a shrunken or reworded one still works, and anything that is not a
 * frame is dropped instead of painted.
 */
class PaneStreamParserTest {

    private fun standard(bytes: ByteArray): String = Base64.getEncoder().withoutPadding().encodeToString(bytes)

    @Test
    fun `frame with data key decodes to its bytes`() {
        val bytes = "hello\r\nworld".toByteArray(Charsets.UTF_8)
        val line = """{"type":"terminal.frame","data":"${standard(bytes)}","revision":7}"""

        val chunk = parseFrameLine(line)

        requireNotNull(chunk)
        assertArrayEquals(bytes, chunk.bytes)
        assertNull(chunk.cols)
        assertNull(chunk.rows)
    }

    @Test
    fun `url safe alphabet decodes to the same bytes as standard`() {
        // 0xfb 0xff is "+/8=" in the standard alphabet and "-_8=" in the URL-safe one.
        val bytes = byteArrayOf(0xfb.toByte(), 0xff.toByte())
        val urlSafe = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        assertEquals("-_8", urlSafe)

        val chunk = parseFrameLine("""{"type":"terminal.frame","bytes":"$urlSafe"}""")

        requireNotNull(chunk)
        assertArrayEquals(bytes, chunk.bytes)
    }

    @Test
    fun `payload nested inside a frame object is found`() {
        val bytes = "\u001b[31mred".toByteArray(Charsets.UTF_8)
        val line = """{"type":"terminal.frame","frame":{"data":"${standard(bytes)}","cols":132,"rows":43}}"""

        val chunk = parseFrameLine(line)

        requireNotNull(chunk)
        assertArrayEquals(bytes, chunk.bytes)
        assertEquals(132, chunk.cols)
        assertEquals(43, chunk.rows)
    }

    @Test
    fun `window size is taken from alternate key names`() {
        val line = """{"type":"terminal.frame","chunk":"${standard("x".toByteArray())}","columns":"100","height":30}"""

        val chunk = parseFrameLine(line)

        requireNotNull(chunk)
        assertEquals(100, chunk.cols)
        assertEquals(30, chunk.rows)
    }

    @Test
    fun `closed record is not a frame`() {
        assertNull(parseFrameLine("""{"type":"terminal.closed"}"""))
        // A closed record that carried a payload would still be a close, not a frame.
        assertNull(parseFrameLine("""{"type":"terminal.closed","data":"${standard("x".toByteArray())}"}"""))
    }

    @Test
    fun `records of other types are not frames`() {
        assertNull(parseFrameLine("""{"type":"terminal.ack","data":"${standard("x".toByteArray())}"}"""))
    }

    @Test
    fun `garbage never throws`() {
        assertNull(parseFrameLine(""))
        assertNull(parseFrameLine("   "))
        assertNull(parseFrameLine("plain log line"))
        assertNull(parseFrameLine("{"))
        assertNull(parseFrameLine("""{"type":"terminal.frame"}"""))
        assertNull(parseFrameLine("""{"type":"terminal.frame","data":42}"""))
        // Valid JSON, no payload anywhere.
        assertNull(parseFrameLine("""{"type":"terminal.frame","frame":{"cols":80}}"""))
    }

    @Test
    fun `invalid base64 is dropped instead of decoded`() {
        assertNull(parseFrameLine("""{"type":"terminal.frame","data":"!!!!not base64!!!!"}"""))
        assertNull(parseFrameLine("""{"type":"terminal.frame","data":"$!$"}"""))
        // A single leftover character cannot encode even one byte.
        assertNull(parseFrameLine("""{"type":"terminal.frame","data":"?"}"""))
        assertNull(parseFrameLine("""{"type":"terminal.frame","data":""}"""))
    }

    @Test
    fun `oversized frame is refused`() {
        val huge = standard(ByteArray(2 shl 20))
        assertNull(parseFrameLine("""{"type":"terminal.frame","data":"$huge"}"""))
    }
}
