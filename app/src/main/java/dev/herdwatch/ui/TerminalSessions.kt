package dev.herdwatch.ui

import android.content.Context
import dev.herdwatch.data.PaneHistoryCache
import dev.herdwatch.model.HostConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Every SSH session the process is holding, keyed by host.
 *
 * Before this, one [TerminalController] existed per process and leaving the page closed it, so a
 * second machine meant losing the first one's scrollback mid-run. A shell is a long-lived thing on
 * the far side; the phone should be able to hold more than one at a time.
 *
 * The number is capped because each session is a real socket, a VT screen and a scrollback buffer —
 * phones are not desktops, and a silent cap beats an out-of-memory kill. When the cap is reached the
 * least recently used session that is not the one being opened is closed, an ended one before a live one.
 */
class TerminalSessions(
    private val scope: CoroutineScope,
    private val onFingerprintTrusted: (hostId: String, fingerprint: String) -> Unit,
    private val applicationContext: Context?,
    private val historyCache: PaneHistoryCache? = null,
    private val maxSessions: Int = MAX_SESSIONS,
) {
    private val controllers = LinkedHashMap<String, TerminalController>()

    /** One state collector per host: it must die with its controller, or it rewrites a reset state. */
    private val collectors = mutableMapOf<String, Job>()

    private val _evicted = MutableStateFlow<String?>(null)

    /**
     * The host whose session was closed to make room for another, so the page can say so. It is a
     * latest-value flag: [clearEvicted] after the notice has been shown.
     */
    val evicted: StateFlow<String?> = _evicted.asStateFlow()

    fun clearEvicted() {
        _evicted.value = null
    }

    /** Per-host state, created on first use so the page can always collect something. */
    private val states = mutableMapOf<String, MutableStateFlow<TerminalUiState>>()

    private val _liveHostIds = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Hosts that currently hold a session worth returning to: connected, or still dialling. This is
     * what the machine card and the notification read — not the page you happen to be on.
     */
    val liveHostIds: StateFlow<Set<String>> = _liveHostIds.asStateFlow()

    private val _held = MutableStateFlow<List<TerminalUiState>>(emptyList())

    /**
     * Every session this process still holds, oldest first, with ended ones included.
     *
     * The machine card only needs to know whether a session is live; the session list needs to say
     * how a session ended. A shell that exited on its own is still holding its scrollback, so it
     * belongs in the list until the person closes it.
     */
    val held: StateFlow<List<TerminalUiState>> = _held.asStateFlow()

    /** The controller for [hostId], alive or not; null when this host has never been opened. */
    fun controller(hostId: String): TerminalController? = controllers[hostId]

    /** State for one host, always collectable even before its session exists. */
    fun stateFor(hostId: String): StateFlow<TerminalUiState> =
        states.getOrPut(hostId) { MutableStateFlow(TerminalUiState()) }.asStateFlow()

    fun open(config: HostConfig, fontSize: Float) {
        val existing = controllers.remove(config.id)
        if (existing != null) {
            // Re-opening the same host attaches to the live session instead of redialling. It moves
            // to the end of the map, which is what makes the map an access order.
            controllers[config.id] = existing
            existing.open(config, fontSize)
            publishLive()
            return
        }
        evictFor(config.id)
        val controller = TerminalController(
            scope = scope,
            onFingerprintTrusted = onFingerprintTrusted,
            applicationContext = applicationContext,
            historyCache = historyCache,
        )
        controllers[config.id] = controller
        val target = states.getOrPut(config.id) { MutableStateFlow(TerminalUiState()) }
        collectors.remove(config.id)?.cancel()
        collectors[config.id] = scope.launch {
            controller.state.collect { latest ->
                target.value = latest
                publishLive()
            }
        }
        controller.open(config, fontSize)
    }

    fun close(hostId: String) {
        collectors.remove(hostId)?.cancel()
        controllers.remove(hostId)?.dispose()
        states[hostId]?.value = TerminalUiState()
        publishLive()
    }

    fun closeAll() {
        collectors.values.forEach { it.cancel() }
        collectors.clear()
        controllers.keys.toList().forEach { controllers.remove(it)?.dispose() }
        states.values.forEach { it.value = TerminalUiState() }
        publishLive()
    }

    /**
     * Closes one session to make room, ignoring [keep], and records which one in [evicted].
     * [controllers] is in access order (every open re-inserts), so the first candidate is the least
     * recently used; a session that has already ended goes before any live one.
     */
    private fun evictFor(keep: String) {
        if (controllers.size < maxSessions) return
        val victim = pickEvictionVictim(controllers.keys.toList(), keep) { hostId ->
            controllers[hostId]?.state?.value?.let(::sessionHasEnded) ?: true
        } ?: return
        close(victim)
        _evicted.value = victim
    }

    private fun publishLive() {
        val live = controllers.filterValues {
            val state = it.state.value
            state.connected || state.connecting
        }.keys
        _liveHostIds.value = live
        // Same pass, so the list and the "can I go back to it" flag can never disagree.
        // Strip per-frame volatile fields so 30 FPS terminal output does not churn callers
        // that only display session lifecycle metadata (connected, target, exitStatus, etc.).
        _held.value = controllers.values.map { controller ->
            controller.state.value.copy(snapshot = null, followRequests = 0L, cols = 0, rows = 0)
        }
    }

    companion object {
        /**
         * Three is the point where a phone still has room for the VT buffers and the sockets; more
         * sessions than that is a tablet or a desktop habit.
         */
        const val MAX_SESSIONS = 3
    }
}

/** A session that is neither connected, dialling nor about to retry: only its scrollback is left. */
internal fun sessionHasEnded(state: TerminalUiState): Boolean =
    !state.connected && !state.connecting && !state.retrying

/**
 * Which host to close for [keep]: the least recently used ended session, else the least recently
 * used one. [accessOrder] runs oldest first.
 */
internal fun pickEvictionVictim(
    accessOrder: List<String>,
    keep: String,
    hasEnded: (String) -> Boolean,
): String? {
    val candidates = accessOrder.filter { it != keep }
    return candidates.firstOrNull(hasEnded) ?: candidates.firstOrNull()
}
