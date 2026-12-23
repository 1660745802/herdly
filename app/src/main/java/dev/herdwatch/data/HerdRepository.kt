package dev.herdwatch.data

import com.jcraft.jsch.JSchException
import dev.herdwatch.R
import dev.herdwatch.domain.AgentSpec
import dev.herdwatch.domain.AskParser
import dev.herdwatch.domain.ScrollbackAssembler
import dev.herdwatch.i18n.Str
import dev.herdwatch.domain.Transcript
import dev.herdwatch.domain.TranscriptParser
import dev.herdwatch.domain.TranscriptSource
import dev.herdwatch.model.Agent
import dev.herdwatch.model.AgentStatus
import dev.herdwatch.model.ConnState
import dev.herdwatch.model.FailureKind
import dev.herdwatch.model.HostConfig
import dev.herdwatch.model.HostRuntime
import dev.herdwatch.model.KeyMismatch
import dev.herdwatch.model.PaneText
import dev.herdwatch.model.PendingHostKey
import dev.herdwatch.model.ScrollbackRead
import dev.herdwatch.ssh.HostConnection
import dev.herdwatch.ssh.IntegrationsResult.Companion.toSpec
import dev.herdwatch.ssh.HerdrClient
import dev.herdwatch.ssh.IntegrationsResult
import dev.herdwatch.ssh.HerdrRequestTimeoutException
import dev.herdwatch.ssh.HerdrRpcException
import dev.herdwatch.ssh.HostKeyMismatchException
import dev.herdwatch.ssh.UnknownHostKeyException
import dev.herdwatch.ssh.Snapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

data class RepoState(
    val hosts: List<HostRuntime> = emptyList(),
    val agents: List<Agent> = emptyList(),
    val refreshing: Boolean = false,
    val lastSyncAt: Long? = null,
    val error: String? = null,
    // Set when the credential store could not be read at startup. The UI must say so instead of
    // showing an empty fleet as if the user had never added a machine.
    val storeError: String? = null,
    val foreground: Boolean = true,
    /**
     * The CLIs the connected hosts report they can run, keyed by host id.
     *
     * Kept beside the agents rather than in the page because two pages ask for it (the new-task
     * sheet and the structure tree's pane creator) and both must offer the same list. A host with
     * no entry has not answered yet; the callers fall back to the known-target list and say so.
     */
    val integrations: Map<String, List<AgentSpec>> = emptyMap(),
    /** Host ids whose integration list was asked for and refused, so the UI can say why. */
    val integrationsFailed: Set<String> = emptySet(),
)

private data class Seen(val status: AgentStatus, val since: Long)

class HerdRepository internal constructor(
    private val store: HostStore,
    private val clientFactory: (HostConfig) -> HostConnection,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val connectTimeoutMillis: Long = 25_000,
    private val batchTimeoutMillis: Long = 30_000,
    private val refreshJoinPollMillis: Long = 100,
    private val pollIntervalMillis: Long = 5_000,
    // Background polling is still polling, just cheaper. Connections stay up; the cadence drops.
    private val backgroundPollIntervalMillis: Long = 20_000,
) {
    /** The last agent list written per host, so an unchanged poll skips the encrypted disk write. */
    private val savedCache = HashMap<String, List<Agent>>()

    constructor(store: HostStore) : this(
        store, ::HerdrClient, CoroutineScope(SupervisorJob() + Dispatchers.IO), Dispatchers.IO,
    )
    // Only small in-memory transitions use gate. Never hold it across IO or suspension.
    private val gate = Any()
    // Serializes durable configuration transactions, separately from network/state work.
    private val configGate = Any()
    private val clients = HashMap<String, HostConnection>()
    private val hostLocks = HashMap<String, Mutex>()
    private val versions = HashMap<String, Long>()
    private val mismatches = HashMap<String, HostKeyMismatchException>()
    private val unknownKeys = HashMap<String, PendingHostKey>()
    /** Hosts where SSH succeeded but `herdr` bridge was absent; skipped by automatic bridge polling. */
    private val pureSshHosts = HashSet<String>()
    private val marks = HashMap<String, Seen>()
    private var refreshingGeneration: Long? = null
    private val networkSlots = Semaphore(4)
    private var generation = 0L
    private var pollJob: Job? = null
    // A process can be recreated by the system just to run the keep-alive service, with no Activity
    // ever reporting ON_START. Until then poll at the background cadence rather than the foreground
    // 5 s one.
    @Volatile private var visible = false
    private val loadedHosts = runCatching { store.load() }
    private var storedHosts = loadedHosts.getOrDefault(emptyList())
    private val cached = storedHosts.flatMap { host ->
        store.loadAgents(host.id).filter { it.hostId == host.id }.map { it.copy(hostLabel = host.label) }
    }.distinctBy { it.key }.also { agents ->
        agents.forEach { marks[it.key] = Seen(it.status, it.sinceMillis) }
    }
    private val _state = MutableStateFlow(RepoState(
        hosts = storedHosts.map { HostRuntime(it) },
        agents = cached.sortedWith(agentOrder),
        storeError = loadedHosts.exceptionOrNull()?.let { humanize(it) },
    ))
    val state: StateFlow<RepoState> = _state.asStateFlow()

    private data class Lease(val hostId: String, val generation: Long, val version: Long, val client: HostConnection)

    private fun current(lease: Lease): Boolean =
        _state.value.foreground && generation == lease.generation &&
            versions[lease.hostId].orZero() == lease.version && clients[lease.hostId] === lease.client

    private fun Long?.orZero() = this ?: 0L

    // Call under gate, disconnect outside it. A closed client is never reused.
    private fun invalidate(hostId: String): HostConnection? {
        versions[hostId] = versions[hostId].orZero() + 1
        mismatches.remove(hostId)
        unknownKeys.remove(hostId)
        return clients.remove(hostId)
    }

    suspend fun bootstrap() = connectAll()

    /**
     * Whether the UI is on screen. Unlike [setForeground] this does not tear anything down: the
     * keep-alive service owns the process precisely so a switch to another app stops costing a
     * reconnect. Background work runs at a slower cadence instead of stopping.
     */
    fun setVisible(visible: Boolean) {
        this.visible = visible
    }

    fun setForeground(foreground: Boolean) {
        val close = synchronized(gate) {
            if (_state.value.foreground == foreground) return
            generation++
            pollJob?.cancel()
            pollJob = null
            val old = clients.values.toList()
            clients.clear()
            _state.update { s -> s.copy(
                foreground = foreground, refreshing = false,
                hosts = s.hosts.map { it.copy(conn = ConnState.Idle) },
            ) }
            old
        }
        close.forEach { it.close() }
        if (foreground) scope.launch { connectAll() }
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    suspend fun addHost(config: HostConfig): HostConfig {
        withContext(dispatcher) {
            synchronized(configGate) {
                val updated = synchronized(gate) {
                    require(storedHosts.none { it.id == config.id }) { Str.get(R.string.repo_host_exists) }
                    storedHosts + config
                }
                store.save(updated)
                synchronized(gate) {
                    storedHosts = updated
                    _state.update { it.copy(hosts = it.hosts + HostRuntime(config), storeError = null) }
                }
            }
        }
        connectHost(config.id)
        return synchronized(gate) { storedHosts.first { it.id == config.id } }
    }

    /**
     * Writes the configuration durably, then republishes the host.
     *
     * [HostStore.save] encrypts with the Keystore and then `commit()`s, which is a synchronous disk
     * write; callers that can suspend should use [updateHostAsync] so the fsync happens off the
     * caller's thread. This form exists for the one caller that cannot: a host-key confirmation is a
     * decision the dialog has to be told the outcome of, and "write it eventually" is not an answer
     * for a security prompt. It is safe to call from a coroutine on IO.
     */
    fun updateHost(config: HostConfig) {
        val close = synchronized(configGate) {
            val updated = synchronized(gate) {
                require(storedHosts.any { it.id == config.id }) { Str.get(R.string.repo_host_deleted) }
                storedHosts.map { if (it.id == config.id) config else it }
            }
            store.save(updated)
            synchronized(gate) {
                storedHosts = updated
                pureSshHosts.remove(config.id)
                val old = invalidate(config.id)
                _state.update { s -> s.copy(
                    hosts = s.hosts.map { if (it.host.id == config.id) HostRuntime(config) else it },
                    agents = s.agents.map { if (it.hostId == config.id) it.copy(hostLabel = config.label) else it },
                    storeError = null,
                ) }
                old
            }
        }
        close?.close()
    }

    /** [updateHost] with the Keystore write and the fsync moved off the caller's thread. */
    suspend fun updateHostAsync(config: HostConfig) = withContext(dispatcher) { updateHost(config) }

    fun disconnectHost(hostId: String) {
        val close = synchronized(gate) {
            val old = invalidate(hostId)
            _state.update { s -> s.copy(hosts = s.hosts.map {
                if (it.host.id == hostId) it.copy(conn = ConnState.Idle) else it
            }) }
            old
        }
        close?.close()
    }

    suspend fun removeHost(hostId: String) = withContext(dispatcher) {
        val close = synchronized(configGate) {
            val updated = synchronized(gate) { storedHosts.filterNot { it.id == hostId } }
            store.save(updated, removedHostIds = setOf(hostId))
            synchronized(savedCache) { savedCache.remove(hostId) }
            synchronized(gate) {
                storedHosts = updated
                pureSshHosts.remove(hostId)
                val old = invalidate(hostId)
                marks.keys.removeAll { it.startsWith("$hostId:") }
                hostLocks.remove(hostId)
                versions.remove(hostId)
                _state.update { s -> s.copy(
                    hosts = s.hosts.filterNot { it.host.id == hostId },
                    agents = s.agents.filterNot { it.hostId == hostId },
                    storeError = null,
                ) }
                old
            }
        }
        close?.close()
    }

    suspend fun connectAll() {
        refreshAll(silent = true)
        startPolling()
    }

    suspend fun refreshAll(silent: Boolean = false) {
        // Coalesce within a lifecycle generation: the five-second poll and a manual pull must not
        // open two batches against the same machines.
        val started = synchronized(gate) {
            if (!_state.value.foreground) return
            if (!silent) _state.update { it.copy(refreshing = true, error = null) }
            if (refreshingGeneration == generation) null else {
                refreshingGeneration = generation
                generation
            }
        }
        if (started == null) {
            // A pull that arrives while a poll is in flight used to return immediately and leave
            // `refreshing = true` behind: the poll's own cleanup skipped the reset because it was
            // silent, so the indicator stayed on screen until some later manual pull happened to
            // land between polls. Join the running batch instead and end with it.
            awaitRefresh()
            return
        }
        try {
            val ids = synchronized(gate) {
                storedHosts.map { it.id }.filterNot { silent && it in pureSshHosts }
            }
            // The deadline belongs *inside* the permit, not around the whole batch. Around it, a host
            // queued behind four busy slots was cancelled by the batch timer instead of by its own
            // connect timeout, so the fifth host onwards never got a fair turn: with more than four
            // configured machines, one slow host quietly starved the rest of the refresh.
            supervisorScope {
                ids.map { id -> async { networkSlots.withPermit {
                    withTimeoutOrNull(batchTimeoutMillis) {
                        if (synchronized(gate) { generation == started }) connectHost(id, silent = true)
                    }
                } } }.awaitAll()
            }
        } finally {
            synchronized(gate) { if (refreshingGeneration == started) refreshingGeneration = null }
            finishRefresh()
        }
    }

    /** Wait for the batch that is already running, without starting a second one. */
    private suspend fun awaitRefresh() {
        val epoch = synchronized(gate) { generation }
        while (currentCoroutineContext().isActive) {
            val running = synchronized(gate) {
                _state.value.foreground && generation == epoch && refreshingGeneration == epoch
            }
            if (!running) break
            delay(refreshJoinPollMillis)
        }
        finishRefresh()
    }

    /**
     * Clear the indicator. Whatever the lifecycle generation is now: leaving the flag set would
     * keep a spinner on screen for work that has already finished.
     */
    private fun finishRefresh() {
        _state.update { if (it.refreshing) it.copy(refreshing = false) else it }
    }

    suspend fun connectHost(hostId: String, silent: Boolean = false) = withContext(dispatcher) {
        val lock = synchronized(gate) {
            if (!silent) pureSshHosts.remove(hostId)
            hostLocks.getOrPut(hostId) { Mutex() }
        }
        val (epoch, version) = synchronized(gate) { generation to versions[hostId].orZero() }
        // A timeout here is local to this attempt, including the per-host lock wait.
        val finished = withTimeoutOrNull(connectTimeoutMillis) {
            lock.withLock {
                val lease = synchronized(gate) {
                    val host = storedHosts.firstOrNull { it.id == hostId }
                    if (host == null || !_state.value.foreground || generation != epoch || versions[hostId].orZero() != version) return@withLock
                    val client = clients.getOrPut(hostId) { clientFactory(host) }
                    if (!silent) _state.update { s -> s.copy(hosts = s.hosts.map {
                        if (it.host.id == hostId) it.copy(conn = ConnState.Connecting) else it
                    }) }
                    Lease(hostId, generation, versions[hostId].orZero(), client)
                }
                try {
                    lease.client.connect()
                    val actual = lease.client.fingerprint ?: error(Str.get(R.string.repo_fingerprint_unreadable))
                    persistFingerprint(lease, actual)
                    lease.client.ping()
                    val snapshot = lease.client.snapshot()
                    currentCoroutineContext().ensureActive()
                    val cache = synchronized(gate) {
                        if (!current(lease)) return@withLock
                        applySnapshot(lease, snapshot, actual)
                    }
                    // Cache failure does not turn a successful network snapshot into failure.
                    // configGate orders this against deletion so an old refresh cannot recreate
                    // a cache after its host has been removed.
                    synchronized(configGate) {
                        if (synchronized(gate) { current(lease) }) {
                            recordRoute(lease)
                            // A poll that changed nothing must not pay for an encrypt and a
                            // synchronous disk commit every few seconds.
                            val unchanged = synchronized(savedCache) { savedCache[hostId] == cache }
                            try {
                                if (!unchanged) {
                                    store.saveAgents(hostId, cache)
                                    synchronized(savedCache) { savedCache[hostId] = cache }
                                }
                            }
                            catch (t: Exception) { _state.update { it.copy(error = Str.get(R.string.repo_cache_save_failed, humanize(t))) } }
                        }
                    }
                    // The CLIs this host can run are asked for after the successful connect finishes,
                    // outside the connect deadline: a slow `integration.list` is best effort and must
                    // not turn an already-good snapshot into a failed host.
                } catch (e: TimeoutCancellationException) {
                    // The enclosing connect attempt's deadline is a host failure. The enclosing
                    // host or caller cancellation must still propagate to its owner.
                    if (!currentCoroutineContext().isActive) {
                        fail(lease, null)
                        throw e
                    }
                    fail(lease, e)
                } catch (e: CancellationException) {
                    fail(lease, null)
                    throw e
                } catch (e: HerdrRequestTimeoutException) {
                    // Same rule as useHost/dropDeadSession: a request's own deadline says nothing
                    // about the session. The handshake finished and the socket is still up, so a
                    // slow first read must not close a healthy session or mark the host failed;
                    // the next poll retries the read on the same connection. Only a session that
                    // is actually gone is dropped.
                    dropDeadSession(lease, e)
                    if (synchronized(gate) { current(lease) && lease.client.isConnected }) {
                        _state.update { s -> s.copy(hosts = s.hosts.map {
                            if (it.host.id == hostId) it.copy(conn = ConnState.Connected) else it
                        }) }
                    }
                } catch (t: Exception) {
                    fail(lease, t)
                }
            }
            true
        }
        if (finished == null) synchronized(gate) {
            if (generation == epoch && versions[hostId].orZero() == version && _state.value.foreground) _state.update { s -> s.copy(hosts = s.hosts.map {
                if (it.host.id == hostId && it.conn != ConnState.Connected) it.copy(conn = ConnState.Failed(Str.get(R.string.repo_operation_timeout))) else it
            }) }
        } else {
            val lease = synchronized(gate) {
                if (generation == epoch && versions[hostId].orZero() == version &&
                    _state.value.foreground && clients[hostId]?.isConnected == true
                ) Lease(hostId, epoch, version, clients.getValue(hostId)) else null
            }
            if (lease != null) {
                // The CLIs this host can run are asked for once per successful poll, so the
                // start-agent sheets list what the machine actually has. Best effort and bounded
                // on its own: an older bridge or a slow answer never fails a good snapshot.
                val lock = synchronized(gate) { hostLocks.getOrPut(hostId) { Mutex() } }
                withTimeoutOrNull(INTEGRATIONS_TIMEOUT_MILLIS) { lock.withLock { learnIntegrations(lease) } }
            }
        }
    }

    private fun fail(lease: Lease, error: Exception?) {
        val close = synchronized(gate) {
            if (!current(lease)) return
            clients.remove(lease.hostId)
            val kind = error?.let(::failureKindOf)
            if (kind == FailureKind.BRIDGE) {
                pureSshHosts.add(lease.hostId)
            } else if (error != null) {
                pureSshHosts.remove(lease.hostId)
            }
            if (error is HostKeyMismatchException) mismatches[lease.hostId] = error
            if (error is UnknownHostKeyException) {
                unknownKeys[lease.hostId] = PendingHostKey(error.fingerprint, error.keyType)
            }
            val observedFingerprint = lease.client.fingerprint
            val observedAddress = lease.client.activeAddress
            _state.update { s -> s.copy(hosts = s.hosts.map {
                if (it.host.id != lease.hostId) return@map it
                it.copy(
                    conn = error?.let { e -> ConnState.Failed(humanize(e), e.message, kind ?: FailureKind.OTHER) } ?: ConnState.Idle,
                    fingerprint = observedFingerprint ?: it.fingerprint,
                    activeAddress = observedAddress ?: it.activeAddress,
                    keyMismatch = (error as? HostKeyMismatchException)?.let { e -> KeyMismatch(e.expected, e.actual) },
                    pendingKey = unknownKeys[lease.hostId],
                )
            }) }
            lease.client
        }
        close.close()
    }

    suspend fun refreshHost(hostId: String) = connectHost(hostId, silent = true)

    /**
     * The CLIs this host reports it can drive.
     *
     * Deliberately not cached in the repository state: `integration.list` is cheap, and a cache
     * would let a stale answer outlive a CLI the user installed a minute ago.
     */
    suspend fun integrations(hostId: String): IntegrationsResult = withContext(dispatcher) {
        try {
            useHost(hostId) { it.listIntegrations() }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            IntegrationsResult.Unavailable(humanize(e))
        }
    }

    fun isHostReady(hostId: String): Boolean = synchronized(gate) {
        _state.value.foreground && clients[hostId]?.isConnected == true &&
            _state.value.hosts.any { it.host.id == hostId && it.conn == ConnState.Connected }
    }

    private suspend fun <T> useHost(
        hostId: String,
        acceptedMutation: Boolean = false,
        failFast: Boolean = true,
        block: suspend (HostConnection) -> T,
    ): T {
        val (epoch, version) = synchronized(gate) { generation to versions[hostId].orZero() }
        if (!isHostReady(hostId)) connectHost(hostId, silent = true)
        val lock = synchronized(gate) { hostLocks.getOrPut(hostId) { Mutex() } }
        return lock.withLock {
            val lease = synchronized(gate) {
                if (generation != epoch || versions[hostId].orZero() != version || !isHostReady(hostId)) {
                    // The check that guards *entering* a multi-step interaction has to obey `failFast`:
                    // a caller that explicitly said "don't reconnect for me" (a poll, a background
                    // sync) must get the real reason, not a message telling it to reconnect. Only the
                    // post-condition below is unconditional, because a result read from a lease that
                    // went stale mid-flight cannot be trusted.
                    if (failFast) throw IllegalStateException(Str.get(R.string.repo_connection_stale_reconnect))
                    throw IllegalStateException(Str.get(R.string.repo_connection_stale))
                }
                Lease(hostId, generation, versions[hostId].orZero(), clients.getValue(hostId))
            }
            try {                val result = block(lease.client)                // An accepted mutation keeps its result; its caller must not retry it.
                if (!acceptedMutation) synchronized(gate) { check(current(lease)) { Str.get(R.string.repo_connection_stale) } }
                result
            }
            catch (e: TimeoutCancellationException) {
                // A slow request says nothing about the session. The socket is still up and the
                // next request can use it; closing here is why a slow read turned into a fresh SSH
                // handshake, and why a connection that was fine felt like it kept dropping.
                currentCoroutineContext().ensureActive()
                dropDeadSession(lease, e)
                throw e
            }
            // A cancelled request is not a broken connection. Superseding a read (a newer poll,
            // a history fetch, a page leave) used to close the shared client and mark the host
            // failed, which is why scrolling for history looked like the machine had dropped.
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { dropDeadSession(lease, e); throw e }
        }
    }

    /**
     * Close the shared client only when the *session* is gone, not when one request failed.
     *
     * A rejected key, a mismatched fingerprint or a bridge that answered with an error all leave a
     * usable SSH session behind: reconnecting would cost a handshake and, with a public address
     * configured, might land on a different route for no reason. `isConnected` is the fact we act
     * on; everything else is the request's own problem and reaches the caller as an error.
     */
    private fun dropDeadSession(lease: Lease, error: Exception) {
        if (error is HostKeyMismatchException || error is UnknownHostKeyException) return
        if (synchronized(gate) { lease.client.isConnected }) return
        fail(lease, error)
    }

    // RPC acceptance is the operation's result. Refresh belongs to a separate task;
    // an offline/failed refresh must never invite retry of an accepted mutation.
    private fun refreshAfterAcceptance(hostId: String) {
        val epoch = synchronized(gate) { generation }
        scope.launch {
            if (synchronized(gate) { generation == epoch && _state.value.foreground }) refreshHost(hostId)
        }
    }

    private suspend fun mutate(hostId: String, block: suspend (HostConnection) -> Unit) {
        useHost(hostId, acceptedMutation = true, block = block)
        refreshAfterAcceptance(hostId)
    }

    private suspend fun accepted(block: suspend () -> Unit): Result<Unit> = try {
        block()
        Result.success(Unit)
    } catch (e: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        Result.failure(e)
    } catch (e: CancellationException) { throw e }
      catch (e: Exception) { Result.failure(e) }

    suspend fun createWorkspace(hostId: String, label: String?, cwd: String? = null) =
        mutate(hostId) { it.createWorkspace(label, cwd)?.paneId }
    suspend fun createTab(hostId: String, workspaceId: String, label: String?, cwd: String? = null) =
        mutate(hostId) { it.createTab(workspaceId, label, cwd)?.paneId }
    suspend fun splitPane(hostId: String, paneId: String, direction: String) =
        mutate(hostId) { it.splitPane(paneId, direction) }
    suspend fun closePane(hostId: String, paneId: String) = mutate(hostId) { it.closePane(paneId) }
    suspend fun closeTab(hostId: String, tabId: String) = mutate(hostId) { it.closeTab(tabId) }
    suspend fun closeWorkspace(hostId: String, workspaceId: String) = mutate(hostId) { it.closeWorkspace(workspaceId) }
    suspend fun focusPane(hostId: String, paneId: String) = mutate(hostId) { it.focusPane(paneId) }
    suspend fun focusTab(hostId: String, tabId: String) = mutate(hostId) { it.focusTab(tabId) }
    suspend fun focusWorkspace(hostId: String, workspaceId: String) = mutate(hostId) { it.focusWorkspace(workspaceId) }
    suspend fun renameAgent(agent: Agent, name: String) = mutate(agent.hostId) { it.renameAgent(agent.paneId, name) }
    suspend fun renameWorkspace(hostId: String, workspaceId: String, label: String) = mutate(hostId) { it.renameWorkspace(workspaceId, label) }
    suspend fun renameTab(hostId: String, tabId: String, label: String) = mutate(hostId) { it.renameTab(tabId, label) }
    suspend fun renamePane(hostId: String, paneId: String, label: String) = mutate(hostId) { it.renamePane(paneId, label) }

    suspend fun startInNewTab(hostId: String, workspaceId: String?, kind: String, name: String, args: List<String>): Result<Unit> = accepted {
        mutate(hostId) { client ->
            val newWorkspace = workspaceId == null
            val created = (if (newWorkspace) client.createWorkspace(null) else client.createTab(workspaceId, null))
                ?: throw IllegalStateException(Str.get(R.string.repo_no_new_pane))
            try {
                client.startAgent(created.paneId, kind, name, args)
            } catch (e: HerdrRpcException) {
                // The server answered "no" to the start, so the container we just created is empty
                // and retrying would pile up duplicates. Undo it — for a new workspace that means
                // the workspace, not its root tab, or an empty workspace would be left behind.
                // A timeout or dropped transport is different: the start may already have happened,
                // and closing would kill it.
                val containerId = if (newWorkspace) created.workspaceId else created.tabId
                try {
                    if (containerId != null) {
                        if (newWorkspace) client.closeWorkspace(containerId) else client.closeTab(containerId)
                    }
                } catch (t: Exception) {
                    e.addSuppressed(t)
                }
                throw e
            }
        }
    }

    suspend fun startAgent(hostId: String, paneId: String, kind: String, name: String, args: List<String>): Result<Unit> = accepted {
        mutate(hostId) { it.startAgent(paneId, kind, name, args) }
    }

    // "recent_unwrapped" asks the bridge to undo the TUI's hard wrapping before we get the text.
    // Reading prose on a phone means every wrapped line otherwise becomes its own line, which is
    // what made both the raw view and the chat segmentation look shredded.
    suspend fun readPane(
        agent: Agent,
        lines: Int = 400,
        history: Boolean = false,
        unwrapped: Boolean = true,
        visible: Boolean = false,
    ): PaneText =
        useHost(agent.hostId, failFast = !history) {
            val source = when {
                visible -> "visible"
                unwrapped -> "recent_unwrapped"
                else -> "recent"
            }
            it.readPane(agent.paneId, lines, source)
        }

    /**
     * Reads rows older than [heldRows] by paging the host pane's own scrollback.
     *
     * `pane.read recent` is capped at 1000 rows, so widening it can never reach older output on a
     * pane whose scrollback is longer. `pane.scroll` addresses the whole buffer instead. Each page
     * is read from the visible viewport and checked against the rows already held; the host pane's
     * original scroll position is restored afterwards even when a page fails.
     *
     * Returns null when the connection does not support scrolling, so the caller can fall back to
     * the older widening read.
     */
    suspend fun readScrollback(
        agent: Agent,
        heldRows: List<String>,
        maxPages: Int = 12,
    ): ScrollbackRead? = useHost(agent.hostId, failFast = false) { host ->
        val first = try {
            host.paneScroll(agent.paneId)
        } catch (unsupported: UnsupportedOperationException) {
            return@useHost null
        }
        // No scroll range means the host buffer is only the visible viewport. Returning a
        // successful empty read here used to make the caller mark history exhausted on the very
        // first attempt, so a wider `pane.read` was never tried.
        if (first.maxOffsetFromBottom <= 0) return@useHost null
        val overlap = minOf(8, maxOf(1, first.viewportRows / 6))
        val original = first.offsetFromBottom
        var info = first
        var rows = heldRows
        var moved = false
        var pages = 0
        var reachedTop = false
        var lastTarget = -1
        var stalled = 0
        try {
            var offset = maxOf(0, rows.size - overlap)
            while (pages < maxPages && !reachedTop) {
                val target = offset.coerceAtMost(info.maxOffsetFromBottom)
                val after = try {
                    host.scrollPane(agent.paneId, target)
                } catch (unsupported: UnsupportedOperationException) {
                    return@useHost null
                }
                moved = true
                info = after
                val viewport = after.viewportRows.coerceAtLeast(1)
                val view = host.readPane(agent.paneId, viewport + 2, "visible")
                val pageLines = ScrollbackAssembler.lines(view.text)
                val next = ScrollbackAssembler.prepend(rows, pageLines, target)
                    ?: throw IllegalStateException("pane changed while reading scrollback")
                val added = next.size - rows.size
                rows = next
                pages++
                if (target >= after.maxOffsetFromBottom) {
                    reachedTop = true
                    break
                }
                if (added == 0) {
                    if (target == lastTarget) stalled++ else stalled = 0
                    if (stalled >= 1) break
                } else {
                    stalled = 0
                }
                lastTarget = target
                val step = maxOf(1, pageLines.size - overlap)
                offset = if (added > 0) rows.size - overlap else target + step
                offset = offset.coerceAtMost(after.maxOffsetFromBottom)
            }
            val older = if (rows.size > heldRows.size) {
                rows.subList(0, rows.size - heldRows.size).toList()
            } else emptyList()
            ScrollbackRead(older, reachedTop)
        } finally {
            if (moved) {
                withContext(NonCancellable) {
                    withTimeoutOrNull(3_000L) {
                        runCatching { host.scrollPane(agent.paneId, original) }
                    }
                }
            }
        }
    }

    /**
     * How much of the end of a session log is read.
     *
     * A conversation view paints the tail; a log is append-only, and the newest turns are the ones
     * the reader is asking about. 256 KB carries several hundred turns of a Claude Code or pi
     * session, which is far more than one page of scrolling.
     */
    private val TRANSCRIPT_BYTES = 256 * 1024

    /**
     * Reads an agent's own conversation log off the host.
     *
     * Not a bridge method: herdr reports which session a pane runs (and usually where its file
     * lives), but nothing serves the file. So this runs one `tail`/`find` over the host's own shell
     * and parses what comes back. A pane whose CLI keeps no log, or a login shell that echoes a
     * banner, produces text with no JSONL in it — which parses to an empty transcript with a reason,
     * never to a fabricated conversation.
     *
     * @param ref the session the pane reported; null when it reported none.
     */
    suspend fun readTranscript(
        hostId: String,
        ref: TranscriptSource.Ref?,
        cwd: String?,
        maxBytes: Int = TRANSCRIPT_BYTES,
        agentKind: String? = null,
        afterPath: String = "",
        afterBytes: Long = 0L,
    ): Transcript {
        val source = ref?.value ?: agentKind.orEmpty()
        val agent = ref?.agent ?: agentKind
        val command = TranscriptSource.readCommandFor(ref, cwd, maxBytes, agentKind, afterPath, afterBytes)
        if (command == null) {
            return if (ref == null) {
                Transcript(emptyList(), "", failure = Transcript.NO_SESSION)
            } else {
                Transcript(emptyList(), ref.value, failure = Str.get(R.string.repo_transcript_unknown_format, ref.agent))
            }
        }
        return try {
            useHost(hostId) { it.execCaptured(command, maxBytes + 1024, capTail = false) }.let { out ->
                TranscriptReadParser.parse(out, source, maxBytes, agent) ?: run {
                    val trimmed = out.trim()
                    if (trimmed.isEmpty()) {
                        // Nothing printed at all. That is a different fact from "a file of housekeeping
                        // rows", and it is the one the reader needs: the session id this pane reported
                        // has no file on the host, so the way to a readable conversation is to send the
                        // agent something.
                        Transcript(
                            emptyList(),
                            source,
                            failure = Str.get(R.string.repo_transcript_no_log, ref?.value ?: agentKind.orEmpty()),
                        )
                    } else {
                        // A host without the header protocol (or a test fake) printed raw log text.
                        TranscriptParser.parse(out, source, whole = out.length.toLong() < maxBytes, agent = agent)
                    }
                }
            }
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (t: Exception) {
            Transcript(emptyList(), source, failure = Str.get(R.string.repo_transcript_read_failed, dev.herdwatch.data.humanize(t)))
        }
    }

    /**
     * Parses the header + bounded content produced by [TranscriptSource.readCommandFor].
     *
     * Returns null when the output carries no header, so callers can keep supporting a plain log
     * tail from an older host or a fake connection.
     */
    internal object TranscriptReadParser {
    fun parse(out: String, source: String, maxBytes: Int, agent: String?): Transcript? {
        val marker = "@@HERDWATCH\t"
        if (!out.startsWith(marker)) return null
        val nl = out.indexOf('\n')
        val header = if (nl >= 0) out.substring(0, nl).trimEnd('\r') else out.trimEnd('\r')
        val body = if (nl >= 0) out.substring(nl + 1) else ""
        val parts = header.split('\t', limit = 4)
        if (parts.size < 4) return null
        val fileSize = parts[1].toLongOrNull() ?: return null
        val delta = parts[2] == "delta"
        val filePath = parts[3]
        // Do not consume a half-written final JSONL row: leave the cursor before it so the next
        // poll reads it from its first byte once the agent has finished writing the line.
        val lastNl = body.lastIndexOf('\n')
        val trailing = if (lastNl >= 0) body.substring(lastNl + 1) else body
        val trailingComplete = trailing.isBlank() || TranscriptParser.isCompleteRecord(trailing)
        val trailingBytes = if (trailingComplete) 0L else trailing.toByteArray(Charsets.UTF_8).size.toLong()
        val cursor = (fileSize - trailingBytes).coerceAtLeast(0L)
        val parseBody = if (trailingComplete) body else body.substring(0, lastNl + 1)
        val parsed = TranscriptParser.parse(
            parseBody,
            source,
            whole = !delta && fileSize <= maxBytes,
            agent = agent,
        )
        return if (delta && parsed.turns.isEmpty()) {
            Transcript(
                emptyList(),
                source,
                failure = null,
                whole = false,
                filePath = filePath,
                fileBytes = cursor,
                delta = true,
            )
        } else {
            parsed.copy(
                whole = if (delta) false else parsed.whole,
                filePath = filePath,
                fileBytes = cursor,
                delta = delta,
            )
        }
    }
    }
    suspend fun sendKeys(agent: Agent, keys: List<String>): Result<Unit> = accepted {
        mutate(agent.hostId) { it.sendKeys(agent.paneId, keys) }
    }

    /**
     * Writes literal text (optionally followed by what the caller wants) into the pane's PTY.
     * Unlike [prompt] this is not interpreted by an agent — it is what makes the detail page work
     * for panes that have no agent in them (shell, vim, tmux).
     */
    suspend fun sendInput(agent: Agent, text: String?, keys: List<String> = emptyList()): Result<Unit> = accepted {
        mutate(agent.hostId) { it.sendInput(agent.paneId, text, keys) }
    }
    suspend fun prompt(agent: Agent, text: String): Result<Unit> = accepted {
        mutate(agent.hostId) { it.prompt(agent.paneId, text) }
    }

    /**
     * Remembers which address the live session is on, so the next reconnect dials it first.
     *
     * Two addresses exist to make one machine reachable from two places; which one worked is the
     * only thing the client learns on its own, and re-deriving it costs a full connect timeout on
     * the address that cannot answer (a LAN address on mobile data, say). Failure to persist is
     * harmless: the session is already up, only the next dial pays for it.
     */
    private fun recordRoute(lease: Lease) {
        val address = lease.client.activeAddress ?: return
        if (lease.client.config.lastGoodEndpoint == address) return
        val host = synchronized(gate) { storedHosts.firstOrNull { it.id == lease.hostId } } ?: return
        if (host.lastGoodEndpoint == address) {
            lease.client.updateConfig(lease.client.config.copy(lastGoodEndpoint = address))
            return
        }
        val updated = synchronized(gate) {
            storedHosts.map { if (it.id == host.id) it.copy(lastGoodEndpoint = address) else it }
        }
        // A route hint is not user configuration: it must not bump the host version, or every
        // reconnect would invalidate in-flight work the way an edited config does.
        try {
            store.save(updated)
            synchronized(gate) { storedHosts = updated }
        } catch (t: Exception) {
            // Keep the in-memory hint regardless: this session is alive on that address.
        }
        lease.client.updateConfig(lease.client.config.copy(lastGoodEndpoint = address))
    }

    private fun persistFingerprint(lease: Lease, fingerprint: String) {
        synchronized(configGate) {
            val host = synchronized(gate) {
                check(current(lease)) { Str.get(R.string.repo_connection_stale) }
                storedHosts.first { it.id == lease.hostId }
            }
            if (!host.fingerprint.isNullOrBlank()) {
                if (host.fingerprint != fingerprint) throw HostKeyMismatchException(host.fingerprint, fingerprint)
                return
            }
            // First contact is never implicit trust. The real client refuses an unpinned handshake,
            // but a connection that did present a key must not write it either: the pin is the
            // user's decision. Surface it for confirmation through the normal failure path.
            throw UnknownHostKeyException(fingerprint)
        }
    }

    fun updateFingerprint(hostId: String, fingerprint: String) {
        require(fingerprint.isNotBlank()) { Str.get(R.string.repo_fingerprint_not_clearable) }
        // No `configGate` here: `updateHost` takes it.
        val host = synchronized(gate) { storedHosts.firstOrNull { it.id == hostId } } ?: return
        updateHost(host.copy(fingerprint = fingerprint))
    }

    /**
     * Deliberate user action ("我只在确实换了机器时用"): forget every pinned host key so the next
     * handshake asks again. The pin is cleared durably *before* anything is forgotten in memory, so a
     * failed write never leaves the app trusting an unpinned host it silently forgot about.
     */
    suspend fun resetFingerprints() = withContext(dispatcher) {
        val closes = synchronized(configGate) {
            val pinned = synchronized(gate) { storedHosts.filter { !it.fingerprint.isNullOrBlank() } }
            if (pinned.isEmpty()) return@withContext
            val ids = pinned.map { it.id }.toSet()
            val updated = synchronized(gate) {
                storedHosts.map { if (it.id in ids) it.copy(fingerprint = null) else it }
            }
            store.save(updated)
            synchronized(gate) {
                storedHosts = updated
                _state.update { s -> s.copy(hosts = s.hosts.map { runtime ->
                    if (runtime.host.id in ids) {
                        runtime.copy(host = runtime.host.copy(fingerprint = null), conn = ConnState.Idle)
                    } else runtime
                }) }
                ids.mapNotNull { invalidate(it) }
            }
        }
        closes.forEach { it.close() }
    }

    /**
     * Pins [fingerprint] for [hostId] — but only while it is still the key awaiting confirmation.
     *
     * The confirmation dialog renders a snapshot of the pending key, and the background poll keeps
     * reconnecting every few seconds. Without this check a dialog showing key A could be confirmed
     * after a retry had already observed key B, silently pinning B — the exact key the user never
     * looked at. Comparing against the value captured when the dialog opened makes the confirmation
     * all-or-nothing: if the remote changed in between, the user is asked again.
     */
    suspend fun trustNewFingerprint(hostId: String, fingerprint: String) {
        withContext(dispatcher) {
            val pending = synchronized(gate) {
                mismatches[hostId]?.actual ?: unknownKeys[hostId]?.fingerprint
            } ?: throw IllegalStateException(Str.get(R.string.repo_no_new_fingerprint))
            if (!pending.equals(fingerprint, ignoreCase = true)) {
                throw IllegalStateException(Str.get(R.string.repo_stale_fingerprint))
            }
            // Trusting a key is a decision the dialog has to be told the outcome of, so the write
            // happens here and its failure reaches the caller, off the UI thread.
            updateFingerprint(hostId, pending)
            synchronized(gate) { unknownKeys.remove(hostId) }
            scope.launch { connectHost(hostId) }
        }
    }

    // Called only under gate; returns a stable copy for optional cache persistence.
    private fun applySnapshot(lease: Lease, snapshot: Snapshot, fingerprint: String): List<Agent> {
        val hostId = lease.hostId
        pureSshHosts.remove(hostId)
        unknownKeys.remove(hostId)
        mismatches.remove(hostId)
        val now = System.currentTimeMillis()
        val incoming = snapshot.agents.distinctBy { it.key }.map { agent ->
            val prev = marks[agent.key]
            val seen = if (prev?.status == agent.status) prev else Seen(agent.status, now)
            marks[agent.key] = seen
            // Keep the triage preview across snapshots while the status holds, so a capped-out
            // agent does not flicker between question and bare elapsed time every cycle. A
            // status change drops it: the question belonged to the old state.
            val previous = _state.value.agents.firstOrNull { it.key == agent.key }
            agent.copy(
                sinceMillis = seen.since,
                previewQuestion = previous?.previewQuestion.takeIf { prev?.status == agent.status },
            )
        }
        val liveKeys = incoming.map { it.key }.toSet()
        marks.keys.removeAll { it.startsWith("$hostId:") && it !in liveKeys }
        _state.update { s -> s.copy(
            agents = (s.agents.filterNot { it.hostId == hostId } + incoming).sortedWith(agentOrder),
            hosts = s.hosts.map { runtime -> if (runtime.host.id == hostId) runtime.copy(
                conn = ConnState.Connected,
                agentCount = incoming.size,
                waitingCount = incoming.count { it.status == AgentStatus.WAITING || it.status == AgentStatus.UNKNOWN },
                lastSyncAt = now, fingerprint = fingerprint, activeAddress = lease.client.activeAddress,
                structure = snapshot.structure,
                keyMismatch = null,
                pendingKey = null,
            ) else runtime },
            lastSyncAt = now,
        ) }
        // Cache only agents that are actually present in the latest successful snapshot.
        // Stale/remembered agents are intentionally not persisted or offered for restore.
        return incoming
    }

    /**
     * Asks the host which CLIs it can run, and records the answer (or the refusal) beside the hosts.
     *
     * Never throws: this runs inside a successful poll, and a bridge too old to know
     * `integration.list` is not a host failure — it is a host whose start sheet must fall back to
     * the known-target list and say that the list is unverified.
     */
    private suspend fun learnIntegrations(lease: Lease) {
        val hostId = lease.hostId
        val result = try {
            lease.client.listIntegrations()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
        synchronized(gate) {
            if (!current(lease)) return
            _state.update { s ->
                when (result) {
                    is IntegrationsResult.Listed -> s.copy(
                        integrations = s.integrations + (hostId to result.integrations.map { it.toSpec() }),
                        integrationsFailed = s.integrationsFailed - hostId,
                    )
                    // A host that answered "nothing usable" is also a settled answer; only a silent
                    // failure leaves the previous list in place for the page to keep showing.
                    is IntegrationsResult.Unavailable -> if (result.settled) {
                        s.copy(integrationsFailed = s.integrationsFailed + hostId)
                    } else {
                        s
                    }
                    null -> s
                }
            }
        }
    }

    private fun startPolling() = synchronized(gate) {
        if (!_state.value.foreground || pollJob?.isActive == true) return@synchronized
        val epoch = generation
        pollJob = scope.launch {
            while (isActive && synchronized(gate) { generation == epoch && _state.value.foreground }) {
                delay(if (visible) pollIntervalMillis else backgroundPollIntervalMillis)
                refreshAll(silent = true)
                // Triage previews ride the foreground poll only: never in the background,
                // never on a lifecycle generation that has moved on.
                if (visible) refreshPreviews(epoch)
            }
        }
    }

    fun newId(): String = "h_" + UUID.randomUUID().toString().take(8)

    /** The parsed question, or null when the read itself failed (keep whatever was there). */
    private data class Preview(val question: String?)

    /**
     * Inbox triage previews: for WAITING/UNKNOWN agents only, read a small tail so the list can
     * show what is being asked instead of only that something waits. On-screen foreground only,
     * capped per cycle so a fleet of thirty cannot turn one poll into thirty reads. Best effort:
     * a failed, slow or stale preview changes nothing — no host failure, no dropped agents, no
     * retry. The text is never approval evidence; the detail page still does its own wide read
     * and policy checks.
     */
    private suspend fun refreshPreviews(epoch: Long) {
        val targets = synchronized(gate) {
            if (!visible || !_state.value.foreground || generation != epoch) return
            _state.value.agents
                .filter { it.status == AgentStatus.WAITING || it.status == AgentStatus.UNKNOWN }
                .take(PREVIEW_MAX_PER_CYCLE)
        }
        for (agent in targets) {
            if (synchronized(gate) { !visible || !_state.value.foreground || generation != epoch }) return
            val preview = readPreview(epoch, agent) ?: continue
            synchronized(gate) {
                if (generation != epoch) return@synchronized
                _state.update { s -> s.copy(agents = s.agents.map {
                    if (it.key == agent.key && it.status == agent.status) it.copy(previewQuestion = preview.question) else it
                }) }
            }
        }
    }

    private suspend fun readPreview(epoch: Long, agent: Agent): Preview? {
        val lock = synchronized(gate) { hostLocks[agent.hostId] } ?: return null
        val client = synchronized(gate) {
            if (generation != epoch || !_state.value.foreground || !visible) return null
            clients[agent.hostId]?.takeIf { it.isConnected }
        } ?: return null
        val pane = try {
            // The same host lock as detail reads and mutations: a preview queues behind them
            // instead of interleaving on the shared channel. Its own short deadline keeps a
            // busy or stalled host from stretching the poll cycle.
            withTimeoutOrNull(PREVIEW_TIMEOUT_MILLIS) {
                lock.withLock {
                    val stillCurrent = synchronized(gate) {
                        generation == epoch && _state.value.foreground && visible &&
                            clients[agent.hostId] === client && client.isConnected
                    }
                    if (!stillCurrent) null
                    else client.readPane(agent.paneId, PREVIEW_LINES, "recent_unwrapped")
                }
            }
        } catch (e: CancellationException) {
            // Enclosing cancellation (poll stopped, app left) propagates; a stray request-level
            // timeout is just a failed preview.
            currentCoroutineContext().ensureActive()
            return null
        } catch (t: Exception) {
            // A preview is decoration. Nothing here may fail the host or drop the session;
            // the regular poll owns connection health.
            return null
        } ?: return null
        val question = AskParser.parse(pane.text)?.question
            ?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotBlank() }
            ?.take(PREVIEW_QUESTION_MAX_CHARS)
        return Preview(question)
    }

    companion object {
        // One poll reads at most six 60-line tails, foreground only.
        private const val PREVIEW_LINES = 60
        private const val PREVIEW_MAX_PER_CYCLE = 6
        private const val PREVIEW_TIMEOUT_MILLIS = 4_000L
        private const val PREVIEW_QUESTION_MAX_CHARS = 120
        private const val INTEGRATIONS_TIMEOUT_MILLIS = 5_000L

        val agentOrder: Comparator<Agent> = compareBy<Agent>(
            { when (it.status) {
                AgentStatus.WAITING -> 0
                AgentStatus.REVIEW -> 1
                AgentStatus.WORKING -> 2
                AgentStatus.UNKNOWN -> 3
                AgentStatus.IDLE -> 4
            } },
            { if (it.status == AgentStatus.WAITING) it.sinceMillis else -it.stateChangeSeq },
            { it.name.lowercase() },
        )
    }
}

/**
 * The typed cause behind [humanize]. Kept next to it so the two cannot drift: a new branch in one
 * without the other is visible in a single diff hunk.
 */
fun failureKindOf(t: Throwable): FailureKind = when (t) {
    is UnknownHostKeyException, is HostKeyMismatchException -> FailureKind.KEY
    is HerdrRpcException -> FailureKind.BRIDGE
    is JSchException -> when {
        t.message?.contains("Auth fail", true) == true || t.message?.contains("auth cancel", true) == true -> FailureKind.AUTH
        t.message?.contains("channel is not opened", true) == true ||
            t.message?.contains("failed to send channel request", true) == true -> FailureKind.BRIDGE
        t.message?.contains("reject HostKey", true) == true -> FailureKind.KEY
        else -> FailureKind.NETWORK
    }
    is java.net.SocketTimeoutException, is kotlinx.coroutines.TimeoutCancellationException -> FailureKind.NETWORK
    else -> FailureKind.OTHER
}

fun humanize(t: Throwable): String = when (t) {
    is HostStoreUnavailableException -> t.message ?: Str.get(R.string.store_unavailable)
    // One short line: the card has room for a sentence, and the review dialog shows both keys.
    is UnknownHostKeyException -> Str.get(R.string.repo_host_key_first)
    is HostKeyMismatchException -> Str.get(R.string.repo_host_key_mismatch)
    is HerdrRpcException -> Str.get(R.string.repo_rpc_error, t.message ?: "")
    is JSchException -> when {
        t.message?.contains("Auth fail", true) == true || t.message?.contains("auth cancel", true) == true -> Str.get(R.string.repo_auth_failed)
        t.message?.contains("Connection refused", true) == true -> Str.get(R.string.repo_connection_refused)
        t.message?.contains("UnknownHost", true) == true -> Str.get(R.string.repo_unknown_host)
        t.message?.contains("timeout", true) == true -> Str.get(R.string.repo_connect_timeout)
        t.message?.contains("session is down", true) == true -> Str.get(R.string.repo_ssh_session_down)
        t.message?.contains("reject HostKey", true) == true -> Str.get(R.string.repo_host_key_rejected)
        // A plain SSH machine accepts the login and then refuses the exec channel, or runs a shell
        // that has no bridge command. The transport words ("failed to send channel request") name
        // neither the cause nor the next step, so say what to check on the host instead.
        t.message?.contains("channel is not opened", true) == true ||
            t.message?.contains("failed to send channel request", true) == true ->
            Str.get(R.string.repo_bridge_unavailable)
        else -> Str.get(R.string.repo_ssh_failed, t.message ?: Str.get(R.string.repo_unknown_error))
    }
    is java.net.SocketTimeoutException -> Str.get(R.string.repo_request_timeout)
    is kotlinx.coroutines.TimeoutCancellationException -> Str.get(R.string.repo_operation_timeout)
    else -> t.message ?: t.javaClass.simpleName
}
