package dev.herdwatch.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import dev.herdwatch.R
import dev.herdwatch.model.Agent
import dev.herdwatch.model.AgentStatus
import dev.herdwatch.model.ConnState
import dev.herdwatch.model.FailureKind
import dev.herdwatch.model.HostConfig
import dev.herdwatch.model.HostEndpoint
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
import dev.herdwatch.ui.design.NeoDialog
import dev.herdwatch.ui.design.NeoDivider
import dev.herdwatch.ui.design.NeoGlyph
import dev.herdwatch.ui.design.NeoIcon
import dev.herdwatch.ui.design.NeoIconButton
import dev.herdwatch.ui.design.NeoPageHeader
import dev.herdwatch.ui.design.NeoLamp
import dev.herdwatch.ui.design.NeoMenu
import dev.herdwatch.ui.design.NeoMenuDivider
import dev.herdwatch.ui.design.NeoMenuItem
import dev.herdwatch.ui.design.NeoShadowBleed
import dev.herdwatch.ui.design.NeoWell
import dev.herdwatch.ui.design.ds
import dev.herdwatch.ui.theme.connStatusColor
import dev.herdwatch.ui.design.spacing

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HostsScreen(
    hosts: List<HostRuntime>,
    scrollToTopTick: Int = 0,
    onAdd: () -> Unit,    onReconnect: (String) -> Unit,
    onEdit: (HostConfig) -> Unit,
    onDelete: (String) -> Unit,
    onTerminal: (String) -> Unit,
    onManage: (String) -> Unit,
    onOpenHelp: () -> Unit,
    // Host whose SSH session is still alive in this process.
    liveSessions: Set<String> = emptySet(),
    // Every session the process holds, ended ones included: a shell that exited is still holding
    // its scrollback, and the only way to end one used to be the app's own overflow menu.
    sessions: List<TerminalUiState> = emptyList(),
    onResumeSession: (String) -> Unit = {},
    onEndSession: (String) -> Unit = {},
    // hostId to displayed fingerprint: the dialog's decision is only valid for the key it showed.
    onTrustNewKey: (String, String) -> Unit,
    // Every agent the fleet knows, already passed through the seen rule, so a machine's header can
    // show the most urgent thing on it instead of a bare online dot.
    agents: List<Agent> = emptyList(),
) {
    var pendingDelete by remember { mutableStateOf<HostConfig?>(null) }
    var pendingTrust by remember { mutableStateOf<HostRuntime?>(null) }
    val compact = LocalConfiguration.current.run { screenWidthDp < 360 || fontScale >= 1.3f }
    val connected = hosts.count { it.conn is ConnState.Connected }
    val listState = rememberLazyListState()
    var handledScrollTick by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(scrollToTopTick) {
        if (scrollToTopTick > handledScrollTick) {
            handledScrollTick = scrollToTopTick
            if (listState.layoutInfo.totalItemsCount > 0) listState.animateScrollToItem(0)
        }
    }
    Column(Modifier.fillMaxSize()) {
        NeoPageHeader(
            title = stringResource(R.string.hosts_title),
            subtitle = if (compact) {
                pluralStringResource(R.plurals.hosts_subtitle_short, connected, connected, hosts.size)
            } else {
                pluralStringResource(R.plurals.hosts_subtitle_count, hosts.size, hosts.size, connected)
            },
            // Same root header chassis as the inbox: the same mark, title scale and height, so
            // switching tabs does not move the body or restyle the page name.
            leading = ({ BrandMark(mark = 28.dp) }),
            compact = true,
            actions = {
                NeoIconButton(
                    glyph = NeoGlyph.Sliders,
                    onClick = onOpenHelp,
                    contentDescription = stringResource(R.string.hosts_usage_security),
                )
                NeoButton(
                    label = stringResource(R.string.common_add),
                    onClick = onAdd,
                    tone = NeoButtonTone.Primary,
                    icon = NeoGlyph.Plus,
                    compact = true,
                )
            },
        )

        // Outside the list on purpose: sessions are the thing you come back for, and a row that
        // gets inserted above a preserved scroll offset is a row nobody ever sees.
        if (sessions.isNotEmpty()) {
            SessionList(
                sessions = sessions,
                onResume = onResumeSession,
                onEnd = onEndSession,
                modifier = Modifier.padding(start = spacing().gutter, end = spacing().gutter, top = DsSpace.m),
            )
        }

        LazyColumn(
            Modifier.weight(1f),
            state = listState,
            // Top padding is not cosmetic: the card's highlight is drawn outside its bounds, and
            // a LazyColumn clips at the viewport edge, so without it the first card's top rim is
            // sliced off (the inbox already had this breathing room).
            // Bottom clearance for the floating tab bar, expressed on the spacing scale
            // (32*3 + 12 = 108) instead of a magic number.
            contentPadding = PaddingValues(
                start = spacing().gutter,
                end = spacing().gutter,
                top = DsSpace.m,
                bottom = DsSpace.xxl * 3 + DsSpace.m,
            ),
            verticalArrangement = Arrangement.spacedBy(DsSpace.m),
        ) {
            if (hosts.isEmpty()) {
                item { EmptyMachines(onAdd) }
                return@LazyColumn
            }
            items(hosts, key = { it.host.id }) { runtime ->
                HostCard(
                    runtime,
                    mostUrgent = agents
                        .filter { it.hostId == runtime.host.id }
                        .minByOrNull { urgencyOf(it.status) }
                        ?.status,
                    modifier = animateItemMotion(),

                    onTerminal = { onTerminal(runtime.host.id) },
                    onManage = { onManage(runtime.host.id) },
                    onReconnect = { onReconnect(runtime.host.id) },
                    onEdit = { onEdit(runtime.host) },
                    onDelete = { pendingDelete = runtime.host },
                    onTrustNewKey = { pendingTrust = runtime },
                )
            }
            item {
                Text(
                    stringResource(R.string.hosts_footer),
                    style = DsTypography.caption,
                    color = ds().textFaint,
                    modifier = Modifier.padding(top = DsSpace.s, bottom = DsSpace.l),
                )
            }
        }
    }

    pendingTrust?.let { runtime ->
        val mismatch = runtime.keyMismatch
        val pending = runtime.pendingKey
        if (mismatch != null || pending != null) {
            HostKeyDialog(
                label = runtime.host.label,
                mismatch = mismatch,
                pending = pending,
                onDismiss = { pendingTrust = null },
                onTrust = {
                    val shown = mismatch?.actual ?: pending?.fingerprint
                    if (shown != null) onTrustNewKey(runtime.host.id, shown)
                    pendingTrust = null
                },
            )
        }
    }

    pendingDelete?.let { host ->
        NeoConfirmRemove(
            label = host.label,
            onDismiss = { pendingDelete = null },
            onConfirm = {
                onDelete(host.id)
                pendingDelete = null
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyMachines(onAdd: () -> Unit) {
    NeoEmptyState(
        icon = NeoGlyph.Terminal,
        title = stringResource(R.string.hosts_empty_title),
        body = stringResource(R.string.hosts_empty_body),
    ) {
        NeoButton(
            label = stringResource(R.string.hosts_empty_action),
            onClick = onAdd,
            tone = NeoButtonTone.Primary,
            icon = NeoGlyph.Plus,
        )
    }
}

@Composable
private fun NeoConfirmRemove(label: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    NeoDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.hosts_delete_title, label),
        subtitle = stringResource(R.string.hosts_delete_body),
        confirmLabel = stringResource(R.string.common_remove),
        onConfirm = onConfirm,
        dismissLabel = stringResource(R.string.common_cancel),
        destructive = true,
    )
}

/**
 * The decision a key change actually needs: both fingerprints side by side, and a warning that
 * accepting means the old machine is gone or someone is in the middle. The card only offers this
 * when the repository reported a real mismatch, so it cannot be used to pin an unverified key.
 */
@Composable
private fun HostKeyDialog(
    label: String,
    mismatch: dev.herdwatch.model.KeyMismatch?,
    pending: dev.herdwatch.model.PendingHostKey?,
    onDismiss: () -> Unit,
    onTrust: () -> Unit,
) {
    val colors = ds()
    val changed = mismatch != null
    NeoDialog(
        onDismissRequest = onDismiss,
        title = stringResource(
            if (changed) R.string.hosts_key_changed_title else R.string.hosts_key_first_title,
            label,
        ),
    ) {
        Text(
            stringResource(if (changed) R.string.hosts_key_changed_body else R.string.hosts_key_first_body),
            style = DsTypography.body,
            color = colors.textSoft,
        )
        if (mismatch != null) {
            KeyFingerprint(stringResource(R.string.hosts_key_expected), mismatch.expected)
            KeyFingerprint(stringResource(R.string.hosts_key_actual), mismatch.actual)
        }
        pending?.let {
            val type = dev.herdwatch.ssh.hostKeyLabel(it.keyType)
            KeyFingerprint(stringResource(R.string.hosts_key_first_label, type), it.fingerprint)
        }
        Text(
            stringResource(if (changed) R.string.hosts_key_changed_warning else R.string.hosts_key_first_warning),
            style = DsTypography.caption,
            color = if (changed) colors.danger else colors.textSoft,
        )
        // Stacked, decision first: side by side the destructive label was cut to "Machine
        // changed, tr…", which is exactly the text a person must read before tapping.
        Column(
            Modifier.fillMaxWidth().padding(top = DsSpace.xs, bottom = NeoShadowBleed),
            verticalArrangement = Arrangement.spacedBy(NeoShadowBleed + DsSpace.xs),
        ) {
            NeoButton(
                label = stringResource(if (changed) R.string.hosts_key_trust else R.string.hosts_key_first_trust),
                onClick = onTrust,
                tone = if (changed) NeoButtonTone.Danger else NeoButtonTone.Primary,
                modifier = Modifier.fillMaxWidth(),
            )
            NeoButton(
                label = stringResource(R.string.common_cancel),
                onClick = onDismiss,
                tone = NeoButtonTone.Ghost,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun KeyFingerprint(caption: String, value: String) {
    val colors = ds()
    Column(verticalArrangement = Arrangement.spacedBy(DsSpace.xxs)) {
        Text(caption, style = DsTypography.micro, color = colors.textSoft)
        // A fingerprint is something read out of a recess: default well physics (inset shadow,
        // well radius). A flat tinted rectangle read as a box, not a milled slot.
        NeoWell {
            SelectionContainer {
                Text(
                    value,
                    style = DsTypography.mono,
                    color = colors.text,
                    modifier = Modifier.padding(horizontal = DsSpace.m, vertical = DsSpace.s),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HostCard(
    runtime: HostRuntime,
    mostUrgent: AgentStatus? = null,

    modifier: Modifier = Modifier,
    onTerminal: () -> Unit,
    onManage: () -> Unit,
    onReconnect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onTrustNewKey: () -> Unit,
) {
    val host = runtime.host
    val conn = runtime.conn
    var details by rememberSaveable(host.id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val colors = ds()
    val clipboard = LocalClipboardManager.current
    val fingerprint = host.fingerprint ?: runtime.fingerprint
    val stateLabel = when (conn) {
        is ConnState.Connected -> stringResource(R.string.hosts_state_connected)
        ConnState.Connecting -> stringResource(R.string.hosts_state_connecting)
        is ConnState.Failed -> stringResource(R.string.hosts_state_failed)
        ConnState.Idle -> stringResource(R.string.hosts_state_idle)
    }
    val lampColor = connStatusColor(conn)
    val connected = conn is ConnState.Connected
    NeoCard(
        modifier = modifier.fillMaxWidth().semantics { stateDescription = stateLabel },
        depth = DsElev.rest,
    ) {
        Column(Modifier.padding(DsSpace.l)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NeoLamp(color = lampColor, pulse = conn == ConnState.Connecting)
                Spacer(Modifier.width(DsSpace.s))
                Text(
                    host.label,
                    style = DsTypography.headline,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                // One word for the whole machine, the most urgent agent's own status: this is the
                // rollup rule the official client uses for a space, and it answers "which machine
                // do I look at first" without opening anything.
                if (connected && mostUrgent != null && mostUrgent != AgentStatus.IDLE) {
                    // Only while connected: an offline card shows the last snapshot, and calling
                    // that "waiting for you" beside "connection failed" promises something the
                    // app cannot currently deliver.
                    // No lamp here: the card already opens with the connection lamp, and two dots
                    // of different colours on one line read as a contradiction. The word carries
                    // the urgency; the colour only accents it.
                    Text(
                        stringResource(mostUrgent.labelRes),
                        style = DsTypography.caption,
                        color = if (mostUrgent in attentionStatuses) colors.accent else colors.textSoft,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(DsSpace.s))
                }
                Box {
                    NeoIconButton(
                        glyph = NeoGlyph.More,
                        onClick = { menu = true },
                        contentDescription = stringResource(R.string.hosts_manage_a11y, host.label),
                    )
                    NeoMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        NeoMenuItem(
                            label = stringResource(R.string.hosts_menu_edit),
                            onClick = { menu = false; onEdit() },
                        )
                        NeoMenuDivider()
                        NeoMenuItem(
                            label = stringResource(R.string.hosts_menu_delete),
                            onClick = { menu = false; onDelete() },
                            danger = true,
                        )
                    }
                }
            }
            // The address and the sync time on one line: both answer "which machine, and how
            // fresh is what I am looking at", and three stacked one-line texts were what made a
            // card 490dp tall with one button on it. The address keeps its own row when a route
            // note follows it, because that note describes the address.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${host.user}@${host.host}:${host.port}",
                    style = DsTypography.mono,
                    color = colors.textSoft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!host.hasFallback) {
                    Spacer(Modifier.width(DsSpace.s))
                    Text(
                        stringResource(R.string.hosts_last_sync, formatAgo(runtime.lastSyncAt, System.currentTimeMillis())),
                        style = DsTypography.caption,
                        color = colors.textFaint,
                        maxLines = 1,
                    )
                }
            }
            // With a fallback address the primary one above is only half the story: say which
            // route the live session took, so "home goes over Wi-Fi" is verifiable, not assumed.
            val route = runtime.activeAddress
            if (host.hasFallback && route != null) {
                // Compare the rendered form: `HostEndpoint` drops `:22`, so "host" and
                // "host:22" are the same route and must not be reported as the fallback.
                // The configured primary, not `endpoints.first()`: that list is reordered to
                // try the route that worked last, which would label the fallback "primary".
                val primary = HostEndpoint(host.host, host.port).toString()
                Text(
                    stringResource(
                        if (route == primary) R.string.hosts_route_primary
                        else R.string.hosts_route_fallback,
                        route,
                    ),
                    style = DsTypography.caption,
                    color = colors.textFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(DsSpace.s))
            // No crossfade on the label itself: the motion table has no text-content animation,
            // and 180ms was off the table anyway. The state word simply updates.
            //
            // A connected card carries its sync time at the end of this line rather than on a
            // third text row of its own, and the failure text below keeps it for the same reason:
            // a card that devotes four stacked lines to say "connected, 2 agents, synced just now"
            // is 490dp of card for one button.
            Text(
                when (conn) {
                    is ConnState.Connected ->
                        pluralStringResource(R.plurals.hosts_connected_agents, runtime.agentCount, runtime.agentCount)
                    ConnState.Connecting -> stringResource(R.string.hosts_connecting_ellipsis)
                    // "see Details" hid the one fact the user needs: which failure it was.
                    // The message is already humanised by the repository, so show it here.
                    // A first connection is not a failure: no "connection failed" prefix, and
                    // the hint below already says what to do, so the line is the step itself.
                    is ConnState.Failed -> when {
                        runtime.pendingKey != null -> stringResource(R.string.hosts_key_first_hint)
                        // SSH works, the bridge does not: the terminal on this card is fine, so
                        // "connection failed" would be a lie about the one thing that works.
                        conn.kind == FailureKind.BRIDGE -> stringResource(R.string.hosts_bridge_absent)
                        else -> stringResource(R.string.hosts_failed_reason, conn.message)
                    }
                    ConnState.Idle -> stringResource(R.string.hosts_state_idle)
                },
                style = DsTypography.body,
                // A first connection is a step, not an incident: amber, like the hint below it.
                color = when {
                    runtime.pendingKey != null -> colors.warn
                    conn is ConnState.Failed && conn.kind == FailureKind.BRIDGE -> colors.warn
                    conn is ConnState.Failed -> colors.danger
                    else -> colors.textSoft
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (conn is ConnState.Failed && runtime.keyMismatch == null && runtime.pendingKey == null &&
                conn.kind != FailureKind.BRIDGE
            ) {
                // The card is a summary: two lines of red plus a paragraph of advice pushed the
                // actual actions below the fold. Raw transport text lives in Details. When the
                // reason already names the command to run, generic advice would only repeat it.
                Text(
                    stringResource(R.string.hosts_failure_hint),
                    style = DsTypography.caption,
                    color = colors.textSoft,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // Fixing the credentials is what most failures need, and it used to sit three taps deep
            // in an overflow menu behind a chevron. Put the door on the card that reports the problem.
            if (conn is ConnState.Failed && runtime.keyMismatch == null && runtime.pendingKey == null &&
                conn.kind != FailureKind.BRIDGE
            ) {
                NeoButton(
                    label = stringResource(R.string.hosts_menu_edit),
                    onClick = onEdit,
                    tone = NeoButtonTone.Ghost,
                    icon = NeoGlyph.Edit,
                    compact = true,
                )
            }
            if (runtime.keyMismatch != null) {
                Text(
                    stringResource(R.string.hosts_key_changed_hint),
                    style = DsTypography.caption,
                    color = colors.danger,
                )
            }
            Spacer(Modifier.height(DsSpace.m))
            // Two actions, not five: the terminal is the thing you came for, and everything about
            // the machine's sessions — browsing, creating, renaming, closing — lives on one page.
            // "Check sessions" and "Manage" used to be two buttons leading to two views of the same
            // tree; the structure page is now reached from inside Manage.
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                // 8dp rhythm gap; the 6dp shadow-bleed constant is geometry, not spacing.
                horizontalArrangement = Arrangement.spacedBy(DsSpace.s),
            ) {
                if (runtime.keyMismatch != null) {
                    NeoButton(
                        label = stringResource(R.string.hosts_key_review),
                        onClick = onTrustNewKey,
                        tone = NeoButtonTone.Danger,
                        icon = NeoGlyph.Key,
                        compact = true,
                        modifier = Modifier.weight(1f),
                    )
                } else if (runtime.pendingKey != null) {
                    NeoButton(
                        label = stringResource(R.string.hosts_key_confirm),
                        onClick = onTrustNewKey,
                        tone = NeoButtonTone.Primary,
                        icon = NeoGlyph.Fingerprint,
                        compact = true,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    NeoButton(
                        label = stringResource(
                            // One verb for one action. This row used to say 「回到终端」 for a live
                            // session and 「打开终端」 for a fresh one — the same act, two names, on
                            // two cards of the same page. The row also carries 会话 and a chevron, so
                            // the label stays short enough for English not to ellipsise.
                            R.string.hosts_open_terminal_card,
                        ),
                        onClick = onTerminal,
                        tone = NeoButtonTone.Primary,
                        icon = NeoGlyph.Terminal,
                        compact = true,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Spacer(Modifier.height(DsSpace.xs))
            // The secondary doors share one line at the card's foot instead of standing beside
            // the primary button: three controls in one row of equal width made 打开终端 look like
            // one of three options, when it is the thing the card exists for. Both are text here,
            // so the row reads as a footer of links, and the chevrons say which way each one goes.
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DsSpace.l),
            ) {
                // Without a bridge there is no tree to browse, so the door is not offered.
                if ((conn as? ConnState.Failed)?.kind != FailureKind.BRIDGE) {
                    CardLink(
                        label = stringResource(R.string.hosts_sessions),
                        glyph = NeoGlyph.Workspace,
                        onClick = onManage,
                    )
                }
                CardLink(
                    label = stringResource(if (details) R.string.common_collapse else R.string.hosts_details),
                    glyph = if (details) NeoGlyph.ChevronDown else NeoGlyph.ChevronRight,
                    onClick = { details = !details },
                )
            }
            ExpandableSection(details) {
                Column(verticalArrangement = Arrangement.spacedBy(DsSpace.s), modifier = Modifier.padding(top = DsSpace.m)) {
                    NeoDivider()
                    // The raw transport words live here, not on the card: this is the panel a
                    // person opens when the one-line summary is not enough to act on.
                    (conn as? ConnState.Failed)?.technical?.takeIf { it.isNotBlank() && it != conn.message }?.let { raw ->
                        SelectionContainer {
                            Text(
                                raw,
                                style = DsTypography.mono,
                                color = colors.danger,
                            )
                        }
                    }
                    // A failure that reads like "command not found" is an environment problem the
                    // person fixes on the host, so say the check here instead of letting them
                    // guess. Same shape the official client uses when it offers to install hc.
                    if (conn is ConnState.Failed) {
                        Text(
                            stringResource(R.string.hosts_bridge_check_hint),
                            style = DsTypography.caption,
                            color = colors.textSoft,
                        )
                    }
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(DsSpace.xs)) {
                            Text(
                                "${host.user}@${host.host}:${host.port}",
                                style = DsTypography.mono,
                                color = colors.text,
                            )
                            Text(
                                stringResource(
                                    R.string.hosts_detail_session,
                                    host.session.ifBlank { stringResource(R.string.hosts_session_default) },
                                    host.herdrCommand,
                                ),
                                style = DsTypography.body,
                                color = colors.textSoft,
                            )
                            Text(
                                stringResource(
                                    R.string.hosts_detail_fingerprint_line,
                                    if (host.fingerprint != null) {
                                        stringResource(R.string.hosts_detail_fingerprint_saved)
                                    } else {
                                        stringResource(R.string.hosts_detail_fingerprint_observed)
                                    },
                                    fingerprint ?: stringResource(R.string.hosts_detail_fingerprint_none),
                                ),
                                style = DsTypography.mono,
                                color = colors.textSoft,
                            )
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(DsSpace.s)) {
                        NeoButton(
                            label = stringResource(R.string.hosts_detail_copy),
                            onClick = {
                                clipboard.setText(
                                    AnnotatedString(
                                        buildString {
                                            appendLine("${host.label}: ${host.user}@${host.host}:${host.port}")
                                            appendLine("session=${host.session.ifBlank { "-" }}; herdr=${host.herdrCommand}")
                                            appendLine("fingerprint=${fingerprint ?: "-"}")
                                            appendLine("lastSync=${runtime.lastSyncAt ?: "-"}")
                                            if (conn is ConnState.Failed) {
                                                appendLine(conn.message)
                                                conn.technical?.takeIf { it != conn.message }?.let(::append)
                                            }
                                        },
                                    ),
                                )
                            },
                            tone = NeoButtonTone.Ghost,
                            icon = NeoGlyph.Copy,
                            compact = true,
                        )
                        NeoButton(
                            label = stringResource(R.string.common_reconnect),
                            onClick = onReconnect,
                            tone = NeoButtonTone.Ghost,
                            icon = NeoGlyph.Refresh,
                            compact = true,
                        )
                    // What actually keeps work alive: a process on the host, not our socket.
                    // Kept last and visually quiet because it is advice, not a fact about this
                    // connection — next to the diagnostics it read like another error line.
                    if (conn is ConnState.Connected) {
                        NeoDivider()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(DsSpace.s),
                        ) {
                            NeoIcon(
                                glyph = NeoGlyph.Info,
                                tint = colors.textFaint,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                stringResource(R.string.hosts_tmux_hint),
                                style = DsTypography.caption,
                                color = colors.textSoft,
                            )
                        }
                    }
                    }
                }
            }
        }
    }
}

/**
 * A secondary door on a host card, drawn as a line of text rather than a plate.
 *
 * The card has exactly one primary action (open the terminal) and up to two secondary ones. Two
 * `NeoButton`s of equal weight in the same row as the primary made all three read as choices of
 * the same rank, which is why 打开终端 looked optional on a page whose whole job is opening it.
 * A text link also survives translation: 会话 / 详情 fit beside the button, "Sessions" / "Details"
 * did not fit when they were pills.
 */
@Composable
private fun CardLink(label: String, glyph: NeoGlyph, onClick: () -> Unit) {
    val colors = ds()
    Row(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(DsRadius.pill))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = DsSpace.s, vertical = DsSpace.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NeoIcon(glyph, modifier = Modifier.size(16.dp), tint = colors.textSoft)
        Spacer(Modifier.width(DsSpace.xs))
        Text(label, style = DsTypography.caption, color = colors.textSoft, maxLines = 1)
    }
}

/**
 * The sessions this process is holding, in the order they were opened.
 *
 * A host card can only say "you have a session here". This list is where a person sees how many
 * sessions exist, which one ended with a non-zero code, and which one to close — all facts that had
 * no home before, because the terminal page could only talk about the one it was showing.
 */
@Composable
private fun SessionList(
    sessions: List<TerminalUiState>,
    onResume: (String) -> Unit,
    onEnd: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ds()
    NeoCard(modifier.fillMaxWidth()) {
        // NeoCard's content scope is a Box and carries no padding of its own, so the parts need an
        // explicit column and the column needs the inset — otherwise the lamp clips the corner.
        Column(Modifier.padding(DsSpace.l)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.hosts_sessions_title),
                // Same card-title voice as the host cards (headline), not a second near-identical
                // emphasis one point smaller.
                style = DsTypography.headline,
                color = colors.text,
                modifier = Modifier.weight(1f),
            )
            Text(
                sessions.size.toString(),
                style = DsTypography.caption,
                color = colors.textFaint,
            )
        }
        Text(
            stringResource(R.string.hosts_sessions_hint),
            style = DsTypography.micro,
            color = colors.textFaint,
        )
        sessions.forEachIndexed { index, session ->
            // Rows sit flush with this column's padding, so the hairline matches their content
            // width; an extra inset made it 32dp shorter than the rows it separates.
            if (index > 0) NeoDivider()
            SessionRow(session, onResume = { onResume(session.hostId.orEmpty()) }, onEnd = { onEnd(session.hostId.orEmpty()) })
        }
        }
    }
}

@Composable
private fun SessionRow(session: TerminalUiState, onResume: () -> Unit, onEnd: () -> Unit) {
    val colors = ds()
    val aimed = session.connected || session.connecting
    var confirmEnd by remember { mutableStateOf(false) }
    val lamp = when {
        session.connected -> colors.ok
        session.connecting || session.retrying -> colors.warn
        session.exitStatus != null || session.problem == TerminalProblem.EXITED -> colors.textFaint
        else -> colors.danger
    }
    // Press is the chassis sinking into a wash (same pattern as the structure pane row), never
    // a Material ripple: one press language on the matte surface.
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressWash by animateColorAsState(
        targetValue = if (pressed) colors.well else Color.Transparent,
        animationSpec = tween(motionMillis(DsMotion.press)),
        label = "session-row-press",
    )
    val word = when {
        session.connected -> stringResource(R.string.hosts_session_connected)
        session.retrying && session.retryAttempt > 0 ->
            stringResource(R.string.hosts_session_retrying, session.retryAttempt)
        session.connecting -> stringResource(R.string.hosts_session_connecting)
        session.exitStatus != null -> stringResource(R.string.hosts_session_exit, session.exitStatus)
        session.problem == TerminalProblem.EXITED -> stringResource(R.string.hosts_session_ended)
        else -> stringResource(R.string.hosts_session_failed)
    }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(DsRadius.control))
            .background(pressWash)
            .clickable(
                interactionSource = interaction,
                indication = null,
                // Every state is tappable: a dead row re-dials through the same resume path the
                // Structure page's "Open terminal" uses, so the two pages cannot disagree.
                onClick = onResume,
            )
            .padding(vertical = DsSpace.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DsSpace.s),
    ) {
        // Default 9dp lamp: one lamp family, one size.
        NeoLamp(color = lamp, modifier = Modifier.clearAndSetSemantics { })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DsSpace.xxs)) {
            Text(
                session.hostLabel.ifBlank { session.target },
                style = DsTypography.body,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOf(session.target, word).filter { it.isNotBlank() }.joinToString(" · "),
                style = DsTypography.micro,
                color = if (session.connected) colors.textSoft else colors.textFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!aimed) {
            NeoButton(
                label = stringResource(R.string.common_reconnect),
                onClick = onResume,
                tone = NeoButtonTone.Ghost,
                icon = NeoGlyph.Refresh,
                compact = true,
            )
        }
        NeoIconButton(
            glyph = NeoGlyph.Close,
            // A live shell holds work on the far side; only a dead row can be dropped in one tap.
            onClick = { if (session.connected) confirmEnd = true else onEnd() },
            contentDescription = stringResource(R.string.terminal_close_session),
        )
    }
    if (confirmEnd) {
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
}
