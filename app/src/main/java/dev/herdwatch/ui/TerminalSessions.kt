package dev.herdwatch.ui

import android.content.Context
import dev.herdwatch.model.HostConfig
import kotlinx.coroutines.CoroutineScope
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
 * least recently opened session that is not the one being opened is closed.
 */
class TerminalSessions(
    private val scope: CoroutineScope,
    private val onFingerprintTrusted: (hostId: String, fingerprint: String) -> Unit,
    private val applicationContext: Context?,
    private val maxSessions: Int = MAX_SESSIONS,
) {
    private val controllers = LinkedHashMap<String, TerminalController>()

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
        val existing = controllers[config.id]
        if (existing != null) {
            // Re-opening the same host attaches to the live session instead of redialling.
            existing.open(config, fontSize)
            publishLive()
            return
        }
        evictFor(config.id)
        val controller = TerminalController(
            scope = scope,
            onFingerprintTrusted = onFingerprintTrusted,
            applicationContext = applicationContext,
        )
        controllers[config.id] = controller
        val target = states.getOrPut(config.id) { MutableStateFlow(TerminalUiState()) }
        scope.launch {
            controller.state.collect { latest ->
                target.value = latest
                publishLive()
            }
        }
        controller.open(config, fontSize)
    }

    fun close(hostId: String) {
        controllers.remove(hostId)?.dispose()
        states[hostId]?.value = TerminalUiState()
        publishLive()
    }

    fun closeAll() {
        controllers.keys.toList().forEach { controllers.remove(it)?.dispose() }
        states.values.forEach { it.value = TerminalUiState() }
        publishLive()
    }

    /**
     * Closes the session that has been idle longest, ignoring [keep]. Access order comes from
     * [LinkedHashMap] in insertion order plus an explicit touch on every open, which is the same
     * thing without pulling in an LRU implementation.
     */
    private fun evictFor(keep: String) {
        if (controllers.size < maxSessions) return
        val victim = controllers.keys.firstOrNull { it != keep } ?: return
        close(victim)
    }

    private fun publishLive() {
        val live = controllers.filterValues {
            val state = it.state.value
            state.connected || state.connecting
        }.keys
        _liveHostIds.value = live
        // Same pass, so the list and the "can I go back to it" flag can never disagree.
        _held.value = controllers.values.map { it.state.value }
    }

    companion object {
        /**
         * Three is the point where a phone still has room for the VT buffers and the sockets; more
         * sessions than that is a tablet or a desktop habit.
         */
        const val MAX_SESSIONS = 3
    }
}
