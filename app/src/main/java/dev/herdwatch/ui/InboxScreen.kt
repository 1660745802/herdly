package dev.herdwatch.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.herdwatch.R
import dev.herdwatch.domain.PaneNames
import dev.herdwatch.model.Agent
import dev.herdwatch.model.HerdPane
import dev.herdwatch.model.AgentStatus
import dev.herdwatch.model.ConnState
import dev.herdwatch.model.FailureKind
import dev.herdwatch.model.HostRuntime
import dev.herdwatch.ui.design.DsElev
import dev.herdwatch.ui.design.DsMotion
import dev.herdwatch.ui.design.DsRadius
import dev.herdwatch.ui.design.DsSpace
import dev.herdwatch.ui.design.DsTypography
import dev.herdwatch.ui.design.NeoButton
import dev.herdwatch.ui.design.NeoButtonTone
import dev.herdwatch.ui.design.NeoCard
import dev.herdwatch.ui.design.NeoEmptyState
import dev.herdwatch.ui.design.NeoField
import dev.herdwatch.ui.design.NeoChip
import dev.herdwatch.ui.design.NeoDivider
import dev.herdwatch.ui.design.NeoGlyph
import dev.herdwatch.ui.design.NeoIcon
import dev.herdwatch.ui.design.NeoIconButton
import dev.herdwatch.ui.design.NeoLamp
import dev.herdwatch.ui.design.NeoPageHeader
import dev.herdwatch.ui.design.NeoSkeleton
import dev.herdwatch.ui.design.NeoSection
import dev.herdwatch.ui.design.NeoSpinner
import dev.herdwatch.ui.design.NeoWell
import dev.herdwatch.ui.design.ds
import kotlinx.coroutines.delay
import dev.herdwatch.ui.theme.agentStatusColor
import dev.herdwatch.ui.theme.connStatusColor
import dev.herdwatch.ui.design.spacing

@Composable
fun InboxScreen(
    ui: UiState,
    seen: Map<String, Long> = emptyMap(),
    onRefresh: () -> Unit,
    onOpenAgent: (Agent) -> Unit,
    onQuery: (String) -> Unit,
    onToggleSearch: (Boolean) -> Unit,
    onAddHost: () -> Unit,
    onReconnect: (String) -> Unit,
    onNewTask: (() -> Unit)? = null,
    onOpenHost: ((String) -> Unit)? = null,
    onOpenPane: ((String, String) -> Unit)? = null,
) {
    val agents = ui.repo.agents
    val configuration = LocalConfiguration.current
    val compact = configuration.screenWidthDp < 360 || configuration.fontScale >= 1.3f
    // One ticker for the page, but the value is only read inside the row that renders a relative
    // label. Reading it here would recompose the whole inbox every second.
    val now = rememberNow()

    var selectedHostId by rememberSaveable { mutableStateOf<String?>(null) }
    // One list: every pane the fleet has. A pane running an agent shows that agent's name, lamp
    // and clock in the same row, so a second "agents" list was the same data twice.
    // The saved selection can outlive the host it pointed at (deleted, or removed by a refresh).
    // Keeping it would filter the fleet down to nothing and the page would look empty while other
    // machines are fine, so an unknown id silently falls back to "all hosts".
    val hostScope = selectedHostId?.takeIf { id ->
        ui.repo.hosts.size > 1 && ui.repo.hosts.any { it.host.id == id }
    }
    val scopedHosts = hostScope?.let { id -> ui.repo.hosts.filter { it.host.id == id } } ?: ui.repo.hosts
    // A machine we cannot reach has nothing to report right now. Its cached agents and panes were
    // still listed, so the home page showed rows that could not be opened and statuses that were
    // minutes old. Offline machines keep a one-line block with a retry; their content comes back
    // when the connection does.
    val liveHosts = scopedHosts.filter { it.conn is ConnState.Connected }
    val offlineHosts = scopedHosts.filter { it.conn !is ConnState.Connected }
    val scopedAgents = liveHosts.flatMap { runtime -> agents.filter { it.hostId == runtime.host.id } }
        // A finished agent the person has already read is idle, not news. Applied once here so the
        // queue, the counts, the lamps and the search all describe the same status.
        .let { withSeen(it, seen) }
    // Agents get their own section whenever the host reports any: "who is working" is a different
    // question from "what is running where", and a section that vanishes when everyone is idle makes
    // the page look like it lost half its content.
    // Same queue definition as the detail traversal: urgency first, then the search query. Sorting
    // here separately meant searching filtered the panes but left every agent on screen.
    val agentGroup = inboxQueue(scopedAgents, ui.query)
    val panes = liveHosts.flatMap { runtime ->
        runtime.structure.panes.map { pane -> runtime to pane }
    }.filter { (runtime, pane) ->
        ui.query.isBlank() || listOf(
            pane.id, pane.title, pane.agentKind.orEmpty(), pane.cwd.orEmpty(),
            runtime.host.label,
            runtime.structure.workspaces.firstOrNull { it.id == pane.workspaceId }?.label.orEmpty(),
            runtime.structure.tabs.firstOrNull { it.id == pane.tabId }?.label.orEmpty(),
        ).any { it.contains(ui.query, ignoreCase = true) }
    }
    // J3-9: row ORDER is snapshotted for the duration of a visit. Answering an agent flips its
    // status (WAITING -> WORKING, REVIEW -> IDLE via seen marks), which changes the sort keys; on
    // return from the detail page the list used to re-shuffle at the same scroll offset, moving
    // the row under the reader's thumb. rememberSaveable keeps the snapshot across the round trip
    // (the inbox leaves composition while a detail page is open). Only the ORDER is frozen —
    // statuses, lamps and counts keep updating live. The snapshot is replaced on an explicit
    // refresh, or after the list has been idle (no scrolling, no query/filter edits) for a quiet
    // window, so "next waiting rises to top" still happens — just never under a moving thumb.
    // While searching, the fresh queue order applies: a search is a new question, not the visit.
    var hostOrder by rememberSaveable { mutableStateOf(ArrayList<String>()) }
    var agentOrder by rememberSaveable { mutableStateOf(ArrayList<String>()) }
    var resortPending by remember { mutableStateOf(false) }
    val phoneListState = rememberLazyListState()
    val wideAgentListState = rememberLazyListState()
    val widePaneListState = rememberLazyListState()
    val freshHostOrder = liveHosts.sortedWith(
        hostBlockComparator(agentGroup.groupBy { it.hostId }, panes.groupBy { it.first.host.id }),
    ).map { it.host.id }
    val latestFreshHostOrder by rememberUpdatedState(freshHostOrder)
    val latestAgentKeys by rememberUpdatedState(agentGroup.map { it.key })
    LaunchedEffect(selectedHostId, ui.query) {
        // Seed on first composition so background polls cannot reorder even the first visit.
        if (hostOrder.isEmpty()) hostOrder = ArrayList(latestFreshHostOrder)
        if (agentOrder.isEmpty()) agentOrder = ArrayList(latestAgentKeys)
        while (true) {
            delay(RESORT_IDLE_MILLIS)
            val idle = !phoneListState.isScrollInProgress &&
                !wideAgentListState.isScrollInProgress &&
                !widePaneListState.isScrollInProgress
            if (idle) {
                hostOrder = ArrayList(latestFreshHostOrder)
                agentOrder = ArrayList(latestAgentKeys)
            }
        }
    }
    // An explicit refresh is the user asking for the latest truth: re-sort once it completes.
    LaunchedEffect(ui.repo.refreshing) {
        if (resortPending && !ui.repo.refreshing) {
            hostOrder = ArrayList(latestFreshHostOrder)
            agentOrder = ArrayList(latestAgentKeys)
            resortPending = false
        }
    }
    val refreshAndResort: () -> Unit = { resortPending = true; onRefresh() }
    // Unknown keys (new since the snapshot) keep their fresh relative order after the known ones;
    // they rise to their proper place on the next refresh or idle re-sort.
    val orderedAgentGroup = if (ui.query.isNotBlank() || agentOrder.isEmpty()) agentGroup else {
        agentGroup.sortedBy { agentOrder.indexOf(it.key).let { i -> if (i < 0) Int.MAX_VALUE else i } }
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val colors = ds()

    Column(Modifier.fillMaxSize()) {
        // Header describes the whole queue, not the current search/filter result; otherwise
        // typing a query would make the task summary appear to change.
        NeoPageHeader(
            title = "Herdly",
            // Connection state stays on the host strip; the header describes the fleet, never a
            // "mode" the user has to manage.
            subtitle = when {
                ui.repo.hosts.isEmpty() -> stringResource(R.string.inbox_subtitle_pocket)
                // The host section below already names the machine and its state. Repeating it in
                // the header was the same fact twice, one line apart.
                scopedHosts.size == 1 -> stringResource(R.string.inbox_subtitle_single)
                else -> listOf(
                    pluralStringResource(R.plurals.inbox_count_hosts, scopedHosts.size, scopedHosts.size),
                    pluralStringResource(
                        R.plurals.inbox_connected_hosts,
                        scopedHosts.count { it.conn is ConnState.Connected },
                        scopedHosts.count { it.conn is ConnState.Connected },
                    ),
                ).joinToString(stringResource(R.string.inbox_list_separator))
            },
            // The page's own name is a heading, not a masthead. Drawn as a brand block above the
            // title it cost about 200dp of every screen — a sixth of the phone — to say the same
            // word the launcher already says, and the first agent row did not start until a third
            // of the way down. Two facts belong here instead: which app, and what is in it.
            compact = true,
            // The mark survives as a 28dp glyph beside the title: the page still says what it is,
            // without reserving a masthead row to say it.
            leading = ({ BrandMark(mark = 28.dp) }),
            actions = {
                // Nothing to search and nothing to refresh before the first machine exists: two live
                // controls over an empty page invite a tap that can only do nothing.
                if (ui.repo.hosts.isEmpty()) return@NeoPageHeader
                NeoIconButton(
                    glyph = if (ui.searching) NeoGlyph.Close else NeoGlyph.Search,
                    onClick = { keyboard?.hide(); onToggleSearch(!ui.searching) },
                    contentDescription = stringResource(
                        if (ui.searching) R.string.inbox_cd_search_collapse else R.string.inbox_cd_search,
                    ),
                )
                // The control keeps its shape while it works: replacing the icon with a grey
                // skeleton pill made the header look broken, and a second spinner appeared under
                // it from the pull gesture. One affordance, one piece of feedback.
                RefreshAction(refreshing = ui.repo.refreshing, onRefresh = refreshAndResort)
            },
        )

        // The chip lane is a page block, not part of the title: it used to sit flush under the
        // subtitle, so the first host card's rim showed right beneath it and the page opened with
        // two things touching. The gap says the chips and the list are separate blocks.
        if (ui.repo.hosts.size > 1) {
            HostStrip(
                hosts = ui.repo.hosts,
                agents = withSeen(ui.repo.agents, seen),
                selectedHostId = selectedHostId,
                onSelectHost = { selectedHostId = it },
            )
        }

        // 搜索框放在列表外：若作为第一个 item，列表已有滚动位置时它会插到视口上方，
        // 视觉上“点了搜索没反应”。
        AnimatedVisibility(
            visible = ui.searching,
            // In-place appear/disappear is height+fade at one table duration, not a bare fade
            // that makes the list jump under it.
            enter = fadeIn(tween(motionMillis(DsMotion.base))) + expandVertically(tween(motionMillis(DsMotion.base))),
            exit = fadeOut(tween(motionMillis(DsMotion.base))) + shrinkVertically(tween(motionMillis(DsMotion.base))),
        ) {
            val searchFocus = remember { FocusRequester() }
            // The field can be gone before this effect runs (search closed again); a focus
            // request against a detached node throws, and losing the caret is not worth a crash.
            LaunchedEffect(Unit) { runCatching { searchFocus.requestFocus() } }
            NeoField(
                value = ui.query,
                onValueChange = onQuery,
                label = stringResource(R.string.inbox_search_label),
                hint = stringResource(R.string.inbox_search_placeholder),
                focusRequester = searchFocus,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                trailing = if (ui.query.isNotEmpty()) {
                    {
                        NeoIconButton(
                            glyph = NeoGlyph.Close,
                            onClick = { onQuery("") },
                            contentDescription = stringResource(R.string.inbox_cd_clear_search),
                        )
                    }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth().padding(start = spacing().gutter, end = spacing().gutter, top = DsSpace.s),
            )
        }

        if (!ui.searching && ui.query.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = spacing().gutter),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NeoButton(
                    label = stringResource(R.string.inbox_search_active, ui.query),
                    onClick = { onToggleSearch(true) },
                    tone = NeoButtonTone.Ghost,
                    compact = true,
                    modifier = Modifier.weight(1f),
                )
                NeoButton(
                    label = stringResource(R.string.inbox_clear),
                    onClick = { onQuery("") },
                    tone = NeoButtonTone.Ghost,
                    compact = true,
                )
            }
        }

        // One list on a phone, two columns on a wide screen. Both branches emit the same items
        // through the same builders, so the queue cannot drift between the two layouts.
        // Two columns need a real tablet, not any landscape phone: 840dp is the expanded-width
        // breakpoint where two readable columns actually fit side by side.
        val wide = configuration.screenWidthDp >= 840
        val listPadding = PaddingValues(
            start = spacing().gutter,
            end = spacing().gutter,
            top = DsSpace.m,
            // Bottom clearance for the floating tab bar, on the spacing scale (32*3 + 4 = 100).
            bottom = DsSpace.xxl * 3 + DsSpace.xs,
        )
        val connectingHosts = ui.repo.hosts.filter { it.conn == ConnState.Connecting }
        val showConnecting = connectingHosts.isNotEmpty() && agents.isEmpty()
        val noMatchVisible = panes.isEmpty() && agentGroup.isEmpty() &&
            (scopedAgents.isNotEmpty() || ui.query.isNotBlank())
        // Mutually exclusive: a search with no hit used to show "nothing matched" and "no machines"
        // at the same time, and a quiet fleet showed both the agent-empty and the pane-empty card.
        val panesEmptyVisible = !noMatchVisible && panes.isEmpty() && liveHosts.isNotEmpty()
        val agentsEmptyVisible = !noMatchVisible && ui.repo.hosts.isNotEmpty() &&
            scopedAgents.isEmpty() &&
            (hostScope != null || ui.repo.hosts.any { it.conn is ConnState.Connected })
        // On a wide screen the big "no agents" card only earns its space when there is nothing at
        // all to show; otherwise the queue column states it in one line and the panes stay visible.
        val wideAgentsEmptyCard = agentsEmptyVisible && panes.isEmpty()

        // No pull-to-refresh: the header action is the refresh, and it reports progress in place.
        // Two controls for one action meant two spinners, and the Material indicator sat on top of
        // the first machine block instead of inside the page's own material language.
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (wide) {
                Column(Modifier.fillMaxSize()) {
                    if (ui.repo.hosts.isEmpty()) {
                        // Nothing to split yet: the first-run card is the whole screen.
                        LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding) {
                            item(key = "setup") { SetupCard(onAddHost) }
                        }
                    } else {
                        // Screen-wide notices stay outside the columns: they describe the fleet,
                        // not one side of the queue.
                        Column(Modifier.fillMaxWidth().padding(horizontal = spacing().gutter)) {
                            if (showConnecting) ConnectingNotice(connectingHosts)
                            if (wideAgentsEmptyCard) {
                                AgentsEmptyCard(
                                    hostScope = hostScope,
                                    onNewTask = onNewTask,
                                    onShowAllHosts = { selectedHostId = null },
                                    onRefresh = refreshAndResort,
                                )
                            }
                            if (noMatchVisible) NoMatchCard(ui.query, hostScope) { onQuery("") }
                            if (panesEmptyVisible) {
                                PanesEmptyCard(ui.query, refreshAndResort)
                            }
                        }
                        Row(Modifier.weight(1f).fillMaxWidth()) {
                            LazyColumn(
                                Modifier.weight(1f).fillMaxHeight(),
                                state = wideAgentListState,
                                contentPadding = listPadding,
                            ) {
                                if (agentGroup.isEmpty() && offlineHosts.isEmpty()) {
                                    item(key = "agents-empty-line") { QueueEmptyLine() }
                                } else {
                                    offlineBlocks(offlineHosts, onReconnect, onOpenHost)
                                    hostQueueBlocks(
                                        hosts = liveHosts,
                                        agentGroup = orderedAgentGroup,
                                        panes = panes,
                                        hostOrder = hostOrder,
                                        now = now,
                                        onOpenAgent = onOpenAgent,
                                        onOpenPane = onOpenPane,
                                        emitPanes = false,
                                    )
                                }
                            }
                            LazyColumn(
                                Modifier.weight(1f).fillMaxHeight(),
                                state = widePaneListState,
                                contentPadding = listPadding,
                            ) {
                                if (panes.isNotEmpty()) {
                                    hostQueueBlocks(
                                        hosts = liveHosts,
                                        agentGroup = orderedAgentGroup,
                                        panes = panes,
                                        hostOrder = hostOrder,
                                        now = now,
                                        onOpenAgent = onOpenAgent,
                                        onOpenPane = onOpenPane,
                                        emitAgents = false,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), state = phoneListState, contentPadding = listPadding) {
                    if (showConnecting) {
                        item(key = "connecting") { ConnectingNotice(connectingHosts) }
                    }
                    if (agentsEmptyVisible) {
                        item(key = "agents-empty") {
                            AgentsEmptyCard(
                                hostScope = hostScope,
                                onNewTask = onNewTask,
                                onShowAllHosts = { selectedHostId = null },
                                onRefresh = refreshAndResort,
                            )
                        }
                    }
                    if (ui.repo.hosts.isEmpty()) {
                        item(key = "setup") { SetupCard(onAddHost) }
                        return@LazyColumn
                    }
                    // One block per machine: its agents first, then its workspaces, then a weak
                    // hairline before the next machine. Grouping by state first and machine second
                    // made a six-device fleet read as one long list where the same machine appeared
                    // in two unrelated places.
                    hostQueueBlocks(
                        hosts = liveHosts,
                        agentGroup = orderedAgentGroup,
                        panes = panes,
                        hostOrder = hostOrder,
                        now = now,
                        onOpenAgent = onOpenAgent,
                        onOpenPane = onOpenPane,
                    )
                    // Offline machines come last: they are a fact about the environment, not work
                    // to triage, and each one carries its own retry instead of a fleet-wide row.
                    offlineBlocks(offlineHosts, onReconnect, onOpenHost)
                    if (noMatchVisible) {
                        item(key = "no-match") { NoMatchCard(ui.query, hostScope) { onQuery("") } }
                    }
                    if (panesEmptyVisible) {
                        item(key = "panes-empty") {
                            PanesEmptyCard(ui.query, refreshAndResort)
                        }
                    }
                }
            }
        }
    }
}

/**
 * A single 1 Hz clock, returned as state so reading it does not recompose the page that owns it.
 */
@Composable
private fun rememberNow(): State<Long> {
    val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now.longValue = System.currentTimeMillis()
            delay(1_000)
        }
    }
    return now
}

/** How long the list must be idle before the visit's order snapshot adopts the fresh sort. */
private const val RESORT_IDLE_MILLIS = 30_000L

/** Machines with attention first, then whichever has more happening, then alphabetical. */
private fun hostBlockComparator(
    agentsByHost: Map<String, List<Agent>>,
    panesByHost: Map<String, List<Pair<HostRuntime, HerdPane>>>,
): Comparator<HostRuntime> =
    compareByDescending<HostRuntime> { runtime ->
        agentsByHost[runtime.host.id].orEmpty().count { isAttention(it) }
    }
        .thenByDescending { runtime -> agentsByHost[runtime.host.id].orEmpty().size }
        .thenByDescending { runtime -> panesByHost[runtime.host.id].orEmpty().size }
        .thenBy { it.host.label }

/**
 * The phone queue: one block per machine.
 *
 * Order inside a block answers the two questions a reader actually has, in order: who needs me here
 * (its agents), then what is running here (workspaces → tabs → panes). Between machines there is a
 * weak hairline instead of a gap, so a long fleet stays scannable without turning into a wall of
 * cards: a divider is a glance, a card is an object.
 */
private fun LazyListScope.hostQueueBlocks(
    hosts: List<HostRuntime>,
    agentGroup: List<Agent>,
    panes: List<Pair<HostRuntime, HerdPane>>,
    hostOrder: List<String>,
    now: State<Long>,
    onOpenAgent: (Agent) -> Unit,
    onOpenPane: ((String, String) -> Unit)?,
    // On a wide screen the two columns are the same machine blocks, split: the left column is the
    // agents of each machine, the right column the sessions of the same machine. Splitting the page
    // into "all agents" and "all panes" instead lost the machine grouping on exactly the layout with
    // room to show it.
    emitAgents: Boolean = true,
    emitPanes: Boolean = true,
) {
    val agentsByHost = agentGroup.groupBy { it.hostId }
    val panesByHost = panes.groupBy { it.first.host.id }
    // Machines with attention come first, then whichever has more happening, then alphabetical.
    // The visit snapshot (J3-9) then fixes the order; hosts new since the snapshot keep their
    // fresh relative order after the known ones.
    val ordered = hosts.sortedWith(hostBlockComparator(agentsByHost, panesByHost)).let { fresh ->
        if (hostOrder.isEmpty()) fresh
        else fresh.sortedBy { hostOrder.indexOf(it.host.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }
    }
    var first = true
    ordered.forEach { runtime ->
        val hostAgents = agentsByHost[runtime.host.id].orEmpty()
        // An agent is a pane. Listing its pane again under the workspaces showed the same process
        // twice in one machine block, once with a status and once with a path, and made the reader
        // wonder which row to tap. The agent row is the richer one, so the pane list keeps only the
        // panes that have no agent above them.
        val shownAgents = if (emitAgents) hostAgents else emptyList()
        // Every pane the host reports, not just the ones without an agent: the tree draws one row
        // per pane and decides from `agentByPane` how that row looks. Filtering the agent panes out
        // here is what used to need a second, separately grouped list to put them back.
        //
        // On a wide screen the split columns each emit part of the tree, and there the old keep-
        // agent-panes-out rule still applies: the agent column would otherwise repeat every agent
        // pane as a shell row, and the pane column would repeat it as a second row of its own.
        val showWholeTree = emitAgents && emitPanes
        val agentPanes = hostAgents.map { it.paneId }.toSet()
        val shownPanes = if (!emitPanes) {
            emptyList()
        } else {
            panesByHost[runtime.host.id].orEmpty()
                .filterNot { !showWholeTree && it.second.id in agentPanes }
        }
        if (shownAgents.isEmpty() && shownPanes.isEmpty()) return@forEach
        if (!first) {
            item(key = "host-rule:" + runtime.host.id) { HostBlockRule() }
        }
        first = false
        item(key = "host-block:" + runtime.host.id) {
            HostBlockHeader(runtime, shownAgents, shownPanes.map { it.second })
        }
        // One tree per machine: workspace → tab → pane. The two lists used to be drawn one after
        // the other with their own workspace headings, so a machine with agents in `performance_test`
        // and shells in the same workspace printed that name three times — once for the agents and
        // twice more for two tabs of shells — and the reader had no way to tell which of the three
        // headings they were under. A pane is a pane whether or not an agent is drawing in it, so
        // it gets one row in one place, and the row says which of the two it is.
        machineTreeItems(
            runtime = runtime,
            agents = shownAgents,
            panes = shownPanes.map { it.second },
            now = now,
            onOpenAgent = onOpenAgent,
            onOpenPane = onOpenPane,
        )
    }
}

/**
 * One machine's tree, with every pane in exactly one row.
 *
 * The ordering is the host's own: workspaces as `session.snapshot` lists them, tabs and panes as
 * they appear inside the workspace. An agent is looked up by pane id, so a pane that is running
 * one draws the agent's row and a pane that is not draws the shell's — the same row either way.
 */
private fun LazyListScope.machineTreeItems(
    runtime: HostRuntime,
    agents: List<Agent>,
    panes: List<HerdPane>,
    now: State<Long>,
    onOpenAgent: (Agent) -> Unit,
    onOpenPane: ((String, String) -> Unit)?,
) {
    val agentByPane = agents.associateBy { it.paneId }
    val byWorkspace = panes.groupBy { it.workspaceId }
    // Three workspaces on the real host were all named `performance_test`, and each had a tab
    // named `1`. Drawn by name alone the tree showed the same two headings three times and gave
    // the reader no way to tell one subtree from another — the only thing that differed was the
    // panes inside them. A number disambiguates at a glance, and it is the same number the
    // structure page already prints (`W1`), so the two pages name the same workspace the same way.
    byWorkspace.forEach { (workspaceId, workspacePanes) ->
        val workspace = runtime.structure.workspaces.firstOrNull { it.id == workspaceId }
        if (workspace != null) {
            item(key = "ws:" + runtime.host.id + ":" + workspaceId) {
                TreeHeading(
                    stringResource(R.string.inbox_workspace_heading, workspace.number, workspace.label),
                    NeoGlyph.Workspace,
                    top = DsSpace.m,
                )
            }
        }
        val byTab = workspacePanes.groupBy { it.tabId }
        byTab.forEach { (tabId, group) ->
            val tab = runtime.structure.tabs.firstOrNull { it.id == tabId }
            val tabLabel = tab?.label ?: tabId.substringAfterLast(':')
            item(key = "tab:" + runtime.host.id + ":" + tabId) {
                TreeHeading(tabLabel, NeoGlyph.Tab, depth = 1)
            }
            // Names are resolved against the tab's own panes, so a row grows just far enough into
            // its path to stop looking like its neighbour. See PaneNames.
            val paneNames = PaneNames.of(group)
            item(key = "panes:" + runtime.host.id + ":" + tabId) {
                NeoCard(modifier = Modifier.fillMaxWidth(), depth = DsElev.soft) {
                    Column(Modifier.fillMaxWidth()) {
                        group.forEachIndexed { index, pane ->
                            val agent = agentByPane[pane.id]
                            if (agent != null) {
                                AgentRow(agent, now, runtime, hostScoped = true, compact = true) {
                                    onOpenAgent(agent)
                                }
                            } else {
                                PaneRow(
                                    pane = pane,
                                    runtime = runtime,
                                    agent = null,
                                    hostScoped = true,
                                    name = paneNames[pane.id],
                                ) {
                                    if (onOpenPane != null) onOpenPane(runtime.host.id, pane.id)
                                }
                            }
                            if (index != group.lastIndex) NeoDivider(inset = DsSpace.l)
                        }
                    }
                }
            }
        }
    }
}

/**
 * The refresh control. While a refresh runs the slot shows the one sanctioned loading indicator
 * (NeoSpinner: reduced-motion aware) instead of a third bespoke infinite loop; the hit target and
 * the screen-reader announcement stay on the same 48dp button.
 */
@Composable
private fun RefreshAction(refreshing: Boolean, onRefresh: () -> Unit) {
    val colors = ds()
    val syncingLabel = stringResource(R.string.inbox_state_syncing)
    Box(contentAlignment = Alignment.Center) {
        NeoIconButton(
            glyph = NeoGlyph.Refresh,
            onClick = onRefresh,
            enabled = !refreshing,
            // Hide the glyph under the spinner rather than removing the button: same slot, same
            // hit target, same semantics node.
            tint = if (refreshing) Color.Transparent else colors.textSoft,
            contentDescription = stringResource(R.string.inbox_cd_refresh),
            modifier = Modifier.semantics { if (refreshing) stateDescription = syncingLabel },
        )
        if (refreshing) {
            NeoSpinner(size = 20.dp, color = colors.accent)
        }
    }
}

/**
 * Machines that are not reachable: one line each, with the reason and a retry.
 *
 * Their cached agents and panes are deliberately not listed. A row you cannot open, with a status
 * from the last successful poll, is worse than an honest "offline" — and on a fleet with one dead
 * machine it pushed the live work below the fold.
 */
private fun LazyListScope.offlineBlocks(
    hosts: List<HostRuntime>,
    onReconnect: (String) -> Unit,
    onOpenHost: ((String) -> Unit)?,
) {
    hosts.forEach { runtime ->
        item(key = "offline:" + runtime.host.id) {
            OfflineHostRow(runtime, onReconnect, onOpenHost)
        }
    }
}

@Composable
private fun OfflineHostRow(
    runtime: HostRuntime,
    onReconnect: (String) -> Unit,
    onOpenHost: ((String) -> Unit)?,
) {
    val colors = ds()
    val state = runtime.conn
    Row(
        Modifier.fillMaxWidth().padding(vertical = DsSpace.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Default 9dp lamp: one lamp family, one size.
        NeoLamp(color = connStatusColor(state))
        Spacer(Modifier.width(DsSpace.m))
        Column(Modifier.weight(1f)) {
            Text(
                runtime.host.label,
                style = DsTypography.bodyStrong,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                when (state) {
                    is ConnState.Failed -> state.message
                    ConnState.Connecting -> stringResource(R.string.inbox_host_connecting)
                    else -> stringResource(R.string.inbox_host_offline)
                },
                style = DsTypography.caption,
                color = if (state is ConnState.Failed) colors.warn else colors.textSoft,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(DsSpace.s))
        if (onOpenHost != null) {
            NeoIconButton(
                glyph = NeoGlyph.Server,
                onClick = { onOpenHost(runtime.host.id) },
                contentDescription = stringResource(R.string.inbox_cd_open_host, runtime.host.label),
            )
        }
        NeoButton(
            label = stringResource(R.string.inbox_env_retry),
            onClick = { onReconnect(runtime.host.id) },
            tone = NeoButtonTone.Ghost,
            compact = true,
        )
    }
}

/** A structural caption inside a machine block: which half of the block follows. */
/**
 * One heading level for the tree, used by workspaces, tabs and the agent/shell blocks alike.
 *
 * The inbox used to draw three levels as three different things: a workspace was a caption with a
 * 2×2 glyph, a tab was the same caption indented one step with a frame glyph, and the agent block
 * announced itself in uppercase Latin (`AGENT`) between two Chinese headings. Read together they
 * looked like three unrelated kinds of label rather than a path, and the uppercase row in
 * particular read as a section of some other app. One glyph, one weight, one ink for the whole
 * tree; [depth] alone says how far in you are.
 */
@Composable
private fun TreeHeading(
    text: String,
    glyph: NeoGlyph,
    depth: Int = 0,
    top: Dp = DsSpace.s,
) {
    val colors = ds()
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = DsSpace.s + (DsSpace.s * depth), top = top, bottom = DsSpace.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NeoIcon(glyph, modifier = Modifier.size(14.dp), tint = colors.textFaint)
        Spacer(Modifier.width(DsSpace.xs))
        Text(
            text,
            style = DsTypography.caption,
            color = colors.textSoft,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A hairline between two machine blocks: the design-system divider (one ink, one thickness) with
 * block-sized breathing room, not a Material divider in a third colour. The list's own gutter
 * padding provides the side inset, so the rule matches the row content width.
 */
@Composable
private fun HostBlockRule() {
    Spacer(Modifier.height(spacing().block))
    NeoDivider()
    Spacer(Modifier.height(spacing().block))
}



/**
 * The first line of a machine block: which machine, whether it is reachable, and how much is on it.
 * Everything after this line belongs to this machine, which is the point of the whole restructure.
 */
@Composable
private fun HostBlockHeader(runtime: HostRuntime, agents: List<Agent>, panes: List<HerdPane>) {
    val colors = ds()
    val attention = agents.count { isAttention(it) }
    Row(
        Modifier.fillMaxWidth().padding(bottom = DsSpace.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The sanctioned lamp, not a hand-drawn dot: one status vocabulary, and the colour comes
        // from the shared conn mapping instead of a local ok/danger fork.
        NeoLamp(color = connStatusColor(runtime.conn), modifier = Modifier.clearAndSetSemantics { })
        Spacer(Modifier.width(DsSpace.s))
        Text(
            runtime.host.label,
            style = DsTypography.bodyStrong,
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // The name owns the flexible space; the counts never push it into ellipsis.
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(DsSpace.s))
        Text(
            buildList {
                if (agents.isNotEmpty()) {
                    add(pluralStringResource(R.plurals.inbox_group_agents, agents.size, agents.size))
                }
                if (panes.isNotEmpty()) {
                    add(pluralStringResource(R.plurals.inbox_group_panes, panes.size, panes.size))
                }
            }.joinToString(stringResource(R.string.inbox_list_separator)),
            style = DsTypography.micro,
            color = colors.textFaint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (attention > 0) {
            Spacer(Modifier.width(DsSpace.s))
            Text(
                pluralStringResource(R.plurals.inbox_group_waiting, attention, attention),
                style = DsTypography.micro,
                color = colors.warn,
                maxLines = 1,
            )
        }
    }
}

/**
 * The agent queue, emitted into whichever list is hosting it. Machines are the outer block:
 * heading, its cards, then a weak hairline before the next machine.
 */
private fun LazyListScope.agentQueueItems(
    agentGroup: List<Agent>,
    hosts: List<HostRuntime>,
    now: State<Long>,
    showHeader: Boolean,
    showHostHeadings: Boolean,
    onOpenAgent: (Agent) -> Unit,
) {
    if (agentGroup.isEmpty()) return
    if (showHeader) {
        val waitingTotal = agentGroup.count { isAttention(it) }
        item(key = "agents-header") {
            val colors = ds()
            NeoSection(
                title = pluralStringResource(R.plurals.inbox_group_agents, agentGroup.size, agentGroup.size),
                trailing = if (waitingTotal > 0) ({
                    Text(
                        pluralStringResource(R.plurals.inbox_group_waiting, waitingTotal, waitingTotal),
                        style = DsTypography.micro,
                        color = colors.warn,
                    )
                }) else null,
            )
        }
    }
    val byHost = agentGroup.groupBy { it.hostId }
    byHost.entries.forEachIndexed { hostIndex, (hostId, hostAgents) ->
        val hostRuntime = hosts.firstOrNull { it.host.id == hostId }
        if (showHostHeadings) {
            val waitingForHost = hostAgents.count { isAttention(it) }
            item(key = "agents-host:$hostId") {
                val colors = ds()
                NeoSection(
                    title = hostAgents.first().hostLabel,
                    trailing = if (waitingForHost > 0) ({
                        Text(
                            pluralStringResource(R.plurals.inbox_group_waiting, waitingForHost, waitingForHost),
                            style = DsTypography.micro,
                            color = colors.warn,
                        )
                    }) else null,
                )
            }
        }
        val byWorkspace = hostAgents.groupBy { it.workspaceLabel ?: it.repo ?: "" }
        byWorkspace.forEach { (workspaceLabel, workspaceAgents) ->
            if (workspaceLabel.isNotBlank()) {
                item(key = "agents-ws:$hostId:$workspaceLabel") {
                    TreeHeading(workspaceLabel, NeoGlyph.Workspace)
                }
            }
            item(key = "agents-card:$hostId:$workspaceLabel") {
                NeoCard(modifier = Modifier.fillMaxWidth(), depth = DsElev.soft) {
                    Column(Modifier.fillMaxWidth()) {
                        workspaceAgents.forEachIndexed { index, agent ->
                            AgentRow(
                                agent,
                                now,
                                hostRuntime,
                                hostScoped = true,
                                compact = true,
                            ) { onOpenAgent(agent) }
                            if (index != workspaceAgents.lastIndex) NeoDivider(inset = DsSpace.l)
                        }
                    }
                }
            }
        }
        if (hostIndex != byHost.size - 1) {
            item(key = "agents-host-divider:$hostId") {
                NeoDivider(Modifier.padding(vertical = DsSpace.s))
            }
        }
    }
}

/** The pane tree. Machines are the outer block here too: heading, its panes, a weak hairline. */
private fun LazyListScope.paneItems(
    scopedHosts: List<HostRuntime>,
    panes: List<Pair<HostRuntime, HerdPane>>,
    scopedAgents: List<Agent>,
    showHeader: Boolean,
    showHostHeadings: Boolean = true,
    onOpenPane: ((String, String) -> Unit)?,
    onOpenAgent: (Agent) -> Unit,
) {
    if (showHeader) {
        item(key = "panes-header") {
            NeoSection(
                title = pluralStringResource(R.plurals.inbox_group_panes, panes.size, panes.size),
            )
        }
    }
    val perHost = scopedHosts.mapNotNull { runtime ->
        val hostPanes = panes.filter { it.first.host.id == runtime.host.id }.map { it.second }
        if (hostPanes.isEmpty()) null else runtime to hostPanes
    }
    perHost.forEachIndexed { hostIndex, (runtime, hostPanes) ->
        val tabs = runtime.structure.tabs
        if (showHostHeadings) {
            item(key = "host:" + runtime.host.id) {
                val colors = ds()
                NeoSection(
                    title = runtime.host.label + "  ·  " +
                        pluralStringResource(R.plurals.inbox_group_panes, hostPanes.size, hostPanes.size),
                    trailing = {
                        Text(
                            stringResource(
                                if (runtime.conn is ConnState.Connected) R.string.inbox_host_up
                                else R.string.inbox_host_down,
                            ),
                            style = DsTypography.micro,
                            color = if (runtime.conn is ConnState.Connected) colors.ok else colors.danger,
                        )
                    },
                )
            }
        }
        // Group by tab so the path and the tab a pane belongs to are structural facts, not
        // three dots of text squeezed into a caption.
        // Workspace first, then its tabs: repeating "hyper" above every tab made the same
        // level look like three different machines.
        val byWorkspace = hostPanes.groupBy { it.workspaceId }
        byWorkspace.forEach { (workspaceId, workspacePanes) ->
            val workspace = runtime.structure.workspaces.firstOrNull { it.id == workspaceId }
            if (workspace?.label != null) {
                item(key = "ws:" + runtime.host.id + ":" + workspaceId) {
                    TreeHeading(workspace.label, NeoGlyph.Workspace, top = DsSpace.m)
                }
            }
            val groups = workspacePanes.groupBy { it.tabId }
            groups.forEach { (tabId, group) ->
                // Names are resolved against the tab's own panes, so a row grows just far enough
                // into its path to stop looking like its neighbour. See PaneNames.
                val paneNames = PaneNames.of(group)
                val tab = tabs.firstOrNull { it.id == tabId }
                // Same heading as the workspace above; depth alone says it is one level in.
                val tabLabel = tab?.label ?: tabId.substringAfterLast(':')
                item(key = "tab:" + runtime.host.id + ":" + tabId) {
                    TreeHeading(tabLabel, NeoGlyph.Tab, depth = 1)
                }
                item(key = "panes:" + runtime.host.id + ":" + tabId) {
                    NeoCard(modifier = Modifier.fillMaxWidth(), depth = DsElev.soft) {
                        Column(Modifier.fillMaxWidth()) {
                            group.forEachIndexed { index, pane ->
                                PaneRow(
                                    pane = pane,
                                    runtime = runtime,
                                    agent = scopedAgents.firstOrNull { it.hostId == runtime.host.id && it.paneId == pane.id },
                                    hostScoped = true,
                                    name = paneNames[pane.id],
                                ) {
                                    if (onOpenPane != null) onOpenPane(runtime.host.id, pane.id)
                                    else runtimeHostAgent(scopedAgents, pane, runtime)
                                        ?.let { onOpenAgent(it) }
                                }
                                if (index != group.lastIndex) NeoDivider(inset = DsSpace.l)
                            }
                        }
                    }
                }
            }
        }
        if (hostIndex != perHost.lastIndex) {
            item(key = "host-divider:" + runtime.host.id) {
                NeoDivider(Modifier.padding(vertical = DsSpace.s))
            }
        }
    }
}

/** Wide-screen queue column with nothing in it: one line, not a full empty-state card. */
@Composable
private fun QueueEmptyLine() {
    val colors = ds()
    Text(
        stringResource(R.string.inbox_queue_empty),
        style = DsTypography.body,
        color = colors.textSoft,
        modifier = Modifier.fillMaxWidth().padding(horizontal = DsSpace.s, vertical = DsSpace.l),
    )
}

@Composable
private fun ConnectingNotice(hosts: List<HostRuntime>) {
    val colors = ds()
    NeoWell(
        modifier = Modifier.fillMaxWidth().padding(top = DsSpace.m),
        corner = DsRadius.control,
        depth = DsElev.inset,
    ) {
        Row(
            Modifier.padding(horizontal = DsSpace.l, vertical = DsSpace.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NeoSkeleton(Modifier.width(DsSpace.l), height = DsSpace.l, corner = DsSpace.s)
            Spacer(Modifier.width(DsSpace.m))
            Text(
                stringResource(
                    R.string.inbox_connecting_hosts,
                    hosts.joinToString(stringResource(R.string.inbox_list_separator)) { it.host.label },
                ),
                style = DsTypography.body,
                color = colors.textSoft,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AgentsEmptyCard(
    hostScope: String?,
    onNewTask: (() -> Unit)?,
    onShowAllHosts: () -> Unit,
    onRefresh: () -> Unit,
) {
    // One way out of an empty state. Offering "start a task", "check this machine's sessions" and
    // "check again" at once made the reader choose between three doors that all lead to the same
    // room; the per-machine door already exists on the machine's own block and on 机器.
    NeoEmptyState(
        icon = NeoGlyph.Tray,
        title = stringResource(
            if (hostScope == null) R.string.inbox_empty_none_title else R.string.inbox_empty_host_title,
        ),
        body = stringResource(
            if (hostScope == null) R.string.inbox_empty_none_body else R.string.inbox_empty_host_body,
        ),
    ) {
        when {
            hostScope != null -> NeoButton(
                label = stringResource(R.string.inbox_show_all_hosts),
                onClick = onShowAllHosts,
                tone = NeoButtonTone.Ghost,
                compact = true,
            )
            onNewTask != null -> NeoButton(
                label = stringResource(R.string.inbox_start_new_task),
                onClick = onNewTask,
                tone = NeoButtonTone.Primary,
                icon = NeoGlyph.Plus,
            )
            else -> NeoButton(
                label = stringResource(R.string.inbox_recheck_agents),
                onClick = onRefresh,
                tone = NeoButtonTone.Ghost,
                icon = NeoGlyph.Refresh,
                compact = true,
            )
        }
    }
}

@Composable
private fun SetupCard(onAddHost: () -> Unit) {
    val colors = ds()
    val clipboard = LocalClipboardManager.current
    NeoEmptyState(
        icon = NeoGlyph.Server,
        title = stringResource(R.string.inbox_setup_title),
        body = stringResource(R.string.inbox_setup_body),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(DsSpace.s)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(DsSpace.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NeoButton(
                    label = stringResource(R.string.inbox_add_host),
                    onClick = onAddHost,
                    tone = NeoButtonTone.Primary,
                    icon = NeoGlyph.Plus,
                    compact = true,
                )
                NeoButton(
                    label = stringResource(R.string.inbox_copy_check_command),
                    onClick = { clipboard.setText(AnnotatedString("herdr remote-api-bridge --check")) },
                    tone = NeoButtonTone.Quiet,
                    icon = NeoGlyph.Copy,
                    compact = true,
                )
            }
            Text(
                stringResource(R.string.inbox_check_command_hint),
                style = DsTypography.caption,
                color = colors.textSoft,
            )
        }
    }
}

@Composable
private fun NoMatchCard(query: String, hostScope: String?, onClearQuery: () -> Unit) {
    NeoEmptyState(
        icon = NeoGlyph.Search,
        title = stringResource(R.string.inbox_no_match_title),
        body = stringResource(
            when {
                query.isNotBlank() -> R.string.inbox_no_match_search_body
                hostScope != null -> R.string.inbox_no_match_host_body
                else -> R.string.inbox_no_match_none_body
            },
        ),
    ) {
        if (query.isNotBlank()) {
            NeoButton(
                label = stringResource(R.string.inbox_clear_search),
                onClick = onClearQuery,
                tone = NeoButtonTone.Ghost,
                compact = true,
            )
        }
    }
}

@Composable
private fun PanesEmptyCard(query: String, onRefresh: () -> Unit) {
    NeoEmptyState(
        icon = NeoGlyph.Pane,
        title = stringResource(R.string.inbox_panes_empty_title),
        body = stringResource(
            if (query.isNotBlank()) R.string.inbox_no_match_search_body
            else R.string.inbox_panes_empty_body,
        ),
    ) {
        NeoButton(
            label = stringResource(R.string.inbox_recheck_agents),
            onClick = onRefresh,
            tone = NeoButtonTone.Ghost,
            icon = NeoGlyph.Refresh,
            compact = true,
        )
    }
}

@Composable
private fun BrandMark(mark: Dp = 38.dp) {
    val colors = ds()
    Canvas(
        Modifier
            .size(mark)
            .clip(RoundedCornerShape(DsRadius.key))
            .background(colors.well),
    ) {
        val u = size.width / 108f
        val ink = Brush.verticalGradient(
            listOf(colors.text, colors.textSoft),
            startY = 39f * u, endY = 75f * u,
        )
        drawRoundRect(ink, Offset(31f * u, 39f * u), Size(46f * u, 36f * u), CornerRadius(14f * u))
        drawRoundRect(colors.baseRaised, Offset(50f * u, 31f * u), Size(8f * u, 9f * u), CornerRadius(2f * u))
        drawCircle(colors.warn, radius = 4.7f * u, center = Offset(54f * u, 26f * u))
        drawRoundRect(colors.well, Offset(37f * u, 51f * u), Size(34f * u, 13f * u), CornerRadius(6.5f * u))
        drawCircle(colors.baseRaised, radius = 3.5f * u, center = Offset(44f * u, 57.5f * u))
        drawCircle(colors.accent, radius = 3.5f * u, center = Offset(61f * u, 57.5f * u))
    }
}


@Composable
private fun HostStrip(
    hosts: List<HostRuntime>,
    agents: List<Agent>,
    selectedHostId: String?,
    onSelectHost: (String?) -> Unit,
) {
    val colors = ds()
    LazyRow(
        // Top and bottom gaps are the page's block rhythm: the lane is a block between the title
        // and the queue, and when it sat flush against the queue's first card the two read as one
        // surface with a stray arc across it.
        Modifier.fillMaxWidth().padding(top = DsSpace.xs, bottom = spacing().block),
        // A chip row scrolls edge to edge on purpose: the gutter lives in the content padding so a
        // half-scrolled chip can slide out under the screen edge instead of stopping at a margin.
        contentPadding = PaddingValues(horizontal = spacing().gutter),
        horizontalArrangement = Arrangement.spacedBy(DsSpace.s),
    ) {
        item(key = "all-hosts") {
            HostFilterChip(
                label = stringResource(R.string.inbox_host_all),
                selected = selectedHostId == null,
                count = agents.size,
                status = null,
                dot = colors.textFaint,
            ) { onSelectHost(null) }
        }
        items(hosts, key = { it.host.id }) { host ->
            val hostAgents = agents.filter { it.hostId == host.host.id }
            val connected = host.conn is ConnState.Connected
            // Cached agents describe the last successful snapshot. They are useful once the host
            // reconnects, but must not override an offline/connecting connection state.
            val count = if (connected) hostAgents.size else 0
            // Same attention set the queue sorts by (WAITING + UNKNOWN + REVIEW): a badge that
            // counted WAITING only looked calm while the list below sorted unseen work to the top.
            val waiting = if (connected) hostAgents.count { isAttention(it) } else 0
            val status = when {
                waiting > 0 -> pluralStringResource(R.plurals.inbox_host_waiting, waiting, waiting)
                host.conn is ConnState.Connected -> stringResource(R.string.inbox_host_online)
                host.conn is ConnState.Connecting -> stringResource(R.string.inbox_host_connecting)
                host.conn is ConnState.Failed && host.conn.kind != FailureKind.BRIDGE ->
                    stringResource(R.string.inbox_host_offline)
                else -> stringResource(R.string.inbox_host_disconnected)
            }
            val dot = if (waiting > 0) agentStatusColor(AgentStatus.WAITING) else connStatusColor(host.conn)
            HostFilterChip(
                label = host.host.label,
                selected = selectedHostId == host.host.id,
                count = count,
                status = status,
                dot = dot,
            ) { onSelectHost(if (selectedHostId == host.host.id) null else host.host.id) }
        }
    }
}

@Composable
private fun HostFilterChip(
    label: String,
    selected: Boolean,
    count: Int,
    status: String?,
    dot: Color,
    onClick: () -> Unit,
) {
    // `127.0.0.1 · 4 · 3 waiting` said the same thing twice and ran off the right edge of the
    // strip before the second host could be seen: one fact per chip, the status when there is one.
    val text = if (status != null) "$label · $status" else "$label · $count"
    NeoChip(
        label = text,
        selected = selected,
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp),
        dot = dot,
    )
}


/** One row per pane: the whole fleet, agent or not, in the same shape as an agent row. */
@Composable
private fun PaneRow(
    pane: HerdPane,
    runtime: HostRuntime,
    agent: Agent?,
    hostScoped: Boolean,
    name: String? = null,
    onClick: () -> Unit,
) {
    val colors = ds()
    // A shell pane has no agent status to report; calling it "unknown" reads as a fault.
    val isShell = agent == null && pane.agentKind.isNullOrBlank()
    val statusLabel = if (isShell) {
        stringResource(R.string.inbox_pane_shell)
    } else {
        stringResource((agent?.status ?: pane.status).labelRes)
    }
    val lamp = when {
        agent != null -> agentStatusColor(agent.status)
        isShell -> connStatusColor(runtime.conn)
        else -> agentStatusColor(pane.status)
    }
    // Terminal titles for a shell are the whole "user@host" string; the directory is the useful name.
    // `name` is the caller's sibling-aware name when it resolved one, which may reach further into
    // the path than the last segment to avoid reading like its neighbour.
    val displayName = if (isShell) {
        name ?: pane.cwd?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: pane.title
    } else {
        pane.title
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { stateDescription = statusLabel }
            .padding(horizontal = DsSpace.l, vertical = spacing().row),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            NeoLamp(color = lamp, pulse = agent?.status == AgentStatus.WORKING)
            Spacer(Modifier.width(DsSpace.m))
            val rowTitle = displayName.ifBlank { pane.id }
            // The short id is here to tell this row from its siblings. When the name fell all the
            // way back to the id — the two panes share a directory, so nothing else distinguishes
            // them — printing `p1` beside `w4:p1` says the same thing twice in one row.
            val shortId = pane.id.substringAfterLast(':')
            val showShortId = rowTitle != shortId && rowTitle != pane.id
            Text(
                rowTitle,
                style = DsTypography.bodyStrong,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (showShortId) {
                Text(
                    shortId,
                    style = DsTypography.mono,
                    color = colors.textFaint,
                    maxLines = 1,
                    modifier = Modifier.padding(start = DsSpace.s),
                )
            }
            Spacer(Modifier.width(DsSpace.s))
            Text(statusLabel, style = DsTypography.caption, color = colors.textSoft, maxLines = 1)
            // The destination is part of the row: an agent pane opens a conversation, a shell pane
            // opens a terminal. Saying so beats making the user tap to find out.
            // A real spacer, not padding inside the icon box (which shrank the glyph to 11dp).
            Spacer(Modifier.width(DsSpace.xs))
            NeoIcon(
                if (agent != null || !pane.agentKind.isNullOrBlank()) NeoGlyph.Agent else NeoGlyph.Terminal,
                modifier = Modifier.size(14.dp),
                tint = colors.textFaint,
            )
        }
        // The workspace and tab are the group heading above this card, so the row itself carries
        // only what is unique inside that tab: the pane id (next to the name) and the directory.
        val cwd = agent?.cwd?.takeIf { it.isNotBlank() } ?: pane.cwd?.takeIf { it.isNotBlank() }
        if (cwd != null) {
            Text(
                cwd.replace(Regex("^/home/[^/]+"), "~"),
                style = DsTypography.micro,
                color = colors.textFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = DsSpace.l + DsSpace.s, top = DsSpace.xxs),
            )
        } else if (!hostScoped) {
            Text(
                runtime.host.label,
                style = DsTypography.micro,
                color = colors.textFaint,
                maxLines = 1,
                modifier = Modifier.padding(start = DsSpace.l + DsSpace.s, top = DsSpace.xxs),
            )
        }
    }
}

private fun runtimeHostAgent(agents: List<Agent>, pane: HerdPane, runtime: HostRuntime): Agent? =
    agents.firstOrNull { it.paneId == pane.id && it.hostId == runtime.host.id }

@Composable
private fun AgentRow(
    agent: Agent,
    now: State<Long>,
    runtime: HostRuntime?,
    hostScoped: Boolean,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    // Read here, not in the list builder: only visible rows recompose on each tick.
    val nowMillis = now.value
    val colors = ds()
    val statusDescription = stringResource(agent.status.labelRes)
    val lamp = agentStatusColor(agent.status)
    // Triage preview: only a waiting/unknown agent's question is shown, and only when the poll
    // actually parsed one. Rows without a preview render exactly as before.
    val preview = agent.previewQuestion?.takeIf {
        it.isNotBlank() && (agent.status == AgentStatus.WAITING || agent.status == AgentStatus.UNKNOWN)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { stateDescription = statusDescription }
            // One 8dp step for compact rows; 8+2 was an off-scale in-between.
            .padding(horizontal = DsSpace.l, vertical = if (compact) DsSpace.s else spacing().row),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            NeoLamp(color = lamp, pulse = agent.status == AgentStatus.WORKING)
            Spacer(Modifier.width(DsSpace.m))
            Text(
                agent.name,
                style = DsTypography.bodyStrong,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (compact) {
                // Tab and pane, not the workspace: the group heading above already names the
                // project, and "main · p1" is what tells two same-named agents apart.
                // Pane only: every row in this section already sits under the same project
                // heading, so repeating "Development" on each line was four copies of one fact
                // and the width it took is width the agent's name did not get.
                Text(
                    agent.paneId.substringAfterLast(':'),
                    style = DsTypography.caption,
                    color = colors.textSoft,
                    maxLines = 1,
                    modifier = Modifier.padding(start = DsSpace.s),
                )
            }
            Spacer(Modifier.width(DsSpace.s))
            Text(
                // A bare "10 天" next to a green dot could be an age of anything; the word says
                // the agent has been waiting that long.
                if (agent.status == AgentStatus.WAITING) {
                    stringResource(R.string.inbox_waiting_for, formatElapsed(agent.sinceMillis, nowMillis))
                } else {
                    statusDescription
                },
                style = DsTypography.caption,
                color = colors.textSoft,
                maxLines = 1,
            )
        }
        // The question gets its own line. Squeezed onto the name's line it ellipsised to "Do you …"
        // while the name lost its tail too, so the row answered neither who nor what. Only waiting
        // agents pay the extra line, which is exactly where reading the question saves an open.
        if (preview != null) {
            Text(
                preview,
                style = DsTypography.caption,
                color = colors.textSoft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = DsSpace.l + DsSpace.s, top = DsSpace.xxs),
            )
        }
        // Compact rows (the agent section) put the location on the name's own line: five agents
        // then fit above the fold instead of pushing the pane list off the screen.
        if (!compact) {
            val location = listOfNotNull(
                agent.paneId.substringAfterLast(':').takeIf { it.isNotBlank() },
                agent.workspaceLabel ?: agent.repo,
                if (hostScoped) null else agent.hostLabel,
            ).distinct().joinToString("  ·  ")
            Text(
                location,
                style = DsTypography.caption,
                color = colors.textSoft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = DsSpace.l + DsSpace.s, top = DsSpace.xxs),
            )
        }
        val lastSync = runtime?.lastSyncAt
        val stale = runtime?.conn !is ConnState.Connected || lastSync == null || nowMillis - lastSync > 15_000
        if (stale) {
            Text(
                if (runtime?.conn is ConnState.Connected)
                    stringResource(R.string.inbox_stale_snapshot, formatAgo(lastSync, nowMillis))
                else stringResource(R.string.inbox_offline_snapshot, formatAgo(lastSync, nowMillis)),
                style = DsTypography.micro,
                color = colors.textFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = DsSpace.l + DsSpace.s, top = DsSpace.xxs),
            )
        }
    }
}
