package dev.herdwatch.ssh

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import dev.herdwatch.model.AuthType
import dev.herdwatch.model.HostConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/** What the pane page needs to draw one live frame, or to know that it must keep polling. */
data class PaneStreamState(
    val connecting: Boolean = false,
    val streaming: Boolean = false,
    /** This stream owns the pane's input: keys and text go over it, not through the bridge. */
    val controlling: Boolean = false,
    /** The CLI does not know `terminal session observe`: this host must be read the polling way. */
    val unsupported: Boolean = false,
    val error: String? = null,
)

/** One newline-delimited record from `herdr terminal session observe`, already decoded. */
internal class FrameChunk(val bytes: ByteArray, val cols: Int?, val rows: Int?)

/**
 * Raw transport events for the long-lived terminal session coordinator.
 *
 * The stream itself never interprets the pane's bytes: VT semantics live in TerminalSessionCore.
 */
sealed interface PaneTransportEvent {
    val generation: Long

    data class LiveBytes(
        override val generation: Long,
        val bytes: ByteArray,
        val cols: Int?,
        val rows: Int?,
    ) : PaneTransportEvent

    data class Connection(
        override val generation: Long,
        val connecting: Boolean,
        val streaming: Boolean,
        val error: String? = null,
        val unsupported: Boolean = false,
    ) : PaneTransportEvent

    data class Ownership(
        override val generation: Long,
        val controlling: Boolean,
    ) : PaneTransportEvent
}

/**
 * A live, read-only view of one Herdr pane, streamed over a plain SSH exec channel.
 *
 * `pane.read` returns a rendered snapshot with a request in between, so a busy agent's screen moves
 * in three-second steps. `herdr terminal session observe` hands over the pane's real PTY bytes as
 * they are produced, which is the same thing the desktop client sees, and it does so without taking
 * input authority: the app is a second observer, never the terminal's owner. `control` (and
 * `--takeover`) is deliberately unused — owning input is a product decision for a later task.
 *
 * Every failure is recoverable by the caller: [PaneStreamState.streaming] simply stays false and the
 * page keeps its polled snapshot. Nothing here invents output; a stream that cannot start says so
 * through [PaneStreamState.error] and [PaneStreamState.unsupported].
 */
class PaneStream(
    private val scope: CoroutineScope,
    private val config: HostConfig,
    private val paneId: String,
    cols: Int = 80,
    rows: Int = 24,
    /** `control` streams frames AND accepts input; `observe` is read-only by design. */
    private val control: Boolean = false,
    /** Only meaningful with [control]: replace whatever client currently owns the pane's input. */
    private val takeover: Boolean = false,
) {
    private val cols = cols.coerceIn(20, 400)
    private val rows = rows.coerceIn(6, 200)

    private val _state = MutableStateFlow(PaneStreamState())
    val state: StateFlow<PaneStreamState> = _state.asStateFlow()

    /**
     * Raw terminal transport for the new session core. Unlike [state], this never turns PTY bytes
     * back into rendered text, so VT semantics are interpreted exactly once by TerminalSessionCore.
     */
    private val eventChannel = Channel<PaneTransportEvent>(capacity = Channel.UNLIMITED)

    /**
     * Bytes queued for the collector and not yet delivered. Output must reach the VT parser whole
     * and in order, so frames are never dropped; instead the reader pauses while a stalled
     * collector holds too much, which lets SSH flow control push back on the host.
     */
    private val pendingLiveBytes = java.util.concurrent.atomic.AtomicLong(0)
    val events: Flow<PaneTransportEvent> = eventChannel.receiveAsFlow().onEach { event ->
        if (event is PaneTransportEvent.LiveBytes) pendingLiveBytes.addAndGet(-event.bytes.size.toLong())
    }

    // Written on Main, read by the IO reader/pump: without the epoch a reconnect's old channel can
    // publish a frame into the new session's buffer.
    @Volatile
    private var generation = 0L

    @Volatile
    private var session: Session? = null
    @Volatile
    private var channel: ChannelExec? = null
    /** Kept open on purpose: an unset stdin makes JSch send EOF, which can end the CLI with it. */
    @Volatile
    private var stdin: PipedOutputStream? = null

    /**
     * The pane's own geometry, as the producer had it before we touched it.
     *
     * Taking the keyboard to fit a phone must not leave the desktop window at 46 columns: on the way
     * out we hand the size back. Remembered from the first frame that carries one, because that is
     * the pane's real size — asking the bridge would only tell us the layout, not the cell grid.
     */
    @Volatile
    private var originalCols: Int = 0

    @Volatile
    private var originalRows: Int = 0

    /** The writable half: its own exec channel, its own stdin, drained stdout. */
    @Volatile
    private var controlChannel: ChannelExec? = null

    @Volatile
    private var controlStdin: PipedOutputStream? = null

    @Volatile
    private var controlErrors: CappedErrorSink? = null

    @Volatile
    private var controlPipe: PipedInputStream? = null

    private var drainJob: Job? = null

    /**
     * Control lines wait here for the one writer coroutine that owns [controlStdin]. Writing to the
     * pipe directly would block the caller (an 8 KB pipe, or a reader that is gone) and two callers
     * could interleave a line.
     */
    @Volatile
    private var controlQueue: Channel<WriteRequest>? = null

    private var writerJob: Job? = null

    /** Set once release() has begun: the stream no longer accepts input. */
    @Volatile
    private var releasing = false

    /** True once the pane's size may have been changed by us (control opened or a resize sent). */
    @Volatile
    private var sizeLocked = false

    private var readJob: Job? = null

    init {
        start()
    }

    /**
     * True while this stream owns the pane: keys and text must travel over it.
     *
     * A caller that keeps sending through `pane.send_input` while a controller is attached still
     * works, but the two write paths would interleave, and `--takeover` exists precisely so there is
     * one writer. Ownership is published as part of the state, never assumed from the request.
     */
    /**
     * Whether this stream may write to the pane right now.
     *
     * Input is not a rendering concern: a pane that has stopped pushing frames — its agent exited,
     * or the observe half ended while the control half is still open — is still a pane the reader
     * owns and can type into. Gating on [streaming] made the page claim `独占中` and then swallow
     * every keystroke without a word.
     */
    val controls: Boolean
        get() = !releasing && _state.value.controlling && controlStdin != null

    /**
     * Types text as if it came from the keyboard. Control bytes go through [typeBytes].
     *
     * Every input call reports whether the line was written to the control channel; false means the
     * input did not reach the pane and the caller must not show it as sent.
     */
    suspend fun typeText(text: String): Boolean {
        if (text.isEmpty()) return true
        if (!controls) return false
        return writeLine(controlInputLine(text))
    }

    /** Types raw bytes (arrow keys, Ctrl-C): base64 keeps the JSON line printable. */
    suspend fun typeBytes(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return true
        if (!controls) return false
        return writeLine(controlInputBytesLine(bytes))
    }

    /**
     * Tells the pane how big our viewport is.
     *
     * The pane reflows to the last controller's size, so a phone that never resizes would leave the
     * desktop's `120x40` layout in place and wrap every long line at the wrong column.
     */
    suspend fun resizeViewport(
        cols: Int,
        rows: Int,
        cellWidthPx: Int = 0,
        cellHeightPx: Int = 0,
    ): Boolean {
        if (!controls) return false
        val safeCols = cols.coerceIn(20, 400)
        val safeRows = rows.coerceIn(6, 200)
        sizeLocked = true
        return writeLine(controlResizeLine(safeCols, safeRows, cellWidthPx, cellHeightPx))
    }

    /** Moves the pane's own scrollback, for panes whose scrollback belongs to the program. */
    suspend fun scroll(direction: String, lines: Int): Boolean {
        if (lines <= 0) return true
        if (!controls) return false
        return writeLine(controlScrollLine(direction, lines))
    }

    /**
     * Hands input back to whoever owns it next, then closes: leaving the page must not hold it.
     *
     * The pane keeps whatever size the last controller asked for, so a phone that fitted itself to
     * 46 columns would leave the desktop window at 46 columns. Put the producer's geometry back
     * first; a pane we never resized (or never learned the size of) is left exactly as it was.
     */
    fun release() {
        val wasControlling = control && controls
        if (!wasControlling) {
            close()
            return
        }
        releasing = true
        _state.update { it.copy(controlling = false) }
        eventChannel.trySend(PaneTransportEvent.Ownership(generation = generation, controlling = false))
        val gen = generation
        // Detached from the page's scope on purpose: onCleared() runs after viewModelScope is
        // already cancelled, and the hand-back still has to reach the pane and close the channel.
        CoroutineScope(Dispatchers.IO + NonCancellable).launch {
            try {
                if (originalCols > 0 && originalRows > 0 && sizeLocked) {
                    writeLine(controlResizeLine(originalCols, originalRows, 0, 0))
                }
                writeLine(CONTROL_RELEASE_LINE)
                // Closing the queue lets the writer drain what is queued and then close the CLI's stdin.
                controlQueue?.close()
                val chan = controlChannel
                withTimeoutOrNull(RELEASE_WAIT_MILLIS) {
                    while (chan != null && !chan.isClosed) delay(RELEASE_POLL_MILLIS)
                }
            } finally {
                // A newer start() owns the fields now; closing would tear that connection down.
                if (gen == generation) close()
            }
        }
    }

    /**
     * Queues one control line and waits until the writer coroutine has put it on the pipe.
     * False means it did not get there: no control channel, a full queue, a dead pipe or a timeout.
     */
    private suspend fun writeLine(line: String): Boolean {
        val queue = controlQueue ?: return false
        val request = WriteRequest((line + "\n").toByteArray(Charsets.UTF_8))
        if (queue.trySend(request).isFailure) return false
        val written = withTimeoutOrNull(WRITE_TIMEOUT_MILLIS) { request.ack.await() }
        if (written == null) {
            // The caller has already reported this line as not sent. Mark it cancelled so a writer
            // that reaches it later skips it instead of typing it after the user retried.
            request.cancelled.set(true)
            return false
        }
        return written
    }

    /** One line for the writer, and the answer to whoever is waiting for it. */
    private class WriteRequest(val bytes: ByteArray) {
        val ack = CompletableDeferred<Boolean>()
        val cancelled = AtomicBoolean(false)
    }

    /** The retry button: throw away the dead channel and dial again. */
    fun reconnect() {
        close()
        start()
    }

    /** Cancels the reader and closes the channel. Safe to call twice, or after a failure. */
    fun close() {
        generation++
        readJob?.cancel()
        readJob = null
        drainJob?.cancel()
        drainJob = null
        writerJob?.cancel()
        writerJob = null
        controlQueue?.let { queue ->
            queue.close()
            while (true) queue.tryReceive().getOrNull()?.ack?.complete(false) ?: break
        }
        controlQueue = null
        // Tear down JSch channels/session off the calling thread so leaving a pane on Main never
        // blocks waiting for a stalled peer to acknowledge SSH disconnect.
        val oldControlPipe = controlPipe.also { controlPipe = null }
        val oldControlStdin = controlStdin.also { controlStdin = null }
        val oldControlChannel = controlChannel.also { controlChannel = null }
        controlErrors = null
        val oldStdin = stdin.also { stdin = null }
        val oldChannel = channel.also { channel = null }
        val oldSession = session.also { session = null }
        SshCloser.closeAsync {
            runCatching { oldControlPipe?.close() }
            runCatching { oldControlStdin?.close() }
            runCatching { oldControlChannel?.disconnect() }
            runCatching { oldStdin?.close() }
            runCatching { oldChannel?.disconnect() }
            runCatching { oldSession?.disconnect() }
        }
        _state.update { it.copy(connecting = false, streaming = false, controlling = false) }
        eventChannel.trySend(
            PaneTransportEvent.Connection(
                generation = generation,
                connecting = false,
                streaming = false,
            ),
        )
        eventChannel.trySend(
            PaneTransportEvent.Ownership(
                generation = generation,
                controlling = false,
            ),
        )
    }

    private fun start() {
        val gen = ++generation
        releasing = false
        sizeLocked = false
        originalCols = 0
        originalRows = 0
        _state.update {
            it.copy(
                connecting = true,
                streaming = false,
                controlling = false,
                unsupported = false,
                error = null,
            )
        }
        eventChannel.trySend(
            PaneTransportEvent.Connection(
                generation = gen,
                connecting = true,
                streaming = false,
            ),
        )
        readJob = scope.launch(Dispatchers.IO) { read(gen) }
    }

    private suspend fun read(gen: Long) {
        val opened = try {
            dial()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (gen == generation) {
                _state.update {
                    it.copy(connecting = false, streaming = false, error = failure.message)
                }
            }
            return
        }
        if (gen != generation) {
            runCatching { opened.disconnect() }
            return
        }
        session = opened

        val exec = try {
            opened.openChannel("exec") as ChannelExec
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            runCatching { opened.disconnect() }
            if (session === opened) session = null
            if (gen == generation) {
                _state.update { it.copy(connecting = false, streaming = false, error = failure.message) }
            }
            return
        }
        channel = exec

        var frames = 0
        try {
            exec.setCommand(streamCommand())
            val stderr = CappedErrorSink()
            exec.setErrStream(stderr)
            // `observe` reads no commands, but JSch closes a channel's stdin on connect when none is
            // set, and a CLI that sees EOF may decide its observer left. A pipe nobody writes to
            // keeps stdin open for as long as the stream lives.
            val pipe = PipedInputStream(STDIN_PIPE_BYTES)
            val sink = PipedOutputStream(pipe)
            stdin = sink
            exec.setInputStream(pipe)
            exec.connect(CONNECT_TIMEOUT_MILLIS)
            if (gen != generation) return
            // Ownership rides on a second exec channel of the same session. Opening it must never
            // cost us the picture: a host that refuses `control` keeps streaming as an observer,
            // and the page simply keeps sending through the bridge.
            // It is opened after the first frame: that frame carries the pane's size as it was
            // before our `--cols/--rows` (or a later resize) could change it.
            var controlTried = !control
            _state.update {
                it.copy(connecting = false, streaming = true, controlling = false, error = null)
            }
            eventChannel.trySend(
                PaneTransportEvent.Connection(
                    generation = gen,
                    connecting = false,
                    streaming = true,
                ),
            )
            val reader = exec.inputStream.bufferedReader(Charsets.UTF_8)
            while (currentCoroutineContext().isActive && gen == generation) {
                while (pendingLiveBytes.get() > MAX_PENDING_LIVE_BYTES && currentCoroutineContext().isActive && gen == generation) {
                    delay(10)
                }
                val line = readBoundedLine(reader, MAX_ENCODED_CHARS + 4096) ?: break
                val chunk = parseFrameLine(line) ?: continue
                chunk.cols?.let { width ->
                    chunk.rows?.let { height ->
                        if (originalCols == 0 && !sizeLocked && width > 0 && height > 0) {
                            originalCols = width
                            originalRows = height
                        }
                    }
                }
                pendingLiveBytes.addAndGet(chunk.bytes.size.toLong())
                eventChannel.trySend(
                    PaneTransportEvent.LiveBytes(
                        generation = gen,
                        bytes = chunk.bytes,
                        cols = chunk.cols,
                        rows = chunk.rows,
                    ),
                )
                frames++
                if (!controlTried) {
                    controlTried = true
                    sizeLocked = true
                    val owned = openControlChannel(opened, gen)
                    if (owned && gen == generation) {
                        _state.update { it.copy(controlling = true) }
                        eventChannel.trySend(
                            PaneTransportEvent.Ownership(generation = gen, controlling = true),
                        )
                    }
                }
            }
            val status = runCatching { exec.exitStatus }.getOrDefault(-1)
            if (gen == generation) {
                // A positive exit code, or an unknown-subcommand message, with no frame at all is
                // the CLI saying "no such subcommand" (a host running an older Herdr): retrying
                // would burn battery and hide that this pane can only be polled. JSch reports -1
                // until the exit-status message arrives, so -1 is just a dropped stream.
                val text = stderr.text()
                val unsupported = streamIsUnsupported(frames, status, text)
                _state.update {
                    it.copy(
                        streaming = false,
                        controlling = false,
                        unsupported = unsupported,
                        error = text.takeIf { message -> message.isNotEmpty() } ?: it.error,
                    )
                }
                eventChannel.trySend(
                    PaneTransportEvent.Connection(
                        generation = gen,
                        connecting = false,
                        streaming = false,
                        error = _state.value.error,
                        unsupported = unsupported,
                    ),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (gen == generation) {
                _state.update {
                    it.copy(connecting = false, streaming = false, error = failure.message)
                }
            }
        } finally {
            // `disconnect()` closes both the channel and its input stream, and that is what releases
            // the reader blocked in `readLine`. Closing only the pipe left a thread parked in
            // `SocketInputStream.socketRead0` until the host happened to speak.
            runCatching { stdin?.close() }
            stdin = null
            runCatching { exec.disconnect() }
            runCatching { exec.inputStream.close() }
            if (channel === exec) channel = null
            runCatching { opened.disconnect() }
            if (session === opened) session = null
        }
    }

    /**
     * `observe` is the default: a second observer must not be able to type into somebody else's
     * session. `control` is opt-in and only ever used with an explicit warning in the UI, because
     * `--takeover` takes input authority away from the desktop client that may be driving the pane.
     */
    private fun streamCommand(): String {
        val binary = config.herdrCommand.trim().ifEmpty { DEFAULT_BINARY }
        val sessionArg = config.session.trim().takeIf { it.isNotEmpty() }
            ?.let { " --session ${shellQuote(it)}" }
            .orEmpty()
        val inner = "$binary$sessionArg terminal session observe ${shellQuote(paneId)}" +
            " --cols $cols --rows $rows"
        // A non-interactive SSH command gets a minimal PATH, where a herdr installed in ~/.local/bin
        // is invisible; the bridge command pays the same price and answers it the same way.
        return if (binary == DEFAULT_BINARY) "bash -lc ${shellQuote(inner)}" else inner
    }

    /**
     * Opens the writable half and reports whether it is actually attached.
     *
     * Kept separate from the observer so a refusal (`another client owns this terminal`, an older
     * CLI without `control`) degrades to read-only streaming instead of blanking the page. The
     * control channel's own stdout is drained and discarded: its frames, when a host does send
     * them, would duplicate the observer's, and an unread pipe eventually stalls the CLI.
     */
    private fun openControlChannel(opened: Session, gen: Long): Boolean {
        val exec = try {
            opened.openChannel("exec") as ChannelExec
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return false
        }
        return try {
            exec.setCommand(controlCommand())
            val errors = CappedErrorSink()
            exec.setErrStream(errors)
            val pipe = PipedInputStream(STDIN_PIPE_BYTES)
            val sink = PipedOutputStream(pipe)
            exec.setInputStream(pipe)
            exec.connect(CONNECT_TIMEOUT_MILLIS)
            if (gen != generation) {
                runCatching { exec.disconnect() }
                return false
            }
            val queue = Channel<WriteRequest>(CONTROL_QUEUE_LINES)
            controlChannel = exec
            controlStdin = sink
            controlPipe = pipe
            controlErrors = errors
            controlQueue = queue
            writerJob = scope.launch(Dispatchers.IO) { runWriter(queue, sink) }
            drainJob = scope.launch(Dispatchers.IO) {
                val scratch = ByteArray(8 * 1024)
                val stream = exec.inputStream
                while (currentCoroutineContext().isActive && gen == generation) {
                    val read = runCatching { stream.read(scratch) }.getOrDefault(-1)
                    if (read < 0) break
                }
                // The CLI closed the control channel. When that was not our own release, input is
                // no longer reaching the pane: say so, with whatever the CLI said on stderr.
                if (gen == generation && !releasing) {
                    queue.close()
                    val reason = errors.text()
                    _state.update {
                        it.copy(
                            controlling = false,
                            error = reason.takeIf { text -> text.isNotEmpty() } ?: it.error,
                        )
                    }
                    eventChannel.trySend(
                        PaneTransportEvent.Ownership(generation = gen, controlling = false),
                    )
                }
            }
            true
        } catch (cancelled: CancellationException) {
            runCatching { exec.disconnect() }
            throw cancelled
        } catch (failure: Exception) {
            runCatching { exec.disconnect() }
            false
        }
    }

    /** The only code that touches [sink]: lines are written in order, each acknowledged. */
    private suspend fun runWriter(queue: Channel<WriteRequest>, sink: PipedOutputStream) {
        try {
            for (request in queue) {
                if (request.cancelled.get()) {
                    request.ack.complete(false)
                    continue
                }
                val written = try {
                    sink.write(request.bytes)
                    sink.flush()
                    true
                } catch (_: IOException) {
                    false
                }
                request.ack.complete(written)
                if (!written) break
            }
        } finally {
            queue.close()
            while (true) queue.tryReceive().getOrNull()?.ack?.complete(false) ?: break
            // EOF on stdin is how the CLI learns it should exit after its release line.
            runCatching { sink.close() }
        }
    }

    /**
     * The input half, on its own channel.
     *
     * `control --takeover` on the hosts we tested accepts the command and then stays silent: it
     * never painted a frame, while `observe` painted one in half a second. Display and input are
     * therefore two channels on one SSH session - the picture always comes from the observer that
     * demonstrably works, and ownership only decides where keystrokes go.
     */
    private fun controlCommand(): String {
        val binary = config.herdrCommand.trim().ifEmpty { DEFAULT_BINARY }
        val sessionArg = config.session.trim().takeIf { it.isNotEmpty() }
            ?.let { " --session ${shellQuote(it)}" }
            .orEmpty()
        val inner = "$binary$sessionArg terminal session control" +
            (if (takeover) " --takeover" else "") +
            " ${shellQuote(paneId)} --cols $cols --rows $rows"
        return if (binary == DEFAULT_BINARY) "bash -lc ${shellQuote(inner)}" else inner
    }

    /**
     * Dials with the interactive shell's pinning rules, kept deliberately strict.
     *
     * This is a viewer for a pane the user already trusts; a stream that cannot prove the host key
     * is the one that was confirmed must fail instead of quietly accepting a new key. The pin is
     * therefore required — the dialog that creates it belongs to the SSH and bridge pages, and a
     * background viewer is the wrong place to ask.
     */
    private fun dial(): Session {
        val pinned = config.fingerprint?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Host key has not been confirmed")
        var lastSeen: String? = null
        val jsch = JSch()
        jsch.hostKeyRepository = object : HostKeyRepository {
            override fun check(host: String, key: ByteArray): Int {
                lastSeen = fingerprintOf(key)
                return if (lastSeen == pinned) HostKeyRepository.OK else HostKeyRepository.NOT_INCLUDED
            }

            override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
            override fun remove(host: String?, type: String?) = Unit
            override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
            override fun getKnownHostsRepositoryID(): String = "herdwatch-pin"
            override fun getHostKey(): Array<HostKey> = emptyArray()
            override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
        }
        if (config.authType == AuthType.KEY) {
            val keyBytes = config.secret.replace("\r\n", "\n").toByteArray()
            val passphrase = config.passphrase.takeIf { it.isNotBlank() }?.toByteArray()
            try {
                jsch.addIdentity("herdwatch-key", keyBytes, null, passphrase)
            } finally {
                keyBytes.fill(0)
                passphrase?.fill(0)
            }
        }
        // The fallback address is for the same machine reached another way; it is tried only when
        // the primary cannot be reached, never to route around a rejected key or password.
        var lastFailure: JSchException? = null
        for ((index, endpoint) in config.endpoints.withIndex()) {
            lastSeen = null
            val candidate = jsch.getSession(config.user, endpoint.host, endpoint.port)
            applyStrongSshAlgorithms(candidate)
            candidate.setConfig(
                "PreferredAuthentications",
                if (config.authType == AuthType.KEY) "publickey" else "password,keyboard-interactive",
            )
            candidate.serverAliveInterval = 30_000
            candidate.serverAliveCountMax = 3
            if (config.authType == AuthType.PASSWORD) {
                candidate.setConfig("MaxAuthTries", "1")
                candidate.setPassword(config.secret)
                candidate.userInfo = passwordUserInfo(config.secret)
            }
            // Deliberately no socket read timeout: an idle pane can be silent for minutes, and a
            // timeout would tear the observer down between two prompts. Liveness comes from the
            // keepalive above; teardown comes from close(), which drops the channel.
            try {
                candidate.connect(8_000)
            } catch (failure: JSchException) {
                runCatching { candidate.disconnect() }
                lastFailure = failure
                val observed = lastSeen
                val moreAddresses = index < config.endpoints.lastIndex
                if (moreAddresses && observed == null && failure.isUnreachableAddress()) continue
                // A key was *seen* during this attempt, but that is not the same as a key that was
                // *rejected*: the handshake may have got past the host key and failed at auth. Only
                // report a mismatch when the key actually differs from the pin — otherwise a wrong
                // password on a changed-address host reads as a security warning, and the user is
                // told to distrust a machine that is fine.
                if (observed != null && observed != pinned) {
                    throw HostKeyMismatchException(pinned, observed)
                }
                throw failure
            }
            val observed = lastSeen
            if (observed != pinned) {
                runCatching { candidate.disconnect() }
                throw HostKeyMismatchException(pinned, observed ?: "")
            }
            return candidate
        }
        throw lastFailure ?: IllegalStateException("No address to dial")
    }

    private fun fingerprintOf(key: ByteArray): String = sshKeyFingerprint(key)

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private companion object {
        const val CONNECT_TIMEOUT_MILLIS = 12_000
        const val STDIN_PIPE_BYTES = 8 * 1024
        const val CONTROL_QUEUE_LINES = 64
        const val WRITE_TIMEOUT_MILLIS = 5_000L
        const val RELEASE_WAIT_MILLIS = 500L
        const val RELEASE_POLL_MILLIS = 25L
        const val DEFAULT_BINARY = "herdr"
    }
}

private const val MAX_STDERR_BYTES = 4 * 1024

/** Keeps the first few KB of a channel's stderr: enough to show the CLI's message, never unbounded. */
internal class CappedErrorSink(private val limit: Int = MAX_STDERR_BYTES) : OutputStream() {
    private val buffer = ByteArrayOutputStream()

    @Synchronized
    override fun write(b: Int) {
        if (buffer.size() < limit) buffer.write(b)
    }

    @Synchronized
    override fun write(b: ByteArray, off: Int, len: Int) {
        val room = limit - buffer.size()
        if (room > 0) buffer.write(b, off, minOf(len, room))
    }

    @Synchronized
    fun text(): String = buffer.toString(Charsets.UTF_8.name()).trim()
}

/** True when the CLI's stderr says the subcommand itself does not exist. */
internal fun mentionsUnknownCommand(stderr: String): Boolean {
    val text = stderr.lowercase()
    return UNKNOWN_COMMAND_MARKERS.any { it in text }
}

private val UNKNOWN_COMMAND_MARKERS = listOf(
    "unknown subcommand",
    "unknown command",
    "unrecognized subcommand",
    "unrecognized command",
)

/**
 * A stream that ended before its first frame is "this host can only be polled" only when the CLI
 * really failed: a positive exit status, or a message that names an unknown command. JSch reports
 * -1 until the exit-status message arrives, so -1 is a dropped connection, not a verdict.
 */
internal fun streamIsUnsupported(frames: Int, status: Int, stderr: String): Boolean =
    frames == 0 && (status > 0 || mentionsUnknownCommand(stderr))

/** Record keys the CLI has been seen to use for the payload, in the order we try them. */
private val PAYLOAD_KEYS = listOf("data", "bytes", "frame", "chunk")

/** A frame larger than this is not a pane update; refusing it keeps a bad line from filling the heap. */
/**
 * Wire format of the control channel, taken from Herdr's own `TerminalControlCommand`
 * (`src/client/terminal_sessions.rs`): `text` and `bytes` are mutually exclusive, `bytes` is
 * standard base64, and every command is one JSON object per line.
 */
internal fun controlInputLine(text: String): String =
    "{\"type\":\"terminal.input\",\"text\":" + jsonString(text) + "}"

internal fun controlInputBytesLine(bytes: ByteArray): String =
    "{\"type\":\"terminal.input\",\"bytes\":\"" +
        Base64.getEncoder().encodeToString(bytes) + "\"}"

internal fun controlResizeLine(
    cols: Int,
    rows: Int,
    cellWidthPx: Int,
    cellHeightPx: Int,
): String = "{\"type\":\"terminal.resize\",\"cols\":$cols,\"rows\":$rows," +
    "\"cell_width_px\":$cellWidthPx,\"cell_height_px\":$cellHeightPx}"

internal fun controlScrollLine(direction: String, lines: Int): String =
    "{\"type\":\"terminal.scroll\",\"direction\":\"" +
        (if (direction == "up") "up" else "down") + "\",\"lines\":$lines}"

internal const val CONTROL_RELEASE_LINE = "{\"type\":\"terminal.release\"}"

/** Minimal JSON string escaping: quotes, backslashes, newlines and other control characters. */
internal fun jsonString(value: String): String {
    val out = StringBuilder(value.length + 2)
    out.append('"')
    for (ch in value) {
        when {
            ch == '"' -> out.append("\\\"")
            ch == '\\' -> out.append("\\\\")
            ch == '\n' -> out.append("\\n")
            ch == '\r' -> out.append("\\r")
            ch == '\t' -> out.append("\\t")
            ch < ' ' -> out.append("\\u").append(String.format("%04x", ch.code))
            else -> out.append(ch)
        }
    }
    out.append('"')
    return out.toString()
}

private const val MAX_FRAME_BYTES = 1 shl 20

/** Most undelivered output the reader lets pile up before it stops reading the host. */
private const val MAX_PENDING_LIVE_BYTES = 8L shl 20

/**
 * `readLine` with a ceiling. A host that sends one endless line would otherwise grow the string
 * until the app runs out of memory. An over-long line is consumed to its end and reported as an
 * empty line, which the frame parser skips.
 */
internal fun readBoundedLine(reader: java.io.Reader, maxChars: Int): String? {
    val out = StringBuilder()
    var overflow = false
    var any = false
    while (true) {
        val c = reader.read()
        if (c < 0) return if (any) (if (overflow) "" else out.toString()) else null
        any = true
        if (c == '\n'.code) return if (overflow) "" else out.toString().removeSuffix("\r")
        if (!overflow) {
            if (out.length >= maxChars) {
                overflow = true
                out.setLength(0)
            } else {
                out.append(c.toChar())
            }
        }
    }
}

/** Encoded input longer than this cannot decode to a frame we would accept, so it is skipped early. */
private const val MAX_ENCODED_CHARS = 4 shl 20

private const val MAX_FRAME_NESTING = 4

/**
 * One line of `herdr terminal session observe` -> decoded bytes, or null when the line is not a
 * frame (`{"type":"terminal.closed"}`, a log line, a malformed record).
 *
 * Tolerant on purpose: the field names of this protocol are not documented, so the payload is
 * accepted under any of [PAYLOAD_KEYS], at the top level or inside a nested `frame` object, and the
 * window size may arrive as `cols`/`columns`/`width` and `rows`/`height`. Unknown keys are ignored
 * and nothing here throws: one unreadable line must cost one frame, never the stream.
 */
internal fun parseFrameLine(line: String): FrameChunk? {
    val text = line.trim()
    if (text.isEmpty() || text[0] != '{') return null
    val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
    val type = (root["type"] as? JsonPrimitive)?.contentOrNull?.lowercase()
    // A record that names itself something other than a frame (closed, ack, error) is not one.
    if (type != null && !type.contains("frame")) return null
    val nested = root["frame"] as? JsonObject
    val cols = dimension(root, nested, DIMENSION_COLUMNS)
    val rows = dimension(root, nested, DIMENSION_ROWS)
    val encoded = payload(root, 0) ?: return null
    val bytes = decodeBase64(encoded) ?: return null
    return FrameChunk(bytes, cols, rows)
}

private val DIMENSION_COLUMNS = listOf("cols", "columns", "width")
private val DIMENSION_ROWS = listOf("rows", "height")

private fun dimension(root: JsonObject, nested: JsonObject?, keys: List<String>): Int? {
    for (key in keys) {
        val size = number(root[key]) ?: nested?.let { number(it[key]) } ?: continue
        // A screen outside these bounds is not a pane this app could draw; dropping the hint keeps
        // the buffer at the geometry the caller asked for instead of resizing to nonsense.
        if (size in 1..MAX_DIMENSION) return size
    }
    return null
}

private fun number(element: kotlinx.serialization.json.JsonElement?): Int? {
    val primitive = element as? JsonPrimitive ?: return null
    if (primitive.isString) return primitive.contentOrNull?.toIntOrNull()
    return primitive.intOrNull
}

private const val MAX_DIMENSION = 1_000

/**
 * Finds the base64 payload anywhere it has been seen: directly under one of [PAYLOAD_KEYS], or one
 * level (a few levels, in practice) inside a nested object such as `{"frame":{"data":"..."}}`.
 */
private fun payload(node: JsonObject, depth: Int): String? {
    if (depth > MAX_FRAME_NESTING) return null
    for (key in PAYLOAD_KEYS) {
        when (val value = node[key]) {
            is JsonPrimitive -> {
                if (value.isString) value.contentOrNull?.takeIf { it.isNotEmpty() }?.let { return it }
            }
            is JsonObject -> payload(value, depth + 1)?.let { return it }
            else -> Unit
        }
    }
    return null
}

/**
 * Standard base64 first, then the URL-safe alphabet — the sender may use either and both decode to
 * the same bytes. The MIME decoder is deliberately not a fallback: it ignores invalid characters,
 * which would turn a garbage line into a handful of bytes and paint noise on the screen.
 */
private fun decodeBase64(value: String): ByteArray? {
    // Checked before the whitespace strip, which would otherwise copy an oversized value first.
    if (value.length > MAX_ENCODED_CHARS + 4096) return null
    val clean = value.filterNot { it.isWhitespace() }
    if (clean.isEmpty() || clean.length > MAX_ENCODED_CHARS) return null
    for (decoder in listOf(Base64.getDecoder(), Base64.getUrlDecoder())) {
        val bytes = try {
            decoder.decode(clean)
        } catch (_: IllegalArgumentException) {
            continue
        }
        if (bytes.isEmpty() || bytes.size > MAX_FRAME_BYTES) return null
        return bytes
    }
    return null
}
