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
import dev.herdwatch.term.VtScreen
import dev.herdwatch.term.VtSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.ByteArrayOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.security.MessageDigest
import java.util.Base64

/** What the pane page needs to draw one live frame, or to know that it must keep polling. */
data class PaneStreamState(
    val snapshot: VtSnapshot? = null,
    val connecting: Boolean = false,
    val streaming: Boolean = false,
    /** The CLI does not know `terminal session observe`: this host must be read the polling way. */
    val unsupported: Boolean = false,
    val error: String? = null,
    /** Bumped for every published snapshot, so the page can key a `remember` on the frame. */
    val revision: Long = 0L,
)

/** One newline-delimited record from `herdr terminal session observe`, already decoded. */
internal class FrameChunk(val bytes: ByteArray, val cols: Int?, val rows: Int?)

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
) {
    private val cols = cols.coerceIn(20, 400)
    private val rows = rows.coerceIn(6, 200)

    private val _state = MutableStateFlow(PaneStreamState())
    val state: StateFlow<PaneStreamState> = _state.asStateFlow()

    /** Replaced on every dial: a reconnected stream must not paint over the dead session's screen. */
    @Volatile
    private var screen = VtScreen(this.cols, this.rows, SCROLLBACK_LINES)

    @Volatile
    private var dirty = false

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

    private var readJob: Job? = null
    private var pumpJob: Job? = null

    init {
        start()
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
        pumpJob?.cancel()
        pumpJob = null
        dirty = false
        runCatching { stdin?.close() }
        stdin = null
        runCatching { channel?.disconnect() }
        channel = null
        runCatching { session?.disconnect() }
        session = null
        _state.update { it.copy(connecting = false, streaming = false) }
    }

    private fun start() {
        val gen = ++generation
        val buffer = VtScreen(cols, rows, SCROLLBACK_LINES)
        screen = buffer
        dirty = false
        _state.update {
            it.copy(
                snapshot = buffer.snapshot(),
                connecting = true,
                streaming = false,
                unsupported = false,
                error = null,
                revision = it.revision + 1,
            )
        }
        startPump(gen, buffer)
        readJob = scope.launch(Dispatchers.IO) { read(gen, buffer) }
    }

    /**
     * Frames arrive at PTY speed; the page can paint 30 a second. Coalescing on a dirty flag is the
     * same pump the interactive terminal uses, so both pages take frames on one cadence.
     */
    private fun startPump(gen: Long, buffer: VtScreen) {
        pumpJob = scope.launch {
            while (isActive && gen == generation) {
                delay(FRAME_MILLIS)
                if (!dirty) continue
                dirty = false
                val shot = buffer.snapshot()
                _state.update { it.copy(snapshot = shot, revision = it.revision + 1) }
            }
        }
    }

    private suspend fun read(gen: Long, buffer: VtScreen) {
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
            exec.setCommand(observeCommand())
            val stderr = ByteArrayOutputStream()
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
            _state.update { it.copy(connecting = false, streaming = true, error = null) }
            val reader = exec.inputStream.bufferedReader(Charsets.UTF_8)
            while (currentCoroutineContext().isActive && gen == generation) {
                val line = reader.readLine() ?: break
                val chunk = parseFrameLine(line) ?: continue
                chunk.cols?.let { width -> chunk.rows?.let { height -> buffer.resize(width, height) } }
                buffer.feed(chunk.bytes)
                dirty = true
                frames++
            }
            val status = runCatching { exec.exitStatus }.getOrDefault(-1)
            if (gen == generation) {
                // An exit code with no frame at all is the CLI saying "no such subcommand" (a host
                // running an older Herdr), not a transient failure: retrying would burn battery and
                // hide the fact that this pane can only be polled.
                _state.update {
                    it.copy(streaming = false, unsupported = frames == 0 && status != 0)
                }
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
            runCatching { stdin?.close() }
            stdin = null
            runCatching { exec.disconnect() }
            if (channel === exec) channel = null
            runCatching { opened.disconnect() }
            if (session === opened) session = null
        }
    }

    /**
     * `observe` only: a second observer must not be able to type into somebody else's session, and
     * `--takeover` would steal authority from the desktop client that may be driving this pane.
     */
    private fun observeCommand(): String {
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
            jsch.addIdentity(
                "herdwatch-key",
                config.secret.replace("\r\n", "\n").toByteArray(),
                null,
                config.passphrase.takeIf { it.isNotBlank() }?.toByteArray(),
            )
        }
        // The fallback address is for the same machine reached another way; it is tried only when
        // the primary cannot be reached, never to route around a rejected key or password.
        var lastFailure: JSchException? = null
        for ((index, endpoint) in config.endpoints.withIndex()) {
            lastSeen = null
            val candidate = jsch.getSession(config.user, endpoint.host, endpoint.port)
            candidate.setConfig("StrictHostKeyChecking", "yes")
            candidate.setConfig("server_host_key", HOST_KEY_ALGORITHMS)
            candidate.setConfig(
                "PreferredAuthentications",
                if (config.authType == AuthType.KEY) "publickey" else "password",
            )
            candidate.serverAliveInterval = 30_000
            candidate.serverAliveCountMax = 3
            if (config.authType == AuthType.PASSWORD) candidate.setPassword(config.secret)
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
                if (observed != null) throw HostKeyMismatchException(pinned, observed)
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

    private fun fingerprintOf(key: ByteArray): String =
        "SHA256:" + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(key))

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private companion object {
        const val FRAME_MILLIS = 33L
        const val CONNECT_TIMEOUT_MILLIS = 12_000
        const val STDIN_PIPE_BYTES = 8 * 1024
        const val SCROLLBACK_LINES = 5_000
        const val DEFAULT_BINARY = "herdr"
    }
}

/** Record keys the CLI has been seen to use for the payload, in the order we try them. */
private val PAYLOAD_KEYS = listOf("data", "bytes", "frame", "chunk")

/** A frame larger than this is not a pane update; refusing it keeps a bad line from filling the heap. */
private const val MAX_FRAME_BYTES = 1 shl 20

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
