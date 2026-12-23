package dev.herdwatch.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.herdwatch.ConnectionService
import dev.herdwatch.R
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.herdwatch.model.ConnState
import dev.herdwatch.model.Screen
import androidx.compose.ui.unit.dp

private data class Tab(val label: String, val icon: dev.herdwatch.ui.design.NeoGlyph, val screen: Screen)

@Composable
fun HerdwatchRoot(vm: AppViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val prefs by vm.preferences.collectAsStateWithLifecycle()
    val seen by vm.seenMarks.collectAsStateWithLifecycle()
    val liveSessions by vm.liveSessionHostIds.collectAsStateWithLifecycle()
    val heldSessions by vm.heldSessions.collectAsStateWithLifecycle()
    val version = vm.version
    val snackbar = remember { SnackbarHostState() }
    val processLifecycle = ProcessLifecycleOwner.get()
    val context = LocalContext.current

    // The keep-alive service starts while the app is visible (starting a foreground service from
    // the background is restricted on Android 12+) and then survives `ON_STOP`, which is exactly
    // when the connection used to be dropped. No hosts, no reason to hold the process.
    val hasHosts = ui.repo.hosts.isNotEmpty()
    val keepAliveFailed = stringResource(R.string.service_start_failed)
    // Keyed on the Activity's foreground state too: an Android 14 `dataSync` budget can end the
    // service while the user is away, and returning must restart it. A background start is refused
    // by the platform, so only the visible transition starts the service; ON_STOP just leaves the
    // running one alone.
    // Notifications are worth asking about only once there is a machine that could need you. Asking
    // at first launch put a system dialog in front of an empty app that had nothing to notify about.
    LaunchedEffect(hasHosts) {
        if (hasHosts) (context as? dev.herdwatch.MainActivity)?.maybeAskNotificationPermission()
    }
    LaunchedEffect(hasHosts, ui.repo.foreground) {
        if (!hasHosts) {
            runCatching { ConnectionService.stop(context) }
            return@LaunchedEffect
        }
        if (!ui.repo.foreground) return@LaunchedEffect
        // Android can refuse the start (background restrictions, a revoked notification channel on
        // some OEMs). Swallowing that left the user believing the connection would survive, so say
        // what actually happens instead: it stays up only while the app is on screen.
        runCatching { ConnectionService.start(context) }.onFailure {
            vm.say(keepAliveFailed)
        }
    }

    DisposableEffect(processLifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> vm.onForeground()
                Lifecycle.Event.ON_STOP -> vm.onBackground()
                else -> Unit
            }
        }
        processLifecycle.lifecycle.addObserver(observer)
        onDispose { processLifecycle.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(ui.message, ui.messageSeq) {
        ui.message?.let {
            snackbar.showSnackbar(it)
            vm.eatMessage()
        }
    }
    LaunchedEffect(ui.repo.error) {
        ui.repo.error?.let {
            snackbar.showSnackbar(it)
            vm.dismissError()
        }
    }

    BackHandler(
        enabled = ui.screen is Screen.Detail || ui.screen is Screen.Structure ||
            ui.screen is Screen.Terminal || ui.screen == Screen.Settings,
    ) { vm.back() }
    // Back closes search before it leaves the app: on a root tab the system back used to exit
    // outright while the search field was open. With a filter active but the field hidden, back
    // clears the filter so the next press can still leave normally.
    val inboxSearchActive = ui.screen == Screen.Inbox && (ui.searching || ui.query.isNotBlank())
    BackHandler(enabled = inboxSearchActive) {
        if (ui.searching) vm.setSearching(false) else vm.setQuery("")
    }

    val tabInbox = stringResource(R.string.app_tab_inbox)
    val tabHosts = stringResource(R.string.app_tab_hosts)
    val tabSettings = stringResource(R.string.app_tab_settings)
    val tabs = remember(tabInbox, tabHosts, tabSettings) {
        listOf(
            Tab(tabInbox, dev.herdwatch.ui.design.NeoGlyph.Tray, Screen.Inbox),
            Tab(tabHosts, dev.herdwatch.ui.design.NeoGlyph.Server, Screen.Hosts),
            Tab(tabSettings, dev.herdwatch.ui.design.NeoGlyph.Sliders, Screen.Settings),
        )
    }
    val tabItems = remember(tabs) { tabs.map { it.label to it.icon } }
    val showTabs = ui.screen == Screen.Inbox || ui.screen == Screen.Hosts || ui.screen == Screen.Settings
    // The tab bar carries the one number that can change "which tab do I open": how many live
    // agents need a person (waiting, unknown, or an unseen review). Cached agents on offline hosts
    // are excluded for the same reason the inbox does not list them — there is nothing to act on.
    val attentionCount = remember(ui.repo.hosts, ui.repo.agents, seen) {
        val liveHosts = ui.repo.hosts.filter { it.conn is ConnState.Connected }.map { it.host.id }.toSet()
        withSeen(ui.repo.agents, seen).count { it.hostId in liveHosts && isAttention(it) }
    }
    // Tapping the tab you are already on returns its list to the top, the same gesture every
    // mobile app uses for a long feed. A different tab still navigates normally.
    var inboxReselectTick by remember { mutableIntStateOf(0) }
    var hostsReselectTick by remember { mutableIntStateOf(0) }
    var settingsReselectTick by remember { mutableIntStateOf(0) }
    val pageState = rememberSaveableStateHolder()
    // Page transition durations, already scaled by the reduced-motion preference.
    val txEnter = motionMillis(180)
    val txFadeMid = motionMillis(160)
    val txFadeShort = motionMillis(100)
    val txExit = motionMillis(120)
    val txSlide = motionMillis(240)
    val txSlideOut = motionMillis(220)

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = dev.herdwatch.ui.design.ds().text,
        snackbarHost = {
            SnackbarHost(snackbar) { data ->
                dev.herdwatch.ui.design.NeoSnackbarBody(message = data.visuals.message)
            }
        },
        bottomBar = {
            if (showTabs) {
                dev.herdwatch.ui.design.NeoTabBar(
                    tabs = tabItems,
                    selectedIndex = tabs.indexOfFirst { it.screen == ui.screen }.coerceAtLeast(0),
                    onSelect = { index ->
                        val target = tabs[index].screen
                        if (target != ui.screen) {
                            vm.navigate(target)
                        } else when (target) {
                            Screen.Inbox -> inboxReselectTick++
                            Screen.Hosts -> hostsReselectTick++
                            Screen.Settings -> settingsReselectTick++
                            else -> Unit
                        }
                    },
                    badges = listOf(attentionCount, 0, 0),
                )
            }
        },
    ) { inner ->
        Box(Modifier.fillMaxSize()) {
            // The backdrop paints under the status bar too; only the content is inset. Insetting the
            // whole tree left the system bar showing the window's light background above a dark page.
            GlassBackdrop(Modifier.fillMaxSize())
            AnimatedContent(
                targetState = ui.screen,
                contentKey = { screen -> if (screen is Screen.Detail) "detail" else screen },
                transitionSpec = {
                    // Durations are resolved outside the lambda: transitionSpec is not a composable
                    // scope, so the reduced-motion factor has to be applied before it runs.
                    when {
                        targetState is Screen.Detail && initialState !is Screen.Detail ->
                            (fadeIn(tween(txEnter)) + slideInHorizontally(tween(txSlide)) { it / 10 }) togetherWith fadeOut(tween(txFadeShort))
                        initialState is Screen.Detail && targetState !is Screen.Detail ->
                            fadeIn(tween(txFadeMid)) togetherWith (fadeOut(tween(txExit)) + slideOutHorizontally(tween(txSlideOut)) { it / 10 })
                        else -> fadeIn(tween(txFadeMid)) togetherWith fadeOut(tween(txFadeShort))
                    }
                },
                label = "screen",
            ) { screen ->
                val pageKey = when (screen) {
                    Screen.Inbox -> "inbox"
                    Screen.Hosts -> "hosts"
                    Screen.Settings -> "settings"
                    is Screen.Structure -> "structure:${screen.hostId}"
                    is Screen.Terminal -> "terminal:${screen.hostId}"
                    is Screen.Detail -> "detail" // Drafts live in the ViewModel; avoid unbounded page state per agent.
                }
                // Full-screen surfaces own their own insets: the terminal page unions ime+nav bars
                // on its root, so adding a top inset here would push its dock past the top edge.
                // For the same reason the scaffold's bottom inset is dropped for them: applying
                // both left a dead strip of navigation bar under the terminal dock.
                val ownsInsets = screen is Screen.Terminal || screen is Screen.Detail
                val insets = if (ownsInsets) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)
                }
                Box(insets.padding(bottom = if (ownsInsets) 0.dp else inner.calculateBottomPadding())) {
                pageState.SaveableStateProvider(pageKey) {
                    when (screen) {
                        Screen.Inbox -> InboxScreen(
                            ui = ui,
                            seen = seen,
                            scrollToTopTick = inboxReselectTick,
                            onRefresh = vm::refresh,
                            onOpenAgent = vm::openAgent,
                            onQuery = vm::setQuery,
                            onToggleSearch = vm::setSearching,
                            onAddHost = { vm.showAddHost(true) },
                            onReconnect = vm::reconnect,
                            onNewTask = { vm.showNewTask(true) },
                            onOpenHost = vm::openStructure,
                            onOpenPane = vm::openPane,
                            onOpenTerminal = vm::openTerminal,
                        )
                        Screen.Hosts -> HostsScreen(
                            hosts = ui.repo.hosts,
                            scrollToTopTick = hostsReselectTick,
                            onAdd = { vm.showAddHost(true) },
                            onReconnect = vm::reconnect,
                            onEdit = vm::editHost,
                            onDelete = vm::deleteHost,
                            onTerminal = vm::openTerminal,
                            // One page for the tree: split, focus, rename and start agent all live
                            // in the same place, so nobody has to learn two vocabularies.
                            onManage = vm::openStructure,
                            onOpenHelp = { vm.navigate(Screen.Settings) },
                            onTrustNewKey = vm::trustNewFingerprint,
                            agents = withSeen(ui.repo.agents, seen),
                            liveSessions = liveSessions,
                            sessions = heldSessions,
                            onResumeSession = vm::openTerminal,
                            onEndSession = vm::endSession,
                        )
                        is Screen.Structure -> {
                            val runtime = ui.repo.hosts.firstOrNull { it.host.id == screen.hostId }
                            if (runtime == null) {
                                LaunchedEffect(screen.hostId) { vm.back() }
                            } else {
                                StructureScreen(
                                    runtime = runtime,
                                    currentAgents = ui.repo.agents,
                                    integrations = ui.repo.integrations[runtime.host.id].orEmpty(),
                                    onBack = vm::back,
                                    onRefresh = { vm.reconnect(runtime.host.id) },
                                    onCreateWorkspace = { vm.createWorkspace(runtime.host.id) },
                                    onCreateTab = { ws -> vm.createTab(runtime.host.id, ws) },
                                    onSplit = { pane, dir -> vm.splitPane(runtime.host.id, pane, dir) },
                                    onClosePane = { vm.closePane(runtime.host.id, it) },
                                    onCloseTab = { vm.closeTab(runtime.host.id, it) },
                                    onCloseWorkspace = { vm.closeWorkspace(runtime.host.id, it) },
                                    onFocusPane = { vm.focusPane(runtime.host.id, it) },
                                    onFocusTab = { vm.focusTab(runtime.host.id, it) },
                                    onFocusWorkspace = { vm.focusWorkspace(runtime.host.id, it) },
                                    onStartAgent = { pane -> vm.openStartAgent(runtime.host.id, pane) },
                                    onCreateTabStart = { workspaceId -> vm.openStartAgentCreatingTarget(runtime.host.id, workspaceId) },
                                    onRenameWorkspace = { id, name -> vm.renameWorkspace(runtime.host.id, id, name) },
                                    onRenameTab = { id, name -> vm.renameTab(runtime.host.id, id, name) },
                                    onRenamePane = { id, name -> vm.renamePane(runtime.host.id, id, name) },
                                    onOpenAgent = { agent -> vm.openAgent(agent) },
                                    onOpenPane = vm::openPane,
                                    session = heldSessions.firstOrNull { it.hostId == runtime.host.id },
                                    onOpenSession = { vm.openTerminal(runtime.host.id) },
                                    onEndSession = { vm.endSession(runtime.host.id) },
                                )
                            }
                        }
                        Screen.Settings -> {
                            val update by vm.update.collectAsStateWithLifecycle()
                            SettingsScreen(
                                hosts = ui.repo.hosts,
                                scrollToTopTick = settingsReselectTick,
                                preferences = prefs,
                                storeError = ui.repo.storeError,
                                onLanguage = vm::setLanguage,
                                onTheme = vm::setTheme,
                                onFontSize = vm::terminalFontSize,
                                onResetFingerprints = vm::resetFingerprints,
                                version = version,
                                update = update,
                                onCheckUpdate = vm::checkForUpdate,
                                onDismissUpdate = vm::dismissUpdate,
                                onInstallUpdate = vm::installUpdate,
                                onOpenInstallPermission = vm::retryInstall,
                            )
                        }
                        is Screen.Detail -> {
                            val paneTerminal by vm.paneTerminal.collectAsStateWithLifecycle()
                            AgentScreen(
                                // The strip describes this page's agent; a finished turn already on screen
                                // is idle here too, so the row and the page never disagree.
                                detail = ui.detail.copy(agent = ui.detail.agent?.let { withSeen(it, seen) }),
                                onBack = vm::back,
                                onRefresh = vm::reloadPane,
                                onReconnect = { ui.detail.agent?.hostId?.let(vm::reconnect) },
                                onAutoRefresh = vm::refreshPaneQuietly,
                                onReadingPaused = vm::setReadingPaused,
                                // Two entry points, one difference: the automatic trigger yields to a
                                // read already in flight (`historyFailed` gates it), while an explicit
                                // tap means "try now" and supersedes it.
                                onLoadMoreHistory = { vm.loadMoreHistory() },
                                onLoadMoreChat = { vm.loadMoreChat() },
                                onLoadOlder = { vm.loadMoreHistory(force = true) },
                                onReadingPosition = vm::rememberReadingPosition,
                                onTerminalFollow = { following, firstVisibleRow ->
                                    vm.setTerminalFollow(following, firstVisibleRow)
                                },
                                onChoose = vm::choose,
                                onVerifyOperation = vm::confirmOperationVerified,
                                onDraftChange = vm::setDraft,
                                onSendPrompt = { vm.sendPrompt(it) },
                                onSendKeys = vm::sendRawKeys,
                                onTypeIntoPane = vm::typeIntoPane,
                                onTypeBytesIntoPane = vm::typeBytesIntoPane,
                                onNextAttention = vm::openNextAttention,
                                onSendRawBytes = vm::sendRawBytes,
                                // `ctrl-c` is a bridge key *name*. A bridge that does not know that name
                                // answers invalid_keys and nothing reaches the pane, which is exactly
                                // what happened when 停 was tapped. ^C is the byte the terminal needs.
                                onStop = { vm.sendRawBytes("\u0003") },
                                onChooseScreenRow = vm::chooseScreenRow,
                                onRename = vm::renameAgent,
                                onStartAgent = ui.detail.agent?.takeIf { !it.hasAgent }?.let { pane ->
                                    { vm.openStartAgent(pane.hostId, pane.paneId) }
                                },
                                paneTerminal = paneTerminal,
                                onPaneViewport = vm::resizePaneViewport,
                                reading = ui.detail.reading,
                                onSelectReading = vm::selectReading,
                                onReloadChat = { vm.loadTranscript(force = true) },
                                onToggleThinking = vm::setShowThinking,
                                fontSize = prefs.terminalFontSize,
                                onFontSize = vm::terminalFontSize,
                            )
                        }
                        is Screen.Terminal -> {
                            val terminal by vm.terminalState.collectAsStateWithLifecycle()
                            // Only panes we can see right now: a stale snapshot would offer doors to
                            // terminals that no longer exist.
                            val paneShortcuts = remember(ui.repo, terminal.hostId) {
                                val host = ui.repo.hosts.firstOrNull { it.host.id == terminal.hostId }
                                host?.structure?.panes.orEmpty().map { pane ->
                                    val agent = ui.repo.agents.firstOrNull {
                                        it.hostId == host?.host?.id && it.paneId == pane.id
                                    }
                                    PaneShortcut(
                                        paneId = pane.id,
                                        label = pane.title.ifBlank { pane.id },
                                        statusRes = agent?.status?.labelRes,
                                        attention = agent != null && isAttention(agent),
                                    )
                                }
                            }
                            TerminalScreen(
                                state = terminal,
                                onBack = vm::back,
                                onReconnect = vm::terminalReconnect,
                                onInput = vm::terminalInput,
                                onKey = vm::terminalKey,
                                onResize = vm::terminalResize,
                                onFontSize = vm::terminalFontSize,
                                onFollow = vm::terminalFollow,
                                onTrustFingerprint = vm::terminalTrustFingerprint,
                                onCloseSession = vm::closeTerminal,
                                onEditHost = vm::editTerminalHost,
                                panes = paneShortcuts,
                                onOpenPane = { paneId -> vm.openPane(terminal.hostId.orEmpty(), paneId) },
                            )
                        }
                    }
                }
                }
            }
        }
    }

    ui.startAgent?.let { req ->
        val runtime = ui.repo.hosts.firstOrNull { it.host.id == req.hostId }
        if (runtime != null) {
            StartAgentSheet(
                host = runtime,
                currentAgents = ui.repo.agents,
                initialPaneId = req.paneId,
                createsTarget = req.createsTarget,
                onDismiss = vm::dismissStartAgent,
                onStart = { pane, kind, name, args -> vm.startAgent(req, pane, kind, name, args) },
                integrations = ui.repo.integrations[req.hostId].orEmpty(),
            )
        }
    }

    if (ui.showNewTask) {
        NewTaskSheet(
            hosts = ui.repo.hosts,
            currentAgents = ui.repo.agents,
            integrations = ui.repo.integrations,
            initialHostId = null,
            onDismiss = { vm.showNewTask(false) },
            onStart = { hostId, workspaceId, kind, name, args ->
                vm.startNewTask(hostId, workspaceId, kind, name, args)
            },
        )
    }

    if (ui.showAddHost) {
        AddHostSheet(
            adding = ui.addingHost,
            initial = ui.editingHost,
            storeError = ui.repo.storeError,
            onDismiss = { vm.showAddHost(false) },
            onSave = vm::saveHost,
        )
    }
}
