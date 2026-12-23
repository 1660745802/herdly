package dev.herdwatch.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.herdwatch.R
import dev.herdwatch.domain.AgentSpec
import dev.herdwatch.domain.PaneNames
import dev.herdwatch.model.Agent
import dev.herdwatch.model.AgentStatus
import dev.herdwatch.model.ConnState
import dev.herdwatch.model.HerdPane
import dev.herdwatch.model.HerdStructure
import dev.herdwatch.model.HerdTab
import dev.herdwatch.model.HerdWorkspace
import dev.herdwatch.model.HostRuntime
import dev.herdwatch.ui.design.DsElev
import dev.herdwatch.ui.design.DsMotion
import dev.herdwatch.ui.design.DsRadius
import dev.herdwatch.ui.design.DsSpace
import dev.herdwatch.ui.design.DsTypography
import dev.herdwatch.ui.design.NeoButton
import dev.herdwatch.ui.design.NeoButtonTone
import dev.herdwatch.ui.design.NeoCard
import dev.herdwatch.ui.design.NeoWell
import dev.herdwatch.ui.design.NeoEmptyState
import dev.herdwatch.ui.design.NeoChip
import dev.herdwatch.ui.design.NeoDialog
import dev.herdwatch.ui.design.NeoField
import dev.herdwatch.ui.design.NeoGlyph
import dev.herdwatch.ui.design.NeoIcon
import dev.herdwatch.ui.design.NeoIconButton
import dev.herdwatch.ui.design.NeoLamp
import dev.herdwatch.ui.design.NeoMenu
import dev.herdwatch.ui.design.NeoMenuDivider
import dev.herdwatch.ui.design.NeoMenuItem
import dev.herdwatch.ui.design.NeoPageHeader
import dev.herdwatch.ui.design.NeoSheet
import dev.herdwatch.ui.design.NeoToggle
import dev.herdwatch.ui.design.ds
import dev.herdwatch.ui.theme.statusPalette
import dev.herdwatch.ui.theme.statusColor
import dev.herdwatch.ui.theme.connStatusColor
import dev.herdwatch.ui.design.spacing
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.delay

/**
 * Workspace > tab > pane tree.
 *
 * One card per workspace; tabs and panes nest behind a hairline rail instead of repeating the
 * words "tab"/"pane" on every row. Workspaces default to collapsed except the focused one, so a
 * 3-workspace / 7-tab / 11-pane host fits on one phone screen. Each level has exactly one
 * overflow menu; destructive entries go through a NeoDialog that names the target and counts
 * what will end.
 *
 * [onOpenAgent] is optional: App.kt wires it, so agent panes get a trailing chevron and tapping
 * opens the agent instead. A caller that leaves it out renders the "Open agent" menu entry
 * disabled with a reason.
 *
 * Tapping a shell row calls [onOpenPane] — navigation only, never a remote mutation (App.kt wires
 * it to the pane detail page, same destination as the inbox). Focusing a pane stays an explicit
 * overflow-menu entry so the remote "focus" mutation is always a deliberate act.
 */
@Composable
fun StructureScreen(
    runtime: HostRuntime,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onCreateWorkspace: () -> Unit,
    onCreateTab: (String) -> Unit,
    onSplit: (String, String) -> Unit,
    onClosePane: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onCloseWorkspace: (String) -> Unit,
    onFocusPane: (String) -> Unit,
    onFocusTab: (String) -> Unit,
    onFocusWorkspace: (String) -> Unit,
    onStartAgent: (String?) -> Unit,
    /**
     * Starts an agent in a container this page creates first.
     *
     * A host with no idle shell has nothing for [onStartAgent] to target, and the page used to say
     * "create a tab first" without offering to. Null workspace means a fresh workspace.
     */
    onCreateTabStart: (workspaceId: String?) -> Unit = {},
    onRenameWorkspace: (String, String) -> Unit,
    onRenameTab: (String, String) -> Unit,
    onRenamePane: (String, String) -> Unit,
    currentAgents: List<Agent>? = null,
    /** The CLIs this host reports it can run; empty means it has not answered yet. */
    integrations: List<AgentSpec> = emptyList(),
    onOpenAgent: ((Agent) -> Unit)? = null,
    onOpenPane: (hostId: String, paneId: String) -> Unit = { _, _ -> },
    // This machine's own SSH shell, if the process is holding one. It is a different process from
    // every Herdr pane in the tree below, and the page is where people look for both.
    session: TerminalUiState? = null,
    onOpenSession: () -> Unit = {},
    onEndSession: () -> Unit = {},
) {
    val structure = runtime.structure
    val colors = ds()
    var pendingClose by rememberSaveable(stateSaver = CloseTargetSaver) { mutableStateOf<CloseTarget?>(null) }
    var renaming by remember { mutableStateOf<RenameTarget?>(null) }
    val availablePaneIds = structure.panes.filter { it.isAvailableShell(runtime, currentAgents) }.map { it.id }.toSet()
    val occupancyAvailable = currentAgents != null
    fun targetPath(paneId: String? = null, tabId: String? = null, workspaceId: String? = null): String {
        val pane = structure.panes.firstOrNull { it.id == paneId }
        val tab = structure.tabs.firstOrNull { it.id == (tabId ?: pane?.tabId) }
        val workspace = structure.workspaces.firstOrNull { it.id == (workspaceId ?: tab?.workspaceId ?: pane?.workspaceId) }
        return listOfNotNull(runtime.host.label, workspace?.label, tab?.label, pane?.let { "${it.title.ifBlank { it.id }} (${it.id})" }, pane?.cwd ?: workspace?.worktreePath).joinToString("\n")
    }
    // Cards resolve the consequence sentence (counts, agent name) during composition where
    // string resources are available, then hand it up with the target id. The path is not part of
    // it: the dialog derives that from the live tree, so a stale path can never be shown.
    val requestClose: (String, String, String) -> Unit = { type, id, detail ->
        pendingClose = CloseTarget(type = type, id = id, detail = detail)
    }
    fun targetExists(type: String, id: String): Boolean = when (type) {
        "workspace" -> structure.workspaces.any { it.id == id }
        "tab" -> structure.tabs.any { it.id == id }
        else -> structure.panes.any { it.id == id }
    }
    val requestRename: (String, String, String) -> Unit = { type, id, label ->
        renaming = RenameTarget(type, id, label)
    }
    // Close/split confirmations are accepted before the snapshot round trip lands. Each affected
    // row carries a quiet "syncing" marker until the tree actually changes (or a bounded timeout
    // passes), so a slow link reads as "working", not "failed" — and cannot be re-fired.
    var pendingEdits by remember { mutableStateOf<Map<String, StructurePendingEdit>>(emptyMap()) }
    // Fingerprint of the target's neighbourhood: "" once the target is gone, the sorted sibling
    // ids otherwise. A close clears the marker when the row disappears; a split clears it when a
    // new sibling pane appears in the same tab.
    fun pendingSignature(type: String, id: String): String = when (type) {
        "workspace" -> if (structure.workspaces.none { it.id == id }) "" else
            "w:" + structure.tabs.filter { it.workspaceId == id }.map { it.id }.sorted().joinToString(",")
        "tab" -> if (structure.tabs.none { it.id == id }) "" else
            "t:" + structure.panes.filter { it.tabId == id }.map { it.id }.sorted().joinToString(",")
        else -> structure.panes.firstOrNull { it.id == id }?.let { pane ->
            "p:" + structure.panes.filter { it.tabId == pane.tabId }.map { it.id }.sorted().joinToString(",")
        } ?: ""
    }
    val markPending: (String, String) -> Unit = { type, id ->
        pendingEdits = pendingEdits + (id to StructurePendingEdit(type, pendingSignature(type, id), System.currentTimeMillis()))
    }
    LaunchedEffect(pendingEdits, structure) {
        while (pendingEdits.isNotEmpty()) {
            val signatures = pendingEdits.entries.associate { (id, edit) -> id to pendingSignature(edit.type, id) }
            val pruned = pruneStructurePending(pendingEdits, signatures, System.currentTimeMillis())
            if (pruned.size != pendingEdits.size) pendingEdits = pruned
            if (pruned.isEmpty()) break
            delay(500)
        }
    }
    val splitWithPending: (String, String) -> Unit = { paneId, direction ->
        markPending("pane", paneId)
        onSplit(paneId, direction)
    }
    Column(Modifier.fillMaxSize()) {
        NeoPageHeader(
            title = runtime.host.label,
            subtitle = stringResource(R.string.structure_header_breadcrumb),
            onBack = onBack,
            actions = {
                NeoIconButton(
                    glyph = NeoGlyph.Refresh,
                    onClick = onRefresh,
                    contentDescription = stringResource(R.string.common_refresh),
                    enabled = !runtime.conn.isConnecting(),
                )
            },
        )

        if (runtime.conn is ConnState.Failed) {
            Row(
                // Same horizontal inset as every other page-level element, not an ad-hoc 16 token.
                Modifier.fillMaxWidth().padding(horizontal = spacing().gutter, vertical = DsSpace.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    runtime.conn.message,
                    style = DsTypography.caption,
                    color = colors.danger,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                NeoButton(
                    label = stringResource(R.string.common_reconnect),
                    onClick = onRefresh,
                    tone = NeoButtonTone.Quiet,
                    compact = true,
                )
            }
        }

        LazyColumn(
            Modifier.weight(1f),
            // The first card's raised top rim needs room; otherwise the header/tab above clips it.
            contentPadding = PaddingValues(
                start = spacing().gutter, top = DsSpace.m, end = spacing().gutter, bottom = DsSpace.xxl,
            ),
            verticalArrangement = Arrangement.spacedBy(spacing().block),
        ) {
            item {
                SummaryCard(
                    runtime = runtime,
                    availableShellCount = availablePaneIds.size,
                    occupancyAvailable = occupancyAvailable,
                    onCreateWorkspace = onCreateWorkspace,
                    onStartAgent = onStartAgent,
                    onCreateTabAndStart = { onCreateTabStart(null) },
                )
            }
            item(key = "shell-session") {
                SessionPanel(
                    session = session,
                    onOpen = onOpenSession,
                    onEnd = onEndSession,
                )
            }
            if (structure.workspaces.isEmpty()) {
                item {
                    if (runtime.conn is ConnState.Connecting || runtime.conn is ConnState.Idle) {
                        // Loading reads as a state with a next step, not a spinner in a list.
                        NeoEmptyState(
                            icon = NeoGlyph.Server,
                            title = stringResource(R.string.structure_loading_title),
                            body = stringResource(R.string.structure_loading_body),
                        )
                    } else {
                        NeoEmptyState(
                            icon = NeoGlyph.Tray,
                            title = stringResource(R.string.structure_empty_title),
                            body = stringResource(R.string.structure_empty_body),
                        ) {
                            NeoButton(
                                label = stringResource(R.string.structure_new_workspace),
                                onClick = onCreateWorkspace,
                                tone = NeoButtonTone.Primary,
                                icon = NeoGlyph.Plus,
                                enabled = runtime.conn is ConnState.Connected,
                            )
                        }
                    }
                }
            }
            items(structure.workspaces, key = { it.id }) { workspace ->
                WorkspaceCard(
                    workspace = workspace,
                    modifier = animateItemMotion(),
                    structure = structure,
                    hostId = runtime.host.id,
                    currentAgents = currentAgents,
                    occupancyAvailable = occupancyAvailable,
                    availablePaneIds = availablePaneIds,
                    // Focused workspace opens by default; if Herdr reports no focus at all,
                    // open the first one so the page never loads as a wall of collapsed cards.
                    defaultExpanded = workspace.focused ||
                        (structure.workspaces.none { it.focused } && workspace == structure.workspaces.first()),
                    onFocusWorkspace = { onFocusWorkspace(workspace.id) },
                    onCreateTab = { onCreateTab(workspace.id) },
                    onFocusTab = onFocusTab,
                    onFocusPane = onFocusPane,
                    onSplit = splitWithPending,
                    onStartAgent = onStartAgent,
                    onOpenAgent = onOpenAgent,
                    onOpenPane = { paneId -> onOpenPane(runtime.host.id, paneId) },
                    pendingIds = pendingEdits.keys,
                    onRequestClose = requestClose,
                    onRequestRename = requestRename,
                )
            }
        }
    }

    renaming?.let { target ->
        var value by remember(target.id) { mutableStateOf(target.label) }
        NeoDialog(
            onDismissRequest = { renaming = null },
            title = stringResource(R.string.structure_rename_title, typeName(target.type)),
            confirmLabel = stringResource(R.string.common_save),
            onConfirm = {
                val name = value.trim()
                when (target.type) {
                    "workspace" -> onRenameWorkspace(target.id, name)
                    "tab" -> onRenameTab(target.id, name)
                    else -> onRenamePane(target.id, name)
                }
                renaming = null
            },
            dismissLabel = stringResource(R.string.common_cancel),
            confirmEnabled = value.isNotBlank(),
        ) {
            NeoField(
                value = value,
                onValueChange = { value = it.take(40) },
                label = stringResource(R.string.structure_new_name),
            )
        }
    }

    pendingClose?.let { target ->
        // The tree can change under a dialog that outlived rotation. A close for an id that is no
        // longer in the tree would act on something the person can no longer see, so drop it.
        if (!targetExists(target.type, target.id)) {
            LaunchedEffect(target) { pendingClose = null }
        } else {
            NeoDialog(
                onDismissRequest = { pendingClose = null },
                title = stringResource(R.string.structure_close_title, typeName(target.type)),
                subtitle = stringResource(
                    R.string.structure_close_message,
                    targetPath(
                        paneId = target.id.takeIf { target.type == "pane" },
                        tabId = target.id.takeIf { target.type == "tab" },
                        workspaceId = target.id.takeIf { target.type == "workspace" },
                    ),
                    target.detail,
                ),
                confirmLabel = stringResource(R.string.common_close),
                onConfirm = {
                    // Re-checked here too: the composition that drew the dialog may be a poll old.
                    if (targetExists(target.type, target.id) && target.id !in pendingEdits) {
                        markPending(target.type, target.id)
                        when (target.type) {
                            "workspace" -> onCloseWorkspace(target.id)
                            "tab" -> onCloseTab(target.id)
                            else -> onClosePane(target.id)
                        }
                    }
                    pendingClose = null
                },
                dismissLabel = stringResource(R.string.common_cancel),
                destructive = true,
                // Non-repeating: a close already awaiting its snapshot cannot be confirmed again.
                confirmEnabled = target.id !in pendingEdits,
            )
        }
    }
}

private data class CloseTarget(val type: String, val id: String, val detail: String)

// Saved as the target's identity plus the already-resolved consequence, so an open dialog survives
// rotation without saving the tree. The path is re-derived and existence re-checked on every draw.
private val CloseTargetSaver: Saver<CloseTarget?, Any> = listSaver(
    save = { target -> target?.let { listOf(it.type, it.id, it.detail) }.orEmpty() },
    restore = { saved -> if (saved.size == 3) CloseTarget(saved[0], saved[1], saved[2]) else null },
)

private data class RenameTarget(val type: String, val id: String, val label: String)

/**
 * A structure edit (close/split) that was accepted locally and is awaiting its snapshot receipt.
 * [signature] fingerprints the target's neighbourhood at confirm time; the marker clears when the
 * live signature differs (row gone, sibling added) or after [STRUCTURE_PENDING_TIMEOUT_MILLIS].
 */
internal data class StructurePendingEdit(val type: String, val signature: String, val startedAtMillis: Long)

/** Bounded wait: a marker never outlives this even if the snapshot never confirms the change. */
internal const val STRUCTURE_PENDING_TIMEOUT_MILLIS = 20_000L

/**
 * Keeps only entries whose neighbourhood is still unchanged and whose timeout has not elapsed.
 * An id missing from [currentSignatures] counts as changed (the row is gone — receipt received).
 */
internal fun pruneStructurePending(
    pending: Map<String, StructurePendingEdit>,
    currentSignatures: Map<String, String>,
    nowMillis: Long,
    timeoutMillis: Long = STRUCTURE_PENDING_TIMEOUT_MILLIS,
): Map<String, StructurePendingEdit> = pending.filter { (id, edit) ->
    currentSignatures[id] == edit.signature && nowMillis - edit.startedAtMillis < timeoutMillis
}

@Composable
private fun typeName(type: String): String = when (type) {
    "workspace" -> stringResource(R.string.structure_type_workspace)
    "tab" -> stringResource(R.string.structure_type_tab)
    else -> stringResource(R.string.structure_type_pane)
}

private fun ConnState.isConnecting() = this == ConnState.Connecting

// UNKNOWN is not evidence of an empty shell. Missing current-agent data is also unsafe.
private fun HerdPane.isAvailableShell(host: HostRuntime, currentAgents: List<Agent>?): Boolean =
    host.conn is ConnState.Connected && host.lastSyncAt != null &&
        System.currentTimeMillis() - host.lastSyncAt <= 15_000 &&
        currentAgents != null && currentAgents.none { it.hostId == host.host.id && it.paneId == id } &&
        agentKind == null && status == AgentStatus.IDLE && sessionKind == null && sessionValue == null && restoreError == null

/** Agent count prefers live occupancy data; falls back to the pane's reported kind. */
private fun countAgents(panes: List<HerdPane>, hostId: String, currentAgents: List<Agent>?): Int =
    if (currentAgents != null) {
        panes.count { pane -> currentAgents.any { it.hostId == hostId && it.paneId == pane.id } }
    } else {
        panes.count { it.agentKind != null }
    }

/** Caption-sized mono: ids and paths must never drop below the caption token. */
private val captionMono
    @Composable get() = DsTypography.mono.copy(
        fontSize = DsTypography.caption.fontSize,
        lineHeight = DsTypography.caption.lineHeight,
    )

/**
 * The hairline rail that carries the tree: one 1dp line in the divider ink, indented per level.
 * Must live inside a Row with IntrinsicSize.Min height so fillMaxHeight measures against content.
 */
@Composable
private fun TreeRail() {
    val colors = ds()
    Box(
        Modifier
            .width(1.dp)
            .fillMaxHeight()
            .padding(vertical = DsSpace.xs)
            .background(colors.shadowDark.copy(alpha = if (colors.isDark) 0.35f else 0.18f)),
    )
}

@Composable
private fun SummaryCard(
    runtime: HostRuntime,
    availableShellCount: Int,
    occupancyAvailable: Boolean,
    onCreateWorkspace: () -> Unit,
    onStartAgent: (String?) -> Unit,
    /** Starts an agent in a pane this app creates first, for hosts with no idle shell to lend. */
    onCreateTabAndStart: () -> Unit,
) {
    val s = runtime.structure
    val colors = ds()
    NeoCard(modifier = Modifier.fillMaxWidth(), depth = DsElev.rest) {
        Column(Modifier.padding(DsSpace.l)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // One lamp family: the flat 8dp dot was a second status vocabulary with an
                // off-table 220ms tween. NeoLamp is the sanctioned bead (no pulse: only the
                // WORKING lamp may loop).
                NeoLamp(color = connStatusColor(runtime.conn), modifier = Modifier.clearAndSetSemantics { })
                Spacer(Modifier.width(DsSpace.s))
                Text(
                    stringResource(
                        R.string.structure_summary_line,
                        pluralStringResource(R.plurals.structure_workspace_count, s.workspaces.size, s.workspaces.size),
                        pluralStringResource(R.plurals.structure_tab_count, s.tabs.size, s.tabs.size),
                        pluralStringResource(R.plurals.structure_pane_count, s.panes.size, s.panes.size),
                    ),
                    // Body size, not headline: at 20sp these counts wrapped and collided with the
                    // actions in English and at 1.3x font scale.
                    style = DsTypography.body,
                    color = colors.text,
                    maxLines = 2,
                    modifier = Modifier.weight(1f),
                )
            }
            // The footer hint's first sentence lives here, where it is actually seen.
            Text(
                stringResource(R.string.structure_summary_hint),
                style = DsTypography.caption,
                color = colors.textFaint,
                modifier = Modifier.padding(top = DsSpace.xs),
            )
            Spacer(Modifier.height(DsSpace.m))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DsSpace.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NeoButton(
                    label = stringResource(R.string.structure_add_workspace),
                    onClick = onCreateWorkspace,
                    tone = NeoButtonTone.Primary,
                    icon = NeoGlyph.Plus,
                    enabled = runtime.conn is ConnState.Connected,
                    compact = true,
                )
                // A disabled button that only a caption explains is a dead end: the caption tells
                // the reader to create a tab, and this is the one place that can do it for them.
                // With an idle shell it starts in that shell; without one it creates a tab on the
                // host and starts the agent inside it, which is exactly what the caption says.
                NeoButton(
                    label = stringResource(R.string.structure_start_agent),
                    onClick = if (availableShellCount > 0) ({ onStartAgent(null) }) else onCreateTabAndStart,
                    tone = NeoButtonTone.Quiet,
                    enabled = runtime.conn is ConnState.Connected,
                    compact = true,
                )
            }
            if (runtime.conn !is ConnState.Connected) {
                Text(
                    stringResource(R.string.structure_connect_first),
                    style = DsTypography.caption,
                    color = colors.textSoft,
                    modifier = Modifier.padding(top = DsSpace.s),
                )
            }
            // Only while connected: offline, "no verified idle shell pane" is a consequence of the
            // first caveat, and three captions saying the same thing read as three problems.
            if (runtime.conn is ConnState.Connected && availableShellCount == 0) {
                Text(
                    if (!occupancyAvailable) stringResource(R.string.structure_occupancy_unverified)
                    else stringResource(R.string.structure_no_shell_start_in_new_tab),
                    style = DsTypography.caption,
                    color = colors.textSoft,
                    modifier = Modifier.padding(top = DsSpace.s),
                )
            }
            val lastSync = formatAgo(runtime.lastSyncAt, System.currentTimeMillis())
            Text(
                stringResource(R.string.structure_last_sync, lastSync),
                style = DsTypography.caption,
                color = colors.textSoft,
                modifier = Modifier.padding(top = DsSpace.s),
            )
        }
    }
}

@Composable
private fun WorkspaceCard(
    workspace: HerdWorkspace,
    structure: HerdStructure,
    hostId: String,
    currentAgents: List<Agent>?,
    occupancyAvailable: Boolean,
    availablePaneIds: Set<String>,
    defaultExpanded: Boolean,
    modifier: Modifier = Modifier,
    onFocusWorkspace: () -> Unit,
    onCreateTab: () -> Unit,
    onFocusTab: (String) -> Unit,
    onFocusPane: (String) -> Unit,
    onSplit: (String, String) -> Unit,
    onStartAgent: (String?) -> Unit,
    onOpenAgent: ((Agent) -> Unit)?,
    onOpenPane: (String) -> Unit,
    pendingIds: Set<String>,
    onRequestClose: (String, String, String) -> Unit,
    onRequestRename: (String, String, String) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var expanded by rememberSaveable(workspace.id) { mutableStateOf(defaultExpanded) }
    val pending = workspace.id in pendingIds
    val contentAlpha by animateFloatAsState(
        targetValue = if (pending) 0.55f else 1f,
        animationSpec = tween(motionMillis(DsMotion.quick)),
        label = "ws-pending-dim",
    )
    val expandedState = stringResource(R.string.structure_state_expanded)
    val collapsedState = stringResource(R.string.structure_state_collapsed)
    val tabs = structure.tabsOf(workspace.id)
    val panes = structure.panes.filter { it.workspaceId == workspace.id }
    val agentCount = countAgents(panes, hostId, currentAgents)
    val colors = ds()
    val closeDetail = stringResource(
        R.string.structure_close_workspace_detail,
        pluralStringResource(R.plurals.structure_tab_count, tabs.size, tabs.size),
        pluralStringResource(R.plurals.structure_pane_count, panes.size, panes.size),
        pluralStringResource(R.plurals.structure_agent_count, agentCount, agentCount),
    )
    NeoCard(modifier = modifier.fillMaxWidth(), depth = DsElev.soft) {
        Column(Modifier.padding(DsSpace.l)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) stringResource(R.string.common_collapse) else stringResource(R.string.common_expand),
                    ) { expanded = !expanded }
                    .semantics { stateDescription = if (expanded) expandedState else collapsedState },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RotatingChevron(expanded = expanded, contentDescription = null)
                Spacer(Modifier.width(DsSpace.s))
                Column(Modifier.weight(1f).alpha(contentAlpha), verticalArrangement = Arrangement.spacedBy(DsSpace.xxs)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            workspace.label,
                            style = DsTypography.headline,
                            color = colors.text,
                            modifier = Modifier.weight(1f, fill = false),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        AnimatedVisibility(
                            visible = workspace.focused,
                            // One in-place appear/disappear duration from the motion table.
                            enter = fadeIn(tween(motionMillis(DsMotion.base))) + expandHorizontally(tween(motionMillis(DsMotion.base))),
                            exit = fadeOut(tween(motionMillis(DsMotion.base))) + shrinkHorizontally(tween(motionMillis(DsMotion.base))),
                        ) {
                            Row {
                                Spacer(Modifier.width(DsSpace.s))
                                FocusPill(stringResource(R.string.structure_pill_current))
                            }
                        }
                    }
                    Text(
                        stringResource(
                            R.string.structure_summary_line,
                            stringResource(R.string.structure_ws_number, workspace.number),
                            pluralStringResource(R.plurals.structure_tab_count, tabs.size, tabs.size),
                            pluralStringResource(R.plurals.structure_pane_count, panes.size, panes.size),
                        ),
                        style = DsTypography.caption,
                        color = colors.textSoft,
                        maxLines = 2,
                    )
                    if (pending) {
                        Text(
                            stringResource(R.string.structure_pending_sync),
                            style = DsTypography.caption,
                            color = colors.textSoft,
                        )
                    }
                }
                // A collapsed card still offers the most common verb: new tab, one tap, same
                // action as the overflow entry. Expanded cards keep the labelled button below.
                if (!expanded) {
                    NeoIconButton(
                        glyph = NeoGlyph.Plus,
                        onClick = onCreateTab,
                        contentDescription = stringResource(R.string.structure_new_tab),
                        enabled = !pending,
                    )
                }
                Box {
                    NeoIconButton(
                        glyph = NeoGlyph.More,
                        onClick = { menu = true },
                        contentDescription = stringResource(R.string.structure_workspace_actions_desc, workspace.label),
                    )
                    NeoMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        NeoMenuItem(label = stringResource(R.string.structure_focus), onClick = { menu = false; onFocusWorkspace() })
                        NeoMenuItem(label = stringResource(R.string.structure_rename), icon = NeoGlyph.Edit, onClick = { menu = false; onRequestRename("workspace", workspace.id, workspace.label) })
                        NeoMenuItem(label = stringResource(R.string.structure_new_tab), icon = NeoGlyph.Plus, onClick = { menu = false; onCreateTab() })
                        NeoMenuDivider()
                        NeoMenuItem(label = stringResource(R.string.structure_close_workspace), icon = NeoGlyph.Close, danger = true, enabled = !pending, onClick = { menu = false; onRequestClose("workspace", workspace.id, closeDetail) })
                    }
                }
            }
            ExpandableSection(expanded) {
                if (workspace.linkedWorktree || workspace.repoName != null) {
                    Row(
                        Modifier.padding(top = DsSpace.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (workspace.linkedWorktree) {
                            FocusPill(stringResource(R.string.structure_pill_worktree), active = false)
                            Spacer(Modifier.width(DsSpace.s))
                        }
                        workspace.repoName?.let { repo ->
                            Text(
                                buildString {
                                    append(repo)
                                    workspace.worktreePath?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                                },
                                style = captionMono,
                                color = colors.textFaint,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                tabs.forEachIndexed { index, tab ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = DsSpace.s)
                            .height(IntrinsicSize.Min),
                    ) {
                        TreeRail()
                        Spacer(Modifier.width(DsSpace.m))
                        Column(Modifier.weight(1f)) {
                            TabBlock(
                                tab = tab,
                                panes = structure.panesOf(tab.id),
                                hostId = hostId,
                                currentAgents = currentAgents,
                                occupancyAvailable = occupancyAvailable,
                                availablePaneIds = availablePaneIds,
                                defaultExpanded = tab.focused || (tabs.none { it.focused } && index == 0),
                                onFocusTab = { onFocusTab(tab.id) },
                                onCreateTab = onCreateTab,
                                onFocusPane = onFocusPane,
                                onSplit = onSplit,
                                onStartAgent = onStartAgent,
                                onOpenAgent = onOpenAgent,
                                onOpenPane = onOpenPane,
                                pendingIds = pendingIds,
                                onRequestClose = onRequestClose,
                                onRequestRename = onRequestRename,
                            )
                        }
                    }
                }
                NeoButton(
                    label = if (tabs.isEmpty()) stringResource(R.string.structure_no_tabs) else stringResource(R.string.structure_new_tab_plus),
                    onClick = onCreateTab,
                    tone = NeoButtonTone.Ghost,
                    icon = NeoGlyph.Plus,
                    compact = true,
                    modifier = Modifier.padding(top = DsSpace.xs),
                )
            }
        }
    }
}

@Composable
private fun TabBlock(
    tab: HerdTab,
    panes: List<HerdPane>,
    hostId: String,
    currentAgents: List<Agent>?,
    occupancyAvailable: Boolean,
    availablePaneIds: Set<String>,
    defaultExpanded: Boolean,
    onFocusTab: () -> Unit,
    /** Creates a tab in this workspace; the row carries it as its own control. */
    onCreateTab: () -> Unit,
    onFocusPane: (String) -> Unit,
    onSplit: (String, String) -> Unit,
    onStartAgent: (String?) -> Unit,
    onOpenAgent: ((Agent) -> Unit)?,
    onOpenPane: (String) -> Unit,
    pendingIds: Set<String>,
    onRequestClose: (String, String, String) -> Unit,
    onRequestRename: (String, String, String) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var expanded by rememberSaveable(tab.id) { mutableStateOf(defaultExpanded) }
    val pending = tab.id in pendingIds
    val contentAlpha by animateFloatAsState(
        targetValue = if (pending) 0.55f else 1f,
        animationSpec = tween(motionMillis(DsMotion.quick)),
        label = "tab-pending-dim",
    )
    val expandedState = stringResource(R.string.structure_state_expanded)
    val collapsedState = stringResource(R.string.structure_state_collapsed)
    val colors = ds()
    val agentCount = countAgents(panes, hostId, currentAgents)
    val tabShell = panes.firstOrNull { it.id in availablePaneIds }
    val closeDetail = stringResource(
        R.string.structure_close_tab_detail,
        pluralStringResource(R.plurals.structure_pane_count, panes.size, panes.size),
        pluralStringResource(R.plurals.structure_agent_count, agentCount, agentCount),
    )
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (expanded) stringResource(R.string.common_collapse) else stringResource(R.string.common_expand),
                ) { expanded = !expanded }
                .semantics { stateDescription = if (expanded) expandedState else collapsedState },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Default 9dp lamp: one lamp family, one size across the tree.
            NeoLamp(
                color = statusColor(tab.status, statusPalette()),
                pulse = tab.status == AgentStatus.WORKING,
            )
            Spacer(Modifier.width(DsSpace.s))
            Column(Modifier.weight(1f).alpha(contentAlpha), verticalArrangement = Arrangement.spacedBy(DsSpace.xxs)) {
                Text(
                    stringResource(
                        R.string.structure_tab_title,
                        stringResource(R.string.structure_tab_number, tab.number),
                        tab.label,
                    ),
                    style = DsTypography.headline,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(
                        R.string.structure_summary_line,
                        pluralStringResource(R.plurals.structure_agent_count, agentCount, agentCount),
                        pluralStringResource(R.plurals.structure_pane_count, panes.size, panes.size),
                        stringResource(tab.status.labelRes),
                    ),
                    style = DsTypography.caption,
                    color = colors.textSoft,
                    maxLines = 2,
                )
                if (pending) {
                    Text(
                        stringResource(R.string.structure_pending_sync),
                        style = DsTypography.caption,
                        color = colors.textSoft,
                    )
                }
            }
            // Creating a tab is the one action this page tells people to take most often ("no idle
            // shell — make a tab"), so it sits on the row instead of one menu deep. The row's own
            // tap still toggles the disclosure; this is a sibling, not a nested clickable.
            NeoIconButton(
                glyph = NeoGlyph.Plus,
                onClick = onCreateTab,
                contentDescription = stringResource(R.string.structure_new_tab),
                tint = colors.textSoft,
            )
            Box {
                NeoIconButton(
                    glyph = NeoGlyph.More,
                    onClick = { menu = true },
                    contentDescription = stringResource(R.string.structure_tab_actions_desc, tab.label),
                )
                NeoMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    NeoMenuItem(label = stringResource(R.string.structure_focus_tab), onClick = { menu = false; onFocusTab() })
                    if (tabShell != null) {
                        NeoMenuItem(label = stringResource(R.string.structure_start_agent), icon = NeoGlyph.Play, onClick = { menu = false; onStartAgent(tabShell.id) })
                    } else {
                        // Disabled with the reason in the label: a greyed "Start agent" alone
                        // would read as a bug instead of a safety gate.
                        NeoMenuItem(
                            label = if (!occupancyAvailable) stringResource(R.string.structure_start_agent_unverified)
                            else stringResource(R.string.structure_start_agent_no_shell),
                            icon = NeoGlyph.Play,
                            enabled = false,
                            onClick = {},
                        )
                    }
                    NeoMenuItem(label = stringResource(R.string.structure_rename), icon = NeoGlyph.Edit, onClick = { menu = false; onRequestRename("tab", tab.id, tab.label) })
                    NeoMenuDivider()
                    NeoMenuItem(label = stringResource(R.string.structure_close_tab), icon = NeoGlyph.Close, danger = true, enabled = !pending, onClick = { menu = false; onRequestClose("tab", tab.id, closeDetail) })
                }
            }
        }
        ExpandableSection(expanded) {
            if (panes.isEmpty()) {
                Text(
                    stringResource(R.string.structure_no_panes),
                    style = DsTypography.caption,
                    color = colors.textSoft,
                    modifier = Modifier.padding(start = DsSpace.l, top = DsSpace.xs, bottom = DsSpace.xs),
                )
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = DsSpace.s)
                        .height(IntrinsicSize.Min),
                ) {
                    TreeRail()
                    Spacer(Modifier.width(DsSpace.m))
                    Column(Modifier.weight(1f)) {
                        // Resolved against this tab's own panes, the same way the inbox does it: a
                        // name grows just far enough into its path to stop reading like its
                        // neighbour. Without it the real `hyper` tab listed three rows all called
                        // `performance_test` and two called `w4:pT`/`w4:pW` — the id was the only
                        // thing telling them apart, and it was the least meaningful string on the row.
                        val paneNames = PaneNames.of(panes)
                        panes.forEach { pane ->
                            PaneRow(
                                pane = pane,
                                agent = currentAgents?.firstOrNull { it.hostId == hostId && it.paneId == pane.id },
                                siblingName = paneNames[pane.id],
                                availableShell = pane.id in availablePaneIds,
                                occupancyAvailable = occupancyAvailable,
                                pending = pane.id in pendingIds,
                                onFocusPane = onFocusPane,
                                onSplit = onSplit,
                                onStartAgent = onStartAgent,
                                onOpenAgent = onOpenAgent,
                                onOpenPane = onOpenPane,
                                onRequestClose = onRequestClose,
                                onRequestRename = onRequestRename,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PaneRow(
    pane: HerdPane,
    agent: Agent?,
    /** This pane's name, already made distinct from its siblings. Null falls back to the cwd tail. */
    siblingName: String?,
    availableShell: Boolean,
    occupancyAvailable: Boolean,
    pending: Boolean,
    onFocusPane: (String) -> Unit,
    onSplit: (String, String) -> Unit,
    onStartAgent: (String?) -> Unit,
    onOpenAgent: ((Agent) -> Unit)?,
    onOpenPane: (String) -> Unit,
    onRequestClose: (String, String, String) -> Unit,
    onRequestRename: (String, String, String) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    // A shell's terminal title is the whole "user@host" string, which truncated to the same
    // useless prefix on every row; the directory is the name a person recognises.
    val shellDirectory = pane.cwd?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    val paneLabel = if (agent == null && pane.agentKind.isNullOrBlank()) {
        siblingName ?: shellDirectory ?: pane.title.ifBlank { pane.id }
    } else {
        pane.title.ifBlank { pane.id }
    }
    val displayName = agent?.name ?: paneLabel
    val kindLabel = agent?.kind ?: pane.agentKind ?: if (availableShell) {
        stringResource(R.string.structure_pane_idle_shell)
    } else {
        stringResource(R.string.structure_pane_unverified)
    }
    val restoreFailedLabel = stringResource(R.string.structure_restore_failed)
    val paneStatusLabel = stringResource(pane.status.labelRes)
    val cwdBase = pane.cwd?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    val colors = ds()
    // Tapping is navigation only: an agent row opens the agent (when wired), a shell row opens
    // the pane detail — the same destination the inbox uses. The remote "focus" mutation lives
    // exclusively in the overflow menu, so an accidental tap never touches the host.
    val opensAgent = agent != null && onOpenAgent != null
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressWash by animateColorAsState(
        targetValue = if (pressed) colors.well else Color.Transparent,
        animationSpec = tween(motionMillis(DsMotion.press)),
        label = "pane-row-press",
    )
    val contentAlpha by animateFloatAsState(
        targetValue = if (pending) 0.55f else 1f,
        animationSpec = tween(motionMillis(DsMotion.quick)),
        label = "pane-pending-dim",
    )
    val syncingLabel = stringResource(R.string.structure_pending_sync)
    val closeDetail = if (agent != null) {
        stringResource(R.string.structure_close_pane_agent_body, agent.name)
    } else {
        stringResource(R.string.structure_close_pane_body)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(DsRadius.control))
            .background(pressWash)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClickLabel = if (opensAgent) stringResource(R.string.structure_open_agent_label, displayName)
                else stringResource(R.string.structure_open_pane_label, paneLabel),
            ) {
                if (opensAgent) onOpenAgent!!(agent!!) else onOpenPane(pane.id)
            }
            .semantics { stateDescription = paneStatusLabel }
            .padding(vertical = DsSpace.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NeoLamp(
            color = statusColor(pane.status, statusPalette()),
            pulse = pane.status == AgentStatus.WORKING,
            modifier = Modifier.alpha(contentAlpha),
        )
        Spacer(Modifier.width(DsSpace.s))
        Column(Modifier.weight(1f).alpha(contentAlpha), verticalArrangement = Arrangement.spacedBy(DsSpace.xxs)) {
            // The row leads with what differs from its siblings. A pane with no agent and no
            // recognised title has no name to give, and the id — `w2:p9` — was printed in the
            // headline's weight. That is the least meaningful string on the row taking the most
            // prominent place on it, and it pushed the one fact a reader needs ("this split did
            // not come up") down into a caption they have to decode. So: no agent and no name
            // means the headline is the state, and the id goes back to being an id.
            val unnamed = agent == null && pane.agentKind.isNullOrBlank() &&
                (paneLabel.isBlank() || paneLabel == pane.id)
            Text(
                if (unnamed) kindLabel else stringResource(R.string.structure_pane_meta, displayName, kindLabel),
                style = DsTypography.bodyStrong,
                color = if (pane.restoreError != null) colors.danger else colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(
                    // A quiet receipt for a close/split still awaiting its snapshot round trip.
                    syncingLabel.takeIf { pending },
                    pane.id,
                    // The state is the headline for an unnamed pane, so repeating it here would
                    // print the same words twice in one row.
                    paneStatusLabel.takeUnless { unnamed },
                    // The directory is already the row's name when it is a shell, so repeating it
                    // here only added noise to every second line.
                    cwdBase.takeIf { it != paneLabel },
                    pane.restoreError?.let { restoreFailedLabel },
                ).joinToString(" · "),
                style = captionMono,
                color = if (pane.restoreError != null) colors.danger else colors.textSoft,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Every row now navigates on tap, so every row carries the chevron that promises it.
        NeoIcon(
            NeoGlyph.ChevronRight,
            modifier = Modifier.size(18.dp),
            tint = colors.textSoft,
            contentDescription = null,
        )
        Box {
            NeoIconButton(
                glyph = NeoGlyph.More,
                onClick = { menu = true },
                contentDescription = stringResource(R.string.structure_pane_actions_desc, displayName),
            )
            NeoMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (agent != null) {
                    if (onOpenAgent != null) {
                        NeoMenuItem(label = stringResource(R.string.structure_open_agent), icon = NeoGlyph.ChevronRight, onClick = { menu = false; onOpenAgent(agent) })
                    } else {
                        NeoMenuItem(
                            label = stringResource(R.string.structure_open_agent_unavailable),
                            icon = NeoGlyph.ChevronRight,
                            enabled = false,
                            onClick = {},
                        )
                    }
                } else if (availableShell) {
                    NeoMenuItem(label = stringResource(R.string.structure_start_agent), icon = NeoGlyph.Play, enabled = !pending, onClick = { menu = false; onStartAgent(pane.id) })
                } else {
                    NeoMenuItem(
                        label = if (!occupancyAvailable) stringResource(R.string.structure_start_agent_unverified)
                        else stringResource(R.string.structure_start_agent_no_shell),
                        icon = NeoGlyph.Play,
                        enabled = false,
                        onClick = {},
                    )
                }
                NeoMenuItem(label = stringResource(R.string.structure_focus_pane), onClick = { menu = false; onFocusPane(pane.id) })
                NeoMenuItem(label = stringResource(R.string.structure_rename), icon = NeoGlyph.Edit, onClick = { menu = false; onRequestRename("pane", pane.id, pane.title) })
                NeoMenuDivider()
                NeoMenuItem(label = stringResource(R.string.structure_split_right), enabled = !pending, onClick = { menu = false; onSplit(pane.id, "right") })
                NeoMenuItem(label = stringResource(R.string.structure_split_down), enabled = !pending, onClick = { menu = false; onSplit(pane.id, "down") })
                NeoMenuDivider()
                NeoMenuItem(label = stringResource(R.string.structure_close_pane), icon = NeoGlyph.Close, danger = true, enabled = !pending, onClick = { menu = false; onRequestClose("pane", pane.id, closeDetail) })
            }
        }
    }
}

@Composable
private fun FocusPill(text: String, active: Boolean = true) {
    val colors = ds()
    // Accent text on accentWash measures 4.38:1, under the 4.5 floor; the label rides in the
    // primary ink instead (same rule NeoChip/NeoModeTag document). Colour lives in the wash.
    val tint by animateColorAsState(
        targetValue = if (active) colors.text else colors.textSoft,
        animationSpec = tween(motionMillis(DsMotion.quick)),
        label = "focus-pill-tint",
    )
    val wash by animateColorAsState(
        targetValue = if (active) colors.accentWash else colors.well,
        animationSpec = tween(motionMillis(DsMotion.quick)),
        label = "focus-pill-wash",
    )
    Text(
        text,
        style = DsTypography.caption,
        color = tint,
        modifier = Modifier
            .background(wash, RoundedCornerShape(DsRadius.key))
            .padding(horizontal = DsSpace.s, vertical = DsSpace.xxs),
    )
}


@Composable
fun StartAgentSheet(
    host: HostRuntime,
    initialPaneId: String?,
    /**
     * True when there is no shell to lend and the sheet's job is to create the tab it starts in.
     *
     * The alternative was a sheet that lists nothing and tells the reader to go somewhere else to
     * make a tab — which is exactly the trip this page exists to save them.
     */
    createsTarget: Boolean = false,
    onDismiss: () -> Unit,
    onStart: (paneId: String, kind: String, name: String, args: List<String>) -> Unit,
    currentAgents: List<Agent>? = null,
    /** The CLIs this host reports it can run; empty means it has not answered yet. */
    integrations: List<AgentSpec> = emptyList(),
) {
    val candidates = host.structure.panes.filter { it.isAvailableShell(host, currentAgents) }
    var paneId by rememberSaveable(host.host.id, initialPaneId) { mutableStateOf(initialPaneId?.takeIf { id -> candidates.any { it.id == id } } ?: candidates.firstOrNull()?.id) }
    val selectedPane = candidates.firstOrNull { it.id == paneId }
    val workspace = host.structure.workspaces.firstOrNull { it.id == selectedPane?.workspaceId }
    val tab = host.structure.tabs.firstOrNull { it.id == selectedPane?.tabId }
    // Same list as the new-task sheet: the host's own answer, with the known targets as a stated
    // fallback. A kind that the host does not have is not offered as if it did.
    val specs = remember(integrations) {
        if (integrations.isNotEmpty()) AgentSpec.ordered(integrations) else AgentSpec.fallback()
    }
    var kind by rememberSaveable(host.host.id) { mutableStateOf(specs.firstOrNull()?.target ?: "claude") }
    LaunchedEffect(specs) {
        if (specs.isNotEmpty() && specs.none { it.target == kind && it.usable }) {
            specs.firstOrNull { it.usable }?.let { kind = it.target }
        }
    }
    fun resumeArgsFor(target: String) = AgentSpec.of(target, specs)?.resumeArgs() ?: emptyList()
    // Same uniqueness rule as NewTaskSheet: agent names and pane titles share one namespace on a
    // host, so a name that matches an existing pane title is refused there too.
    val usedNames = currentAgents.orEmpty().filter { it.hostId == host.host.id }.map { it.name }.toSet() +
        host.structure.panes.map { it.title }
    // Same suggestion rule as NewTaskSheet: a second "claude" starts as claude-2, never as a
    // greyed-out dead end the user has to rename by hand.
    // Seeded from the host's real history, not from the initial kind: a machine that already runs
    // `claude` must open on `claude-2`, because the first thing a start sheet must never do is
    // propose a name the server will refuse.
    var name by rememberSaveable(host.host.id) { mutableStateOf(suggestedAgentName("claude", usedNames)) }
    // The name field starts before the host has answered which CLIs it has, so its seed is the
    // default kind. Once the kind settles, re-seed only while the field still holds an untouched
    // suggestion — a name the reader typed is never overwritten.
    LaunchedEffect(kind, usedNames) {
        val seededFrom = suggestedAgentName("claude", usedNames)
        val seededNow = suggestedAgentName(kind, usedNames)
        if (name == seededFrom && seededNow != name) name = seededNow
    }
    var resume by rememberSaveable(host.host.id) { mutableStateOf(false) }
    var argsText by rememberSaveable(host.host.id) { mutableStateOf("") }
    val duplicateName = name.trim() in usedNames
    val resumeLabel = stringResource(R.string.structure_resume_label)
    val colors = ds()
    val invalidName = duplicateName || name.isBlank()
    // A body longer than the window scrolls inside a sheet that stays a sheet; without a cap the
    // target list and the options below it could turn this into a full-screen page.
    val maxSheetHeight = LocalConfiguration.current.screenHeightDp.dp * 0.85f

    fun applyResume(on: Boolean) {
        resume = on
        argsText = if (on) resumeArgsFor(kind).joinToString("\n") else ""
    }

    fun applyKind(next: String) {
        kind = next
        name = suggestedAgentName(next, usedNames)
        if (resume) argsText = resumeArgsFor(next).joinToString("\n")
    }
    val kindUsable = integrations.isEmpty() || specs.any { it.target == kind && it.usable }
    val canStart = (createsTarget || selectedPane != null) && kindUsable && name.isNotBlank() && !duplicateName
    // IME Done and the primary button go through one guarded start.
    val start: () -> Unit = start@{
        if (!kindUsable || name.isBlank() || duplicateName) return@start
        val args = if (resume) argsText.lines().filter { it.isNotBlank() } else emptyList()
        if (createsTarget) {
            // No pane to hand over: the start builds its own tab, so there is nothing to look up
            // and nothing to answer here. Returning early unless a pane was found (the old body)
            // made the enabled button do nothing at all.
            onStart("", kind, name.trim(), args)
            return@start
        }
        val pane = host.structure.panes
            .firstOrNull { it.id == paneId && it.isAvailableShell(host, currentAgents) }
            ?: return@start
        onStart(pane.id, kind, name.trim(), args)
    }

    NeoSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = DsSpace.xl, end = DsSpace.xl, bottom = DsSpace.xxl),
        ) {
            Text(stringResource(R.string.structure_start_agent), style = DsTypography.title, color = colors.text)
            Text(
                stringResource(
                    if (createsTarget) R.string.structure_start_sheet_body_new_tab
                    else R.string.structure_start_sheet_body,
                ),
                style = DsTypography.body,
                color = colors.textSoft,
            )
            Spacer(Modifier.height(DsSpace.l))
            // Section labels sit in the muted token, one step below body copy.
            if (createsTarget) {
                Text(stringResource(R.string.structure_target_new_tab), style = DsTypography.caption, color = colors.textFaint)
                Text(
                    // The tab does not exist yet, so the label is the only honest one: where it will be.
                    stringResource(R.string.structure_target_new_tab_detail, host.host.label),
                    style = DsTypography.body,
                    color = colors.text,
                    modifier = Modifier.padding(vertical = DsSpace.xs),
                )
            } else {
            Text(stringResource(R.string.structure_target_pane), style = DsTypography.caption, color = colors.textFaint)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(DsSpace.s), modifier = Modifier.padding(vertical = DsSpace.xs)) {
                items(candidates, key = { it.id }) { pane ->
                    // Same naming rule as PaneRow: a shell's title is the long "user@host" string
                    // that truncates to the same prefix on every chip; the directory is the name
                    // a person recognises.
                    val chipName = pane.cwd?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                        ?: pane.title.ifBlank { pane.id }
                    NeoChip(
                        label = "$chipName · ${pane.id}",
                        selected = paneId == pane.id,
                        onClick = { paneId = pane.id },
                    )
                }
            }
            if (candidates.isEmpty()) {
                Text(
                    if (currentAgents == null) stringResource(R.string.structure_no_candidates_no_agents)
                    else stringResource(R.string.structure_no_candidates_no_shells),
                    style = DsTypography.body,
                    color = colors.textSoft,
                )
            }
            if (selectedPane != null) {
                Text(
                    stringResource(
                        R.string.structure_target_detail,
                        host.host.label,
                        workspace?.label ?: selectedPane.workspaceId,
                        tab?.label ?: selectedPane.tabId,
                        selectedPane.title.ifBlank { selectedPane.id },
                        selectedPane.id,
                        selectedPane.cwd ?: stringResource(R.string.structure_not_provided),
                    ),
                    style = DsTypography.body,
                    color = colors.textSoft,
                )
            }
            }
            Spacer(Modifier.height(DsSpace.s))
            Text(stringResource(R.string.common_agent), style = DsTypography.caption, color = colors.textFaint)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(DsSpace.s), modifier = Modifier.padding(vertical = DsSpace.xs)) {
                items(specs, key = { it.target }) { spec ->
                    NeoChip(
                        label = spec.label,
                        selected = kind == spec.target,
                        onClick = { applyKind(spec.target) },
                        enabled = spec.usable,
                        contentDescription = stringResource(
                            if (spec.usable) R.string.agent_spec_a11y else R.string.agent_spec_unavailable_a11y,
                            spec.label,
                            spec.command.ifBlank { spec.target },
                        ),
                    )
                }
            }
            NeoField(
                value = name,
                onValueChange = { name = it },
                label = stringResource(R.string.structure_name_label),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { start() }),
                modifier = Modifier.fillMaxWidth(),
            )
            // NeoField 没有 isError 态：校验文案放在字段下方，错误时用 danger 色并播报。
            Text(
                when {
                    duplicateName -> stringResource(R.string.structure_duplicate_name, suggestedAgentName(name.trim(), usedNames))
                    name.isBlank() -> stringResource(R.string.structure_name_required)
                    else -> stringResource(R.string.structure_unique_name_hint)
                },
                style = DsTypography.caption,
                color = if (invalidName) colors.danger else colors.textFaint,
                modifier = Modifier
                    .padding(top = DsSpace.xs)
                    .then(
                        if (invalidName) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
                    ),
            )
            Spacer(Modifier.height(DsSpace.s))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.structure_resume_label), style = DsTypography.body, color = colors.text)
                    Text(
                        if (resume) stringResource(R.string.structure_resume_on_hint)
                        else stringResource(R.string.structure_resume_off_hint),
                        style = DsTypography.caption,
                        color = colors.textSoft,
                    )
                }
                NeoToggle(
                    checked = resume,
                    onCheckedChange = { applyResume(it) },
                    modifier = Modifier.semantics { contentDescription = resumeLabel },
                )
            }
            if (resume) {
                NeoField(
                    value = argsText,
                    onValueChange = { argsText = it },
                    label = stringResource(R.string.structure_args_label),
                    hint = stringResource(R.string.structure_args_hint),
                    singleLine = false,
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth().padding(top = DsSpace.s),
                )
            }
            Spacer(Modifier.height(DsSpace.l))
            NeoButton(
                label = stringResource(R.string.structure_start_named, name.ifBlank { kind }),
                onClick = start,
                tone = NeoButtonTone.Primary,
                // When this start creates its own tab, there is no pane to have picked: the tab
                // is the target, and requiring one left the primary action disabled with no
                // explanation — the sheet looked broken at exactly the moment it was meant to help.
                enabled = canStart,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * This machine's own interactive shell, as a peer of the Herdr panes rather than a hidden second
 * concept. Without it the page answered "what is running here" with a tree that silently omitted
 * the one process the person started from this app.
 *
 * The words are the same ones the machines page uses for a session, so one session cannot be
 * "已连接" in one place and something else in another.
 */
@Composable
private fun SessionPanel(
    session: TerminalUiState?,
    onOpen: () -> Unit,
    onEnd: () -> Unit,
) {
    val colors = ds()
    var confirmEnd by remember { mutableStateOf(false) }
    if (confirmEnd && session != null) {
        NeoDialog(
            onDismissRequest = { confirmEnd = false },
            title = stringResource(R.string.hosts_end_title, session.hostLabel.ifBlank { session.target }),
            subtitle = stringResource(R.string.hosts_end_body),
            confirmLabel = stringResource(R.string.terminal_close_session),
            onConfirm = { confirmEnd = false; onEnd() },
            dismissLabel = stringResource(R.string.common_cancel),
            destructive = true,
        )
    }
    val alive = session != null && (session.connected || session.connecting)
    val lamp = when {
        session == null -> colors.textFaint
        session.connected -> colors.ok
        session.connecting || session.retrying -> colors.warn
        session.exitStatus != null || session.problem == TerminalProblem.EXITED -> colors.textFaint
        else -> colors.danger
    }
    val word = when {
        session == null -> stringResource(R.string.structure_session_none)
        session.connected -> stringResource(R.string.hosts_session_connected)
        session.retrying && session.retryAttempt > 0 ->
            stringResource(R.string.hosts_session_retrying, session.retryAttempt)
        session.connecting -> stringResource(R.string.hosts_session_connecting)
        session.exitStatus != null -> stringResource(R.string.hosts_session_exit, session.exitStatus)
        session.problem == TerminalProblem.EXITED -> stringResource(R.string.hosts_session_ended)
        else -> stringResource(R.string.hosts_session_failed)
    }
    // Empty is not "a lit panel with nothing on it": it is a recessed slot, so it stops competing
    // with the live card and with the tree below (in dark a raised wellDeep slab read *lighter*
    // than the base cards next to it, i.e. the opposite of quiet).
    // The empty slot must be *milled* (inset shadow pair), not a flat fill swap on a raised
    // component: NeoCard only raises, so the recessed variant goes through NeoWell at card radius.
    val body: @Composable BoxScope.() -> Unit = {
        Column(Modifier.padding(DsSpace.l)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DsSpace.s)) {
                NeoLamp(color = lamp, modifier = Modifier.clearAndSetSemantics { })
                Text(
                    stringResource(R.string.hosts_sessions_title),
                    // Same card-title voice as the Hosts session card.
                    style = DsTypography.headline,
                    color = colors.text,
                    modifier = Modifier.weight(1f),
                )
                if (session != null) {
                    NeoIconButton(
                        glyph = NeoGlyph.Close,
                        // A live shell takes its foreground program with it; the machines page
                        // asks first, so this one must not be the quicker way to lose it.
                        onClick = { if (session.connected) confirmEnd = true else onEnd() },
                        contentDescription = stringResource(R.string.terminal_close_session),
                    )
                }
            }
            Text(
                if (session == null) word else listOf(word, session.target).joinToString(" · "),
                style = DsTypography.caption,
                color = if (alive) colors.textSoft else colors.textFaint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            // Only while there is nothing to show: with a live session the row already says
            // everything, and a three-line card that mostly repeats itself is noise.
            if (session == null) {
                Text(
                    stringResource(R.string.structure_session_hint),
                    style = DsTypography.micro,
                    color = colors.textFaint,
                    maxLines = 2,
                )
            }
            if (session == null || !session.connected) {
                NeoButton(
                    label = stringResource(R.string.hosts_open_terminal),
                    onClick = onOpen,
                    tone = if (session == null) NeoButtonTone.Quiet else NeoButtonTone.Primary,
                    icon = NeoGlyph.Terminal,
                    compact = true,
                    modifier = Modifier.padding(top = DsSpace.s),
                )
            } else {
                NeoButton(
                    label = stringResource(R.string.hosts_resume_terminal),
                    onClick = onOpen,
                    tone = NeoButtonTone.Primary,
                    icon = NeoGlyph.Terminal,
                    compact = true,
                    modifier = Modifier.padding(top = DsSpace.s),
                )
            }
        }
    }
    if (alive) {
        NeoCard(Modifier.fillMaxWidth()) { body() }
    } else {
        NeoWell(Modifier.fillMaxWidth(), corner = DsRadius.card) { body() }
    }
}
