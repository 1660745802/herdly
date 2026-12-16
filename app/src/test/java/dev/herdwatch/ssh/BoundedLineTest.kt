package dev.herdwatch.ssh

import java.io.StringReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BoundedLineTest {
    @Test
    fun `reads lines and strips carriage return`() {
        val r = StringReader("one\r\ntwo\nlast")
        assertEquals("one", readBoundedLine(r, 100))
        assertEquals("two", readBoundedLine(r, 100))
        assertEquals("last", readBoundedLine(r, 100))
        assertNull(readBoundedLine(r, 100))
    }

    @Test
    fun `an over-long line is consumed and reported empty without losing the next line`() {
        val r = StringReader("x".repeat(500) + "\nnext\n")
        assertEquals("", readBoundedLine(r, 100))
        assertEquals("next", readBoundedLine(r, 100))
    }
}
