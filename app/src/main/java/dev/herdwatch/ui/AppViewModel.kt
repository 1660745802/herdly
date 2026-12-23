package dev.herdwatch.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.herdwatch.HerdwatchApp
import dev.herdwatch.R
import dev.herdwatch.data.HerdRepository
import dev.herdwatch.data.LanguageMode
import dev.herdwatch.data.AppPreferences
import dev.herdwatch.data.AppPresence
import dev.herdwatch.data.PaneHistoryCache
import dev.herdwatch.data.PreferencesStore
import dev.herdwatch.data.RepoState
import dev.herdwatch.data.SeenMarks
import dev.herdwatch.data.ThemeMode
import dev.herdwatch.data.InvalidApkException
import dev.herdwatch.data.UpdateChecker
import dev.herdwatch.data.UpdateInstaller
import dev.herdwatch.data.AndroidUpdateInstaller
import java.io.File
import dev.herdwatch.domain.ApprovalEvidence
import dev.herdwatch.domain.ApprovalPolicy
import dev.herdwatch.domain.OperationState
import dev.herdwatch.domain.Transcript
import dev.herdwatch.domain.PaneHistory
import dev.herdwatch.domain.ScrollbackAssembler
import dev.herdwatch.domain.TranscriptSource
import dev.herdwatch.domain.PageTicket
import dev.herdwatch.domain.operationRpc
import dev.herdwatch.i18n.Str
import dev.herdwatch.model.Agent
import dev.herdwatch.model.AgentStatus
import dev.herdwatch.model.Ask
import dev.herdwatch.model.AskOption
import dev.herdwatch.model.PaneText
import dev.herdwatch.model.paneDetailAgent
import dev.herdwatch.model.ConnState
import dev.herdwatch.model.AuthType
import dev.herdwatch.model.HostConfig
import dev.herdwatch.model.Screen
import dev.herdwatch.ssh.HerdrRpcException
import dev.herdwatch.ssh.PaneStream
import dev.herdwatch.ssh.PaneTransportEvent
import dev.herdwatch.terminal.FollowIntent
import dev.herdwatch.terminal.InputOwnership
import dev.herdwatch.terminal.TerminalCoreState
import dev.herdwatch.terminal.TerminalSessionCore
import dev.herdwatch.terminal.ViewportAnchor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch


/** One thing the user sent from this page. `echoed` means the screen already shows it. */
data class SentMessage(val id: Long, val text: String, val at: Long, val echoed: Boolean = false)

data class DetailState(
    val agent: Agent? = null,
    val text: String = "",
    val ask: Ask? = null,
    val loading: Boolean = false,
    val sending: Boolean = false,
    val revision: Long? = null,
    val shownSeq: Long? = null,
    val truncated: Boolean = false,
    val error: String? = null,
    /**
     * A refusal the reader has not answered yet ("the options changed, nothing was sent"). Quiet
     * polls must not erase it: the page resumes reading the moment a sheet closes, so a message
     * cleared by the next poll is a decision that vanished without an explanation.
     */
    val errorSticky: Boolean = false,
    val loadedAt: Long? = null,
    /** How many lines from the tail we ask for. Grows when the reader scrolls to the top. */
    val historyLines: Int = PANE_READ_LINES,
    /** The widest tail the host has actually delivered; a retry asks for this, not for more. */
    val historyFrontier: Int = PANE_READ_LINES,
    /** When the snapshot text last differed. Polls that return the same screen do not count. */
    val textChangedAt: Long = 0L,
    /**
     * When the remote last reported a different screen revision.
     *
     * A TUI that only animates a spinner changes the revision without changing a character of the
     * flattened text, so this is the honest "the far end is still working" signal: it separates
     * "quiet but alive" from "nothing has happened at all".
     */
    val revisionChangedAt: Long = 0L,
    /** Set once a wider read failed: the page stops retrying and says so inline instead. */
    val historyEnded: Boolean = false,
    /**
     * The conversation view's data: the agent's own session log, or null until the reader asks.
     *
     * Held on the page state rather than fetched by the composable so a rotation does not re-read a
     * 256 KB log, and so a failure can be shown with the terminal still behind it.
     */
    val transcript: Transcript? = null,
    val transcriptLoading: Boolean = false,
    /** When the conversation on screen was read. 0 means nothing has been read yet. */
    val transcriptReadAt: Long = 0L,
    /**
     * How much of the end of the log the reading on screen covers.
     *
     * A session log is append-only, and the conversation view paints its tail; "the reader scrolled
     * to the top" therefore means "read a longer tail". This is the window behind what is on screen,
     * so a failed wider read re-asks with the width that last worked instead of growing the request
     * that just failed.
     */
    val transcriptBytes: Int = 262_144,
    /** True once a reading came back shorter than its window, so the top really is the top. */
    val transcriptEnded: Boolean = false,
    /** Whether the reader asked to see the agent's reasoning; off by default, it is not the answer. */
    val showThinking: Boolean = false,
    /** Which reading of the pane the reader chose. Reset to terminal for panes with no agent. */
    val reading: AgentReading = AgentReading.TERMINAL,
    /** Width of the read that produced the text on screen, so "the host gave less than asked" is measurable. */
    val readLines: Int = PANE_READ_LINES,
    /**
     * The last attempt to read further back failed, as opposed to "the host has nothing older".
     *
     * These are different answers and used to be the same flag: a single timeout made the page
     * claim it had reached the beginning of the buffer, so scrolling up never asked again for the
     * rest of the visit. A failure is retryable and says so; exhaustion is final.
     */
    val historyFailed: Boolean = false,
    /**
     * Set when the host cannot page scrollback at all (no scroll control or no scroll range) and
     * the widening tail read was the only fallback. Kept separate from [historyEnded] so the page
     * can say "this host does not keep scrollback" instead of claiming the reader reached the
     * earliest line of a buffer that does not exist.
     */
    val historyUnsupported: Boolean = false,
    /**
     * What this app has sent to the pane, newest last.
     *
     * The bridge returns a screen, not a transcript: our own message only becomes visible once the
     * agent echoes it, and a slow agent can take seconds. Remembering the send locally is what makes
     * the conversation feel answered the moment Send is pressed.
     */
    val sent: List<SentMessage> = emptyList(),
    val draft: String = "",
    val operationNotice: String? = null,
    val operationUncertain: Boolean = false,
    val canChoose: Boolean = false,
    /** The next agent that needs a person, so answering a queue does not mean going back to hunt. */
    val nextAttention: Agent? = null,
    val canSend: Boolean = false,
    val hostConnected: Boolean = false,
    val hostConnecting: Boolean = false,
    val canVerifyOperation: Boolean = false,
    val stale: Boolean = true,
    val readingPaused: Boolean = false,
    val readingPosition: ReadingPosition = ReadingPosition(),
)

data class UiState(
    val repo: RepoState = RepoState(),
    val screen: Screen = Screen.Inbox,
    /** 「全部」在前，也是默认视图；需要处理只是其中一个筛选。 */
    val query: String = "",
    val searching: Boolean = false,
    val detail: DetailState = DetailState(),
    val addingHost: Boolean = false,
    val message: String? = null,
    /** Bumped by [AppViewModel.say], so an identical repeat is still a new message. */
    val messageSeq: Long = 0,
    val showAddHost: Boolean = false,
    val editingHost: HostConfig? = null,
    val startAgent: StartAgentRequest? = null,
    val showNewTask: Boolean = false,
)

data class StartAgentRequest(
    val hostId: String,
    val paneId: String? = null,
    val kind: String = "claude",
    val name: String = "claude",
    val resume: Boolean = false,
    /**
     * Workspace the agent's own tab is created in, when this start builds its container instead of
     * reusing a shell. Null means a new workspace.
     */
    val createIn: String? = null,
    /** True when the start creates its own tab (or workspace) rather than reusing a shell pane. */
    val createsTarget: Boolean = false,
)

/**
 * Manual update check plus the in-app install that follows it: never runs on its own, so there is
 * no polling state to model.
 */
data class UpdateUi(
    val checking: Boolean = false,
    val result: UpdateChecker.Result? = null,
    /** Whole-percent download progress; [downloading] is false after the file is on disk. */
    val downloading: Boolean = false,
    val progress: Int = 0,
    val installing: Boolean = false,
    /** Android blocks the installer until the user allows this app to install packages. */
    val needsPermission: Boolean = false,
    val error: String? = null,
    /** Set once an APK is downloaded and verified; the next tap goes straight to the installer. */
    val readyVersion: String? = null,
)

/** Agent detail always asks for the widest recent snapshot once; the bridge has no paging. */
private const val PANE_READ_LINES = 3000

/** How long the bridge may stay down before the pane stream is dropped with it. */
internal const val BRIDGE_GRACE_MILLIS = 5_000L

internal const val PANE_FRAME_MILLIS = 33L
internal const val PANE_STREAM_RETRY_CAP_MILLIS = 30_000L
private const val STREAM_REFRESH_MILLIS = 250L
private const val STREAM_FALLBACK_MILLIS = 3_000L
private const val HISTORY_AUTO_RETRY_DELAY_MS = 800L

/** Backoff before redialling a dead pane stream: 1 s, 2 s, 4 s ... capped at 30 s. */
internal fun paneStreamRetryDelayMillis(failures: Int): Long =
    (1_000L shl failures.coerceIn(0, 5)).coerceAtMost(PANE_STREAM_RETRY_CAP_MILLIS)

/** Monotonic id for local sends; only used to key list items. */
private var nextSendId: Long = 1

/**
 * Step for "read further back".
 *
 * There is no ceiling any more: as long as the host still reports `truncated`, scrolling up keeps
 * asking for a bigger tail, which is the only thing the protocol offers (no cursor, every response
 * a superset of the last). A limit would be a wall the reader cannot see the reason for — and the
 * reason for the old one was a request so large it timed out, which is a transport problem, not a
 * rule about how much history exists.
 *
 * Only an overflow guard remains, plus the natural stopping points: `truncated = false` (the host
 * has nothing older) and a failed read (the retry row appears and the reader decides).
 */
private const val MAX_HISTORY_LINES = 48_000

/** The widest a conversation read may grow. A log this big is not a conversation to scroll. */
private const val MAX_TRANSCRIPT_BYTES = 16 * 1024 * 1024

class AppViewModel(
    private val repository: HerdRepository,
    private val preferencesStore: PreferencesStore,
    private val appVersion: String = "0.0.0",
    /**
     * Android side of updating: download, the "install unknown apps" grant, the system installer.
     * Null in JVM tests, where none of it can run; the update row then only offers the check.
     */
    private val updateInstaller: UpdateInstaller? = null,
    /** Application context for the terminal's network callback; null in JVM tests. */
    private val appContext: android.content.Context? = null,
) : ViewModel() {
    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    val preferences: StateFlow<AppPreferences> = preferencesStore.state

    /**
     * Finished turns this process has already displayed, so the inbox can tell
     * "finished while you were elsewhere" from "finished and read".
     */
    val seenMarks: StateFlow<Map<String, Long>> = SeenMarks.marks

    /**
     * The SSH session is application-scoped, so backgrounding, rotating or having this ViewModel
     * thrown away does not close the socket. In JVM tests there is no Application, so the same
     * object is created against the test scope and disposed with the ViewModel.
     */
    /**
     * History the app has already managed to page back, keyed by agent/pane key.
     *
     * Page state is discarded when the reader leaves, and hosts only return a short tail on the
     * next open; keeping the merged buffer locally is what makes those older lines survive a
     * revisit, a reconnect or a process restart. Null application context (JVM tests) uses memory.
     */
    private val appHost = appContext as? dev.herdwatch.HerdwatchApp
    private val paneHistoryCache = appHost?.paneHistoryCache ?: PaneHistoryCache(
        dir = appContext?.let { File(it.cacheDir, "pane-history") },
        scope = viewModelScope,
    )

    private val ownsTerminal = appHost?.terminalSessions == null
    private val sessions = appHost?.terminalSessions
        ?: TerminalSessions(
            scope = viewModelScope,
            onFingerprintTrusted = { hostId, fingerprint ->
                // TerminalController invokes this on Dispatchers.IO and relies on failures
                // propagating so it never reconnects without a durable pin.
                repository.updateFingerprint(hostId, fingerprint)
            },
            applicationContext = appContext,
            historyCache = paneHistoryCache,
        )

    /** Which host the terminal page is showing. The sessions themselves outlive this. */
    private val terminalHostId = MutableStateFlow<String?>(null)

    /** Hosts holding a session worth returning to, for machine cards and the notification. */
    val liveSessionHostIds: StateFlow<Set<String>> = sessions.liveHostIds

    /** Sessions held by the process, for the list on the machines page. */
    val heldSessions: StateFlow<List<TerminalUiState>> = sessions.held

    @OptIn(ExperimentalCoroutinesApi::class)
    val terminalState: StateFlow<TerminalUiState> = terminalHostId
        .flatMapLatest { id -> if (id == null) flowOf(TerminalUiState()) else sessions.stateFor(id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, TerminalUiState())

    /** The live stream of the pane on screen. One at a time: the page shows one pane. */
    private val paneStream = MutableStateFlow<PaneStream?>(null)

    /**
     * Long-term terminal state for the pane page.
     *
     * Driven by raw PTY bytes: terminal semantics live here and are interpreted exactly once by
     * VtScreen inside TerminalSessionCore.
     */
    private val paneTerminalCore = TerminalSessionCore()
    private val _paneTerminal = MutableStateFlow<TerminalCoreState?>(null)
    val paneTerminal: StateFlow<TerminalCoreState?> = _paneTerminal.asStateFlow()
    private var paneTerminalJob: Job? = null
    /** App-local generation; transport generations restart when a new PaneStream instance is built. */
    private var paneTerminalGeneration = 0L

    /**
     * Opt-in input ownership for the pane page.
     *
     * A terminal page is an editor, not a viewer: while it is open the phone takes input so typing
     * goes straight to the pane, and releases it on the way back. The flag is still exposed so the
     * stream lifecycle tests can assert that ownership never leaks across pages.
     */
    private val takeoverRequested = MutableStateFlow(false)

    /** Last grid the page measured, so a stream that starts controlling can fit itself at once. */
    private var paneViewport: Pair<Int, Int>? = null

    /** Mirrors [takeoverRequested] for the stream policy tests. */
    val paneTakeover: StateFlow<Boolean> = takeoverRequested.asStateFlow()

    /**
     * Resizes the pane to the grid this phone actually draws.
     *
     * Only while we own the input: resizing somebody else's pane would reflow the desktop window
     * under the person sitting at it. Herdr applies the last controller's size, so a phone that
     * never reports its grid leaves every long row wrapped at the desktop's column count.
     */
    fun resizePaneViewport(cols: Int, rows: Int) {
        val next = cols to rows
        // A resize while history is being paged changes the host's line layout and offsets
        // underneath the read, which makes the page either fail or splice mismatched rows.
        // Defer it until the history operation has finished instead of dropping it.
        if (historyReadActive()) {
            pendingPaneViewport = next
            return
        }
        sendViewportResize(next)
    }

    private fun sendViewportResize(next: Pair<Int, Int>) {
        // The canvas reports its scanner on every content change; only a real viewport change may
        // send another resize control line (each one triggers host SIGWINCH/redraw churn).
        if (paneViewport == next) return
        paneViewport = next
        val stream = paneStream.value?.takeIf { it.controls } ?: return
        viewModelScope.launch { stream.resizeViewport(next.first, next.second) }
    }

    private fun historyReadActive(): Boolean =
        scrollbackJob?.isActive == true || (loadIsHistory && loadJob?.isActive == true)

    private fun flushPendingPaneResize(force: Boolean = false) {
        if (!force && historyReadActive()) return
        val pending = pendingPaneViewport ?: return
        pendingPaneViewport = null
        sendViewportResize(pending)
    }

    /** Watches the running stream: fits the viewport once it owns input, restarts it when it dies. */
    private var streamJob: Job? = null

    /** Fires [BRIDGE_GRACE_MILLIS] after the bridge went down; cancelled when it comes back. */
    private var bridgeDownJob: Job? = null

    /** Consecutive streams that died without ever streaming: the exponent of the restart backoff. */
    private var streamFailures = 0

    /**
     * Starts streaming only when the host is actually connected: the stream dials its own exec
     * channel, so opening one while the bridge is down would just fail and fall back immediately.
     */
    private fun startPaneStream(agent: Agent) {
        // One stream per page. A dead one is not replaced here but by [watchForDeath], which
        // paces the redial; redialling on every bridge emission would hammer a failing host.
        if (paneStream.value != null) return
        val runtime = _ui.value.repo.hosts
            .firstOrNull { it.host.id == agent.hostId && it.conn == ConnState.Connected }
            ?: return

        // PaneStream's own generation starts over for every new instance, so the ViewModel owns the
        // generation that crosses reconnects. A late event from an old stream cannot mutate the new
        // VtScreen even when both streams happened to call themselves generation 1.
        val terminalGeneration = ++paneTerminalGeneration
        _paneTerminal.value = paneTerminalCore.attach(agent.key, terminalGeneration)

        // Open at the phone's own grid when it is already known: the pane then reflows once, natively,
        // instead of going 80x24 first and being resized again after control is granted.
        val fit = paneViewport
        val stream = PaneStream(
            scope = viewModelScope,
            config = runtime.host,
            paneId = agent.paneId,
            cols = fit?.first ?: 80,
            rows = fit?.second ?: 24,
            control = true,
            takeover = true,
        )
        takeoverRequested.value = true
        paneStream.value = stream
        paneTerminalJob?.cancel()
        paneTerminalJob = viewModelScope.launch {
            stream.events.collect { event ->
                // This collector belongs to exactly one PaneStream instance. Its local generation is
                // intentionally translated to the app-wide generation established above.
                // AgentScreen paints the authoritative pane.read grid (liveSnapshot is unused), so
                // skip 30 FPS VtSnapshot allocation while still keeping terminal input modes synced.
                val next = when (event) {
                    is PaneTransportEvent.LiveBytes -> {
                        if (event.cols != null && event.rows != null) {
                            paneTerminalCore.resize(event.cols, event.rows)
                        }
                        val updated = paneTerminalCore.onLiveBytes(
                            generation = terminalGeneration,
                            bytes = event.bytes,
                            deferSnapshot = true,
                        )
                        scheduleStreamRefresh(agent.key)
                        updated
                    }

                    is PaneTransportEvent.Connection -> paneTerminalCore.setConnection(
                        generation = terminalGeneration,
                        connected = event.streaming || event.connecting,
                        streaming = event.streaming,
                        unsupported = event.unsupported,
                        error = event.error,
                    )

                    is PaneTransportEvent.Ownership -> paneTerminalCore.setOwnership(
                        ownership = if (event.controlling) InputOwnership.OWNED else InputOwnership.OBSERVE_ONLY,
                        generation = terminalGeneration,
                    )
                }
                _paneTerminal.value = next
            }
        }
        // The page measured its grid before the stream existed, and the layout does not change when
        // ownership does: without this the phone would own the keyboard and still draw the desktop's
        // width until the reader rotated the screen.
        streamJob = viewModelScope.launch {
            launch {
                stream.state.first { it.controlling }
                paneViewport?.let { (cols, rows) -> stream.resizeViewport(cols, rows) }
            }
            launch { stream.state.first { it.streaming }; streamFailures = 0 }
            watchForDeath(stream, agent.key)
        }
    }

    /**
     * Brings a dead stream back without the user leaving the page.
     *
     * The stream has its own SSH connection, so a network blip kills it while the bridge may stay
     * up and emit nothing. Retries back off to [PANE_STREAM_RETRY_CAP_MILLIS]; a host that cannot
     * stream at all (`unsupported`) is left to polling.
     */
    private suspend fun watchForDeath(stream: PaneStream, agentKey: String) {
        while (true) {
            val dead = stream.state.first { !it.connecting && !it.streaming }
            if (dead.unsupported) return
            delay(paneStreamRetryDelayMillis(streamFailures++))
            if (paneStream.value !== stream) return
            val agent = _ui.value.detail.agent
                ?.takeIf { it.key == agentKey && _ui.value.screen is Screen.Detail }
                ?: return
            if (!connected(agent)) continue
            // Cancels this very job; nothing below suspends, so the new stream is installed first.
            stopPaneStream()
            startPaneStream(agent)
            return
        }
    }

    private fun stopPaneStream() {
        streamRefreshJob?.cancel()
        streamRefreshJob = null
        streamJob?.cancel()
        streamJob = null
        bridgeDownJob?.cancel()
        bridgeDownJob = null
        paneTerminalJob?.cancel()
        paneTerminalJob = null
        // A controller that vanishes without `terminal.release` leaves the pane owned by a dead
        // client until Herdr notices; hand it back while we still can.
        paneStream.value?.let { stream -> if (stream.controls) stream.release() else stream.close() }
        paneStream.value = null
        _paneTerminal.value = null
    }

    private fun restartPaneStream(agent: Agent) {
        stopPaneStream()
        startPaneStream(agent)
    }

    /** The session this page is driving, if there is one. */
    private fun terminalController(): TerminalController? = terminalHostId.value?.let { sessions.controller(it) }

    private var streamRefreshJob: Job? = null
    private var lastPaneLoadAt = 0L

    /**
     * Coalesce live bytes into one lightweight authoritative poll.
     *
     * The stream tells us the very moment the pane changed, but only the bridge's own rendered
     * rows carry ANSI colour and exact wrapping. Pausing 250 ms batches a burst of output into one
     * `source: "visible"` read instead of polling on a fixed timer regardless of activity.
     */
    private fun scheduleStreamRefresh(agentKey: String) {
        if (streamRefreshJob?.isActive == true) return
        streamRefreshJob = viewModelScope.launch {
            delay(STREAM_REFRESH_MILLIS)
            val detail = _ui.value.detail
            val agent = detail.agent?.takeIf { it.key == agentKey } ?: return@launch
            if (!foreground || detail.readingPaused || detail.sending) return@launch
            if (!detail.loading && loadJob?.isActive != true) loadPane(agent, quiet = true, visible = true)
            if (detail.reading == AgentReading.CHAT && detail.transcript != null &&
                !detail.transcriptLoading && !detail.sending
            ) {
                loadTranscript()
            }
        }
    }

    private var loadJob: Job? = null
    private var scrollbackJob: Job? = null
    private var loadIsHistory = false
    private var pendingPaneViewport: Pair<Int, Int>? = null
    private var historyAutoRetries = 0
    private var transcriptJob: Job? = null
    /**
     * Which read owns `transcriptLoading`.
     *
     * The flag is what the follow tick checks before asking for the log again, so a read that ends
     * without lowering it freezes the conversation for good: no new turns, no spinner, no error.
     * A cancelled read (leaving the page, freezing the view, a newer read) used to leave it up. The
     * counter lets a finished job lower the flag only while it is still the current read — a newer
     * read has already raised it, and an older one must not put it down under it.
     */
    private var transcriptGeneration = 0
    private var pageGeneration = 0L
    private var readGeneration = 0L
    private val operations = OperationState()
    /**
     * The page stack above the current tab root.
     *
     * A single `screen` value could only ever go "back to Inbox", so opening a pane from the
     * structure page and pressing back threw the user out of the tree they were working in. A real
     * stack keeps the trail: detail → structure → machines.
     */
    private val pageStack = mutableListOf<Screen>()

    /** The tab the current trail started from; back lands here once the stack is empty. */
    private var trailRoot: Screen = Screen.Inbox
    private val readingPositions = object : LinkedHashMap<String, ReadingPosition>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ReadingPosition>?) = size > 80
    }
    private val reconnecting = mutableSetOf<String>()

    fun rememberReadingPosition(agentKey: String, position: ReadingPosition) {
        readingPositions[agentKey] = position
    }

    private fun ticket(): PageTicket? = (_ui.value.screen as? Screen.Detail)?.let {
        PageTicket(it.agentKey, pageGeneration)
    }

    private fun matches(page: PageTicket): Boolean = ticket() == page &&
        _ui.value.detail.agent?.key == page.agentKey

    private fun updateDetail(page: PageTicket, block: (DetailState) -> DetailState) {
        if (matches(page)) _ui.update { it.copy(detail = decorate(block(it.detail))) }
    }

    private fun evidence(detail: DetailState) = ApprovalEvidence(
        PaneText(detail.text, detail.revision, detail.truncated), detail.ask,
    )

    private fun connected(agent: Agent, repo: RepoState = _ui.value.repo): Boolean = foreground &&
        repo.hosts.any { it.host.id == agent.hostId && it.conn == ConnState.Connected } &&
        // A pane without an agent is still a legitimate target: the host connection is all it needs.
        (!agent.hasAgent || repo.agents.any { it.key == agent.key })

    private var foreground = true

    /** A page a notification asked for before the host list existed. */
    private var pendingPane: Pair<String, String>? = null

    private fun decorate(detail: DetailState, repo: RepoState = _ui.value.repo): DetailState {
        val agent = detail.agent ?: return detail
        val record = operations.record(agent.key)
        val canSend = connected(agent, repo) && record?.inFlight != true && record?.verificationRequired != true
        return detail.copy(
            sending = record?.inFlight == true,
            draft = operations.draft(agent.key).text,
            operationNotice = record?.notice ?: if (detail.ask != null) ApprovalPolicy.unavailable(evidence(detail)) else null,
            operationUncertain = record?.uncertain == true,
            canSend = canSend,
            hostConnected = connected(agent, repo),
            hostConnecting = agent.hostId in reconnecting || repo.hosts.any { it.host.id == agent.hostId && it.conn == ConnState.Connecting },
            canVerifyOperation = connected(agent, repo) && record?.inFlight != true && !detail.loading && !detail.stale &&
                (record?.verificationRequired == true || operations.blocksApproval(agent.key, evidence(detail))),
            canChoose = canSend && !detail.stale && !detail.loading &&
                (agent.status == AgentStatus.WAITING || agent.status == AgentStatus.UNKNOWN) &&
                ApprovalPolicy.unavailable(evidence(detail)) == null &&
                !operations.blocksApproval(agent.key, evidence(detail)),
            nextAttention = nextAttention(agent, repo),
        )
    }

    /**
     * Answering three approvals should not mean three trips back to the list to hunt for the next
     * one. The detail page already knows the fleet; offer the next agent that needs a person, in
     * the same order the inbox uses, and nothing when nobody is waiting.
     */
    private fun nextAttention(current: Agent, repo: RepoState): Agent? =
        inboxQueue(repo.agents.markSeen(SeenMarks.marks.value), "")
            .firstOrNull { it.key != current.key && it.status in attentionStatuses }

    fun openNextAttention() {
        val current = _ui.value.detail.agent ?: return
        val next = nextAttention(current, _ui.value.repo) ?: return
        showAgent(next)
    }

    private fun syncOperation(key: String) {
        if (_ui.value.detail.agent?.key == key && _ui.value.screen is Screen.Detail) {
            _ui.update { it.copy(detail = decorate(it.detail)) }
        }
    }

    private fun leavePage() {
        _ui.value.detail.agent?.let { agent ->
            val d = _ui.value.detail
            if (d.text.isNotBlank()) {
                paneHistoryCache.put(
                    agent.key,
                    PaneHistoryCache.Entry(d.text, d.historyEnded, d.historyLines, d.historyFailed),
                )
            }
        }
        pageGeneration++
        readGeneration++
        historyAutoRetries = 0
        pendingPaneViewport = null
        loadJob?.cancel()
        scrollbackJob?.cancel()
        transcriptJob?.cancel()
        transcriptJob = null
        transcriptMoreWanted = false
        // Consent to take the keyboard was for the pane that was on screen.
        takeoverRequested.value = false
        streamFailures = 0
        // Leaving the page ends the observer. Leaving it open in the background would hold an exec
        // channel and a second SSH connection for a screen nobody is looking at.
        stopPaneStream()
        // The alert rule asks "is this agent's page on screen"; nothing is being looked at once the
        // page is gone. [showAgent] re-arms it for the page it opens.
        AppPresence.detailKey = null
    }

    init {
        // Opening a fourth shell closes one; say which, or it looks like the connection died.
        viewModelScope.launch {
            sessions.evicted.collect { hostId ->
                if (hostId == null) return@collect
                val name = repository.state.value.hosts.firstOrNull { it.host.id == hostId }?.host?.label
                    ?.takeIf { it.isNotBlank() } ?: hostId
                say(Str.get(R.string.vm_session_evicted, name))
                sessions.clearEvicted()
            }
        }
        viewModelScope.launch {
            repository.state.collect { repo ->
                var reload: Agent? = null
                _ui.update { current ->
                    val fresh = current.detail.agent?.let { a ->
                        repo.agents.firstOrNull { it.key == a.key }
                    }
                    // A status transition means the screen probably changed (new question,
                    // finished work). Re-read the pane so the user doesn't answer a stale prompt.
                    if (current.screen is Screen.Detail && fresh != null &&
                        fresh.stateChangeSeq != (current.detail.shownSeq ?: current.detail.agent?.stateChangeSeq) &&
                        !current.detail.sending && !current.detail.loading && loadJob?.isActive != true && !current.detail.readingPaused
                    ) {
                        reload = fresh
                    }
                    current.copy(
                        repo = repo,
                        detail = if (current.screen is Screen.Detail) {
                            val target = fresh ?: current.detail.agent
                            // A pane with no agent has no status sequence to compare against, so
                            // "stale" can only come from the connection, not from a missing agent.
                            val paneOnly = current.detail.agent?.hasAgent == false
                            val hostDown = target != null &&
                                repo.hosts.none { it.host.id == target.hostId && it.conn == ConnState.Connected }
                            val movedOn = !paneOnly && fresh != null && current.detail.readingPaused &&
                                fresh.stateChangeSeq != (current.detail.shownSeq ?: fresh.stateChangeSeq)
                            decorate(current.detail.copy(
                                agent = target,
                                stale = current.detail.stale || (!paneOnly && fresh == null) || movedOn || hostDown,
                            ), repo)
                        } else current.detail,
                    )
                }
                reload?.let { loadPane(it) }
                // The stream needs the connection, not the page: a reconnect starts it, and a lost
                // transport ends it (the page then shows the polled snapshot, which knows why).
                val shown = _ui.value.detail.agent.takeIf { _ui.value.screen is Screen.Detail }
                if (shown == null) {
                    stopPaneStream()
                } else if (connected(shown, repo)) {
                    bridgeDownJob?.cancel()
                    bridgeDownJob = null
                    startPaneStream(shown)
                } else if (bridgeDownJob == null && paneStream.value != null) {
                    bridgeDownJob = viewModelScope.launch {
                        delay(BRIDGE_GRACE_MILLIS)
                        val current = _ui.value.detail.agent
                        if (current == null || _ui.value.screen !is Screen.Detail || !connected(current)) {
                            stopPaneStream()
                        }
                        bridgeDownJob = null
                    }
                }
                pendingPane?.let { (hostId, paneId) ->
                    if (repo.hosts.any { it.host.id == hostId }) {
                        pendingPane = null
                        openPane(hostId, paneId)
                    }
                }
            }
        }
        viewModelScope.launch { repository.bootstrap() }
    }

    fun onForeground() {
        foreground = true
        // Backgrounding clears both fields so alerts remain eligible while another app is in
        // front. Restore the detail atomically enough for the service's next state emission:
        // otherwise the agent still visible after resume is treated as unwatched.
        val current = _ui.value
        AppPresence.detailKey = (current.screen as? Screen.Detail)?.agentKey
            ?.takeIf { current.detail.agent?.key == it }
        AppPresence.foreground = true
        // The system installer is another app's screen: when we come back and the version is
        // unchanged, the user cancelled or it failed. Without this the row said "Installing…"
        // forever and the button stayed disabled until the process restarted.
        if (_update.value.installing) {
            _update.update { it.copy(installing = false) }
        }
        repository.setVisible(true)
        repository.setForeground(true)
        val capturedPage = ticket()
        viewModelScope.launch {
            repository.connectAll()
            currentCoroutineContext().ensureActive()
            capturedPage?.let { page ->
                if (matches(page)) _ui.value.detail.agent?.let { agent ->
                    loadPane(agent)
                    // onBackground stopped the observer; coming back resumes it for the same pane.
                    startPaneStream(agent)
                }
            }
            if (_ui.value.screen is Screen.Terminal) reopenTerminal()
        }
    }

    fun onBackground() {
        foreground = false
        // Nothing is being watched while the app is behind another app, so a finish from now on is
        // news worth a notification.
        AppPresence.clear()
        leavePage()
        // The terminal and the bridge clients stay open: the keep-alive service holds the process
        // and the connection. Closing them here was what made every return a reconnect.
        repository.setVisible(false)
        _ui.update { it.copy(detail = decorate(it.detail.copy(stale = true, loading = false))) }
    }

    override fun onCleared() {
        // The pane stream is a controller too: it holds a channel, a takeover and a reader thread
        // that blocks in `readLine`. Leaving it running outlives the page it was opened for, and a
        // takeover left behind keeps the pane owned by a client that no longer exists. Only a
        // locally-created controller is ours to close (see below).
        stopPaneStream()
        // Only a locally-created controller belongs to this ViewModel. The application-scoped one
        // must survive: closing it here is what made every return from another app a reconnect.
        if (ownsTerminal) sessions.closeAll()
        super.onCleared()
    }

    fun refresh() {
        viewModelScope.launch { repository.refreshAll() }
    }

    fun dismissError() = repository.dismissError()

    fun setQuery(query: String) = _ui.update { it.copy(query = query) }
    fun setSearching(searching: Boolean) = _ui.update { it.copy(searching = searching) }
    fun showAddHost(show: Boolean) = _ui.update {
        it.copy(showAddHost = show, editingHost = if (show) it.editingHost else null)
    }

    fun editHost(host: HostConfig) = _ui.update {
        it.copy(showAddHost = true, editingHost = host)
    }

    /**
     * A wrong password is not fixed by dialling again. The terminal's auth failure offers the editor
     * instead, which needs the saved config for the session it is showing.
     */
    fun editTerminalHost() {
        val id = terminalHostId.value ?: return
        val host = _ui.value.repo.hosts.firstOrNull { it.host.id == id }?.host
            ?: repository.state.value.hosts.firstOrNull { it.host.id == id }?.host
            ?: return
        editHost(host)
    }

    fun navigate(screen: Screen) {
        if (screen is Screen.Detail) {
            val key = screen.agentKey
            val split = key.indexOf(':')
            if (split > 0) openPane(key.substring(0, split), key.substring(split + 1))
            return
        }
        if (screen is Screen.Terminal) {
            openTerminal(screen.hostId)
            return
        }
        if (isRoot(screen)) {
            // Switching tabs starts a fresh trail; the old stack belonged to another tab.
            // Settings is reached from Machines far more often than from the tab bar, so back
            // returns to the tab we came from instead of forcing a tap on a tab.
            if (screen == Screen.Settings) {
                val from = _ui.value.screen
                trailRoot = if (isRoot(from) && from != Screen.Settings) from else trailRoot
                pageStack.clear()
                leavePage()
                _ui.update { it.copy(screen = screen, detail = DetailState()) }
                return
            }
            pageStack.clear()
            trailRoot = screen
            // Switching tabs only detaches the page: the session keeps running so coming back
            // resumes it instead of redialling, and a second machine can be opened meanwhile.
            if (_ui.value.screen is Screen.Terminal) terminalHostId.value = null
            leavePage()
            _ui.update { it.copy(screen = screen, detail = DetailState()) }
            return
        }
        push(screen)
    }

    private fun isRoot(screen: Screen): Boolean =
        screen == Screen.Inbox || screen == Screen.Hosts || screen == Screen.Settings

    /** Pushes a page, remembering where we came from so back returns there. */
    private fun push(screen: Screen) {
        val current = _ui.value.screen
        if (current == screen) return
        rememberPage()
        if (current is Screen.Terminal) terminalHostId.value = null
        leavePage()
        _ui.update { it.copy(screen = screen, detail = DetailState()) }
    }

    /** Records the page we are leaving, unless it is a tab root (roots are never stacked). */
    private fun rememberPage() {
        val current = _ui.value.screen
        if (!isRoot(current) && pageStack.lastOrNull() != current) pageStack.add(current)
    }

    fun back() {
        leavePage()
        if (_ui.value.screen is Screen.Terminal) terminalHostId.value = null
        val destination = if (pageStack.isNotEmpty()) pageStack.removeAt(pageStack.lastIndex) else tabRoot()
        when (destination) {
            is Screen.Detail -> {
                val key = destination.agentKey
                val split = key.indexOf(':')
                if (split > 0) openPane(key.substring(0, split), key.substring(split + 1), pushPage = false)
                else _ui.update { it.copy(screen = destination, detail = DetailState()) }
            }
            is Screen.Terminal -> openTerminal(destination.hostId, pushPage = false)
            else -> _ui.update { it.copy(screen = destination, detail = DetailState()) }
        }
    }

    /** Where back lands when the stack is empty: the tab this trail started from. */
    private fun tabRoot(): Screen = trailRoot

    fun openStructure(hostId: String) {
        navigate(Screen.Structure(hostId))
    }

    /**
     * Opens a plain SSH shell on the host. This is deliberately independent of Herdr: it works on
     * any SSH host, and Herdr keeps its own bridge connection.
     */
    fun openTerminal(hostId: String, pushPage: Boolean = true) {
        // The repository publishes before the UI collector runs, so a host added a moment ago is
        // already real even if this frame has not seen it yet.
        val runtime = _ui.value.repo.hosts.firstOrNull { it.host.id == hostId }
            ?: repository.state.value.hosts.firstOrNull { it.host.id == hostId }
        if (runtime == null) {
            _ui.update { it.copy(message = Str.get(R.string.vm_host_not_found)) }
            return
        }
        if (pushPage) rememberPage()
        leavePage()
        _ui.update { it.copy(screen = Screen.Terminal(hostId), detail = DetailState()) }
        terminalHostId.value = hostId
        sessions.open(runtime.host, preferencesStore.state.value.terminalFontSize)
    }

    private fun reopenTerminal() {
        val hostId = (_ui.value.screen as? Screen.Terminal)?.hostId ?: return
        // Returning to the foreground reloads the page we are already on; pushing it again made the
        // first Back re-open the same terminal instead of leaving it.
        openTerminal(hostId, pushPage = false)
    }

    /** End one session by host, from the session list. */
    fun endSession(hostId: String) {
        sessions.close(hostId)
        if (terminalHostId.value == hostId) terminalHostId.value = null
    }

    fun closeTerminal() {
        // Closing is the explicit "end this session" action; leaving the page is not.
        terminalHostId.value?.let { sessions.close(it) }
        back()
    }

    fun terminalInput(text: String, submit: Boolean = false) = terminalController()?.write(text, submit)

    fun terminalKey(sequence: String) = terminalController()?.key(sequence)

    fun terminalResize(cols: Int, rows: Int) = terminalController()?.resize(cols, rows)

    fun terminalFontSize(size: Float) {
        preferencesStore.setTerminalFontSize(size)
        terminalController()?.setFontSize(size)
    }

    /** The user confirmed the fingerprint shown for this first connection. */
    fun terminalTrustFingerprint() = terminalController()?.trustFingerprint()

    /**
     * Language is applied by the Activity through the platform locale service; the ViewModel only
     * persists the choice so the switch survives process death.
     */
    fun setLanguage(mode: LanguageMode) = preferencesStore.setLanguage(mode)

    /** Result of the last manual 「检查更新」, null before the first check. */
    private val _update = MutableStateFlow<UpdateUi>(UpdateUi())
    val update: StateFlow<UpdateUi> = _update.asStateFlow()
    private var updateJob: Job? = null
    /** The APK this session already downloaded, so a retry never re-fetches it. */
    private var pendingApk: File? = null

    fun checkForUpdate() {
        if (_update.value.checking) return
        updateJob?.cancel()
        _update.value = UpdateUi(checking = true)
        updateJob = viewModelScope.launch {
            val result = UpdateChecker(appVersion).check()
            _update.update { it.copy(checking = false, result = result) }
        }
    }

    /** Forget a finished check, including a downloaded APK we are no longer offering. */
    fun dismissUpdate() {
        updateJob?.cancel()
        updateJob = null
        pendingApk = null
        _update.value = UpdateUi()
    }

    /**
     * Downloads the newer release and hands it to the installer.
     *
     * A second tap after a successful download skips the network: the APK is already in the cache,
     * and re-downloading ten megabytes to install the same file would be a strange punishment for
     * having pressed the button twice.
     */
    fun installUpdate() {
        val installer = updateInstaller ?: return
        val state = _update.value
        if (state.checking || state.downloading || state.installing) return
        val release = (state.result as? UpdateChecker.Result.Newer)?.release ?: return
        val cached = pendingApk
        if (cached != null && cached.exists() && state.readyVersion == release.version) {
            launchInstaller(installer, cached)
            return
        }
        val url = release.apkUrl
        if (url == null) {
            // A release without an APK asset cannot be installed from here; say so instead of
            // downloading the release page (HTML) and failing later inside the installer.
            _update.update { it.copy(error = Str.get(R.string.update_no_apk)) }
            return
        }
        updateJob?.cancel()
        _update.update { it.copy(downloading = true, progress = 0, error = null, needsPermission = false) }
        updateJob = viewModelScope.launch {
            try {
                val apk = installer.download(url, release.version) { percent ->
                    _update.update { it.copy(progress = percent) }
                }
                pendingApk = apk
                _update.update { it.copy(downloading = false, progress = 100, readyVersion = release.version) }
                launchInstaller(installer, apk)
            } catch (cancelled: CancellationException) {
                _update.update { it.copy(downloading = false) }
                throw cancelled
            } catch (t: Throwable) {
                _update.update {
                    it.copy(
                        downloading = false,
                        error = t.message ?: Str.get(R.string.update_failed_download),
                    )
                }
            }
        }
    }

    /** Called after the user returns from the system settings screen. */
    fun retryInstall() {
        val installer = updateInstaller ?: return
        val apk = pendingApk
        if (apk == null) {
            installer.requestInstallPermission()
            _update.update { it.copy(needsPermission = true) }
            return
        }
        if (!apk.exists()) {
            pendingApk = null
            _update.update { it.copy(readyVersion = null) }
            return
        }
        launchInstaller(installer, apk)
    }

    private fun launchInstaller(installer: UpdateInstaller, apk: File) {
        if (!installer.canInstall()) {
            // Ask once, then leave the state visible: the user comes back from Settings and the
            // row still says what it is waiting for instead of having silently reset.
            _update.update { it.copy(needsPermission = true, installing = false) }
            installer.requestInstallPermission()
            return
        }
        _update.update { it.copy(installing = true, needsPermission = false, error = null) }
        try {
            installer.install(apk)
        } catch (invalid: InvalidApkException) {
            pendingApk = null
            _update.update {
                it.copy(installing = false, readyVersion = null, error = invalid.message)
            }
        } catch (t: Throwable) {
            _update.update {
                it.copy(installing = false, error = t.message ?: Str.get(R.string.update_failed_install))
            }
        }
    }

    /** Current installed version, for the about block. */
    val version: String get() = appVersion

    fun setTheme(mode: ThemeMode) = preferencesStore.setTheme(mode)



    /**
     * Accepts the new key for ONE host after the user compared both fingerprints.
     *
     * Before this existed the only escape from a key change was the global reset in Settings, which
     * throws away every other host's pin too — a bad trade for a single reinstalled machine.
     */
    fun trustNewFingerprint(hostId: String, fingerprint: String) {
        viewModelScope.launch {
            runCatching { repository.trustNewFingerprint(hostId, fingerprint) }.onFailure { error ->
                _ui.update { it.copy(message = error.message ?: Str.get(R.string.vm_trust_failed)) }
            }
        }
    }

    /** Forgets every pinned host key; the next connection asks for confirmation again. */
    fun resetFingerprints() {
        viewModelScope.launch { repository.resetFingerprints() }
    }

    fun terminalReconnect() = terminalController()?.reconnect()

    fun terminalFollow() = terminalController()?.follow()

    fun openStartAgent(hostId: String, paneId: String? = null) = _ui.update {
        it.copy(
            startAgent = StartAgentRequest(hostId = hostId, paneId = paneId),
        )
    }

    fun dismissStartAgent() = _ui.update { it.copy(startAgent = null) }

    /**
     * Opens the start-agent sheet with the container the agent will be started in decided by the
     * start itself.
     *
     * When the host has an idle shell, that pane is the target and the sheet picks it. When it has
     * none, the page still has to be able to act: the start creates its own tab (or workspace) and
     * runs the agent inside it, so the reader never sees a disabled button whose caption tells them
     * to create something the page will not create.
     */
    fun openStartAgentCreatingTarget(hostId: String, workspaceId: String?) = _ui.update {
        it.copy(
            startAgent = StartAgentRequest(
                hostId = hostId,
                paneId = null,
                createIn = workspaceId,
                createsTarget = true,
            ),
        )
    }

    fun showNewTask(show: Boolean) = _ui.update { it.copy(showNewTask = show) }

    fun startNewTask(
        hostId: String,
        workspaceId: String?,
        kind: String,
        name: String,
        args: List<String>,
    ) {
        _ui.update { it.copy(showNewTask = false) }
        screenMutation(Str.get(R.string.vm_start_accepted)) {
            repository.startInNewTab(hostId, workspaceId, kind, name.ifBlank { kind }, args).getOrThrow()
        }
    }

    fun startAgent(request: StartAgentRequest, paneId: String, kind: String, name: String, args: List<String>) {
        _ui.update { it.copy(startAgent = null) }
        if (request.createsTarget) {
            // One mutation end to end: the tab exists because the agent is about to run in it, and
            // it is closed again if the start is refused, so a failed start leaves no empty tab.
            screenMutation(Str.get(R.string.vm_start_accepted_named, name)) {
                repository.startInNewTab(request.hostId, request.createIn, kind, name.ifBlank { kind }, args).getOrThrow()
            }
            return
        }
        screenMutation(Str.get(R.string.vm_start_accepted_named, name)) {
            repository.startAgent(request.hostId, paneId, kind, name.ifBlank { kind }, args).getOrThrow()
        }
    }

    fun createWorkspace(hostId: String, cwd: String? = null) = structureAction(hostId, Str.get(R.string.vm_created_workspace)) {
        repository.createWorkspace(hostId, null, cwd)
    }

    fun createTab(hostId: String, workspaceId: String, cwd: String? = null) = structureAction(hostId, Str.get(R.string.vm_created_tab)) {
        repository.createTab(hostId, workspaceId, null, cwd)
    }

    fun splitPane(hostId: String, paneId: String, direction: String) =
        structureAction(hostId, if (direction == "right") Str.get(R.string.vm_split_right) else Str.get(R.string.vm_split_down)) {
            repository.splitPane(hostId, paneId, direction)
        }

    fun closePane(hostId: String, paneId: String) = structureAction(hostId, Str.get(R.string.vm_closed_pane)) {
        repository.closePane(hostId, paneId)
    }

    fun closeTab(hostId: String, tabId: String) = structureAction(hostId, Str.get(R.string.vm_closed_tab)) {
        repository.closeTab(hostId, tabId)
    }

    fun closeWorkspace(hostId: String, workspaceId: String) = structureAction(hostId, Str.get(R.string.vm_closed_workspace)) {
        repository.closeWorkspace(hostId, workspaceId)
    }

    fun focusPane(hostId: String, paneId: String) = structureAction(hostId, Str.get(R.string.vm_focused_pane)) {
        repository.focusPane(hostId, paneId)
    }

    fun focusTab(hostId: String, tabId: String) = structureAction(hostId, Str.get(R.string.vm_focused_tab)) {
        repository.focusTab(hostId, tabId)
    }

    fun focusWorkspace(hostId: String, workspaceId: String) = structureAction(hostId, Str.get(R.string.vm_focused_workspace)) {
        repository.focusWorkspace(hostId, workspaceId)
    }

    fun renameWorkspace(hostId: String, workspaceId: String, label: String) =
        structureAction(hostId, Str.get(R.string.vm_renamed_workspace)) { repository.renameWorkspace(hostId, workspaceId, label) }

    fun renameTab(hostId: String, tabId: String, label: String) =
        structureAction(hostId, Str.get(R.string.vm_renamed_tab)) { repository.renameTab(hostId, tabId, label) }

    fun renamePane(hostId: String, paneId: String, label: String) =
        structureAction(hostId, Str.get(R.string.vm_renamed_pane)) { repository.renamePane(hostId, paneId, label) }

    fun renameAgent(name: String) {
        val page = ticket() ?: return
        val agent = _ui.value.detail.agent ?: return
        val operation = beginOperation(agent) ?: return
        viewModelScope.launch {
            var accepted = false
            try {
                currentCoroutineContext().ensureActive()
                if (!matches(page) || !connected(agent)) return@launch
                repository.renameAgent(agent, name)
                accepted = true
                currentCoroutineContext().ensureActive()
                updateDetail(page) { it.copy(agent = it.agent?.copy(name = name)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // The API includes a refresh after mutation; failure does not prove rejection.
            } finally {
                finishOperation(agent, operation, if (accepted) Str.get(R.string.vm_rename_accepted) else Str.get(R.string.vm_rename_uncertain), !accepted)
            }
        }
    }

    private fun structureAction(hostId: String, success: String, block: suspend () -> Unit) {
        // No success toast: the workspace/tab/pane appearing in the list is the receipt, and a
        // "request accepted, verify the sync state" banner made every ordinary edit feel uncertain.
        screenMutation(success = "", block = block)
    }

    private fun screenMutation(success: String, block: suspend () -> Unit) {
        val screen = _ui.value.screen
        val generation = pageGeneration
        fun show(text: String) {
            if (_ui.value.screen == screen && pageGeneration == generation) {
                _ui.update { it.copy(message = text) }
            }
        }
        viewModelScope.launch {
            try {
                currentCoroutineContext().ensureActive()
                block()
                currentCoroutineContext().ensureActive()
                if (success.isNotBlank()) show(success)
            } catch (cancelled: CancellationException) {
                show(Str.get(R.string.vm_request_interrupted))
                throw cancelled
            } catch (t: Throwable) {
                show(Str.get(R.string.vm_operation_check_remote, dev.herdwatch.data.humanize(t)))
            }
        }
    }


    fun openAgent(agent: Agent) {
        val state = _ui.value
        val live = state.repo.agents.firstOrNull { it.key == agent.key } ?: return
        rememberPage()
        showAgent(live)
    }

    /**
     * Opens the detail page for any pane of a host, agent or not. A shell pane reads and types
     * through the same page: the page entity is the pane, the agent is only its chat side.
     */
    /**
     * Opens the page a notification was about.
     *
     * A tap can arrive before the first snapshot does (the process may have been restarted by the
     * service), so an unknown host is remembered and opened as soon as the host list exists instead
     * of failing at the user.
     */
    fun openAlertedPane(agentKey: String) {
        val separator = agentKey.indexOf(':')
        if (separator <= 0 || separator == agentKey.lastIndex) return
        val hostId = agentKey.substring(0, separator)
        val paneId = agentKey.substring(separator + 1)
        if (_ui.value.repo.hosts.any { it.host.id == hostId }) {
            openPane(hostId, paneId)
        } else {
            pendingPane = hostId to paneId
        }
    }

    fun openPane(hostId: String, paneId: String, pushPage: Boolean = true) {
        val runtime = _ui.value.repo.hosts.firstOrNull { it.host.id == hostId }
        if (runtime == null) {
            _ui.update { it.copy(message = Str.get(R.string.vm_host_not_found)) }
            return
        }
        val key = "$hostId:$paneId"
        val live = _ui.value.repo.agents.firstOrNull { it.key == key }
        val pane = runtime.structure.panes.firstOrNull { it.id == paneId }
        // Resolve before pushing: a pane that vanished must not cost the user an extra Back press.
        val target = live ?: pane?.let { paneDetailAgent(runtime, it) }
        if (target == null) {
            _ui.update { it.copy(message = Str.get(R.string.vm_pane_not_found)) }
            return
        }
        if (pushPage) rememberPage()
        showAgent(target)
    }

    private fun showAgent(agent: Agent) {
        leavePage()
        val restored = restoredDraft?.takeIf { it.first == agent.key }?.second
        if (restored != null) restoredDraft = null
        val cached = paneHistoryCache.peek(agent.key)
        // The composer is fed from the operation store, so seeding only DetailState would be
        // overwritten by the first sync. Put the recovered text where the field actually reads it.
        if (!restored.isNullOrBlank()) operations.setDraft(agent.key, restored)
        _ui.update {
            it.copy(screen = Screen.Detail(agent.key), detail = decorate(DetailState(agent = agent, loading = true,
                draft = restored.orEmpty(),
                text = cached?.text.orEmpty(),
                historyLines = maxOf(PANE_READ_LINES, cached?.historyLines ?: PANE_READ_LINES),
                readLines = maxOf(PANE_READ_LINES, cached?.historyLines ?: PANE_READ_LINES),
                historyEnded = cached?.historyEnded ?: false,
                historyFailed = false,
                historyUnsupported = false,
                loadedAt = if (cached != null) System.currentTimeMillis() else null,
                readingPosition = readingPositions[agent.key] ?: ReadingPosition(),
                readingPaused = readingPositions[agent.key]?.paused == true)))
        }
        if (cached == null) {
            // Memory miss (usually the first open after a process restart): the disk copy holds
            // the older lines, while the fresh tail below is merged into it once both are here.
            // Capture this page's ticket before the disk read: a slow load from an earlier visit
            // to the same agent must not merge into a later visit that happens to share the key.
            val openPage = ticket()
            if (openPage != null) viewModelScope.launch {
                val loaded = withContext(Dispatchers.IO) { paneHistoryCache.loadFromDisk(agent.key) } ?: return@launch
                val page = ticket() ?: return@launch
                if (page != openPage || page.agentKey != agent.key) return@launch
                updateDetail(page) { cur ->
                    if (loaded.text.isBlank()) return@updateDetail cur
                    val merged = PaneHistory.merge(loaded.text, cur.text)
                    cur.copy(
                        text = merged,
                        historyLines = maxOf(cur.historyLines, loaded.historyLines),
                        readLines = maxOf(cur.readLines, loaded.historyLines),
                        historyEnded = cur.historyEnded || loaded.historyEnded,
                        loadedAt = cur.loadedAt ?: System.currentTimeMillis(),
                    )
                }
            }
        }
        AppPresence.detailKey = agent.key
        loadPane(agent)
        startPaneStream(agent)
        // The conversation is fetched with the page, not on the first switch: a reader who taps
        // 对话 wants the words immediately, and one `tail` over the session's own channel is cheap
        // next to the pane stream that is already running. A pane with no agent never pays for it.
        if (agent.hasAgent) loadTranscript()
    }

    /**
     * Switches between the terminal and the conversation.
     *
     * Opening the conversation is what triggers its log read: a page that pulls 256 KB nobody looked
     * at charges the reader for our curiosity, and the read is cheap enough to pay on the tap.
     */
    fun selectReading(reading: AgentReading) {
        val agent = _ui.value.detail.agent ?: return
        if (reading == AgentReading.CHAT && !agent.hasAgent) return
        _ui.update { it.copy(detail = it.detail.copy(reading = reading)) }
        if (reading == AgentReading.CHAT) loadTranscript()
    }

    fun setShowThinking(show: Boolean) {
        _ui.update { it.copy(detail = it.detail.copy(showThinking = show)) }
    }

    fun reloadPane() {
        val agent = _ui.value.detail.agent ?: return
        loadPane(agent)
    }



    /**
     * Answers any interactive prompt by driving the selector the pane is already drawing.
     *
     * The keys are the terminal's own: move the pointer onto the chosen row with the arrow keys the
     * TUI listens for, then press Enter. Nothing is typed as text, so prompts that have no numbers
     * (Yes/No confirmations, permission dialogs, diff reviews) all work the same way.
     */
    fun chooseScreenRow(menu: ScreenMenu, index: Int) {
        val page = ticket() ?: return
        val agent = _ui.value.detail.agent ?: return
        // The row is addressed by position, not by value: two options can carry the same label, and
        // comparing rows would silently answer the first one.
        val chosen = menu.rows.getOrNull(index) ?: return
        val shown = menu.rows.map { it.label }
        val frozen = evidence(_ui.value.detail)
        val operation = beginOperation(agent) ?: run {
            updateDetail(page) { it.copy(error = Str.get(R.string.vm_menu_not_sent), errorSticky = true) }
            return
        }
        val preflightRequest = readGeneration
        viewModelScope.launch {
            var attempted = false
            var accepted = false
            var refusedMenu = false
            var notice = Str.get(R.string.vm_send_cancelled, Str.get(R.string.vm_label_menu))
            try {
                // The screen the reader answered may be minutes old — scrolling up pauses reading.
                // Re-read it and rebuild the walk from where the pointer is NOW, or refuse.
                val fresh = repository.readPane(agent, PANE_READ_LINES)
                currentCoroutineContext().ensureActive()
                if (!matches(page) || !connected(agent) || preflightRequest != readGeneration) return@launch
                val now = parseScreenMenu(fresh.text)
                val target = if (now != null && index in now.rows.indices && now.rows[index].label == chosen.label) {
                    index
                } else {
                    -1
                }
                val contextChanged = now != null && menu.contextBefore.isNotBlank() &&
                    now.contextBefore != menu.contextBefore
                if (fresh.truncated || now == null || target < 0 ||
                    now.rows.map { it.label } != shown || contextChanged
                ) {
                    applyPane(page, fresh, agent.stateChangeSeq, paneOnly = !agent.hasAgent)
                    // Nothing was sent, so this is a refusal, not a result: it stays on screen in
                    // the error colour until the reader acts, instead of a green "done" lamp.
                    notice = ""
                    updateDetail(page) {
                        it.copy(error = Str.get(R.string.vm_menu_changed), errorSticky = true)
                    }
                    return@launch
                }
                val delta = target - now.cursor
                val keys = buildList {
                    repeat(kotlin.math.abs(delta)) { add(if (delta > 0) "down" else "up") }
                    add("enter")
                }
                attempted = true
                operationRpc(request = { repository.sendInput(agent, null, keys) }) { accepted = true }
                notice = ""
                delay(600)
                if (matches(page) && foreground) loadPane(agent)
            } catch (cancelled: CancellationException) {
                notice = if (accepted) {
                    Str.get(R.string.vm_send_accepted_verify_cancelled, Str.get(R.string.vm_label_menu))
                } else if (attempted) {
                    Str.get(R.string.vm_send_interrupted, Str.get(R.string.vm_label_menu))
                } else {
                    Str.get(R.string.vm_send_cancelled, Str.get(R.string.vm_label_menu))
                }
                throw cancelled
            } catch (t: Throwable) {
                val label = Str.get(R.string.vm_label_menu)
                // The bridge answering "no" is not an uncertain write: nothing was half-applied and
                // there is no remote change to go and check.
                val refused = t is HerdrRpcException
                refusedMenu = refused
                notice = if (accepted) {
                    Str.get(R.string.vm_send_accepted_followup_failed, label, dev.herdwatch.data.humanize(t))
                } else if (refused) {
                    Str.get(R.string.vm_send_refused, label, dev.herdwatch.data.humanize(t))
                } else if (attempted) {
                    Str.get(R.string.vm_send_uncertain, label, dev.herdwatch.data.humanize(t))
                } else {
                    Str.get(R.string.vm_send_not_sent, label, dev.herdwatch.data.humanize(t))
                }
            } finally {
                finishOperation(agent, operation, notice, attempted && !accepted && !refusedMenu, if (attempted) frozen else null)
            }
        }
    }

    /**
     * Quiet reads still have their own request generation and retain visible read errors.
     *
     * This is the tick the whole page runs on: the screen and, when the reader is on it, the
     * conversation. The conversation used to be refreshed only by a button, on the theory that a
     * log on disk changes rarely — but an agent that is writing a reply changes it every second, and
     * a reader who switched to 对话 to watch it work should see it work. A tick that finds the
     * conversation readable while the terminal is being read costs one more exec on the same
     * connection; a tick that finds it unreadable is skipped entirely.
     */
    fun refreshPaneQuietly() {        val detail = _ui.value.detail
        val agent = detail.agent ?: return
        val streamLive = paneStream.value?.state?.value?.let { it.streaming && it.error == null } == true &&
            _paneTerminal.value?.error == null
        val now = System.currentTimeMillis()
        val fallbackDue = now - lastPaneLoadAt >= STREAM_FALLBACK_MILLIS
        if (!detail.readingPaused && !detail.sending && !detail.loading && loadJob?.isActive != true &&
            (!streamLive || fallbackDue)
        ) {
            loadPane(agent, quiet = true, visible = true)
        }
        // One follow-up read per tick at most, and only for a pane whose conversation exists.
        if (detail.reading == AgentReading.CHAT && detail.transcript != null &&
            !detail.transcriptLoading && !detail.readingPaused && !detail.sending
        ) {
            // A finished agent writes nothing: re-reading up to 16 MB over SSH every tick for a
            // log that cannot have changed is pure cost. A live one is read every tick.
            val live = agent.status == AgentStatus.WORKING || agent.status == AgentStatus.WAITING
            val idleFor = System.currentTimeMillis() - detail.transcriptReadAt
            if (live || idleFor > 30_000L) loadTranscript()
        }
    }

    /** Freeze evidence during selection or deliberate reading; explicit refresh remains available. */
    fun setReadingPaused(paused: Boolean) {
        val page = ticket() ?: return
        if (_ui.value.detail.readingPaused == paused) return
        // The first load still supplies evidence when TalkBack pauses a newly opened page.
        // Once evidence is visible, invalidate an in-flight quiet read before freezing it.
        // Freezing the view must not invalidate an approval's preflight/post-read.
        val freezeVisible = paused && _ui.value.detail.loadedAt != null && !_ui.value.detail.sending
        if (freezeVisible) {
            readGeneration++
            loadJob?.cancel()
        }
        updateDetail(page) {
            val sameSequence = _ui.value.repo.agents.any { live -> live.key == page.agentKey && live.stateChangeSeq == it.shownSeq }
            it.copy(readingPaused = paused, loading = if (freezeVisible) false else it.loading,
                stale = it.stale || (freezeVisible && !sameSequence))
        }
        if (!paused && !_ui.value.detail.sending) _ui.value.detail.agent?.let { loadPane(it, quiet = true) }
    }

    private fun applyPane(
        page: PageTicket,
        pane: PaneText,
        shownSeq: Long,
        paneOnly: Boolean = false,
        requestedLines: Int = PANE_READ_LINES,
        visible: Boolean = false,
    ) {
        if (!matches(page)) return
        // A quiet poll only carries the tail, so fold it into the wider history already on the
        // page instead of replacing it. The fresh tail still wins wherever the two overlap.
        val previousText = if (_ui.value.detail.agent?.key == page.agentKey) _ui.value.detail.text else ""
        val mergedText = PaneHistory.merge(previousText, pane.text)
        // Host-rendered reads remain a history/fallback window. They never enter VtScreen, but the
        // core records the replacement and its fingerprint so viewport decisions have one owner.
        // A visible-viewport poll is merged into the page text above, but must not overwrite the
        // wider snapshot metadata the core keeps for history requests/resize decisions.
        if (!visible && paneTerminalCore.state().paneKey == page.agentKey) {
            _paneTerminal.value = paneTerminalCore.onPaneSnapshot(
                generation = paneTerminalCore.state().generation,
                text = pane.text,
                revision = pane.revision ?: 0L,
                requestedLines = requestedLines,
                truncated = pane.truncated,
                loadedAt = System.currentTimeMillis(),
            )
        }
        operations.observe(page.agentKey, ApprovalPolicy.evidence(pane))
        var cachedEntry: PaneHistoryCache.Entry? = null
        updateDetail(page) { current ->
            val changed = current.text != mergedText
            val next = reconcileSent(current, mergedText).copy(
                text = mergedText,
                textChangedAt = if (changed || current.textChangedAt == 0L) System.currentTimeMillis() else current.textChangedAt,
                revisionChangedAt = if (pane.revision != current.revision || current.revisionChangedAt == 0L) {
                    System.currentTimeMillis()
                } else {
                    current.revisionChangedAt
                },
                ask = ApprovalPolicy.evidence(pane).ask,
                loading = false, revision = pane.revision, shownSeq = shownSeq,
                truncated = if (visible) current.truncated else pane.truncated,
                loadedAt = System.currentTimeMillis(),
                // A pane read and the agent snapshot are separate requests. A status
                // transition during the read leaves their ordering unknown. A pane with no
                // agent has no status to compare, so only foreground affects its freshness.
                // A pane read and an agent snapshot are separate requests, so their sequence numbers
                // legitimately disagree for the length of one poll: the agent moved on while this
                // read was in flight. That is normal freshness lag, not suspect evidence — treating
                // it as suspect put a yellow warning bar over a page that had just been read. The
                // page is only stale when nothing is reading it at all.
                stale = !foreground,
                // New screen content does not answer a refusal. "Nothing was sent" stays until the
                // reader acts on it; only an explicit refresh or a new action clears it.
                error = if (current.errorSticky) current.error else null,
            )
            cachedEntry = if (next.text.isNotBlank()) {
                PaneHistoryCache.Entry(next.text, next.historyEnded, next.historyLines, next.historyFailed)
            } else null
            next
        }
        cachedEntry?.let { paneHistoryCache.put(page.agentKey, it) }
    }

    /**
     * The conversation side of the page.
     *
     * Fetched when the reader opens 对话 and then once per poll for as long as it is open: the
     * terminal stream already costs one channel per page, so a chat nobody opened must not add a
     * second. A failure is kept on the state (with its reason) rather than raised, because the
     * terminal behind it is still perfectly usable.
     *
     * The read is cancelled when the page closes or the next tick supersedes it; a cancelled read
     * is not a failure, so it neither reports an error nor lands in the caller's completion.
     */
    fun loadTranscript(force: Boolean = false) {
        val page = ticket() ?: return
        val detail = _ui.value.detail
        val agent = detail.agent ?: return
        if (detail.transcriptLoading && !force) return
        val pane = _ui.value.repo.hosts.firstOrNull { it.host.id == agent.hostId }
            ?.structure?.panes?.firstOrNull { it.id == agent.paneId }
        val ref = pane?.sessionValue?.takeIf { it.isNotBlank() }?.let { value ->
            // The bridge reports the CLI in `agent_session.agent`; the pane row does not carry it,
            // so the agent's own kind is the same answer for every host we have seen.
            TranscriptSource.Ref(agent = if (agent.kind == "claude") "claude" else agent.kind, kind = pane.sessionKind ?: "id", value = value)
        }
        val previous = detail.transcript
        val incremental = !force && previous != null && previous.failure == null &&
            previous.filePath.isNotBlank() && previous.fileBytes > 0
        updateDetail(page) { it.copy(transcriptLoading = true) }
        transcriptGeneration++
        val generation = transcriptGeneration
        val read = transcriptJob
        read?.cancel()
        // A coroutine whose parent was cancelled must not go on to publish: `cancel()` asks a
        // suspending read to stop, but a read that has already returned satisfies `join()` without
        // the body ever observing the cancellation, and the update that followed then ran against a
        // page the reader had left. `isActive` is the question that answer actually needs.
        val job = viewModelScope.launch {
          try {
            val result = try {
                Result.success(
                    repository.readTranscript(
                        hostId = agent.hostId,
                        ref = ref,
                        cwd = pane?.cwd ?: agent.cwd,
                        maxBytes = detail.transcriptBytes,
                        agentKind = agent.kind,
                        afterPath = if (incremental) previous?.filePath.orEmpty() else "",
                        afterBytes = if (incremental) previous?.fileBytes ?: 0L else 0L,
                    ),
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Leaving the page cancels the read. That is not an error the reader caused, and
                // reporting it would put a failure notice on the terminal they went back to.
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            if (!isActive || !matches(page) || page.agentKey != agent.key) return@launch
            // A failed read must still lower the flag: the follow tick skips while it is up, so one
            // lost read would silently stop the conversation from ever updating again.
            updateDetail(page) {
                val read = result.getOrNull()
                val prior = it.transcript
                val keepPrior = !force && read?.failure != null && prior != null && prior.failure == null
                val merged = when {
                    read == null || keepPrior -> prior
                    read.delta && prior != null && prior.filePath == read.filePath ->
                        // Append only a read that moved the cursor forward. A delta whose cursor
                        // did not advance (a log that was rewritten, a capped line) is not new
                        // output; appending it repeats turns already on screen forever.
                        if (read.turns.isEmpty() || read.fileBytes <= prior.fileBytes) {
                            prior.copy(
                                source = read.source,
                                failure = null,
                                filePath = read.filePath,
                                fileBytes = maxOf(prior.fileBytes, read.fileBytes),
                            )
                        } else {
                            prior.copy(
                                turns = prior.turns + read.turns,
                                source = read.source,
                                failure = null,
                                filePath = read.filePath,
                                fileBytes = read.fileBytes,
                            )
                        }
                    else -> read
                }
                val ended = when {
                    result.isFailure || read == null || keepPrior -> it.transcriptEnded
                    read.delta -> it.transcriptEnded
                    else -> read.whole
                }
                it.copy(
                    transcript = merged,
                    transcriptLoading = false,
                    // Only a successful reading may claim the top of the log: a failed wider read
                    // that lowered the flag would end history on evidence that never arrived.
                    transcriptEnded = ended,
                    transcriptReadAt = if (result.isSuccess) System.currentTimeMillis() else it.transcriptReadAt,
                )
            }
            // A request for older history that had to wait for this read: serve it now.
            if (transcriptMoreWanted) {
                transcriptMoreWanted = false
                if (result.isSuccess) viewModelScope.launch { loadMoreChat() }
            }
          } finally {
            // Cancelled, timed out, or abandoned: this read is over, and the flag it raised must
            // come down with it unless a newer read now owns the flag.
            withContext(kotlinx.coroutines.NonCancellable) {
                if (transcriptGeneration == generation && matches(page)) {
                    updateDetail(page) { it.copy(transcriptLoading = false) }
                }
            }
          }
        }
        transcriptJob = job
    }

    /**
     * Reads further back in the agent's own session log.
     *
     * The log is only ever read from its tail, so "older" is a wider window over the same file: each
     * reading is a superset of the last, and the conversation view keeps its place because the page
     * re-anchors on the item it was showing. A reading that came back whole means the reader has
     * reached the agent's first turn, and the page stops asking.
     */
    /** A request for older history that arrived while a read was already running. */
    private var transcriptMoreWanted = false

    fun loadMoreChat() {
        val detail = _ui.value.detail
        if (detail.transcriptEnded) return
        // The follow tick reads the log every second or so, so "at the top" usually arrives while
        // one of those reads is in flight. Dropping the request there made scrolling up do nothing
        // at all: the top is re-entered, but the list never moved, so nothing asked again.
        if (detail.transcriptLoading) {
            transcriptMoreWanted = true
            return
        }
        if (detail.transcript == null) return loadTranscript()
        val next = (detail.transcriptBytes * 2).coerceAtMost(MAX_TRANSCRIPT_BYTES)
        if (next == detail.transcriptBytes) return
        transcriptMoreWanted = false
        updateDetail(ticket() ?: return) { it.copy(transcriptBytes = next) }
        loadTranscript(force = true)
    }

    private fun loadPane(
        agent: Agent,
        quiet: Boolean = false,
        history: Boolean = false,
        visible: Boolean = false,
    ) {
        val page = ticket() ?: return
        if (!matches(page) || page.agentKey != agent.key || !foreground) return
        // A quiet poll is a tail, not an archive. Re-using the widened history width made every
        // three-second poll re-download everything the reader had ever scrolled back to.
        val lines = when {
            history -> _ui.value.detail.historyLines
            visible -> paneViewport?.second?.plus(2) ?: PANE_READ_LINES
            else -> PANE_READ_LINES
        }
        lastPaneLoadAt = System.currentTimeMillis()
        val request = ++readGeneration
        loadJob?.cancel()
        loadIsHistory = history
        if (!history) flushPendingPaneResize(force = true)
        updateDetail(page) {
            val keep = quiet && it.errorSticky
            // A history read is a long, widening request even when it is "quiet" (no error strip).
            // Keeping loading=true is what stops the 1–3s poll loop from cancelling it as if it were
            // just another stale tail read — the reason scrolling up could sit forever on short
            // history without ever finishing the next width.
            it.copy(loading = history || !quiet, error = if (keep) it.error else null, errorSticky = keep)
        }
        loadJob = viewModelScope.launch {
            try {
                if (history && paneTerminalCore.state().paneKey == agent.key) {
                    _paneTerminal.value = paneTerminalCore.historyLoading(lines)
                }
                // The terminal page must show the pane's own rendered rows, not the bridge's
                // unwrapped approximation: unwrapping rewrites line breaks and drops the layout
                // the program actually drew.
                val pane = repository.readPane(agent, lines, history = history, unwrapped = false, visible = visible)
                currentCoroutineContext().ensureActive()
                if (request == readGeneration) {
                    applyPane(
                        page,
                        pane,
                        agent.stateChangeSeq,
                        paneOnly = !agent.hasAgent,
                        requestedLines = if (visible) maxOf(1, _ui.value.detail.readLines) else lines,
                        visible = visible,
                    )
                    // A history read that came back complete means the host had nothing older to
                    // give: the page should say "earliest" rather than silently ignoring the next
                    // swipe.
                    updateDetail(page) {
                        // "Earliest" is a claim about the host's buffer, so it needs more than the
                        // absence of a truncation flag: the host must have returned less than asked.
                        val complete = !pane.truncated && pane.text.count { c -> c == '\n' } + 1 < lines
                        // Remember the width that actually came back. A failed retry must ask for
                        // that same width again, not for a bigger one: widening after a failure
                        // grows exactly the request that just timed out.
                        if (history) {
                            historyAutoRetries = 0
                            it.copy(readLines = lines, historyFrontier = lines, historyEnded = complete)
                        } else if (visible) {
                            it
                        } else {
                            // A routine tail poll must not shrink the width recorded by a wider
                            // history read: that would make the next failure retry the smaller
                            // request, and would make "returned less than asked" lie about what
                            // asked for.
                            it.copy(readLines = maxOf(it.readLines, lines))
                        }
                    }
                    if (history) flushPendingPaneResize(force = true)
                    // The page is on screen and the content has been rendered: this finished turn is
                    // no longer news. Only agents have a turn to acknowledge.
                    if (agent.hasAgent) SeenMarks.mark(agent.key, agent.completionSeq)
                }
            } catch (timedOut: TimeoutCancellationException) {
                // A timeout is an answer, not a supersession: the request was ours and it failed.
                // It has to be caught before `CancellationException`, which it also is, or the page
                // never learns that the wider read was too big and the retry row never appears.
                if (request == readGeneration) {
                    if (history && paneTerminalCore.state().paneKey == agent.key) {
                        _paneTerminal.value = paneTerminalCore.historyFailed(lines, dev.herdwatch.data.humanize(timedOut))
                    }
                    updateDetail(page) {
                        if (history) it.copy(loading = false, historyFailed = true, historyEnded = false)
                        else it.copy(
                            loading = false,
                            stale = true,
                            error = Str.get(R.string.vm_read_failed, dev.herdwatch.data.humanize(timedOut)),
                        )
                    }
                    if (history) {
                        scheduleHistoryAutoRetry(agent, page)
                        flushPendingPaneResize(force = true)
                    }
                }
            } catch (cancelled: CancellationException) {
                // Superseded, not broken: whoever replaced this read owns the page state now.
                currentCoroutineContext().ensureActive()
                throw cancelled
            } catch (t: Throwable) {
                if (request == readGeneration) {
                    if (history && paneTerminalCore.state().paneKey == agent.key) {
                        _paneTerminal.value = paneTerminalCore.historyFailed(lines, dev.herdwatch.data.humanize(t))
                    }
                    updateDetail(page) {
                        if (history) {
                            // The screen keeps what it already shows and says so quietly; an error strip
                            // for "we could not fetch older lines" read as a broken connection. This is
                            // retryable, unlike exhaustion, so the page offers the action again.
                            it.copy(loading = false, historyFailed = true, historyEnded = false)
                        } else {
                            it.copy(
                                loading = false,
                                stale = true,
                                error = Str.get(R.string.vm_read_failed, dev.herdwatch.data.humanize(t)),
                            )
                        }
                    }
                    if (history) {
                        scheduleHistoryAutoRetry(agent, page)
                        flushPendingPaneResize(force = true)
                    }
                }
            }
        }
    }

    /**
     * Reads further back in the terminal buffer.
     *
     * The bridge has no cursor, so "older" means "ask for a bigger tail". Doubling the request is
     * the honest way to do it: every response is a superset of the previous one, and the reader
     * keeps its place because the page re-anchors on the new height.
     *
     * [force] is the difference between the two callers. The automatic trigger fires while the
     * reader sits at the top, which is also exactly when a poll or a wide read may be in flight;
     * dropping those requests is why scrolling up looked like it did nothing. An explicit tap
     * therefore wins the race — [loadPane] cancels the read it supersedes.
     */
    fun setTerminalFollow(following: Boolean, bottomDistanceRows: Int) {
        if (_paneTerminal.value == null) return
        val intent = if (following) FollowIntent.FOLLOWING else FollowIntent.READING_OLDER
        _paneTerminal.value = paneTerminalCore.setFollowIntent(
            intent = intent,
            anchor = ViewportAnchor(bottomDistanceRows = bottomDistanceRows.coerceAtLeast(0)),
        )
    }

    fun loadMoreHistory(force: Boolean = false) {
        val detail = _ui.value.detail
        val agent = detail.agent ?: return
        if (detail.sending) return
        if (!force && (detail.loading || detail.historyFailed)) return
        if (!force && detail.historyEnded) return
        if (!force && scrollbackJob?.isActive == true) return
        // Another trigger while a wider read is in flight would cancel it and double the request again.
        if (!force && loadIsHistory && loadJob?.isActive == true) return
        if (force) scrollbackJob?.cancel()
        // Always try the host's real scrollback first. `pane.read recent` is capped at 1000 rows on
        // the host, so a short tail read is not evidence that the pane has no older output; the
        // old "returned less than asked => ended" shortcut marked history exhausted before the
        // scrollback pager was ever asked. Falling back to the widening tail read is handled inside
        // startScrollback when the host has no scroll control.
        startScrollback(agent, detail)
    }

    /**
     * Pages the host pane's scrollback, then falls back to the wider tail read for hosts that do
     * not implement `pane.scroll`.
     */
    private fun startScrollback(agent: Agent, detail: DetailState) {
        val page = ticket() ?: return
        if (!matches(page) || page.agentKey != agent.key) return
        val held = ScrollbackAssembler.lines(detail.text)
        // Leave historyFailed/historyEnded alone until this attempt has an answer: a host without
        // scroll support falls back to the widening read, which needs the failed frontier intact.
        updateDetail(page) {
            it.copy(loading = true, error = null)
        }
        scrollbackJob = viewModelScope.launch {
            val outcome = try {
                Result.success(repository.readScrollback(agent, held))
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                // A timeout is an answer, not a supersession: keep it as a failed retry.
                Result.failure(cancelled)
            } catch (t: Throwable) {
                Result.failure(t)
            }
            if (!isActive || !matches(page) || _ui.value.detail.agent?.key != agent.key) return@launch
            if (outcome.isFailure) {
                updateDetail(page) {
                    it.copy(loading = false, historyFailed = true, historyEnded = false)
                }
                scheduleHistoryAutoRetry(agent, page)
                flushPendingPaneResize(force = true)
                return@launch
            }
            val read = outcome.getOrNull()
            if (read == null) {
                // This host has no scroll control (or no scroll range): keep the old widening read
                // working, and remember that any "no more" answer comes from a host limitation.
                retryWiderHistory(agent, _ui.value.detail, unsupported = true)
                return@launch
            }
            val latest = _ui.value.detail
            val latestRows = ScrollbackAssembler.lines(latest.text)
            // A quiet poll may have extended the tail, but the top rows we paged against must still
            // be there. If the pane was cleared or reflowed, throw this page away and let the
            // reader try again from the new screen.
            val prefixStillHeld = latestRows.size >= held.size &&
                (held.isEmpty() || latestRows.subList(0, held.size) == held)
            if (!prefixStillHeld) {
                updateDetail(page) {
                    it.copy(loading = false, historyFailed = true, historyEnded = false)
                }
                scheduleHistoryAutoRetry(agent, page)
                flushPendingPaneResize(force = true)
                return@launch
            }
            if (read.olderRows.isEmpty() && !read.reachedTop) {
                // The scrollback pager made no progress and did not reach the top. Rather than
                // reporting "earliest" (which locks the page), fall back to the wider tail read.
                retryWiderHistory(agent, latest, unsupported = true)
                return@launch
            }
            val merged = if (read.olderRows.isEmpty()) latestRows else read.olderRows + latestRows
            val capped = if (merged.size > MAX_HISTORY_LINES) {
                merged.subList(merged.size - MAX_HISTORY_LINES, merged.size)
            } else merged
            var cachedScrollback: PaneHistoryCache.Entry? = null
            updateDetail(page) {
                val next = it.copy(
                    text = capped.joinToString("\n"),
                    loading = false,
                    historyFailed = false,
                    historyUnsupported = false,
                    // Also end when the local cap dropped rows: paging again would only re-fetch
                    // and re-discard the same oldest rows forever.
                    historyEnded = read.reachedTop || merged.size >= MAX_HISTORY_LINES,
                    historyLines = maxOf(it.historyLines, capped.size),
                    readLines = maxOf(it.readLines, capped.size),
                )
                cachedScrollback = PaneHistoryCache.Entry(next.text, next.historyEnded, next.historyLines, false)
                next
            }
            cachedScrollback?.let { paneHistoryCache.put(agent.key, it) }
            historyAutoRetries = 0
            flushPendingPaneResize(force = true)
        }
    }

    /** One automatic retry after a history failure; a second failure leaves the retry row up. */
    private fun scheduleHistoryAutoRetry(agent: Agent, page: PageTicket) {
        if (historyAutoRetries >= 1) return
        historyAutoRetries++
        viewModelScope.launch {
            delay(HISTORY_AUTO_RETRY_DELAY_MS)
            if (!matches(page) || _ui.value.detail.agent?.key != agent.key) return@launch
            val detail = _ui.value.detail
            if (!detail.historyFailed || detail.sending) return@launch
            // A manual retry (or any other history read) may have started during the delay;
            // force-loading now would cancel that live request. Leave it to its own outcome.
            if (detail.loading || scrollbackJob?.isActive == true || (loadIsHistory && loadJob?.isActive == true)) return@launch
            loadMoreHistory(force = true)
        }
    }

    private fun retryWiderHistory(agent: Agent, detail: DetailState, unsupported: Boolean = false) {
        val base = if (detail.historyFailed) detail.historyFrontier else detail.historyLines
        val next = (base * 2).coerceAtMost(MAX_HISTORY_LINES)
        // Compared with the base, not with the last attempt: after a failure the last attempt WAS
        // this width, and asking for it again is the retry the page promises.
        if (next == base) {
            updateDetail(ticket() ?: return) {
                it.copy(
                    historyEnded = true,
                    historyUnsupported = it.historyUnsupported || unsupported,
                )
            }
            // No wider read will run to release a resize deferred during this history attempt.
            flushPendingPaneResize(force = true)
            return
        }
        updateDetail(ticket() ?: return) {
            it.copy(
                historyLines = next,
                historyFrontier = base,
                historyFailed = false,
                historyEnded = false,
                historyUnsupported = it.historyUnsupported || unsupported,
            )
        }
        loadPane(agent, quiet = true, history = true)
    }

    private fun recordSent(agentKey: String, text: String) {
        updateDetail(PageTicket(agentKey, pageGeneration)) {
            it.copy(sent = (it.sent + SentMessage(nextSendId++, text, System.currentTimeMillis())).takeLast(12))
        }
    }

    /**
     * Marks a local send as echoed once the screen carries it.
     *
     * Matching is on the tail of the message, because a TUI wraps long prompts across rows and the
     * snapshot may only hold the last few lines of it.
     */
    private fun reconcileSent(detail: DetailState, screen: String): DetailState {
        if (detail.sent.isEmpty()) return detail
        val flat = screen.filterNot { it.isWhitespace() }
        var changed = false
        val next = detail.sent.map { message ->
            if (message.echoed) return@map message
            val probe = message.text.filterNot { it.isWhitespace() }.takeLast(24)
            if (probe.isNotEmpty() && flat.contains(probe)) {
                changed = true
                message.copy(echoed = true)
            } else message
        }
        return if (changed) detail.copy(sent = next) else detail
    }

    fun setDraft(text: String) {
        val page = ticket() ?: return
        operations.setDraft(page.agentKey, text)
        syncOperation(page.agentKey)
    }

    private fun beginOperation(agent: Agent): OperationState.Record? {
        if (!connected(agent)) return null
        val record = operations.begin(agent.key) ?: run {
            // A write still waiting for a human check locks the page. Every caller used to return
            // silently here, so the strip's keys, the composer and the stop button all looked
            // broken while the notice above them already said why. Say it at the point of refusal.
            if (_ui.value.detail.agent?.key == agent.key) {
                _ui.update { it.copy(detail = it.detail.copy(error = Str.get(R.string.agent_verify_required), errorSticky = true)) }
            }
            return null
        }
        // Invalidate reads already in flight, so they cannot restore pre-write evidence.
        readGeneration++
        loadJob?.cancel()
        _ui.update { it.copy(detail = decorate(it.detail.copy(loading = false, stale = true, error = null, errorSticky = false))) }
        return record
    }

    private fun finishOperation(agent: Agent, record: OperationState.Record, notice: String, uncertain: Boolean, blocked: ApprovalEvidence? = null) {
        operations.finish(agent.key, record.id, notice, uncertain, blocked)
        syncOperation(agent.key)
    }

    /** Call only after the user has read the remote state and explicitly acknowledged it. */
    fun confirmOperationVerified() {
        val page = ticket() ?: return
        val detail = _ui.value.detail
        if (!decorate(detail).canVerifyOperation) return
        operations.verified(page.agentKey)
        // Acknowledging is the answer to the refusal we printed on this page. Leaving the sticky
        // error up would re-draw "the last write has no receipt" on the very next decorate, so the
        // page would look locked again the instant it was released.
        if (detail.errorSticky) detail.error?.let { if (it == Str.get(R.string.agent_verify_required)) _ui.update { it.copy(detail = it.detail.copy(error = null, errorSticky = false)) } }
        syncOperation(page.agentKey)
    }

    fun choose(option: AskOption) {
        val page = ticket() ?: return
        val detail = decorate(_ui.value.detail)
        val agent = detail.agent ?: return
        val frozen = evidence(detail)
        val invalid = ApprovalPolicy.validate(frozen, option, frozen)
        if (invalid != null || !detail.canChoose) {
            updateDetail(page) { it.copy(error = invalid ?: Str.get(R.string.vm_approval_verify_first), errorSticky = true) }
            return
        }
        val operation = beginOperation(agent) ?: run {
            updateDetail(page) { it.copy(error = Str.get(R.string.vm_approval_not_sent), errorSticky = true) }
            return
        }
        val preflightRequest = readGeneration
        viewModelScope.launch {
            var attempted = false
            var accepted = false
            var notice = Str.get(R.string.vm_approval_cancelled)
            var uncertain = false
            var blocked: ApprovalEvidence? = null
            try {
                val fresh = ApprovalPolicy.evidence(repository.readPane(agent, PANE_READ_LINES))
                currentCoroutineContext().ensureActive()
                // A preflight completing on another page must never initiate a write.
                if (!matches(page) || !connected(agent) || preflightRequest != readGeneration) return@launch
                val current = _ui.value.repo.agents.firstOrNull { it.key == agent.key }
                val reason = ApprovalPolicy.validate(frozen, option, fresh)
                    ?: if (current?.status != AgentStatus.WAITING && current?.status != AgentStatus.UNKNOWN) Str.get(R.string.vm_not_waiting_not_sent) else null
                if (reason != null) {
                    applyPane(page, fresh.pane, agent.stateChangeSeq)
                    notice = reason
                    updateDetail(page) { it.copy(error = reason) }
                    return@launch
                }
                attempted = true

                blocked = fresh
                repository.sendKeys(agent, option.keys).getOrThrow()
                accepted = true
                currentCoroutineContext().ensureActive()
                // Successful writes stay silent; the screen itself is the receipt. Only an
                // unresolved outcome earns a line, because a disclaimer makes people doubt the app.
                notice = ""
                uncertain = true
                // One round trip plus a redraw is often slower than 700ms. Declaring uncertainty
                // that fast turned ordinary successes into an amber warning and a confirmation
                // ritual, so look once more before saying anything at all.
                var after: PaneText? = null
                for (wait in listOf(700L, 1600L)) {
                    delay(wait)
                    if (!matches(page) || !foreground) return@launch
                    val postRequest = ++readGeneration
                    loadJob?.cancel()
                    val read = repository.readPane(agent, PANE_READ_LINES)
                    currentCoroutineContext().ensureActive()
                    if (!matches(page) || postRequest != readGeneration) return@launch
                    applyPane(page, read, agent.stateChangeSeq)
                    after = read
                    if (read.truncated || !ApprovalPolicy.sameContext(fresh, ApprovalPolicy.evidence(read))) break
                }
                val settled = after
                if (settled == null || settled.truncated) {
                    notice = ""
                } else if (ApprovalPolicy.sameContext(fresh, ApprovalPolicy.evidence(settled))) {
                    notice = Str.get(R.string.vm_key_accepted_unchanged)
                } else {
                    notice = ""
                    uncertain = false
                }
            } catch (cancelled: CancellationException) {
                notice = when {
                    accepted -> Str.get(R.string.vm_key_accepted_verify_cancelled)
                    attempted -> Str.get(R.string.vm_approval_interrupted)
                    else -> Str.get(R.string.vm_approval_verify_cancelled)
                }
                uncertain = attempted
                throw cancelled
            } catch (t: Throwable) {
                uncertain = attempted
                notice = when {
                    accepted -> Str.get(R.string.vm_key_accepted_read_failed, dev.herdwatch.data.humanize(t))
                    attempted -> Str.get(R.string.vm_approval_uncertain, dev.herdwatch.data.humanize(t))
                    else -> Str.get(R.string.vm_reread_failed_not_sent, dev.herdwatch.data.humanize(t))
                }
            } finally {
                finishOperation(agent, operation, notice, uncertain, blocked)
            }
        }
    }

    fun sendRawKeys(keys: List<String>) {
        if (keys.isEmpty()) return
        val capturedKeys = keys.toList()
        paneTerminalCore.setOwnership(InputOwnership.OWNED)
        _paneTerminal.value = paneTerminalCore.state()
        paneStream.value?.takeIf { it.controls }?.let { stream ->
            sendViaStream(Str.get(R.string.vm_label_keys), stream) { it.typeBytes(keyBytes(capturedKeys)) }
            return
        }
        sendManual(Str.get(R.string.vm_label_keys), rpc = { repository.sendKeys(it, capturedKeys) })
    }

    /**
     * Key-strip names translated to the bytes a PTY expects.
     *
     * Only used while our own control stream owns the pane; the bridge path keeps sending the same
     * names to `pane.send_input`, which understands them itself. A sequence that already starts with
     * ESC is passed through untouched, so a caller can hand over a raw escape code.
     */
    private fun keyBytes(keys: List<String>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (key in keys) {
            when {
                key.startsWith("\u001b") -> out.write(key.toByteArray(Charsets.UTF_8))
                key.length == 1 -> out.write(key.toByteArray(Charsets.UTF_8))
                else -> when (key.lowercase()) {
                    "enter", "return", "ctrlm" -> out.write(13)
                    "tab" -> out.write(9)
                    "shift-tab", "backtab" -> out.write("\u001b[Z".toByteArray(Charsets.UTF_8))
                    "esc", "escape" -> out.write(27)
                    "backspace", "del", "delete" -> out.write(127)
                    "up" -> out.write("\u001b[A".toByteArray(Charsets.UTF_8))
                    "down" -> out.write("\u001b[B".toByteArray(Charsets.UTF_8))
                    "right" -> out.write("\u001b[C".toByteArray(Charsets.UTF_8))
                    "left" -> out.write("\u001b[D".toByteArray(Charsets.UTF_8))
                    "home" -> out.write("\u001b[H".toByteArray(Charsets.UTF_8))
                    "end" -> out.write("\u001b[F".toByteArray(Charsets.UTF_8))
                    "pgup", "pageup" -> out.write("\u001b[5~".toByteArray(Charsets.UTF_8))
                    "pgdn", "pagedown" -> out.write("\u001b[6~".toByteArray(Charsets.UTF_8))
                    "ctrl-c" -> out.write(3)
                    "ctrl-d" -> out.write(4)
                    "ctrl-z" -> out.write(26)
                    "ctrl-l" -> out.write(12)
                    "space" -> out.write(32)
                }
            }
        }
        return out.toByteArray()
    }

    /**
     * Literal IME typing into a controlled pane: the pane itself is the editor.
     *
     * Deliberately not routed through [sendInput]: that one stages a draft and records an
     * operation, which is right for a composer submission but wrong for keystrokes — a draft
     * would duplicate what the PTY already echoes, and half-typed text must survive untouched.
     */
    fun typeIntoPane(text: String) {
        if (text.isEmpty()) return
        // Without a controlling stream, fall back to the bridge: the pane may predate streaming
        // support or the stream may still be reconnecting. Dropping IME keystrokes here makes the
        // terminal look alive while nothing reaches the shell.
        if (paneStream.value?.takeIf { it.controls } == null) {
            sendLegacyInput(text)
            return
        }
        paneTerminalCore.setOwnership(InputOwnership.OWNED)
        _paneTerminal.value = paneTerminalCore.state()
        typeLive { it.typeText(text) }
    }

    /** Control bytes from the IME bridge (DEL, arrows, Enter). No draft, no operation record. */
    fun typeBytesIntoPane(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        if (paneStream.value?.takeIf { it.controls } == null) {
            sendLegacyInput(String(bytes, Charsets.UTF_8))
            return
        }
        paneTerminalCore.setOwnership(InputOwnership.OWNED)
        _paneTerminal.value = paneTerminalCore.state()
        typeLive { it.typeBytes(bytes) }
    }

    /** Direct keystrokes through the bridge when no control stream exists. */
    private fun sendLegacyInput(text: String) {
        if (!decorate(_ui.value.detail).canSend) return
        sendManual(Str.get(R.string.vm_label_input), rpc = { repository.sendInput(it, text, emptyList()) })
    }

    /**
     * Keystrokes into a controlled pane, one launch each so their order is the order they were typed.
     *
     * Not an operation (that would flag the screen stale and drop the next key), but the same gate:
     * nothing is typed while a write is unconfirmed, the host is down, or an approval we already sent
     * is waiting for the user to verify it. A write that did not reach the pane says so.
     */
    private fun typeLive(write: suspend (PaneStream) -> Boolean) {
        val page = ticket() ?: return
        val stream = paneStream.value?.takeIf { it.controls }
        if (stream == null) {
            // Never let an optimistic keystroke vanish without a word: without a controlling stream
            // there is no writer for direct IME input, so tell the reader it was not sent.
            updateDetail(page) {
                it.copy(
                    error = Str.get(R.string.vm_send_not_sent, Str.get(R.string.vm_label_input), Str.get(R.string.terminal_connection_lost)),
                    errorSticky = false,
                )
            }
            return
        }
        if (!decorate(_ui.value.detail).canSend) return
        viewModelScope.launch {
            if (!write(stream) && matches(page)) {
                updateDetail(page) {
                    it.copy(error = Str.get(R.string.vm_send_not_sent, Str.get(R.string.vm_label_keys), streamFailure(stream)), errorSticky = false)
                }
            }
        }
    }

    private fun streamFailure(stream: PaneStream): String =
        stream.state.value.error ?: Str.get(R.string.terminal_connection_lost)

    /**
     * Sends through our own control stream with the same gate as [sendManual]: the page must be
     * connected and idle, the operation is recorded, and a write that did not reach the pane is
     * reported as not sent instead of silently succeeding.
     */
    private fun sendViaStream(
        label: String,
        stream: PaneStream,
        onWritten: () -> Unit = {},
        write: suspend (PaneStream) -> Boolean,
    ) {
        val page = ticket() ?: return
        val agent = _ui.value.detail.agent ?: return
        val operation = beginOperation(agent) ?: return
        viewModelScope.launch {
            var written = false
            var notice = Str.get(R.string.vm_send_cancelled, label)
            try {
                currentCoroutineContext().ensureActive()
                if (!matches(page) || !connected(agent)) return@launch
                written = write(stream)
                if (written) {
                    notice = ""
                    onWritten()
                } else {
                    notice = Str.get(R.string.vm_send_not_sent, label, streamFailure(stream))
                }
            } catch (cancelled: CancellationException) {
                notice = Str.get(R.string.vm_send_interrupted, label)
                throw cancelled
            } finally {
                finishOperation(agent, operation, notice, false)
            }
            // The write is confirmed, so the quiet re-read refreshes the evidence the page shows.
            if (written && matches(page) && foreground) {
                delay(140)
                if (matches(page) && foreground) loadPane(agent, quiet = true)
            }
        }
    }

    /** Terminal input for a pane: literal text into the PTY, no agent interpretation. */
    fun sendInput(text: String, submit: Boolean = true) {
        val value = text.trimEnd()
        if (value.isEmpty()) return
        val agent = _ui.value.detail.agent ?: return
        if (!decorate(_ui.value.detail).canSend) return
        // Our own control stream owns the pane: type straight into the PTY and skip the bridge, so
        // the pane sees one writer and the echo comes back on the stream we are drawing.
        paneStream.value?.takeIf { it.controls }?.let { stream ->
            // The draft stays until the line really reached the pane: a failed send keeps the text.
            operations.setDraft(agent.key, text)
            syncOperation(agent.key)
            val captured = operations.draft(agent.key)
            sendViaStream(Str.get(R.string.vm_label_input), stream, onWritten = {
                if (operations.draft(agent.key) == captured) operations.clearDraft(agent.key, captured)
                syncOperation(agent.key)
            }) {
                if (submit) {
                    // One control line for text + Enter: a split write could type the text and
                    // then fail on Enter, leaving the app claiming nothing was sent while the
                    // command already sits on the prompt.
                    it.typeBytes(value.toByteArray(Charsets.UTF_8) + byteArrayOf(13))
                } else {
                    it.typeText(value)
                }
            }
            return
        }
        // A newline inside `text` is not Enter: `pane.send_input` types the characters and drops the
        // line break, so the command sat at the prompt unexecuted until the user pressed the key
        // strip. Submit is a key press, not a character.
        val payload = value
        val submitKeys = if (submit) listOf("enter") else emptyList()
        // Clear only once the RPC was accepted: clearing up front threw the typed command away
        // whenever the pane was offline, so the user lost text and nothing was sent.
        operations.setDraft(agent.key, text)
        syncOperation(agent.key)
        val captured = operations.draft(agent.key)
        sendManual(Str.get(R.string.vm_label_input), rpc = { repository.sendInput(it, payload, submitKeys) }, onRpcAccepted = {
            if (operations.draft(agent.key) == captured) operations.clearDraft(agent.key, captured)
            syncOperation(agent.key)
        })
    }

    /**
     * Literal bytes for the key strip: escape sequences such as Shift+Tab, or a lone DEL.
     *
     * Not routed through [sendInput]: that one is a composer submission — it stages the text as a
     * draft so a failed send does not lose it. A key press has no draft, and staging one clobbered
     * whatever the user had half-typed.
     */
    fun sendRawBytes(bytes: String) {
        if (bytes.isEmpty()) return
        // While we own the pane the bytes go down the control channel like every other keystroke;
        // routing them through the bridge as well would give the pane two writers.
        paneStream.value?.takeIf { it.controls }?.let { stream ->
            sendViaStream(Str.get(R.string.vm_label_keys), stream) { it.typeBytes(bytes.toByteArray(Charsets.UTF_8)) }
            return
        }
        sendManual(Str.get(R.string.vm_label_keys), rpc = { repository.sendInput(it, bytes, emptyList()) })
    }

    fun sendPrompt(text: String = _ui.value.detail.draft, onSent: () -> Unit = {}) {
        val value = text.trim()
        if (value.isEmpty()) return
        val agent = _ui.value.detail.agent ?: return
        if (!decorate(_ui.value.detail).canSend) return
        // Explicit-text callers also get failure-safe draft storage.
        operations.setDraft(agent.key, text)
        syncOperation(agent.key)
        val captured = operations.draft(agent.key)
        var unchanged = false
        sendManual(Str.get(R.string.vm_label_reply), rpc = { repository.prompt(it, value) }, onRpcAccepted = {
            recordSent(agent.key, value)
            unchanged = operations.draft(agent.key) == captured
            if (captured.text == text) operations.clearDraft(agent.key, captured)
            syncOperation(agent.key)
        }) { page ->
            // Legacy composition-local callbacks must never clear another page or a newer draft.
            if (matches(page) && unchanged && (captured.text == text || captured.text.isEmpty())) onSent()
        }
    }

    private fun sendManual(
        label: String,
        rpc: suspend (Agent) -> Result<Unit>,
        onRpcAccepted: () -> Unit = {},
        onAccepted: (PageTicket) -> Unit = {},
    ) {
        val page = ticket() ?: return
        val agent = _ui.value.detail.agent ?: return
        val frozen = evidence(_ui.value.detail)
        val operation = beginOperation(agent) ?: return
        viewModelScope.launch {
            var attempted = false
            var accepted = false
            var rejection: HerdrRpcException? = null
            var notice = Str.get(R.string.vm_send_cancelled, label)
            try {
                currentCoroutineContext().ensureActive()
                if (!matches(page) || !connected(agent)) return@launch
                attempted = true
                operationRpc(request = { rpc(agent) }) {
                    accepted = true
                    onRpcAccepted()
                }
                notice = ""
                onAccepted(page)
                // Read back early and again after the program had time to echo. A single read at
                // 600 ms made every keystroke feel delayed by most of a second: the PTY echoes in
                // tens of milliseconds, and the pane redraws right after, so the first look hears
                // the echo and the second catches a slower TUI repaint.
                delay(140)
                if (matches(page) && foreground) loadPane(agent, quiet = true)
                delay(420)
                if (matches(page) && foreground) loadPane(agent)
            } catch (cancelled: CancellationException) {
                notice = if (accepted) Str.get(R.string.vm_send_accepted_verify_cancelled, label) else if (attempted) Str.get(R.string.vm_send_interrupted, label) else Str.get(R.string.vm_send_cancelled, label)
                throw cancelled
            } catch (t: Throwable) {
                if (t is HerdrRpcException) rejection = t
                notice = if (accepted) Str.get(R.string.vm_send_accepted_followup_failed, label, dev.herdwatch.data.humanize(t)) else if (t is HerdrRpcException) Str.get(R.string.vm_send_refused, label, dev.herdwatch.data.humanize(t)) else if (attempted) Str.get(R.string.vm_send_uncertain, label, dev.herdwatch.data.humanize(t)) else Str.get(R.string.vm_send_not_sent, label, dev.herdwatch.data.humanize(t))
            } finally {
                // A refusal is a receipt of its own: the bridge answered and nothing was written,
                // so the page must not stay locked waiting on a write that never happened.
                val uncertain = attempted && !accepted && rejection == null
                finishOperation(agent, operation, notice, uncertain, if (attempted) frozen else null)
                // A write the host accepted is the receipt for whatever the page was still asking
                // about; leaving the old notice up is the one moment it is certainly out of date.
                if (accepted) { operations.settle(agent.key); syncOperation(agent.key) }
            }
        }
    }

    fun saveHost(
        id: String?,
        label: String,
        host: String,
        port: String,
        user: String,
        authType: AuthType,
        secret: String,
        passphrase: String,
        session: String,
        herdrCommand: String,
        fallbackHost: String = "",
        fallbackPort: String = "",
    ) {
        if (_ui.value.addingHost) return
        _ui.update { it.copy(addingHost = true) }
        viewModelScope.launch {
            try {
                // Read the latest stored host rather than the dialog snapshot so a fingerprint
                // trusted while the sheet was open is never clobbered. Clear the pin only when
                // the machine's addresses actually changed.
                val existing = id?.let { hostId ->
                    repository.state.value.hosts.firstOrNull { it.host.id == hostId }?.host
                } ?: _ui.value.editingHost
                val trimmedHost = host.trim()
                val parsedPort = port.toIntOrNull() ?: 22
                val trimmedFallbackHost = fallbackHost.trim()
                val parsedFallbackPort = fallbackPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: 0
                val draft = HostConfig(
                    id = id ?: repository.newId(),
                    label = label.trim().ifBlank { trimmedHost },
                    host = trimmedHost,
                    port = parsedPort,
                    user = user.trim(),
                    authType = authType,
                    secret = secret,
                    passphrase = passphrase,
                    session = session.trim(),
                    herdrCommand = herdrCommand.trim().ifBlank { "herdr" },
                    fingerprint = null,
                    fallbackHost = trimmedFallbackHost,
                    fallbackPort = parsedFallbackPort,
                )
                val keptFingerprint = if (existing != null && existing.endpoints == draft.endpoints) {
                    existing.fingerprint
                } else {
                    null
                }
                val config = draft.copy(fingerprint = keptFingerprint)
                if (id == null) {
                    repository.addHost(config)
                } else {
                    repository.disconnectHost(config.id)
                    repository.updateHostAsync(config)
                }
                _ui.update {
                    it.copy(
                        addingHost = false,
                        showAddHost = false,
                        editingHost = null,
                        message = if (id == null) Str.get(R.string.vm_host_added, config.label) else Str.get(R.string.vm_host_updated, config.label),
                    )
                }
                if (id != null) {
                    // Reopen an active or failed terminal session for this host immediately so
                    // edited credentials or addresses take effect without requiring a manual retry.
                    if (sessions.controller(config.id) != null || _ui.value.screen == Screen.Terminal(config.id)) {
                        sessions.open(config, preferencesStore.state.value.terminalFontSize)
                    }
                    repository.connectHost(config.id)
                } else {
                    // Adding a machine is a means, not a destination. Landing back on an empty inbox
                    // with a toast made the user hunt for the button that does the thing they came
                    // for; the shell is the thing. First contact still stops at the fingerprint dialog.
                    openTerminal(config.id, pushPage = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                _ui.update {
                    it.copy(addingHost = false, message = Str.get(R.string.vm_save_failed, dev.herdwatch.data.humanize(t)))
                }
            } finally {
                _ui.update { it.copy(addingHost = false) }
            }
        }
    }

    fun deleteHost(hostId: String) {
        screenMutation(Str.get(R.string.vm_host_removed)) {
            sessions.close(hostId)
            if (terminalHostId.value == hostId) terminalHostId.value = null
            paneHistoryCache.removeHost(hostId)
            readingPositions.keys.removeAll { it == hostId || it.startsWith("$hostId:") }
            repository.removeHost(hostId)
            // Marks are keyed by "$hostId:$paneId" and only ever raised, so a deleted host would
            // leave entries nothing can read again.
            SeenMarks.retain(repository.state.value.hosts.mapTo(HashSet()) { it.host.id })
        }
    }

    fun reconnect(hostId: String) {
        if (!reconnecting.add(hostId)) return
        val page = ticket()
        _ui.update { it.copy(detail = decorate(it.detail)) }
        viewModelScope.launch {
            try {
                repository.connectHost(hostId)
                currentCoroutineContext().ensureActive()
                if (page != null && matches(page) && foreground && repository.isHostReady(hostId)) {
                    _ui.value.detail.agent?.takeIf { it.hostId == hostId }?.let { agent ->
                        // A fresh connection supersedes the failed-history banner. Without this the
                        // page kept saying "读取失败，点一下重试" after the read had actually succeeded.
                        _ui.update { it.copy(detail = it.detail.copy(historyFailed = false, historyEnded = false)) }
                        loadPane(agent)
                        // Retrying means the old channel is suspect: dial a fresh observer.
                        restartPaneStream(agent)
                    }
                }
            } finally {
                reconnecting.remove(hostId)
                _ui.update { it.copy(detail = decorate(it.detail)) }
            }
        }
    }

    /**
     * Android kills backgrounded processes; the person comes back to the app they left, not to an
     * empty inbox with a half-written reply gone. The Activity hands these codes to onSaveInstanceState
     * and back on the next launch. Nothing remote is restored: hosts reconnect on their own.
     */
    fun pageTrail(): ArrayList<String> = ArrayList(
        listOf(screenCode(tabRoot())) + pageStack.map(::screenCode) + screenCode(_ui.value.screen),
    )

    fun draftSnapshot(): String = _ui.value.detail.draft

    /** Only ever applied to a fresh launch, never over a session the person is already using. */
    fun restoreTrail(codes: List<String>, draft: String?) {
        if (codes.size < 2 || pageStack.isNotEmpty() || _ui.value.screen != Screen.Inbox) return
        val pages = codes.map(::screenFromCode)
        if (pages.any { it == null }) return
        val trail = pages.filterNotNull()
        trailRoot = trail.first()
        pageStack.addAll(trail.subList(1, trail.size - 1))
        when (val current = trail.last()) {
            is Screen.Detail -> {
                val split = current.agentKey.indexOf(':')
                if (split > 0) {
                    restoredDraft = draft?.takeIf { it.isNotBlank() }?.let { current.agentKey to it }
                    openPane(current.agentKey.substring(0, split), current.agentKey.substring(split + 1), pushPage = false)
                    if (_ui.value.screen != current) {
                        restoredDraft = null
                        trailRoot = Screen.Inbox
                        pageStack.clear()
                    }
                } else {
                    trailRoot = Screen.Inbox
                    pageStack.clear()
                }
            }
            is Screen.Terminal -> {
                openTerminal(current.hostId, pushPage = false)
                if (_ui.value.screen != current) {
                    trailRoot = Screen.Inbox
                    pageStack.clear()
                }
            }
            else -> _ui.update { it.copy(screen = current) }
        }
    }

    private var restoredDraft: Pair<String, String>? = null

    private fun screenCode(screen: Screen): String = when (screen) {
        Screen.Inbox -> "inbox"
        Screen.Hosts -> "hosts"
        Screen.Settings -> "settings"
        is Screen.Detail -> "detail:" + screen.agentKey
        is Screen.Structure -> "structure:" + screen.hostId
        is Screen.Terminal -> "terminal:" + screen.hostId
    }

    private fun screenFromCode(code: String): Screen? {
        val split = code.indexOf(':')
        val head = if (split < 0) code else code.substring(0, split)
        val tail = if (split < 0) "" else code.substring(split + 1)
        if (split >= 0 && tail.isEmpty()) return null
        return when (head) {
            "inbox" -> Screen.Inbox
            "hosts" -> Screen.Hosts
            "settings" -> Screen.Settings
            "detail" -> Screen.Detail(tail)
            "structure" -> Screen.Structure(tail)
            "terminal" -> Screen.Terminal(tail)
            else -> null
        }
    }

    fun eatMessage() = _ui.update { it.copy(message = null) }

    /** One short line for the user about something the app could not do; never about a remote task. */
    fun say(text: String) = _ui.update { it.copy(message = text, messageSeq = it.messageSeq + 1) }

    class Factory(private val app: HerdwatchApp) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            AppViewModel(
                app.repository,
                app.preferencesStore,
                app.appVersion,
                AndroidUpdateInstaller(app),
                app.applicationContext,
            ) as T
    }
}
