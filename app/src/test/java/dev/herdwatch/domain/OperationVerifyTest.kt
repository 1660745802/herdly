package dev.herdwatch.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationVerifyTest {
    private val key = "h:1"

    @Test fun uncertainWriteLocksThePageUntilSomebodyVerifies() {
        val state = OperationState()
        val started = state.begin(key)
        assertNotNull(started)
        state.finish(key, started!!.id, "没有回执", uncertain = true)
        assertEquals(true, state.record(key)?.verificationRequired)
        assertNull("一个不确定的写入不能开始第二个", state.begin(key))
    }

    @Test fun verifiedReleasesTheLockWithoutInventingARecord() {
        val state = OperationState()
        val started = state.begin(key) ?: error("begin")
        state.finish(key, started.id, "没有回执", uncertain = true)
        state.verified(key)
        assertFalse(state.record(key)?.verificationRequired ?: true)
        assertFalse(state.record(key)?.uncertain ?: true)
        assertNotNull("核对后必须能再发一次", state.begin(key))
    }

    @Test fun verifiedKeepsAnInFlightWriteLocked() {
        val state = OperationState()
        state.begin(key)
        state.verified(key)
        assertTrue("亲手核对不能替一个还在飞的写入作证", state.record(key)?.inFlight ?: false)
    }

    @Test fun verifiedOnAnUnknownKeyIsANoOp() {
        val state = OperationState()
        state.verified("nobody")
        assertNull(state.record("nobody"))
    }
}

class OperationSettleTest {
    private val key = "h:1"

    @Test fun aConfirmedWriteClearsTheOldNotice() {
        val state = OperationState()
        val first = state.begin(key) ?: error("begin")
        state.finish(key, first.id, "没有回执", uncertain = true)
        state.verified(key)
        val second = state.begin(key) ?: error("begin after verify")
        state.finish(key, second.id, "最后一步没有回执", uncertain = false)
        state.settle(key)
        // Cleared means absent, not blank: the page decides whether to draw its strip from
        // `notice != null`, and an empty string drew a lamp and a button with no sentence.
        assertNull(state.record(key)?.notice)
        assertFalse(state.record(key)?.verificationRequired ?: true)
    }

    @Test fun settleNeverTouchesAnInFlightWrite() {
        val state = OperationState()
        val record = state.begin(key) ?: error("begin")
        state.finish(key, record.id, "等待回执", uncertain = false)
        // A new write replaces the record wholesale, notice included: `begin` is the only writer
        // that may drop a notice, because the thing it described is over.
        state.begin(key)
        assertNull(state.record(key)?.notice)
        state.settle(key)
        assertNull("in-flight writes are not settled by a stale receipt", state.record(key)?.notice)
    }

    @Test fun settleOnAnAlreadyCleanRecordIsANoOp() {
        val state = OperationState()
        state.settle(key)
        assertNull(state.record(key))
    }

    // A write whose result is unknown locks every later write until evidence moves on. When the
    // screen never moves (an agent stuck on one line) that condition never fires, so the lock has
    // to have a human door: `verified` after the user confirms, `settle` after a write the host
    // accepted. Without one the page wedges and every control looks broken.

    @Test fun aHumanConfirmationIsTheOnlyDoorOutOfAStuckScreen() {
        val state = OperationState()
        val record = state.begin(key) ?: error("begin")
        state.finish(key, record.id, "没有回执", uncertain = true, blocked = null)
        // Nothing about the screen changed, so `observe` never clears it. Only `verified` does.
        assertNull(state.begin(key))
        state.verified(key)
        // Confirming does not erase the record; it replaces the "check the remote state" demand
        // with the acknowledgement that the check happened.
        assertFalse(state.record(key)?.verificationRequired ?: true)
        assertNotNull(state.begin(key))
    }

    @Test fun aFreshWriteCarriesNoStaleNotice() {
        val state = OperationState()
        val record = state.begin(key) ?: error("begin")
        state.finish(key, record.id, "上一次没有回执", uncertain = true)
        state.verified(key)
        state.begin(key)
        assertNull("a new write must not inherit the old one's message", state.record(key)?.notice)
    }
}
