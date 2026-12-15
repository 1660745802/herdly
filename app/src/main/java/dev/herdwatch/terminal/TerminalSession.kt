package dev.herdwatch.terminal

import dev.herdwatch.domain.GridRow
import dev.herdwatch.domain.TerminalGrid

/**
 * A terminal pane's durable UI state.
 *
 * This is deliberately transport-agnostic: a live `PaneStream` frame, a polled `pane.read`
 * snapshot, and a local optimistic input all become [TerminalEvent]s and are reduced here. The UI
 * never has to decide whether `liveText` or `detail.text` is the truth.
 */
data class TerminalSessionState(
    val paneKey: String = "",
    val rows: List<GridRow> = emptyList(),
    val revision: Long = 0L,
    val connected: Boolean = false,
    val streaming: Boolean = false,
    val input: TerminalInputState = TerminalInputState.ReadOnly,
    val history: TerminalHistoryState = TerminalHistoryState.Idle,
    val following: Boolean = true,
    val firstVisibleRow: Int = 0,
    val unseenOutput: Int = 0,
    val pendingInputs: List<PendingInput> = emptyList(),
    val lastReceipt: InputReceipt? = null,
    val error: String? = null,
) {
    val rowCount: Int get() = rows.size
}

sealed interface TerminalInputState {
    data object ReadOnly : TerminalInputState
    data object TakeoverAvailable : TerminalInputState
    data class TakeoverActive(val keyboardVisible: Boolean) : TerminalInputState
    data class Lost(val reason: String?) : TerminalInputState
}

sealed interface TerminalHistoryState {
    data object Idle : TerminalHistoryState
    data class LoadingOlder(val requestedRows: Int) : TerminalHistoryState
    data class Failed(val message: String, val requestedRows: Int) : TerminalHistoryState
    data object Exhausted : TerminalHistoryState
}

data class PendingInput(
    val id: Long,
    val text: String,
    val submittedAt: Long,
)

sealed interface InputReceipt {
    val id: Long

    data class Accepted(override val id: Long) : InputReceipt
    data class Refused(override val id: Long, val message: String) : InputReceipt
    data class Unknown(override val id: Long, val message: String?) : InputReceipt
}

sealed interface TerminalEvent {
    data class Attach(val paneKey: String) : TerminalEvent
    data class Connection(val connected: Boolean, val streaming: Boolean, val error: String? = null) : TerminalEvent
    data class InputMode(val state: TerminalInputState) : TerminalEvent

    /** Full or partial terminal content accepted from the remote side. */
    data class Snapshot(
        val text: String,
        val revision: Long,
        val isHistoryRead: Boolean = false,
        /** Number of rows requested from the host for this history read. */
        val requestedRows: Int = 0,
    ) : TerminalEvent

    data class FollowChanged(val following: Boolean, val firstVisibleRow: Int) : TerminalEvent
    data class HistoryLoading(val requestedRows: Int) : TerminalEvent
    data class HistoryFailed(val requestedRows: Int, val message: String) : TerminalEvent

    /**
     * Local optimistic echo. It is intentionally visible before the transport responds; otherwise a
     * successful key press can reach the remote PTY while the phone appears to have ignored it.
     */
    /**
     * A keystroke the reader pressed, echoed locally at once.
     *
     * Separate from [InputQueued] because a control byte has no glyph: it is applied to the last row
     * the way a terminal would (backspace removes a cell, Enter starts a line), but it is never
     * printed as text and never staged as a draft.
     */
    data class Keystroke(val bytes: String) : TerminalEvent

    data class InputQueued(val input: PendingInput) : TerminalEvent
    data class InputAccepted(val id: Long) : TerminalEvent
    data class InputRefused(val id: Long, val message: String) : TerminalEvent
    data class InputUnknown(val id: Long, val message: String? = null) : TerminalEvent
}

/** Pure state reducer; safe to exercise entirely with synthetic JVM tests. */
object TerminalSessionReducer {

    fun reduce(state: TerminalSessionState, event: TerminalEvent): TerminalSessionState = when (event) {
        is TerminalEvent.Attach -> {
            if (state.paneKey == event.paneKey) state
            else TerminalSessionState(paneKey = event.paneKey)
        }

        is TerminalEvent.Connection -> state.copy(
            connected = event.connected,
            streaming = event.streaming,
            error = event.error,
            input = if (!event.connected && state.input is TerminalInputState.TakeoverActive) {
                TerminalInputState.Lost(event.error)
            } else {
                state.input
            },
        )

        is TerminalEvent.InputMode -> state.copy(input = event.state)

        is TerminalEvent.Snapshot -> applySnapshot(state, event)

        is TerminalEvent.FollowChanged -> state.copy(
            following = event.following,
            firstVisibleRow = event.firstVisibleRow.coerceAtLeast(0),
            unseenOutput = if (event.following) 0 else state.unseenOutput,
        )

        is TerminalEvent.HistoryLoading -> state.copy(
            history = TerminalHistoryState.LoadingOlder(event.requestedRows.coerceAtLeast(1)),
        )

        is TerminalEvent.HistoryFailed -> state.copy(
            history = TerminalHistoryState.Failed(event.message, event.requestedRows.coerceAtLeast(1)),
        )

        is TerminalEvent.InputQueued -> state.copy(
            rows = optimisticEcho(state.rows, event.input.text),
            pendingInputs = (state.pendingInputs + event.input).takeLast(MAX_PENDING_INPUTS),
            lastReceipt = null,
        )

        is TerminalEvent.Keystroke -> state.copy(rows = applyKeystroke(state.rows, event.bytes))

        is TerminalEvent.InputAccepted -> state.copy(
            pendingInputs = state.pendingInputs.filterNot { it.id == event.id },
            lastReceipt = InputReceipt.Accepted(event.id),
        )

        is TerminalEvent.InputRefused -> state.copy(
            pendingInputs = state.pendingInputs.filterNot { it.id == event.id },
            lastReceipt = InputReceipt.Refused(event.id, event.message),
        )

        is TerminalEvent.InputUnknown -> state.copy(
            pendingInputs = state.pendingInputs.filterNot { it.id == event.id },
            lastReceipt = InputReceipt.Unknown(event.id, event.message),
        )
    }

    private fun applySnapshot(
        state: TerminalSessionState,
        event: TerminalEvent.Snapshot,
    ): TerminalSessionState {
        // Older transport responses are never allowed to repaint newer terminal content.
        if (event.revision < state.revision) return state

        val parsed = TerminalGrid.parse(event.text).takeLast(TerminalGrid.MAX_ROWS)
        val grew = parsed.size > state.rows.size
        val history = if (event.isHistoryRead) {
            val request = event.requestedRows.coerceAtLeast(1)
            if (parsed.size < request) TerminalHistoryState.Exhausted else TerminalHistoryState.Idle
        } else {
            state.history
        }

        val added = (parsed.size - state.rows.size).coerceAtLeast(0)
        return state.copy(
            rows = parsed,
            revision = event.revision,
            history = history,
            // Remote content is authoritative. Any accepted/rejected inputs have already left the
            // pending list; outstanding optimistic inputs stay tracked until their own receipt.
            unseenOutput = when {
                state.following -> 0
                grew -> state.unseenOutput + added
                else -> state.unseenOutput
            },
            error = null,
        )
    }

    /**
     * Minimal optimistic echo used only until the remote frame/snapshot arrives.
     *
     * We append printable text to the last row and honour line breaks. Raw escape/control bytes are
     * deliberately not invented into glyphs; their visual result belongs to the remote terminal.
     */
    private fun optimisticEcho(rows: List<GridRow>, text: String): List<GridRow> {
        if (text.isEmpty() || text.any { it == '\u001B' || (it.code < 0x20 && it != '\n' && it != '\r' && it != '\t') }) {
            return rows
        }

        val lines = rowsToLines(rows).toMutableList()
        if (lines.isEmpty()) lines += ""

        val chunks = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        lines[lines.lastIndex] = lines.last() + chunks.first()
        for (chunk in chunks.drop(1)) lines += chunk

        return linesToRows(lines)
    }

    /**
     * Applies a keystroke the way the remote terminal will, without printing bytes as text.
     *
     * Only the cases where a phone reader presses a key and looks at the screen are modelled:
     * backspace removes a cell, Enter opens a new line. Escape sequences (arrows, mode switches) are
     * left entirely to the remote echo, because guessing where a cursor ends up after an arrow key
     * would be a lie on screen — and a lie that then contradicts the very next frame.
     */
    private fun applyKeystroke(rows: List<GridRow>, bytes: String): List<GridRow> {
        if (bytes.isEmpty()) return rows
        val lines = rowsToLines(rows).toMutableList()
        if (lines.isEmpty()) lines += ""
        var changed = false
        for (byte in bytes) {
            when {
                byte == '\u007F' || byte == '\b' -> {
                    val last = lines[lines.lastIndex]
                    if (last.isNotEmpty()) {
                        lines[lines.lastIndex] = last.dropLast(1)
                        changed = true
                    }
                }
                byte == '\r' || byte == '\n' -> {
                    lines += ""
                    changed = true
                }
                // Any escape sequence starts with ESC; everything after it belongs to the remote.
                byte == '\u001B' -> return if (changed) linesToRows(lines) else rows
                byte.code < 0x20 -> Unit
                else -> {
                    lines[lines.lastIndex] = lines.last() + byte
                    changed = true
                }
            }
        }
        return if (changed) linesToRows(lines) else rows
    }

    private fun rowsToLines(rows: List<GridRow>): List<String> =
        rows.map { row -> row.runs.joinToString(separator = "") { it.text } }

    private fun linesToRows(lines: List<String>): List<GridRow> =
        lines.takeLast(TerminalGrid.MAX_ROWS).map(TerminalGrid::parseRow)

    private const val MAX_PENDING_INPUTS = 64
}
