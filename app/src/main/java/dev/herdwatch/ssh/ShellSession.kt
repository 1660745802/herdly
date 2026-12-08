package dev.herdwatch.ssh

import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UserInfo
import dev.herdwatch.R
import dev.herdwatch.i18n.Str
import dev.herdwatch.model.AuthType
import dev.herdwatch.model.HostConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A failure that happened while establishing or using an interactive shell. */
open class ShellConnectException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The remote shell ended on its own terms rather than the link dying.
 *
 * [status] is the exit code the server reported, or -1 when it closed without one. A session that
 * ends this way must not be retried automatically: the process is gone, and reconnecting on a loop
 * would recreate the thing the person just exited.
 */
class ShellExitedException(val status: Int) :
    Exception(if (status >= 0) "remote shell exited with $status" else "remote shell exited")

/**
 * The server rejected the credentials. Retrying cannot help, so it is its own type: the terminal
 * controller uses it to stop the automatic reconnect instead of hammering a wrong password.
 */
class ShellAuthException(message: String, cause: Throwable? = null) : ShellConnectException(message, cause)

/**
 * The server refused the shell channel itself. That is an answer about what the account is allowed
 * to do (command-only keys, a forced command, a bridge-only appliance), not a dropped packet, so
 * dialling again cannot change it. Named separately so the retry ladder can leave it alone.
 */
class ShellRefusedException(message: String, cause: Throwable? = null) : ShellConnectException(message, cause)

internal fun isShellRefusal(error: Throwable): Boolean {
    val text = generateSequence(error) { it.cause }.joinToString(" ") { it.message.orEmpty() }.lowercase()
    // "session is down" and "channel is not opened" are what JSch says when the link drops during
    // channel open: that is a retryable drop, not an answer from the server.
    return "failed to send channel request" in text || "administratively prohibited" in text
}

/** A real exit status (>= 0) means the shell ended; JSch's -1 means none was seen, so a drop. */
internal fun shellExitStatus(status: Int): Int? = status.takeIf { it >= 0 }

internal fun shellOpenFailure(e: Exception, detail: String): Exception =
    if (isShellRefusal(e)) {
        ShellRefusedException(Str.get(R.string.ssh_shell_refused), e)
    } else {
        ShellConnectException(Str.get(R.string.ssh_open_shell_failed, detail), e)
    }

/**
 * The host asked a question we cannot answer with what it stored, e.g. a one-time code.
 *
 * Only the user can answer it, so this is its own type: the page must not retry, and it must say
 * why rather than showing "authentication failed", which sends people to re-check a password that
 * was never the problem.
 */
class ShellChallengeUnsupportedException(message: String, cause: Throwable? = null) :
    ShellConnectException(message, cause)

/**
 * The host presents a key we have never stored. Nothing has been sent yet: the caller must show
 * the fingerprint to the user and only then reconnect with that exact fingerprint pinned.
 */
class UnknownHostKeyException(val fingerprint: String, val keyType: String? = null) :
    Exception(Str.get(R.string.ssh_unknown_host_key, fingerprint))

/**
 * One interactive SSH shell (PTY + `shell` channel) for the in-app terminal.
 *
 * Everything JSch-side is configured per session, never through `JSch.setConfig`, so several
 * hosts with different pinning/authentication policies can be connected at once. Host keys
 * follow the same policy as [HerdrClient]: a pinned fingerprint is verified *inside* the
 * handshake (credentials are never offered to an unexpected host), and without a pin the
 * observed fingerprint is rejected and reported to the caller for explicit confirmation.
 *
 * There is no automatic reconnect: a closed session stays closed.
 */
class ShellSession(
    private val config: HostConfig,
) : AutoCloseable {
    private val connectMutex = Mutex()
    private val writeMutex = Mutex()
    private val stateGate = Any()

    @Volatile
    private var session: Session? = null

    /** Session whose blocking handshake has started but is not yet safe to publish as connected. */
    @Volatile
    private var connectingSession: Session? = null

    /** Raw TCP socket while JSch is still below its connected state. */
    @Volatile
    private var connectingSocket: Socket? = null

    @Volatile
    private var channel: ChannelShell? = null

    @Volatile
    private var closed = false

    @Volatile
    private var lastSeenFingerprint: String? = null
    private var lastSeenType: String? = null

    @Volatile
    private var ptyCols = 80

    @Volatile
    private var ptyRows = 24

    @Volatile
    var fingerprint: String? = null
        private set

    /** `host:port` the live shell is on; null until a connection succeeded. */
    @Volatile
    var activeAddress: String? = null
        private set

    val isConnected: Boolean get() = !closed && channel?.isConnected == true

    suspend fun connect() = connectMutex.withLock {
        check(!closed) { Str.get(R.string.ssh_session_closed) }
        if (isConnected) return@withLock
        closingIo { openSessionAndShell() }
    }

    /**
     * Pumps the shell until EOF, closed, or cancellation. [onBytes] runs on the IO thread and
     * receives the shared read buffer plus the valid length — copy whatever you keep.
     */
    suspend fun read(onBytes: (ByteArray, Int) -> Unit) {
        val ch = channel?.takeIf { it.isConnected }
            ?: throw ShellConnectException(Str.get(R.string.ssh_not_connected, config.label))
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            // A blocked socket read only unblocks when the channel goes away.
            if (cause is CancellationException) runCatching { ch.disconnect() }
        }
        try {
            withContext(Dispatchers.IO) { pump(ch, onBytes) }
        } finally {
            handle?.dispose()
        }
    }

    /** Appends [text]; with [triggerNewline] a terminal Enter (CR) follows. */
    suspend fun write(text: String, triggerNewline: Boolean = false) = writeMutex.withLock {
        val ch = channel?.takeIf { it.isConnected }
            ?: throw ShellConnectException(Str.get(R.string.ssh_not_connected, config.label))
        withContext(Dispatchers.IO) {
            try {
                val out = ch.outputStream
                if (text.isNotEmpty()) out.write(text.toByteArray(Charsets.UTF_8))
                if (triggerNewline) out.write(ENTER)
                out.flush()
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                throw ShellConnectException(Str.get(R.string.ssh_write_failed, detail(e)), e)
            }
        }
    }

    /** Safe before the channel exists: the size is remembered and applied on connect. */
    suspend fun resize(cols: Int, rows: Int) = writeMutex.withLock {
        ptyCols = cols.coerceAtLeast(1)
        ptyRows = rows.coerceAtLeast(1)
        val ch = channel?.takeIf { it.isConnected } ?: return@withLock
        withContext(Dispatchers.IO) {
            runCatching { ch.setPtySize(ptyCols, ptyRows, 0, 0) }
        }
    }

    override fun close() {
        val (ch, resources) = synchronized(stateGate) {
            if (closed) return
            closed = true
            val currentChannel = channel
            val currentSessions = listOfNotNull(session, connectingSession).distinct()
            val currentSocket = connectingSocket
            channel = null
            session = null
            connectingSession = null
            connectingSocket = null
            currentChannel to (currentSessions to currentSocket)
        }
        runCatching { ch?.disconnect() }
        resources.first.forEach { candidate -> runCatching { candidate.disconnect() } }
        runCatching { resources.second?.close() }
    }

    // ------------------------------------------------------------------ internals

    private suspend fun pump(ch: ChannelShell, onBytes: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(READ_BUFFER_BYTES)
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = ch.inputStream.read(buffer)
                if (read < 0) {
                    // EOF with a reported exit code is the remote shell ending: show the code and do
                    // not redial. EOF without one is a dropped link and goes through the retry ladder.
                    val status = endedExitStatus(ch)
                        ?: throw ShellConnectException(Str.get(R.string.ssh_read_failed, "EOF"))
                    throw ShellExitedException(status)
                }
                if (read == 0) continue
                onBytes(buffer, read)
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive() // cancellation is not a transport failure
            // JSch raises an IOException on some close paths, so a reported exit status decides:
            // with one the shell ended, without one the link broke.
            endedExitStatus(ch)?.let { throw ShellExitedException(it) }
            throw ShellConnectException(Str.get(R.string.ssh_read_failed, detail(e)), e)
        }
    }

    /**
     * The exit code of a shell that has ended, or null when the link itself is what failed.
     *
     * Only a reported exit status counts. A channel that closed without one, even on a transport
     * that still looks connected, is indistinguishable from a dropped link, and treating it as an
     * exit would disable the automatic reconnect.
     */
    private fun endedExitStatus(ch: ChannelShell): Int? =
        shellExitStatus(runCatching { ch.exitStatus }.getOrDefault(-1))

    private fun openSessionAndShell() {
        val pinned = config.fingerprint?.takeIf { it.isNotBlank() }
        lastSeenFingerprint = null
        val jsch = JSch()
        jsch.hostKeyRepository = pinningRepository(pinned)
        if (config.authType == AuthType.KEY) {
            val passphrase = config.passphrase.takeIf { it.isNotBlank() }?.toByteArray()
            jsch.addIdentity(
                "herdwatch-key",
                config.secret.replace("\r\n", "\n").toByteArray(),
                null,
                passphrase,
            )
        }
        // One host, up to two addresses: the shell page uses the same fallback logic as the
        // bridge, so a config that works for agents also works for a raw terminal. Only an
        // address that never answered is skipped; a rejected key or password stops here.
        var opened: Session? = null
        var lastFailure: Exception? = null
        for ((index, endpoint) in config.endpoints.withIndex()) {
            lastSeenFingerprint = null
            val candidate = jsch.getSession(config.user, endpoint.host, endpoint.port)
            candidate.setConfig(
                "PreferredAuthentications",
                if (config.authType == AuthType.PASSWORD) "password,keyboard-interactive" else "publickey",
            )
            // Strict checking always runs inside the handshake. With no pin the repository rejects
            // the key after recording its fingerprint, so credentials are never sent before
            // confirmation.
            candidate.setConfig("StrictHostKeyChecking", "yes")
            // Match OpenSSH's preference so the fingerprint shown to the user is the one an
            // administrator gets from ssh-keygen, not whichever curve JSch happens to like first.
            candidate.setConfig("server_host_key", HOST_KEY_ALGORITHMS)
            candidate.serverAliveInterval = 30_000
            candidate.serverAliveCountMax = 3
            if (config.authType == AuthType.PASSWORD) {
                candidate.setPassword(config.secret)
                candidate.userInfo = passwordUserInfo(config.secret)
            }
            candidate.timeout = SOCKET_TIMEOUT_MS
            candidate.setSocketFactory(cancellableSocketFactory())
            synchronized(stateGate) {
                check(!closed) { Str.get(R.string.ssh_session_closed) }
                connectingSession = candidate
            }
            try {
                candidate.connect(CONNECT_TIMEOUT_MS)
                synchronized(stateGate) {
                    if (closed) {
                        if (connectingSession === candidate) connectingSession = null
                        connectingSocket = null
                        runCatching { candidate.disconnect() }
                        throw ShellConnectException(Str.get(R.string.ssh_session_closed), null)
                    }
                    if (connectingSession === candidate) connectingSession = null
                    connectingSocket = null
                    session = candidate
                }
            } catch (e: Exception) {
                forget(candidate)
                runCatching { candidate.disconnect() }
                // JSch wraps whatever a UserInfo callback throws, so the typed reason is dug out of
                // the cause chain instead of being flattened into "Auth fail".
                generateSequence<Throwable>(e) { it.cause }
                    .firstOrNull { it is ShellChallengeUnsupportedException }
                    ?.let { throw ShellChallengeUnsupportedException(it.message.orEmpty(), e) }
                val observed = lastSeenFingerprint
                if (pinned != null && observed != null && observed != pinned) {
                    throw HostKeyMismatchException(pinned, observed)
                }
                if (pinned == null && observed != null) {
                    throw UnknownHostKeyException(observed, lastSeenType ?: candidate.hostKey?.type)
                }
                lastFailure = e
                if (index < config.endpoints.lastIndex && e.isUnreachableAddress()) continue
                val readable = detail(e)
                // An authentication rejection is final: the controller must not auto-retry it.
                // Classified on the transport message, never on the localized sentence: a copy edit
                // must not turn a wrong password into a retryable failure.
                if (e.isAuthRejection()) {
                    throw ShellAuthException(
                        Str.get(R.string.ssh_connect_failed, endpoint.toString(), readable),
                        e,
                    )
                }
                throw ShellConnectException(Str.get(R.string.ssh_connect_failed, endpoint.toString(), readable), e)
            }
            activeAddress = endpoint.toString()
            opened = candidate
            break
        }
        val s = opened ?: throw ShellConnectException(
            Str.get(R.string.ssh_connect_failed, config.host, lastFailure?.let(::detail).orEmpty()),
            lastFailure,
        )
        val actual = fingerprintOf(s)
        if (pinned != null && pinned != actual) {
            forget(s)
            runCatching { s.disconnect() }
            throw HostKeyMismatchException(pinned, actual)
        }
        fingerprint = actual

        val ch = try {
            (s.openChannel("shell") as ChannelShell).apply {
                setPtyType("xterm-256color")
                setPtySize(ptyCols, ptyRows, 0, 0)
                setEnv("TERM", "xterm-256color")
            }
        } catch (e: Exception) {
            forget(s)
            runCatching { s.disconnect() }
            throw shellOpenFailure(e, detail(e))
        }
        try {
            ch.connect(CONNECT_TIMEOUT_MS)
        } catch (e: Exception) {
            runCatching { ch.disconnect() }
            forget(s)
            runCatching { s.disconnect() }
            throw shellOpenFailure(e, detail(e))
        }
        synchronized(stateGate) {
            if (closed) {
                runCatching { ch.disconnect() }
                runCatching { s.disconnect() }
                throw ShellConnectException(Str.get(R.string.ssh_session_closed))
            }
            channel = ch
        }
    }

    /** Makes TCP establishment cancellable. JSch's Session.disconnect() does nothing until its
     * internal connected flag is set, so cancellation must also close this lower-level socket. */
    private fun cancellableSocketFactory(): SocketFactory = object : SocketFactory {
        override fun createSocket(host: String, port: Int): Socket {
            val socket = Socket()
            synchronized(stateGate) {
                check(!closed) { Str.get(R.string.ssh_session_closed) }
                connectingSocket = socket
            }
            try {
                socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                return socket
            } catch (t: Throwable) {
                synchronized(stateGate) { if (connectingSocket === socket) connectingSocket = null }
                runCatching { socket.close() }
                throw t
            }
        }

        override fun getInputStream(socket: Socket) = socket.getInputStream()
        override fun getOutputStream(socket: Socket) = socket.getOutputStream()
    }

    private fun forget(s: Session) {
        synchronized(stateGate) {
            if (session === s) session = null
            if (connectingSession === s) connectingSession = null
            connectingSocket = null
        }
    }

    private fun pinningRepository(pinned: String?): HostKeyRepository = object : HostKeyRepository {
        override fun check(host: String, key: ByteArray): Int {
            val observed = fingerprintOf(key)
            lastSeenFingerprint = observed
            lastSeenType = keyAlgorithm(key)
            return if (pinned != null && observed == pinned) {
                HostKeyRepository.OK
            } else {
                HostKeyRepository.NOT_INCLUDED
            }
        }

        override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
        override fun remove(host: String?, type: String?) = Unit
        override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
        override fun getKnownHostsRepositoryID(): String = "herdwatch-pin"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }

    private fun fingerprintOf(s: Session): String {
        val encoded = s.hostKey?.key ?: error(Str.get(R.string.ssh_no_host_key))
        return fingerprintOf(Base64.getDecoder().decode(encoded))
    }

    /** Key type of the key we actually negotiated, for display next to the fingerprint. */
    val hostKeyType: String?
        get() = synchronized(stateGate) { session?.hostKey?.type }

    private fun fingerprintOf(key: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key)
        return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
    }

    /** Make a JSch failure readable, and make a timeout identifiable in the text. */
    private fun detail(e: Throwable): String {
        val message = e.message.orEmpty()
        val lower = message.lowercase()
        return when {
            e is ShellConnectException -> message
            lower.contains("auth fail") || lower.contains("auth cancel") || lower.contains("userauth") ->
                Str.get(R.string.ssh_auth_failed)
            lower.contains("timeout") || lower.contains("timed out") || lower.contains("not established") ->
                Str.get(R.string.ssh_connect_timeout, CONNECT_TIMEOUT_MS / 1000)
            lower.contains("connection refused") -> Str.get(R.string.ssh_refused)
            // "failed to connect to /10.0.0.1 (port 22) ... ENETUNREACH" is the phone, not the host,
            // and it is the one failure the app can recover from by waiting.
            lower.contains("enetunreach") || lower.contains("network is unreachable") ||
                lower.contains("no route to host") || lower.contains("ehostunreach") ->
                Str.get(R.string.ssh_network_down)
            lower.contains("unknownhost") || lower.contains("name or service not known") ->
                Str.get(R.string.ssh_unknown_host, config.host)
            message.isBlank() -> e.javaClass.simpleName
            else -> message
        }
    }

    /** Runs blocking SSH work on IO, closing the session if the caller cancels. */
    private suspend fun <T> closingIo(block: () -> T): T = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { close() }
        Dispatchers.IO.dispatch(EmptyCoroutineContext) {
            if (!cont.isActive) return@dispatch
            try {
                cont.resume(block())
            } catch (t: Throwable) {
                cont.resumeWithException(t)
            }
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 8_000
        const val SOCKET_TIMEOUT_MS = 15_000
        const val READ_BUFFER_BYTES = 12 * 1024

        /** A terminal Enter is CR, not LF: the remote PTY translates it. */
        val ENTER = byteArrayOf('\r'.code.toByte())
    }

}
/**
 * Answers keyboard-interactive prompts from the stored secret.
 *
 * Many hardened sshd configurations turn password login off and leave `keyboard-interactive` on,
 * which is the same password typed into a prompt. A prompt that asks for something only the person
 * can supply — a one-time code, a push approval, a PIN token — is refused instead of answered with
 * the wrong thing, because a wrong answer burns an attempt and looks like a wrong password.
 *
 * Returns null when this host needs the user.
 */
internal fun keyboardInteractiveAnswers(prompts: List<String>, echos: List<Boolean>, secret: String): List<String>? {
    if (keyboardInteractiveRefusal(prompts, echos) != null) return null
    return prompts.map { secret }
}

/** Why a prompt round cannot be answered from the stored secret; the two cases need different copy. */
internal enum class ChallengeRefusal { ONE_TIME_CODE, NOT_A_PASSWORD }

internal fun keyboardInteractiveRefusal(prompts: List<String>, echos: List<Boolean>): ChallengeRefusal? {
    if (prompts.isEmpty()) return null
    if (prompts.any { prompt -> looksLikeOneTimeCode(prompt) }) return ChallengeRefusal.ONE_TIME_CODE
    // Only hidden answers are passwords. A visible prompt is a username, a domain or a selector,
    // and answering it with the password would send the secret to the wrong field.
    if (echos.size != prompts.size || echos.any { it }) return ChallengeRefusal.NOT_A_PASSWORD
    return null
}

private val ONE_TIME_CODE_HINTS = listOf(
    "one-time", "one time", "verification code", "passcode", "authenticator",
    "yubikey", "security code", "动态", "验证码", "口令", "二次验证",
)

/** Short hints are whole words: "Allow pinning to this host?" is not a request for a PIN. */
private val ONE_TIME_CODE_WORDS = Regex("""\b(otp|token|pin|duo|push)\b""")

internal fun looksLikeOneTimeCode(prompt: String): Boolean {
    val text = prompt.lowercase()
    return ONE_TIME_CODE_HINTS.any { text.contains(it) } || ONE_TIME_CODE_WORDS.containsMatchIn(text)
}


/**
 * JSch hands every keyboard-interactive round to a [com.jcraft.jsch.UserInfo]. Without one, a host
 * that only offers `keyboard-interactive` looks like a wrong password.
 */
private fun passwordUserInfo(secret: String): com.jcraft.jsch.UserInfo =
    object : com.jcraft.jsch.UserInfo, com.jcraft.jsch.UIKeyboardInteractive {
        override fun getPassphrase(): String = secret

        override fun getPassword(): String = secret

        override fun promptPassword(message: String?): Boolean = true

        override fun promptPassphrase(message: String?): Boolean = true

        override fun promptYesNo(message: String?): Boolean = false

        override fun showMessage(message: String?) = Unit

        override fun promptKeyboardInteractive(
            destination: String?,
            name: String?,
            instruction: String?,
            prompt: Array<String>,
            echo: BooleanArray,
        ): Array<String> {
            when (val refusal = keyboardInteractiveRefusal(prompt.toList(), echo.toList())) {
                ChallengeRefusal.ONE_TIME_CODE ->
                    throw ShellChallengeUnsupportedException(Str.get(R.string.ssh_challenge_unsupported))
                ChallengeRefusal.NOT_A_PASSWORD ->
                    throw ShellChallengeUnsupportedException(Str.get(R.string.ssh_challenge_not_password))
                null -> Unit
            }
            return Array(prompt.size) { secret }
        }
    }
