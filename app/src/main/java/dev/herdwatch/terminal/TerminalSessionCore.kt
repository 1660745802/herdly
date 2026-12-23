package dev.herdwatch.terminal

import dev.herdwatch.term.VtScreen
import dev.herdwatch.term.VtSnapshot
import java.security.MessageDigest

/**
 * Long-lived terminal session coordinator.
 *
 * The live VT stream and `pane.read` deliberately stay different sources:
 * - live bytes are the only input allowed to mutate [VtScreen];
 * - `pane.read` is an already-rendered observation used for fallback/history and is never replayed
 *   through the VT parser.
 *
 * Keeping that boundary here prevents the UI from choosing between competing terminal truths and
 * prevents a rendered snapshot from being interpreted a second time as terminal control bytes.
 */
class TerminalSessionCore(
    cols: Int = 80,
    rows: Int = 24,
    private val maxScrollback: Int = DEFAULT_SCROLLBACK,
) {
    private var cols = cols.coerceAtLeast(1)
    private var rows = rows.coerceAtLeast(1)
    private var screen = VtScreen(cols = this.cols, rows = this.rows, maxScrollback = maxScrollback)
    private var state = TerminalCoreState()
    private var liveDirty = false

    fun state(): TerminalCoreState = state

    /**
     * Starts a new pane generation. Events from every previous generation become inert.
     */
    fun attach(paneKey: String, generation: Long = state.generation + 1L): TerminalCoreState {
        if (state.paneKey == paneKey && state.generation == generation) return state
        // A generation is a different terminal, not just a different label. Reusing the old VT
        // buffer would let the first bytes from a reconnected pane append to the dead connection's
        // screen, even when the pane key itself did not change.
        screen = VtScreen(cols = cols, rows = rows, maxScrollback = maxScrollback)
        liveDirty = false
        state = TerminalCoreState(
            paneKey = paneKey,
            generation = generation,
            input = TerminalInputModel(generation = generation),
        )
        return state
    }

    fun setConnection(
        generation: Long,
        connected: Boolean,
        streaming: Boolean,
        unsupported: Boolean = false,
        error: String? = null,
    ): TerminalCoreState {
        if (generation != state.generation) return state
        state = state.copy(
            connected = connected,
            streaming = streaming,
            unsupported = unsupported,
            error = error,
            input = if (!connected && state.input.ownership == InputOwnership.OWNED) {
                state.input.copy(ownership = InputOwnership.LOST, lossReason = error)
            } else {
                state.input
            },
        )
        return state
    }

    fun resize(cols: Int, rows: Int): TerminalCoreState {
        val nextCols = cols.coerceAtLeast(1)
        val nextRows = rows.coerceAtLeast(1)
        if (nextCols == this.cols && nextRows == this.rows) return state
        this.cols = nextCols
        this.rows = nextRows
        screen.resize(this.cols, this.rows)
        val snapshot = state.liveSnapshot?.let { screen.snapshot() }
        if (snapshot != null) {
            liveDirty = false
            state = state.copy(liveSnapshot = snapshot)
        }
        return state
    }

    /**
     * Accepts raw bytes from the live observe channel.
     *
     * A late frame from an older connection is ignored before it can mutate the screen.
     */
    fun onLiveBytes(generation: Long, bytes: ByteArray): TerminalCoreState =
        onLiveBytes(generation, bytes, deferSnapshot = false)

    /**
     * Feeds raw bytes now and leaves the snapshot for [flushLive].
     *
     * Pane frames arrive at PTY speed while the page paints ~30 times a second, so the caller can
     * coalesce many chunks into one snapshot without ever losing or reordering bytes.
     */
    fun onLiveBytes(
        generation: Long,
        bytes: ByteArray,
        deferSnapshot: Boolean,
    ): TerminalCoreState {
        if (generation != state.generation || bytes.isEmpty()) return state
        screen.feed(bytes)
        liveDirty = true
        val unseen = if (state.viewport.followIntent == FollowIntent.FOLLOWING) {
            0
        } else {
            (state.viewport.unseenOutput + 1).coerceAtMost(Int.MAX_VALUE)
        }
        val appCursor = screen.applicationCursorKeys()
        val bracketed = screen.bracketedPaste()
        if (deferSnapshot) {
            if (state.viewport.unseenOutput != unseen ||
                state.error != null ||
                state.applicationCursorKeys != appCursor ||
                state.bracketedPaste != bracketed
            ) {
                state = state.copy(
                    viewport = state.viewport.copy(unseenOutput = unseen),
                    applicationCursorKeys = appCursor,
                    bracketedPaste = bracketed,
                    error = null,
                )
            }
            return state
        }
        return publishLive(state, unseen)
    }

    /** Publishes the coalesced live snapshot, if newer bytes arrived since the last flush. */
    fun flushLive(generation: Long): TerminalCoreState {
        if (generation != state.generation || !liveDirty) return state
        return publishLive(state, state.viewport.unseenOutput)
    }

    private fun publishLive(base: TerminalCoreState, unseen: Int): TerminalCoreState {
        liveDirty = false
        val snapshot = screen.snapshot()
        state = base.copy(
            liveSnapshot = snapshot,
            applicationCursorKeys = snapshot.applicationCursorKeys,
            bracketedPaste = snapshot.bracketedPaste,
            source = TerminalSourceState.Live(snapshot.revision),
            viewport = base.viewport.copy(unseenOutput = unseen),
            error = null,
        )
        return state
    }

    /**
     * Stores a host-rendered observation without feeding it into [VtScreen].
     *
     * A wider history read replaces the previous host window. It is not appended by row-count
     * guesswork; later viewport anchoring can compare [TerminalHistoryWindow.contentFingerprint]
     * and content suffixes while keeping the live VT state untouched.
     */
    fun onPaneSnapshot(
        generation: Long,
        text: String,
        revision: Long,
        requestedLines: Int,
        truncated: Boolean,
        loadedAt: Long,
    ): TerminalCoreState {
        if (generation != state.generation) return state
        val existing = state.historyWindow
        if (revision < existing.revision) return state

        val receivedLines = countLines(text)
        val request = requestedLines.coerceAtLeast(1)
        val exhausted = !truncated && receivedLines < request
        val window = TerminalHistoryWindow(
            text = text,
            requestedLines = request,
            receivedLines = receivedLines,
            truncated = truncated,
            revision = revision,
            contentFingerprint = fingerprint(text),
            loadedAt = loadedAt,
        )
        state = state.copy(
            historyWindow = window,
            history = if (exhausted) TerminalHistoryLoadState.Exhausted else TerminalHistoryLoadState.Idle,
            source = if (state.liveSnapshot == null) {
                TerminalSourceState.PaneSnapshot(revision)
            } else {
                state.source
            },
            error = null,
        )
        return state
    }

    fun historyLoading(requestedLines: Int): TerminalCoreState {
        state = state.copy(
            history = TerminalHistoryLoadState.LoadingOlder(requestedLines.coerceAtLeast(1)),
        )
        return state
    }

    fun historyFailed(requestedLines: Int, message: String): TerminalCoreState {
        state = state.copy(
            history = TerminalHistoryLoadState.Failed(
                requestedLines = requestedLines.coerceAtLeast(1),
                message = message,
            ),
            error = message,
        )
        return state
    }

    fun setFollowIntent(intent: FollowIntent, anchor: ViewportAnchor? = null): TerminalCoreState {
        state = state.copy(
            viewport = state.viewport.copy(
                followIntent = intent,
                anchor = anchor ?: state.viewport.anchor,
                unseenOutput = if (intent == FollowIntent.FOLLOWING) 0 else state.viewport.unseenOutput,
            ),
        )
        return state
    }

    fun setOwnership(ownership: InputOwnership, reason: String? = null, generation: Long = state.generation): TerminalCoreState {
        if (generation != state.generation) return state
        state = state.copy(
            input = state.input.copy(
                ownership = ownership,
                generation = state.generation,
                lossReason = if (ownership == InputOwnership.LOST) reason else null,
            ),
        )
        return state
    }

    fun queueInput(intent: TerminalInputIntent): TerminalCoreState {
        if (intent.generation != state.generation || state.input.ownership != InputOwnership.OWNED) {
            return state
        }
        state = state.copy(
            input = state.input.copy(
                pending = (state.input.pending + intent).takeLast(MAX_PENDING_INPUTS),
                lastReceipt = null,
            ),
        )
        return state
    }

    fun inputReceipt(receipt: TerminalInputReceipt): TerminalCoreState {
        if (receipt.generation != state.generation) return state
        state = state.copy(
            input = state.input.copy(
                pending = state.input.pending.filterNot { it.id == receipt.id },
                lastReceipt = receipt,
            ),
        )
        return state
    }

    companion object {
        const val DEFAULT_SCROLLBACK = 5_000
        private const val MAX_PENDING_INPUTS = 64
    }
}

data class TerminalCoreState(
    val paneKey: String = "",
    val generation: Long = 0L,
    val connected: Boolean = false,
    val streaming: Boolean = false,
    val unsupported: Boolean = false,
    val liveSnapshot: VtSnapshot? = null,
    val applicationCursorKeys: Boolean = false,
    val bracketedPaste: Boolean = false,
    val historyWindow: TerminalHistoryWindow = TerminalHistoryWindow(),
    val viewport: TerminalViewportState = TerminalViewportState(),
    val history: TerminalHistoryLoadState = TerminalHistoryLoadState.Idle,
    val input: TerminalInputModel = TerminalInputModel(),
    val source: TerminalSourceState = TerminalSourceState.None,
    val error: String? = null,
)

enum class FollowIntent {
    FOLLOWING,
    READING_OLDER,
    PAUSED_BY_ACCESSIBILITY,
}

data class TerminalViewportState(
    val followIntent: FollowIntent = FollowIntent.FOLLOWING,
    val anchor: ViewportAnchor? = null,
    val unseenOutput: Int = 0,
)

/**
 * Stable reading position used when a host history window is replaced with a wider one.
 *
 * [contentFingerprint] identifies the line/block the reader was on when possible. The
 * bottom-relative distance is the deterministic fallback when the host has rewritten content.
 */
data class ViewportAnchor(
    val contentFingerprint: String? = null,
    val bottomDistanceRows: Int = 0,
    val alternateScreen: Boolean = false,
)

data class TerminalHistoryWindow(
    val text: String = "",
    val requestedLines: Int = 0,
    val receivedLines: Int = 0,
    val truncated: Boolean = false,
    val revision: Long = 0L,
    val contentFingerprint: String? = null,
    val loadedAt: Long = 0L,
)

sealed interface TerminalHistoryLoadState {
    data object Idle : TerminalHistoryLoadState
    data class LoadingOlder(val requestedLines: Int) : TerminalHistoryLoadState
    data class Failed(val requestedLines: Int, val message: String) : TerminalHistoryLoadState
    data object Exhausted : TerminalHistoryLoadState
}

sealed interface TerminalSourceState {
    data object None : TerminalSourceState
    data class PaneSnapshot(val revision: Long) : TerminalSourceState
    data class Live(val revision: Long) : TerminalSourceState
}

enum class InputOwnership {
    OBSERVE_ONLY,
    REQUESTING,
    OWNED,
    RELEASING,
    LOST,
}

enum class InputKind {
    TEXT,
    KEY,
    PASTE,
}

data class TerminalInputIntent(
    val id: Long,
    val generation: Long,
    val bytes: ByteArray,
    val kind: InputKind,
    val submittedAt: Long,
) {
    override fun equals(other: Any?): Boolean =
        other is TerminalInputIntent &&
            id == other.id &&
            generation == other.generation &&
            bytes.contentEquals(other.bytes) &&
            kind == other.kind &&
            submittedAt == other.submittedAt

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + generation.hashCode()
        result = 31 * result + bytes.contentHashCode()
        result = 31 * result + kind.hashCode()
        result = 31 * result + submittedAt.hashCode()
        return result
    }
}

data class TerminalInputModel(
    val ownership: InputOwnership = InputOwnership.OBSERVE_ONLY,
    val generation: Long = 0L,
    val pending: List<TerminalInputIntent> = emptyList(),
    val lastReceipt: TerminalInputReceipt? = null,
    val lossReason: String? = null,
)

sealed interface TerminalInputReceipt {
    val id: Long
    val generation: Long

    data class Accepted(override val id: Long, override val generation: Long) : TerminalInputReceipt
    data class Refused(
        override val id: Long,
        override val generation: Long,
        val message: String,
    ) : TerminalInputReceipt
    data class Unknown(
        override val id: Long,
        override val generation: Long,
        val message: String? = null,
    ) : TerminalInputReceipt
    data class RemoteEchoed(override val id: Long, override val generation: Long) : TerminalInputReceipt
}

private fun countLines(text: String): Int {
    if (text.isEmpty()) return 0
    var lines = 1
    for (char in text) if (char == '\n') lines++
    return lines
}

private fun fingerprint(text: String): String? {
    if (text.isEmpty()) return null
    val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
    return digest.take(12).joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xFF) }
}
