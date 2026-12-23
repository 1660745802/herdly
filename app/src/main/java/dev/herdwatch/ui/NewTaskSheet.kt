package dev.herdwatch.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.herdwatch.R
import dev.herdwatch.domain.AgentSpec
import dev.herdwatch.model.Agent
import dev.herdwatch.model.ConnState
import dev.herdwatch.model.HostRuntime
import dev.herdwatch.ui.design.DsSpace
import dev.herdwatch.ui.design.DsTypography
import dev.herdwatch.ui.design.NeoButton
import dev.herdwatch.ui.design.NeoButtonTone
import dev.herdwatch.ui.design.NeoChip
import dev.herdwatch.ui.design.NeoField
import dev.herdwatch.ui.design.NeoSheet
import dev.herdwatch.ui.design.NeoToggle
import dev.herdwatch.ui.design.ds
import dev.herdwatch.ui.theme.statusPalette

@Composable
fun NewTaskSheet(
    hosts: List<HostRuntime>,
    initialHostId: String?,
    onDismiss: () -> Unit,
    onStart: (hostId: String, workspaceId: String?, kind: String, name: String, args: List<String>) -> Unit,
    currentAgents: List<Agent> = emptyList(),
    /** Per-host CLIs reported by the bridge; absent means the host has not answered yet. */
    integrations: Map<String, List<AgentSpec>> = emptyMap(),
) {
    val connected = hosts.filter { it.conn is ConnState.Connected }
    var hostId by rememberSaveable(initialHostId) {
        mutableStateOf(initialHostId?.takeIf { id -> connected.any { it.host.id == id } } ?: connected.firstOrNull()?.host?.id)
    }
    val host = connected.firstOrNull { it.host.id == hostId }
    // Start where the user already is. Defaulting to "new workspace" grew a card per quick task and
    // quietly broke the focused-workspace model the structure page is built on; a new workspace is
    // still one explicit chip away.
    var workspaceId by rememberSaveable(hostId) {
        mutableStateOf(
            host?.structure?.workspaces?.let { list ->
                (list.firstOrNull { it.focused } ?: list.firstOrNull())?.id
            },
        )
    }
    val workspace = host?.structure?.workspaces?.firstOrNull { it.id == workspaceId }
    val validTarget = host != null && (workspaceId == null || workspace != null)
    val usedNames = currentAgents.filter { it.hostId == hostId }.map { it.name }.toSet() + host?.structure?.panes.orEmpty().map { it.title }
    fun suggestedName(agentKind: String): String = suggestedAgentName(agentKind, usedNames)
    // The CLIs come from the selected host: the machine that will run the command is the one that
    // knows which commands it has. When a host has not answered, the known-target list stands in
    // and the sheet says the list is unverified rather than presenting a guess as a fact.
    val hostSpecs = integrations[hostId]
    val verified = hostSpecs != null
    val specs = remember(hostSpecs) {
        if (hostSpecs != null) AgentSpec.ordered(hostSpecs) else AgentSpec.fallback()
    }
    var kind by rememberSaveable { mutableStateOf(AgentSpec.fallback().first().target) }
    // A kind that vanished when the host answered would leave the button pointing at a CLI this
    // host cannot see; fall back to the first startable one instead of failing at start time.
    LaunchedEffect(specs) {
        if (specs.isNotEmpty() && specs.none { it.target == kind && it.usable }) {
            specs.firstOrNull { it.usable }?.let { kind = it.target }
        }
    }
    var name by rememberSaveable(hostId) { mutableStateOf(suggestedName(kind)) }
    val duplicateName = name.trim() in usedNames
    var resume by rememberSaveable { mutableStateOf(false) }
    var argsText by rememberSaveable { mutableStateOf("") }
    val p = statusPalette()
    val resumeLabel = stringResource(R.string.newtask_resume_label)
    val colors = ds()

    fun resumeArgs(k: String) = AgentSpec.of(k, specs)?.resumeArgs() ?: emptyList()
    fun applyKind(next: String) {
        kind = next
        name = suggestedName(next)
        if (resume) argsText = resumeArgs(next).joinToString("\n")
    }
    fun applyResume(on: Boolean) {
        resume = on
        argsText = if (on) resumeArgs(kind).joinToString("\n") else ""
    }
    val kindUsable = !verified || specs.any { it.target == kind && it.usable }
    val canStart = validTarget && kindUsable && name.isNotBlank() && !duplicateName
    // The keyboard's Done key and the primary button run the same guarded start, so the IME
    // action does not submit a half-filled form or differ from what the button accepts.
    val start: () -> Unit = start@{
        val target = hosts.firstOrNull { it.host.id == hostId && it.conn is ConnState.Connected } ?: return@start
        if (!kindUsable || name.isBlank() || duplicateName || (workspaceId != null && target.structure.workspaces.none { it.id == workspaceId })) return@start
        onStart(target.host.id, workspaceId, kind, name.trim(), if (resume) argsText.lines().filter { it.isNotBlank() } else emptyList())
    }

    // NeoSheet 用 ds().base 作底，和页面共用一块底盘（Material surface 不是这个颜色）。
    NeoSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
        ) {
            Text(stringResource(R.string.newtask_title), style = DsTypography.title, color = colors.text)
            Text(
                stringResource(R.string.newtask_body),
                style = DsTypography.caption,
                color = colors.textSoft,
            )
            Spacer(Modifier.height(14.dp))

            Text(stringResource(R.string.newtask_host_label), style = DsTypography.micro, color = colors.textSoft)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                items(hosts, key = { it.host.id }) { h ->
                    val ok = h.conn is ConnState.Connected
                    TaskChip(
                        label = stringResource(
                            R.string.newtask_host_chip,
                            h.host.label,
                            if (ok) stringResource(R.string.newtask_connected) else stringResource(R.string.newtask_disconnected),
                        ),
                        selected = h.host.id == hostId,
                        enabled = ok,
                        dot = if (ok) p.review else p.idle,
                        onClick = { hostId = h.host.id },
                    )
                }
            }
            if (connected.isEmpty()) {
                Text(stringResource(R.string.newtask_no_connected), style = DsTypography.caption, color = colors.textSoft)
            }

            Text(stringResource(R.string.newtask_project_label), style = DsTypography.micro, color = colors.textSoft)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                item {
                    TaskChip(
                        label = stringResource(R.string.newtask_new_workspace),
                        selected = workspaceId == null,
                        enabled = host != null,
                        onClick = { workspaceId = null },
                    )
                }
                items(host?.structure?.workspaces.orEmpty(), key = { it.id }) { w ->
                    NeoChip(
                        label = w.label,
                        selected = workspaceId == w.id,
                        onClick = { workspaceId = w.id },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
            if (workspaceId != null) {
                Text(
                    stringResource(
                        R.string.newtask_target_existing,
                        host?.host?.label ?: stringResource(R.string.newtask_host_unconnected),
                        workspace?.label ?: stringResource(R.string.newtask_workspace_unavailable),
                        workspace?.worktreePath ?: stringResource(R.string.newtask_cwd_by_workspace),
                    ),
                    style = DsTypography.caption,
                    color = colors.textSoft,
                )
            } else {
                Text(
                    stringResource(
                        R.string.newtask_target_new,
                        host?.host?.label ?: stringResource(R.string.newtask_select_host),
                    ),
                    style = DsTypography.caption,
                    color = colors.textSoft,
                )
            }
            Spacer(Modifier.height(12.dp))

            Text(stringResource(R.string.common_agent), style = DsTypography.micro, color = colors.textSoft)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                items(specs, key = { it.target }) { spec ->
                    NeoChip(
                        label = spec.label,
                        selected = kind == spec.target,
                        onClick = { applyKind(spec.target) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        dot = if (spec.usable) null else p.idle,
                        contentDescription = stringResource(
                            if (spec.usable) R.string.agent_spec_a11y else R.string.agent_spec_unavailable_a11y,
                            spec.label,
                            spec.command.ifBlank { spec.target },
                        ),
                        enabled = spec.usable,
                    )
                }
            }
            // Says where the list came from. A fallback list that looks exactly like a verified
            // one is how "my agent is missing" turns into a bug report against the wrong thing.
            if (!verified) {
                Text(
                    stringResource(R.string.agent_specs_unverified),
                    style = DsTypography.micro,
                    color = colors.textFaint,
                )
            }
            if (verified && specs.isNotEmpty() && specs.none { it.usable }) {
                Text(
                    stringResource(R.string.agent_specs_none_installed, host?.host?.label.orEmpty()),
                    style = DsTypography.micro,
                    color = colors.warn,
                )
            }
            // NeoField 没有 isError/supportingText：支持文案放到字段下方，
            // 错误态用 danger 色 + liveRegion 播报，等价于 Material 的 error 语义。
            val nameError = duplicateName || name.isBlank()
            val nameSupport = when {
                duplicateName -> stringResource(R.string.newtask_duplicate_name)
                name.isBlank() -> stringResource(R.string.newtask_name_required)
                else -> stringResource(R.string.newtask_name_hint)
            }
            NeoField(
                value = name,
                onValueChange = { name = it },
                label = stringResource(R.string.newtask_name_label),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { start() }),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(DsSpace.xs))
            Text(
                nameSupport,
                style = DsTypography.caption,
                color = if (nameError) colors.danger else colors.textSoft,
                modifier = if (nameError) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
            )
            Spacer(Modifier.height(DsSpace.s))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.newtask_resume_label), style = DsTypography.body, color = colors.text)
                    Text(
                        if (resume) stringResource(R.string.newtask_resume_on_hint) else stringResource(R.string.newtask_resume_off_hint),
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
                    label = stringResource(R.string.newtask_args_label),
                    singleLine = false,
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                Spacer(Modifier.height(DsSpace.xs))
                Text(
                    stringResource(R.string.newtask_args_hint),
                    style = DsTypography.caption,
                    color = colors.textSoft,
                )
            }
            Spacer(Modifier.height(14.dp))
            NeoButton(
                label = stringResource(R.string.newtask_start_action, name.trim().ifBlank { kind }),
                onClick = start,
                tone = NeoButtonTone.Primary,
                enabled = canStart,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Shared name suggestion for both start flows (NewTaskSheet and StartAgentSheet): the kind itself
 * when free, otherwise the first free "<kind>-N" starting at 2, filling gaps (claude, claude-3 ->
 * claude-2). Matching is exact and case-sensitive, the same rule the duplicate checks use.
 */
internal fun suggestedAgentName(agentKind: String, usedNames: Set<String>): String {
    if (agentKind !in usedNames) return agentKind
    var suffix = 2
    while ("$agentKind-$suffix" in usedNames) suffix++
    return "$agentKind-$suffix"
}

/**
 * NeoChip 没有 `enabled` 参数：禁用态用降低的不透明度 + `disabled()` 语义 + onClick 门控表达，
 * 保持原来 FilterChip(enabled = ...) 的观感与行为。
 */
@Composable
private fun TaskChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
    dot: Color? = null,
) {
    NeoChip(
        label = label,
        selected = selected,
        dot = dot,
        onClick = { if (enabled) onClick() },
        modifier = Modifier
            .heightIn(min = 48.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .semantics { if (!enabled) disabled() },
    )
}
