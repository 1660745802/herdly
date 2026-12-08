package dev.herdwatch.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaneStreamLifecycleTest {
    @Test fun `exit status -1 before the first frame is a dropped stream, not an old CLI`() {
        assertFalse(streamIsUnsupported(frames = 0, status = -1, stderr = ""))
    }

    @Test fun `positive exit status before any frame means unsupported`() {
        assertTrue(streamIsUnsupported(frames = 0, status = 2, stderr = ""))
    }

    @Test fun `unknown subcommand text means unsupported even without a status`() {
        assertTrue(streamIsUnsupported(0, -1, "error: unrecognized subcommand 'observe'"))
        assertTrue(mentionsUnknownCommand("herdr: Unknown command: terminal"))
        assertFalse(mentionsUnknownCommand("connection reset"))
    }

    @Test fun `a stream that produced frames is never unsupported`() {
        assertFalse(streamIsUnsupported(frames = 3, status = 1, stderr = "unknown command"))
    }

    @Test fun `stderr sink keeps only the first bytes`() {
        val sink = CappedErrorSink(limit = 8)
        sink.write("0123456789abc".toByteArray(), 0, 13)
        sink.write('x'.code)
        assertEquals("01234567", sink.text())
    }

    @Test fun `shell exit needs a real status`() {
        assertNull(shellExitStatus(-1))
        assertEquals(0, shellExitStatus(0))
        assertEquals(130, shellExitStatus(130))
    }

    @Test fun `a drop during channel open is not a permanent refusal`() {
        assertFalse(isShellRefusal(java.io.IOException("session is down")))
        assertFalse(isShellRefusal(com.jcraft.jsch.JSchException("channel is not opened.")))
        assertTrue(isShellRefusal(com.jcraft.jsch.JSchException("channel request: administratively prohibited")))
    }
}
