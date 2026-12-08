package dev.herdwatch.ui

import android.content.Context
import android.widget.Toast
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.herdwatch.R
import dev.herdwatch.domain.requiresStandingConfirmation
import dev.herdwatch.domain.AgentCli
import dev.herdwatch.domain.AgentCommand
import dev.herdwatch.ui.design.NeoSheet
import dev.herdwatch.domain.ApprovalScope
import dev.herdwatch.domain.approvalScopeOf
import dev.herdwatch.domain.cliOf
import dev.herdwatch.domain.curatedCommands
import dev.herdwatch.domain.discoverCommands
import dev.herdwatch.domain.replySnippets
import dev.herdwatch.model.Agent
import dev.herdwatch.domain.AgentMode
import dev.herdwatch.domain.detectAgentMode
import dev.herdwatch.model.AgentStatus
import dev.herdwatch.ssh.PaneStreamState
import dev.herdwatch.term.VtRun
import dev.herdwatch.term.VtSnapshot
import dev.herdwatch.ui.SentMessage
import dev.herdwatch.model.Ask
import dev.herdwatch.model.AskConfidence
import dev.herdwatch.model.AskOption
import dev.herdwatch.ui.design.DsElev
import dev.herdwatch.ui.design.DsMotion
import dev.herdwatch.ui.design.DsRadius
import dev.herdwatch.ui.design.DsSpace
import dev.herdwatch.ui.design.DsTypography
import dev.herdwatch.ui.design.LocalDs
import dev.herdwatch.ui.design.NeoButton
import dev.herdwatch.ui.design.NeoChip
import dev.herdwatch.ui.design.NeoButtonTone
import dev.herdwatch.ui.design.NeoCard
import dev.herdwatch.ui.design.NeoDialog
import dev.herdwatch.ui.design.NeoKey
import dev.herdwatch.ui.design.NeoDivider
import dev.herdwatch.ui.design.NeoField
import dev.herdwatch.ui.design.NeoGlyph
import dev.herdwatch.ui.design.NeoIcon
import dev.herdwatch.ui.design.NeoIconButton
import dev.herdwatch.ui.design.NeoLamp
import dev.herdwatch.ui.design.NeoModeTag
import dev.herdwatch.ui.design.NeoMenu
import dev.herdwatch.ui.design.NeoMenuDivider
import dev.herdwatch.ui.design.NeoMenuItem
import dev.herdwatch.ui.design.NeoSpinner
import dev.herdwatch.ui.design.NeoShadowBleed
import dev.herdwatch.ui.design.PageBarSpec
import dev.herdwatch.ui.design.NeoWell
import dev.herdwatch.ui.design.ds
import dev.herdwatch.ui.theme.LocalReducedMotion
import dev.herdwatch.ui.theme.LocalTerminalTokens
import dev.herdwatch.ui.theme.MonoStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import dev.herdwatch.ui.theme.agentStatusColor
import dev.herdwatch.ui.motionMillis
import dev.herdwatch.ui.design.spacing

private val TerminalBackground: Color @Composable get() = LocalTerminalTokens.current.background
private val TerminalText: Color @Composable get() = LocalTerminalTokens.current.text
private val TerminalMuted: Color @Composable get() = LocalTerminalTokens.current.muted
@Composable
fun AgentScreen(
    detail: DetailState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onReconnect: () -> Unit,
    onAutoRefresh: () -> Unit,
    onReadingPaused: (Boolean) -> Unit,
    onLoadMoreHistory: () -> Unit = {},
    /** Same request, but the reader asked for it: retries a failed read instead of staying quiet. */
    onLoadOlder: () -> Unit = onLoadMoreHistory,
    /** Answers whatever selector the pane is drawing (permissions, diffs, pickers). */
    onChooseScreenRow: (ScreenMenu, Int) -> Unit = { _, _ -> },
    onReadingPosition: (String, ReadingPosition) -> Unit,
    onChoose: (AskOption) -> Unit,
    onVerifyOperation: () -> Unit,
    onDraftChange: (String) -> Unit,
    onSendPrompt: (String) -> Unit,
    onSendKeys: (List<String>) -> Unit,
    onSendInput: (String) -> Unit = {},
    /**
     * Literal keystrokes from the invisible IME bridge while this app owns the pane's input.
     * Separate from [onSendInput]: a keystroke is not a composer submission, so it must never
     * stage a draft or record an operation — the pane itself is the editor and echoes the text.
     */
    onTypeIntoPane: (String) -> Unit = {},
    onTypeBytesIntoPane: (ByteArray) -> Unit = {},
    /** Jump to the next agent that needs a person, without going back to the list. */
    onNextAttention: () -> Unit = {},
    /**
     * Literal bytes for the key strip (escape sequences such as Shift+Tab). Separate from
     * [onSendInput] because that one submits a line: appending Enter to `ESC [ Z` would run the
     * half-typed command the mode switch was supposed to protect.
     */
    onSendRawBytes: (String) -> Unit = {},
    onStop: () -> Unit,
    onRename: (String) -> Unit,
    onStartAgent: (() -> Unit)? = null,
    /** The pane's live stream, when one is running. Null keeps the polled snapshot. */
    paneLive: PaneStreamState? = null,
    /** True while our own control stream owns this pane's input. */
    paneControlling: Boolean = false,
    onToggleTakeover: (Boolean) -> Unit = {},
    /** The grid the reader really has, so a controlled pane can be resized to the phone. */
    onPaneViewport: (Int, Int) -> Unit = { _, _ -> },
) {
    val agent = detail.agent ?: return
    val colors = ds()
    var confirmStop by remember(agent.key) { mutableStateOf(false) }
    var renaming by remember(agent.key) { mutableStateOf(false) }
    var menu by remember(agent.key) { mutableStateOf(false) }
    var confirmVerification by remember(agent.key) { mutableStateOf(false) }
    var selecting by remember(agent.key) { mutableStateOf(false) }
    // Ctrl opens a grid of letters instead of latching a modifier: a latch is a mode the reader
    // has to remember, and the next stray tap then sends a control key to a live agent.
    var ctrlSheetOpen by remember(agent.key) { mutableStateOf(false) }
    // Wrapping is on because a phone is narrower than the pane: refusing to wrap cut every long
    // line at the right edge and left the reader with half a screen of text and a gesture they had
    // to discover. What wrapping must not do is re-flow a *box rule* — a 120-column `──────` used
    // to break into several short lines and push everything below it down. Rules are drawn as one
    // clipped line instead (see `isBoxRule`), so text reflows while the frame stays a frame.
    var wrapOutput by rememberSaveable { mutableStateOf(true) }
    // A prompt waiting for an answer is the one thing on a terminal screen that the reader cannot
    // act on by reading, so it gets a visible control instead of a hidden gesture.
    // Derived from `visibleText` below, so the chevron, the mode chip and copy/share describe the
    // screen that is drawn, not an older polled snapshot.
    var optionsOpen by remember(agent.key) { mutableStateOf(false) }
    // Chat is the default reading layout for an agent pane; the terminal layout stays one tap away
    // and is forced whenever the snapshot cannot be segmented honestly.
    // A pane without an agent opens straight into the terminal: there is no turn to read yet.
    // The page a user enters from a list of agents is a session, so it opens as the session: the
    // pane's own screen, typed into directly. 对话 is the reading aid you switch ON, never the thing
    // you have to switch off to get a terminal — an agent page that behaved like a chat window first
    // and a shell second was not an SSH client with extras, it was a different product.
    var commandsOpen by rememberSaveable(agent.key) { mutableStateOf(false) }
    val paneOnly = !agent.hasAgent
    val initialPosition = remember(agent.key) { detail.readingPosition }
    // Not rememberSaveable: a saved value survives process death and comes back attached to a
    // snapshot it was never measured against, so the page reopened parked at the oldest line with
    // "back to bottom" showing. A reading position is a fact about this visit.
    var stickToBottom by remember(agent.key) { mutableStateOf(initialPosition.following) }
    var unseenOutput by remember(agent.key) { mutableStateOf(false) }
    // Bumped when the reader asks to go back to the newest line in terminal mode, where the grid
    // owns its own list state instead of the page's shared scroll state.
    var followTick by remember(agent.key) { mutableLongStateOf(0L) }
    var previousOutput by remember(agent.key) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val accessibility = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager }
    var userPaused by rememberSaveable(agent.key) { mutableStateOf(initialPosition.paused) }
    var accessibilityPaused by remember(agent.key) { mutableStateOf(accessibility.isTouchExplorationEnabled) }
    DisposableEffect(accessibility, agent.key) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled -> accessibilityPaused = enabled }
        accessibility.addTouchExplorationStateChangeListener(listener)
        onDispose { accessibility.removeTouchExplorationStateChangeListener(listener) }
    }
    // Watching without touching. A pane you are reading may be somebody else's work — a hostile-key
    // press sent by accident is not recoverable, so the whole writing surface has one switch.
    var readOnly by rememberSaveable(agent.key) { mutableStateOf(false) }
    var takeoverConfirm by remember { mutableStateOf(false) }
    // Visible lines of the composer: the key bar yields height to a tall draft, never the reverse.
    var composerLines by remember { mutableIntStateOf(1) }
    // The invisible IME endpoint for a controlled pane. Held so a tap on the grid can focus it and
    // raise the keyboard, exactly as the SSH page does with its own bridge.
    var paneInputView by remember(agent.key) { mutableStateOf<TerminalInputView?>(null) }
    // The permission mode an agent's own footer advertises. Recomputed only when the screen text
    // changes, and absent for shells and for any program that does not print one.
    // Scrolling up IS the pause. A separate "pause updates" switch made the user manage a mode
    // before they could read; now leaving the bottom holds the text and returning resumes it.
    val readingAway = !stickToBottom
    val pauseUpdates = userPaused || accessibilityPaused || readingAway
    val autoUpdateStateLabel = stringResource(
        when {
            accessibilityPaused -> R.string.agent_state_talkback_paused
            userPaused || readingAway -> R.string.agent_state_autoupdate_paused
            else -> R.string.agent_state_autoupdate_on
        },
    )
    val wrapStateLabel = stringResource(if (wrapOutput) R.string.agent_state_on else R.string.agent_state_off)
    val replyDescription = stringResource(R.string.agent_cd_reply_to, agent.name)
    val sendDescription = stringResource(R.string.agent_cd_send_to, agent.name)
    val copiedToast = stringResource(R.string.common_copied)
    val copiedScreenToast = stringResource(R.string.agent_toast_copied_screen)
    val arrowUpDescription = stringResource(R.string.agent_cd_arrow_up)
    val arrowDownDescription = stringResource(R.string.agent_cd_arrow_down)
    val arrowLeftDescription = stringResource(R.string.agent_cd_arrow_left)
    val arrowRightDescription = stringResource(R.string.agent_cd_arrow_right)
    // The options sheet is a decision in progress: the screen it was read from must hold still
    // while the reader chooses, exactly as it does for an approval.
    LaunchedEffect(agent.key, pauseUpdates, selecting, optionsOpen) {
        onReadingPaused(pauseUpdates || selecting || optionsOpen)
    }
    val latestRefresh by rememberUpdatedState(onAutoRefresh)
    val currentSending by rememberUpdatedState(detail.sending)
    val currentLoading by rememberUpdatedState(detail.loading)
    val currentPaused by rememberUpdatedState(pauseUpdates || selecting || optionsOpen)
    // The terminal view is the raw screen. Condensing it deleted every `────` and `----` row, so
    // ASCII tables lost their separators in the one view that promises to show what the pane shows.
    // A live stream shows the pane as it moves; a closed, refused or unsupported one leaves the
    // polled snapshot in place. That fallback is not a degraded mode: `pane.read` is still the text
    // approvals are judged on, and the stream never replaces it as evidence.
    // A stream that has connected but not yet painted would replace a readable snapshot with a
    // blank grid - the page flashed empty for a moment on every open. Live output wins only once it
    // actually has something to show; until then the polled snapshot stays on screen.
    val liveSnapshot = paneLive?.snapshot?.takeIf { frame ->
        paneLive.streaming && frame.lines.any { line -> line.runs.any { it.text.isNotBlank() } }
    }
    val liveText = remember(liveSnapshot?.revision) { liveSnapshot?.let(::paneDumpText) }
    val visibleText = remember(detail.text, liveText) { liveText ?: trimTrailingSpaces(detail.text) }
    val screenMenu = remember(visibleText) { parseScreenMenu(visibleText) }
    val agentMode = remember(visibleText, paneOnly) {
        if (paneOnly) null else detectAgentMode(visibleText.lines())
    }
    // A live, painting stream already moves the grid; polling on top of it only spends a round trip.
    val streamHealthy by rememberUpdatedState(liveSnapshot != null && paneLive?.error == null)
    LaunchedEffect(agent.key, detail.text, detail.loadedAt) {
        // The first snapshot on re-entry establishes a baseline; display-only changes must not
        // pretend the remote pane produced output.
        if (detail.loadedAt != null) {
            val changed = previousOutput?.let { it != detail.text } == true
            previousOutput = detail.text
            if (!stickToBottom && changed) unseenOutput = true
        }
    }
    // A working agent is the one case where a three-second gap is visible: the pane is scrolling
    // and the page looks stuck. An idle pane does not deserve a round trip a second, so the cadence
    // follows the status instead of being one compromise number.
    val workingNow by rememberUpdatedState(agent.status == AgentStatus.WORKING)
    // While a draft is being typed the user is watching the prompt for their own characters, so the
    // page pays for a faster cadence only in that window.
    val typingDraft by rememberUpdatedState(detail.draft.isNotEmpty() || detail.sending)
    LaunchedEffect(agent.key) {
        while (true) {
            delay(
                when {
                    typingDraft -> 700L
                    workingNow -> 1_000L
                    else -> 3_000L
                },
            )
            if (!currentSending && !currentLoading && !currentPaused && !streamHealthy) latestRefresh()
        }
    }

    // Read before the page consumes the inset: `windowInsetsPadding(ime)` below zeroes the value
    // for every child, so asking inside the padded box always answered "no keyboard" and the key
    // strip stayed on screen underneath an open keyboard.
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    // The IME inset already includes the nav bar height, so union them instead of stacking
    // padding: the composer must clear the gesture bar when the keyboard is closed.
    // Watching an agent work is a minutes-long activity with no touch input, so the screen stays
    // awake while something is happening or waiting for a decision — not while reading a finished
    // answer with the phone on the desk. Scoped to this page: leaving restores the system default.
    val localView = LocalView.current
    val keepAwake = agent.status == AgentStatus.WORKING || agent.status == AgentStatus.WAITING
    DisposableEffect(keepAwake) {
        localView.keepScreenOn = keepAwake
        onDispose { localView.keepScreenOn = false }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .windowInsetsPadding(
                WindowInsets.statusBars.union(WindowInsets.ime.union(WindowInsets.navigationBars)),
            ),
    ) {
    val compact = maxHeight < 640.dp || LocalDensity.current.fontScale >= 1.3f
    val minimal = maxHeight < 360.dp
    // The layout switch is a header control, not a menu item. Hiding the way back from the
    // terminal inside an overflow menu meant a reader who went to the grid had no visible exit;
    // and the old segmented row only existed while the chat layout was on, so it could switch one
    // way and never the other.
    // The overflow stays reachable even in the minimal landscape header; only the status
    // chrome is allowed to collapse.
    val overflowMenu: @Composable () -> Unit = {
        Box {
            NeoIconButton(
                glyph = NeoGlyph.More,
                onClick = { menu = true },
                contentDescription = stringResource(R.string.agent_cd_more_actions),
            )
            NeoMenu(expanded = menu, onDismissRequest = { menu = false }) {
                // Where this pane lives. It used to sit in the header next to the status word, which
                // at phone width in English pushed the tab into an ellipsis; here it has a full line
                // and it is still one tap away.
                val location = listOfNotNull(
                    agent.hostLabel.takeIf { it.isNotBlank() },
                    (agent.workspaceLabel ?: agent.repo).takeIf { it.isNotBlank() },
                    agent.tabLabel?.takeIf { it.isNotBlank() },
                    agent.paneId,
                ).distinct().joinToString(" · ")
                if (location.isNotBlank()) {
                    Text(
                        location,
                        style = DsTypography.micro,
                        color = colors.textFaint,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(
                            start = DsSpace.l,
                            end = DsSpace.l,
                            top = DsSpace.m,
                            bottom = DsSpace.s,
                        ),
                    )
                }
                NeoMenuItem(
                    label = stringResource(R.string.agent_rename),
                    onClick = { menu = false; renaming = true },
                    enabled = !detail.sending,
                )
                run {
                    NeoMenuItem(
                        label = stringResource(
                            if (wrapOutput) R.string.agent_menu_wrap_off else R.string.agent_menu_wrap_on,
                        ),
                        onClick = { menu = false; wrapOutput = !wrapOutput },
                        modifier = Modifier.semantics { stateDescription = wrapStateLabel },
                    )
                    // The grid scrolls, but the bridge has no cursor: "further back" is always one
                    // more, wider read. Reachable without scrolling first, because a short buffer
                    // never fires the top-of-list request that used to be the only way in.
                    if (!detail.historyEnded) {
                        NeoMenuItem(
                            label = stringResource(R.string.agent_history_more),
                            onClick = { menu = false; onLoadOlder() },
                            enabled = !detail.loading,
                        )
                    }
                }
                NeoMenuDivider()
                // A shell pane is where an agent gets started. Keeping the entry on the pane itself
                // means you never have to leave the screen you are already looking at.
                if (onStartAgent != null) {
                    NeoMenuItem(
                        label = stringResource(R.string.agent_menu_start_agent),
                        icon = NeoGlyph.Play,
                        onClick = { menu = false; onStartAgent() },
                        enabled = detail.canSend,
                    )
                }
                NeoMenuItem(
                    label = stringResource(
                        if (readOnly) R.string.agent_menu_read_only_off else R.string.agent_menu_read_only_on,
                    ),
                    icon = if (readOnly) NeoGlyph.Keyboard else NeoGlyph.Eye,
                    onClick = { menu = false; readOnly = !readOnly },
                )
                // Owning the keyboard is the one action here that takes something away from another
                // client, so it asks first and says exactly what it costs.
                NeoMenuItem(
                    label = stringResource(
                        if (paneControlling) {
                            R.string.agent_menu_takeover_off
                        } else {
                            R.string.agent_menu_takeover_on
                        },
                    ),
                    icon = NeoGlyph.Link,
                    onClick = {
                        menu = false
                        if (paneControlling) onToggleTakeover(false) else takeoverConfirm = true
                    },
                    enabled = !readOnly && (paneLive?.streaming == true || paneControlling),
                )
                NeoMenuItem(
                    label = stringResource(R.string.agent_menu_copy_screen),
                    onClick = {
                        menu = false
                        // "Whole screen" means the whole screen: the condensed form is for the
                        // selection sheet, a bug report needs the blank rows and rules intact.
                        // SGR is dropped because escapes paste as garbage into the next app.
                        clipboard.setText(AnnotatedString(stripAnsi(visibleText)))
                        Toast.makeText(context, copiedScreenToast, Toast.LENGTH_SHORT).show()
                    },
                    enabled = visibleText.isNotBlank(),
                )
                NeoMenuItem(
                    label = stringResource(R.string.agent_menu_select_copy),
                    onClick = {
                        menu = false
                        selecting = true
                    },
                    enabled = visibleText.isNotBlank(),
                )
                NeoMenuItem(
                    label = stringResource(R.string.terminal_share),
                    onClick = {
                        menu = false
                        // Same body as the copy above: the screen as a person reads it, with the
                        // SGR escapes removed so it pastes into a chat intact.
                        val body = condenseScreenText(stripAnsi(visibleText))
                        if (body.isNotBlank()) {
                            val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                                .setType("text/plain")
                                .putExtra(android.content.Intent.EXTRA_TEXT, body)
                            context.startActivity(
                                android.content.Intent.createChooser(
                                    send,
                                    context.getString(R.string.terminal_share),
                                ),
                            )
                        }
                    },
                    enabled = visibleText.isNotBlank(),
                )
                NeoMenuDivider()
                if (!paneOnly) {
                    NeoMenuItem(
                        label = stringResource(R.string.agent_menu_stop),
                        onClick = { menu = false; confirmStop = true },
                        enabled = !detail.sending,
                        danger = true,
                    )
                }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().weight(1f)) {
        // Even in extreme landscape there must be a way back and a visible mode label.
        if (minimal) Row(
            Modifier.fillMaxWidth().padding(horizontal = DsSpace.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NeoIconButton(
                glyph = NeoGlyph.Back,
                onClick = onBack,
                contentDescription = stringResource(R.string.agent_cd_back),
            )
            Text(agent.name, style = DsTypography.headline, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).semantics { heading() })
            NeoModeTag(stringResource(if (paneOnly) R.string.mode_shell_tag else R.string.mode_agent_tag))
            overflowMenu()
        } else Row(
            Modifier.fillMaxWidth()
                .padding(start = PageBarSpec.start, end = PageBarSpec.end, top = PageBarSpec.top),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NeoIconButton(
                glyph = NeoGlyph.Back,
                onClick = onBack,
                contentDescription = stringResource(R.string.agent_cd_back),
            )
            Column(Modifier.weight(1f)) {
                // Same title style as the terminal bar: one page-header size for every pushed page,
                // so moving between an agent and its shell does not change the type ramp.
                Text(agent.name, style = DsTypography.headline, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().semantics { heading() })
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DsSpace.s)) {
                    // No mode tag here: the page says agent or shell in its status word and in the
                    // layout switch below, and the tag was eating the width the breadcrumb needed.
                    val statusWord = if (paneOnly) stringResource(R.string.inbox_pane_shell) else stringResource(agent.status.labelRes)
                    NeoLamp(
                        color = if (paneOnly) (if (detail.hostConnected) colors.ok else colors.warn) else agentStatusColor(agent.status),
                        size = 7.dp,
                        // Decorative: the word beside it already says the status, and a lamp that
                        // also carried the word made TalkBack read it twice per row.
                        modifier = Modifier.clearAndSetSemantics { },
                    )
                    if (paneOnly || agent.status != AgentStatus.IDLE) {
                        Text(
                            statusWord,
                            style = DsTypography.caption,
                            color = colors.textSoft,
                            maxLines = 1,
                        )
                    }
                    if (!compact && !paneOnly && agent.status != AgentStatus.IDLE) {
                        ElapsedLabel(agent.sinceMillis)
                    }
                    // The program's own permission mode, when its footer says it. Read-only on
                    // purpose: this is a fact from the screen, and turning it into a button would
                    // mean sending ⇧Tab at a moment when the person only wanted to look.
                    if (paneControlling) {
                        TakeoverChip(onRelease = { onToggleTakeover(false) })
                    } else if (paneLive?.streaming == true && !readOnly) {
                        // The one thing that makes a desktop-width pane readable on a phone, offered
                        // where the reader can see it instead of buried in the overflow. It asks
                        // first: fitting the width means owning the keyboard for a while.
                        NeoChip(
                            label = stringResource(R.string.agent_fit_phone),
                            selected = false,
                            onClick = { takeoverConfirm = true },
                        )
                    }
                    if (agentMode != null) {
                        ModeChip(agentMode)
                    }
                    // No location here. `status · age · host/workspace/tab` does not fit one line at
                    // phone width in English — the tab was ellipsised away, so the line was paying a
                    // column for a fact nobody could read. The location is one gesture away (back to
                    // the inbox, the panes sheet, or the structure tree, all of which name it), so
                    // this line keeps only what changes: the status word, its age, and the mode.
                }
            }
            NeoIconButton(
                glyph = NeoGlyph.Refresh,
                onClick = onRefresh,
                contentDescription = stringResource(R.string.agent_cd_reread_screen),
                enabled = !detail.loading && !detail.sending,
            )
            overflowMenu()
        }
        // One fixed-height status strip instead of a variable notice stack.
        //
        // Previously every message (offline, stale, error, operation result, "no safe option")
        // added a card above the terminal, so the terminal grew and shrank as the agent's state
        // changed and the page never settled. Now exactly one line is shown, the most actionable
        // one, and the rest live behind the strip's action.
        StatusStrip(
            detail = detail,
            agent = agent,
            userPaused = userPaused,
            readingAway = readingAway,
            accessibilityPaused = accessibilityPaused,
            autoUpdateStateLabel = autoUpdateStateLabel,
            onTogglePause = { userPaused = !userPaused },
            onRefresh = onRefresh,
            onReconnect = onReconnect,
            onVerify = { confirmVerification = true },
        )

        // The layout switch sits on the page surface, not inside the dark well: a light segmented
        // control floating on black read as a piece of another product pasted on top.
        //
        // Terminal mode has no switch row. A terminal is judged on how much of the screen the shell
        // gets, and this row cost a full 48dp band above the grid for a control the reader uses once
        // per visit. The way back to the chat layout lives in the overflow menu.
        // While the reader is scrolled up the chip floats over the well; the content keeps a lane
        // free for it so the last line of output is never covered.
        val chipLane = if (stickToBottom) 0.dp else 56.dp
        NeoWell(
            // Terminal mode goes edge to edge. A rounded card inset from the page edges is a
            // document; the SSH page already paints its shell across the whole screen, and the two
            // pages should feel like the same instrument.
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 0.dp),
            corner = 0.dp,
            fill = TerminalBackground,
        ) {
            // fillMaxHeight, not fillMaxSize: the well is already width-constrained by its parent,
            // and asking for max size here re-measured it at the column's full width, which pushed
            // the whole page past the viewport.
            Column(Modifier.fillMaxWidth().fillMaxHeight()) {
                HorizontalDivider(color = Color.White.copy(alpha = 0.10f))
                // Only states that need a word appear here. "Load older" also lives in the
                // overflow menu: a permanent 40dp band above every terminal is a band the shell
                // does not get, and the grid is what this page is for.
                run {
                    // "This is the earliest the pane has" only earns a band once the reader is
                    // actually at the top looking for more. On a short snapshot the whole content
                    // fits, so a permanent claim of"ended" just consumed a row and read as an error.
                    TerminalHistoryBar(
                        loading = detail.loading && detail.text.isNotBlank(),
                        failed = detail.historyFailed,
                        ended = detail.historyEnded && !stickToBottom,
                        onLoad = onLoadOlder,
                    )
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                        // A live stream already has something to draw while the first polled
                        // snapshot is still in flight, so the spinner must not cover it.
                        if (detail.text.isBlank() && detail.loading && liveText == null) {
                            Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                NeoSpinner(Modifier.size(20.dp), color = TerminalMuted)
                                Text(stringResource(R.string.agent_reading_screen), color = TerminalMuted)
                            }
                        } else {
                            // A pane is a terminal, so it is drawn as one: fixed cells, no re-flow,
                            // the same ink as the SSH page. The old wrapped Text inside a padded
                            // column re-flowed column-aligned output and read as a document.
                            TerminalDump(
                                text = visibleText,
                                modifier = Modifier.padding(bottom = chipLane),
                                fontSize = TerminalUiState.DEFAULT_FONT_SIZE,
                                wrap = wrapOutput,
                                followTick = followTick,
                                onStickToBottom = { following ->
                                    stickToBottom = following
                                    if (following) unseenOutput = false
                                },
                                onReachedTop = onLoadMoreHistory,
                                // Long press + drag for the arrows. There is no double-tap Tab here: a
                                // habitual second tap typed Tab into the agent's prompt, and the key
                                // bar already has Tab.
                                // Releasing a long press without moving opens the selection sheet,
                                // which is where copying lived before the grid took the gesture.
                                onArrow = if (readOnly) null else ({ arrow -> onSendKeys(listOf(arrow)) }),
                                onLongPress = { selecting = true },
                                // While we own the input, a plain tap means "type": focus the IME
                                // bridge instead of leaving the reader without a keyboard. The
                                // long-press gesture above keeps its meaning.
                                onTap = if (paneControlling && !readOnly) ({ paneInputView?.requestInput() }) else null,
                                onViewport = onPaneViewport,
                            )
                        }
                        if (detail.loading && detail.text.isNotBlank()) {
                            NeoSpinner(Modifier.align(Alignment.TopEnd).padding(12.dp).size(16.dp), color = TerminalMuted)
                        }
                        Box(Modifier.align(Alignment.BottomCenter).padding(DsSpace.s)) {
                            BackToBottomChip(
                                visible = !stickToBottom,
                                unseen = unseenOutput,
                                onClick = {
                                    stickToBottom = true
                                    unseenOutput = false
                                    followTick++
                                },
                            )
                        }
                        // The same invisible IME endpoint the SSH page uses: the pane draws the
                        // real cursor and echo, so a second visible input box would only duplicate
                        // what the terminal already shows. Mounted only while we own the input.
                        if (paneControlling) {
                            AndroidView(
                                factory = { context -> TerminalInputView(context).also { paneInputView = it } },
                                update = { view ->
                                    view.isEnabled = !readOnly
                                    view.onBytes = { out ->
                                        if (paneInputIsPlainText(out)) onTypeIntoPane(out)
                                        else onTypeBytesIntoPane(out.toByteArray(Charsets.UTF_8))
                                    }
                                    view.applicationCursorKeys = { paneLive?.snapshot?.applicationCursorKeys == true }
                                    view.bracketedPaste = { paneLive?.snapshot?.bracketedPaste == true }
                                    // A different pane must not inherit the previous pane's shadow
                                    // line or a commit the keyboard queued for it.
                                    if (view.tag != agent.key) {
                                        view.tag = agent.key
                                        view.resetSession()
                                    }
                                    paneInputView = view
                                },
                                // A transport, not content: TalkBack must not stop on an invisible editor.
                                modifier = Modifier.align(Alignment.BottomStart).size(1.dp).alpha(0.01f).clearAndSetSemantics { },
                            )
                        }
                    }
                }
            }
        }

        // Layout contract for this page (do not "simplify" it):
        //   BoxWithConstraints { Column(fillMaxSize) {
        //       Column(weight(1f)) { header; traversal; status strip; NeoWell(weight(1f)) }
        //       Column(dock)   // measured, never weighted
        //   } }
        // The dock must be the SECOND CHILD of the outer Column. When it ended up a sibling of that
        // Column inside the Box, Compose drew it first at the top-left and the weighted body took the
        // full height, so the composer covered the status bar. Keep the braces exactly as they are.
        Column(
            Modifier.fillMaxWidth().background(colors.base).padding(horizontal = spacing().gutter),
        ) {
            // The decision lives in the flow, not behind a button: the question, the exact words
            // the agent used, and every option stay on screen until answered. A bottom sheet hid
            // the very characters an approval is about, which is why it needed a second door back.
            // It also stays while the keyboard is up: hiding it there took the answer away exactly
            // when the reader was typing one.
            AnimatedVisibility(
                visible = detail.ask != null,
                enter = fadeIn(tween(motionMillis(160))) + expandVertically(tween(motionMillis(200))),
                exit = fadeOut(tween(motionMillis(120))) + shrinkVertically(tween(motionMillis(160))),
            ) {
                val ask = detail.ask ?: return@AnimatedVisibility
                DecisionCard(
                    ask = ask,
                    sending = detail.sending,
                    // With the keyboard up the card, the keys and the composer together were taller
                    // than the space above the IME, so the composer sat under the keyboard: the
                    // reader could type but not see what they typed. Collapsed, the card keeps the
                    // question and a way back to the options.
                    collapsed = typing,
                    onExpand = { optionsOpen = true },
                    enabled = detail.canChoose && !readOnly,
                    blockedReason = detail.error ?: detail.operationNotice ?: when {
                        detail.truncated -> stringResource(R.string.agent_blocked_truncated)
                        detail.operationUncertain -> stringResource(R.string.agent_blocked_unverified)
                        !detail.canChoose && !detail.sending -> stringResource(R.string.agent_blocked_cannot_approve)
                        else -> null
                    },
                    onChoose = onChoose,
                    modifier = Modifier.padding(top = DsSpace.s),
                )
            }
            // The key bar is part of the terminal mode, not a switch: in 终端 you are driving a
            // shell, and the keys a shell needs are always the same. In 对话 there is nothing to
            // send keys to, so the bar is simply absent.
            AnimatedVisibility(!readOnly && keyBarRows(typing, compact, composerLines) > 0) {
                Column {
                    // Same key material as the terminal key bar: NeoKey, not an outlined Material
                    // button, so a thumb learns one key shape across both pages. Two fixed rows
                    // instead of one sideways strip — scrolling hid y/n/Enter, the keys you need
                    // most when an agent asks a question.
                    // Lifted keys need their shadow's own room: at a 4dp gap the next key painted
                    // over the previous key's highlight and the row looked clipped.
                    Column(
                        Modifier.padding(vertical = NeoShadowBleed),
                        verticalArrangement = Arrangement.spacedBy(NeoShadowBleed + 2.dp),
                    ) {
                        // A shell has no y/n question to answer, so its second row carries the keys a
                        // shell actually needs: interrupts, EOF, suspend.
                        // With the keyboard up the second row is dropped: the terminal has half the
                        // screen left, and those keys still need a way to reach them without
                        // dismissing the keyboard. Escape and the arrows are the ones a shell needs
                        // while a line is being typed.
                        (if (typing) {
                            listOf(listOf("Esc" to "esc", "⇧Tab" to "__shift_tab", "^C" to "ctrl-c", "⌫" to "__backspace", "↑" to "up", "↓" to "down", "←" to "left", "→" to "right"))
                        } else {
                            listOf(
                            listOf("Esc" to "esc", "⇧Tab" to "__shift_tab", "Tab" to "tab", "⌫" to "__backspace", "↑" to "up", "↓" to "down", "←" to "left", "→" to "right"),
                            if (paneOnly) {
                                listOf("Ctrl" to "__ctrl", "^C" to "ctrl-c", "^D" to "ctrl-d", "PgUp" to "__page_up", "PgDn" to "__page_down", "Enter" to "enter")
                            } else {
                                // 中断 rides in the same row: on its own full-width line it cost a
                                // whole extra row of terminal output for one button.
                                listOf(
                                    "Ctrl" to "__ctrl",
                                    "y" to "y",
                                    "n" to "n",
                                    "Enter" to "enter",
                                    stringResource(R.string.agent_stop_short) to "__stop",
                                )
                            },
                            )
                        }).forEach { row ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(NeoShadowBleed),
                            ) {
                                row.forEach { (label, key) ->
                                    Box(
                                        Modifier.weight(1f).semantics {
                                            when (key) {
                                                "up" -> contentDescription = arrowUpDescription
                                                "down" -> contentDescription = arrowDownDescription
                                                "left" -> contentDescription = arrowLeftDescription
                                                "right" -> contentDescription = arrowRightDescription
                                            }
                                        },
                                    ) {
                                        NeoKey(
                                            label = label,
                                            onPress = {
                                                when (key) {
                                                    "__stop" -> confirmStop = true
                                                    "__ctrl" -> ctrlSheetOpen = true
                                                    // Escape sequences go in as literal bytes through
                                                    // pane.send_input: the bridge's key vocabulary has
                                                    // no name for them, and a terminal sends bytes.
                                                    "__shift_tab" -> onSendRawBytes("\u001B[Z")
                                                    "__backspace" -> onSendRawBytes("\u007F") // Del: backspace is a control byte, never a printable one.
                                                    "__page_up" -> onSendRawBytes("\u001B[5~")
                                                    "__page_down" -> onSendRawBytes("\u001B[6~")
                                                    else -> onSendKeys(listOf(key))
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth(),
                                            stretch = true,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // The composer never steps aside. It used to hide while an ask was pending, which left
            // the page without a send control the moment the keyboard came up; the options above and
            // this field can both be on screen, and Send answers whichever one the reader chooses.
            // A disabled Send button with no reason reads as a broken app. One line under the field
            // says which of the three blocks is in the way, so nobody sits typing into a composer
            // that silently refuses to submit.
            val sendHint = when {
                detail.draft.isBlank() || detail.canSend -> null
                detail.hostConnecting -> R.string.agent_send_blocked_connecting
                !detail.hostConnected -> R.string.agent_send_blocked_offline
                detail.canVerifyOperation -> R.string.agent_send_blocked_verify
                else -> R.string.agent_send_blocked_busy
            }
            if (readOnly) {
                // Silent watcher: the composer and the keys are gone, and one bar says why so the
                // page never looks broken and the way back is a tap away.
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = DsSpace.s, vertical = DsSpace.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DsSpace.s),
                ) {
                    NeoIcon(glyph = NeoGlyph.Eye, tint = colors.textSoft)
                    Text(
                        stringResource(R.string.agent_read_only_banner),
                        style = DsTypography.caption,
                        color = colors.textSoft,
                        modifier = Modifier.weight(1f),
                    )
                    NeoButton(
                        label = stringResource(R.string.agent_read_only_resume),
                        onClick = { readOnly = false },
                        tone = NeoButtonTone.Quiet,
                        compact = true,
                    )
                }
            } else Column(Modifier.fillMaxWidth()) {
            // Answering a queue used to mean back -> scroll -> hunt -> open, once per agent. The
            // page already knows who else is waiting; offer that one and nothing when nobody is.
            detail.nextAttention?.let { next ->
                NeoChip(
                    label = stringResource(R.string.agent_next_attention, next.name),
                    selected = false,
                    onClick = onNextAttention,
                    modifier = Modifier.padding(start = DsSpace.m, bottom = DsSpace.xs),
                )
            }
            if (sendHint != null && !paneControlling) {
                Text(
                    stringResource(sendHint),
                    style = DsTypography.caption,
                    color = colors.textSoft,
                    modifier = Modifier.padding(start = DsSpace.m, bottom = DsSpace.xxs),
                )
            }
            // Controlling means the keyboard types straight into the pane: a second input box
            // would duplicate the terminal's own echo and split the reader's attention between
            // two cursors. One caption line replaces the composer — shorter than it, so the grid
            // gains room instead of losing it.
            if (paneControlling) {
                Text(
                    stringResource(R.string.agent_pane_direct_hint),
                    style = DsTypography.caption,
                    color = colors.textSoft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().padding(start = DsSpace.m, top = DsSpace.xs, bottom = DsSpace.s),
                )
            } else NeoWell(
                Modifier.fillMaxWidth().padding(bottom = DsSpace.xs),
                corner = DsRadius.control,
            ) {
                Row(
                    // The well draws its highlight just inside its own edge. The controls used to
                    // sit on top of it (`end = xs`), which cut the bright edge off behind the send
                    // button and made the field look like it had a notch.
                    Modifier.fillMaxWidth().padding(start = DsSpace.l, end = DsSpace.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicTextField(
                        value = detail.draft,
                        onValueChange = onDraftChange,
                        // A command line answers Enter. Sending only on the button meant the one
                        // gesture every terminal teaches you — type, press Enter — did nothing here.
                        // A shell command is not prose. The IME capitalised the first letter and
                        // autocorrect rewrote words, so `echo hi` arrived as "Echo hi"; an ASCII,
                        // uncorrected field is the only one that types what the finger typed.
                        keyboardOptions = KeyboardOptions(
                            imeAction = ImeAction.Send,
                            keyboardType = KeyboardType.Ascii,
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                        ),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (!readOnly && detail.draft.isNotBlank() && detail.canSend) onSendInput(detail.draft)
                            },
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .padding(vertical = DsSpace.m)
                            .semantics { contentDescription = replyDescription }
                            // A hardware Enter is not an IME action, so it needs its own path or a
                            // physical keyboard (and `adb shell input keyevent 66`) types nothing.
                            .onPreviewKeyEvent { event ->
                                val isEnter = event.key == Key.Enter || event.key == Key.NumPadEnter
                                if (isEnter && event.type == KeyEventType.KeyDown && !event.isShiftPressed) {
                                    if (!readOnly && detail.draft.isNotBlank() && detail.canSend) onSendInput(detail.draft)
                                    true
                                } else {
                                    false
                                }
                            },
                        textStyle = DsTypography.body.copy(color = colors.text),
                        cursorBrush = SolidColor(colors.accent),
                        // A draft is prose: it starts on one line and grows to four as it wraps,
                        // even with the keyboard up. `compact` is about available height, and using
                        // it here meant the keyboard — open exactly while typing — collapsed the
                        // composer to one visible line. The terminal layout stays one line because
                        // there the field is a command line, not a message.
                        minLines = 1,
                        maxLines = composerMaxLines(paneOnly),
                        onTextLayout = { composerLines = it.lineCount },
                        decorationBox = { inner ->
                            if (detail.draft.isEmpty()) Text(
                                stringResource(
                                    when {
                                        // A shell pane takes a command; an agent pane takes text
                                        // for whatever prompt box its TUI is drawing.
                                        paneOnly -> R.string.agent_input_placeholder
                                        else -> R.string.agent_pane_placeholder
                                    },
                                ),
                                style = DsTypography.body,
                                color = colors.textFaint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            inner()
                        },
                    )
                    // The options chevron only exists while the TUI draws a menu. Reserving its
                    // slot either way keeps the send button from sliding sideways under the
                    // thumb that was already on it.
                    Box(Modifier.width(48.dp + DsSpace.s)) {
                        if (screenMenu != null) {
                            NeoIconButton(
                                glyph = NeoGlyph.ChevronDown,
                                contentDescription = stringResource(R.string.agent_menu_options),
                                onClick = { optionsOpen = true },
                                modifier = Modifier.padding(end = DsSpace.s),
                            )
                        }
                    }
                    run {
                        // A slash command is something you type TO the agent, so it belongs in both
                        // modes: hiding it in chat meant switching model required leaving the view
                        // you read in. The list comes from the pane this agent is painting (see
                        // AgentCommandCatalog); the button only fills the composer, never sends.
                        NeoIconButton(
                            glyph = NeoGlyph.Command,
                            contentDescription = stringResource(R.string.agent_commands),
                            onClick = { commandsOpen = true },
                            modifier = Modifier.padding(end = DsSpace.s),
                        )
                    }
                    NeoButton(
                        label = stringResource(
                            when {
                                paneOnly -> R.string.agent_run
                                else -> R.string.agent_pane_send
                            },
                        ),
                        onClick = { onSendInput(detail.draft) },
                        tone = NeoButtonTone.Primary,
                        enabled = !readOnly && detail.draft.isNotBlank() && detail.canSend,
                        compact = true,
                        modifier = Modifier
                            .padding(vertical = DsSpace.xs)
                            .semantics { contentDescription = sendDescription },
                    )
                }
            }
            }
        }
    }
    }
    // Keep the sheet mounted even if the menu disappears underneath it. Closing it silently mid
    // choice looks like the tap was ignored, and the reader never learns why.
    if (optionsOpen) {
        ScreenMenuSheet(
            menu = screenMenu,
            onChoose = { index ->
                optionsOpen = false
                screenMenu?.let { onChooseScreenRow(it, index) }
            },
            onDismiss = { optionsOpen = false },
        )
    }
    if (ctrlSheetOpen) {
        CtrlSheet(
            onSend = { letter ->
                ctrlSheetOpen = false
                onSendKeys(listOf("ctrl-$letter"))
            },
            onDismiss = { ctrlSheetOpen = false },
        )
    }
    if (selecting) SelectionSheet(condenseScreenText(stripAnsi(visibleText)), resetKey = agent.key, onOpenLink = { link ->
        openLink(context, link)
    }, onCopy = {
        clipboard.setText(AnnotatedString(it))
        Toast.makeText(context, copiedToast, Toast.LENGTH_SHORT).show()
    }, onDismiss = { selecting = false })
    if (commandsOpen) {
        val cli = cliOf(agent.kind)
        val discovered = remember(visibleText) { discoverCommands(visibleText) }
        CommandSheet(
            cli = cli,
            discovered = discovered,
            curated = curatedCommands(cli),
            replies = if (paneOnly) emptyList() else replySnippets(),
            onPick = { text ->
                commandsOpen = false
                onDraftChange(if (detail.draft.isBlank()) text else detail.draft.trimEnd() + " " + text)
            },
            onDismiss = { commandsOpen = false },
        )
    }
    if (confirmVerification) {
        NeoDialog(
            onDismissRequest = { confirmVerification = false },
            title = stringResource(R.string.agent_confirm_verify_title),
            subtitle = stringResource(R.string.agent_confirm_verify_body),
            confirmLabel = stringResource(R.string.agent_confirm_verify_action),
            onConfirm = { confirmVerification = false; onVerifyOperation() },
            dismissLabel = stringResource(R.string.agent_confirm_verify_dismiss),
            confirmEnabled = detail.canVerifyOperation,
        )
    }
    if (takeoverConfirm) {
        NeoDialog(
            onDismissRequest = { takeoverConfirm = false },
            title = stringResource(R.string.agent_takeover_title),
            subtitle = stringResource(R.string.agent_takeover_body),
            confirmLabel = stringResource(R.string.agent_takeover_confirm),
            onConfirm = { takeoverConfirm = false; onToggleTakeover(true) },
            dismissLabel = stringResource(R.string.agent_takeover_cancel),
        )
    }
    if (renaming) {
        var value by remember(agent.key) { mutableStateOf(agent.name) }
        NeoDialog(
            onDismissRequest = { renaming = false },
            title = stringResource(R.string.agent_rename_title),
            confirmLabel = stringResource(R.string.common_save),
            onConfirm = { onRename(value.trim()); renaming = false },
            dismissLabel = stringResource(R.string.common_cancel),
            confirmEnabled = value.isNotBlank() && value.trim() != agent.name,
        ) {
            NeoField(
                value = value,
                onValueChange = { value = it.take(40) },
                label = stringResource(R.string.agent_rename_label),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    if (confirmStop) {
        NeoDialog(
            onDismissRequest = { confirmStop = false },
            title = stringResource(R.string.agent_confirm_stop_title, agent.name),
            subtitle = stringResource(R.string.agent_confirm_stop_body, agent.hostLabel, agent.paneId),
            confirmLabel = stringResource(R.string.agent_stop),
            onConfirm = { confirmStop = false; onStop() },
            dismissLabel = stringResource(R.string.common_cancel),
            destructive = true,
            confirmEnabled = detail.canSend,
        )
    }
}


/**
 * The only status line on the page: one row, one message, one action.
 *
 * Priority is deliberate — an error outranks an uncertain operation result, which outranks
 * staleness, which outranks the reading clock. Everything else stays reachable (refresh, pause,
 * reconnect, verify) without ever changing the height of the terminal below.
 */
@Composable
private fun StatusStrip(
    detail: DetailState,
    agent: Agent,
    userPaused: Boolean,
    readingAway: Boolean,
    accessibilityPaused: Boolean,
    autoUpdateStateLabel: String,
    onTogglePause: () -> Unit,
    onRefresh: () -> Unit,
    onReconnect: () -> Unit,
    onVerify: () -> Unit,
) {
    val colors = ds()
    val error = detail.error
    val notice = detail.operationNotice
    val lamp: Color
    val message: String
    var action: (@Composable () -> Unit)? = null
    // A message about the screen never appears without a way forward: Reread while the host is
    // reachable, Reconnect while it is not.
    val recoveryAction: @Composable () -> Unit = {
        if (detail.hostConnected) {
            NeoButton(
                label = stringResource(R.string.agent_reread),
                onClick = onRefresh,
                tone = NeoButtonTone.Ghost,
                enabled = !detail.loading,
                compact = true,
            )
        } else {
            NeoButton(
                label = stringResource(
                    if (detail.hostConnecting) R.string.agent_reconnecting else R.string.common_reconnect,
                ),
                onClick = onReconnect,
                tone = NeoButtonTone.Ghost,
                enabled = !detail.hostConnecting,
                compact = true,
            )
        }
    }
    when {
        error != null -> {
            lamp = colors.danger
            message = error
            action = recoveryAction
        }

        notice != null -> {
            lamp = if (detail.operationUncertain) colors.warn else colors.ok
            message = notice
            if (detail.canVerifyOperation) action = {
                NeoButton(
                    label = stringResource(R.string.agent_verify_remote),
                    onClick = onVerify,
                    tone = NeoButtonTone.Ghost,
                    compact = true,
                )
            }
        }

        !detail.hostConnected -> {
            lamp = colors.warn
            message = stringResource(R.string.agent_host_disconnected, agent.hostLabel)
            action = {
                NeoButton(
                    label = stringResource(
                        if (detail.hostConnecting) R.string.agent_reconnecting else R.string.agent_reconnect_and_read,
                    ),
                    onClick = onReconnect,
                    tone = NeoButtonTone.Ghost,
                    enabled = !detail.hostConnecting,
                    compact = true,
                )
            }
        }

        detail.stale -> {
            lamp = colors.warn
            message = stringResource(R.string.agent_evidence_not_synced)
            // The message used to be a dead end: evidence stays suspect until something re-reads
            // it, and while the reader has scrolled away nothing polls. Give it the same action the
            // error branch has.
            action = recoveryAction
        }

        accessibilityPaused -> {
            lamp = colors.textFaint
            message = stringResource(R.string.agent_pause_talkback)
        }

        // A restored reading bookmark can carry a pause from an older version. Without this branch
        // the page simply stopped refreshing with no control to start it again. `readingAway` is
        // deliberately not shown here: returning to the bottom is its own resume.
        userPaused -> {
            lamp = colors.textFaint
            message = autoUpdateStateLabel
            action = {
                NeoButton(
                    label = stringResource(R.string.agent_resume_updates),
                    onClick = onTogglePause,
                    tone = NeoButtonTone.Ghost,
                    compact = true,
                )
            }
        }

        else -> return
    }
    Row(
        Modifier.fillMaxWidth().padding(start = DsSpace.m, end = DsSpace.m, top = DsSpace.xs, bottom = DsSpace.xxs),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(DsSpace.s),
    ) {
        NeoLamp(color = lamp, size = 6.dp, modifier = Modifier.padding(top = 3.dp).clearAndSetSemantics { })
        Text(
            message,
            style = DsTypography.caption,
            color = if (error != null) colors.danger else colors.textSoft,
            // A failed read used to be cut to a single line, so the reason ("host closed the
            // connection: timeout") was exactly the part that never made it on screen.
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        action?.invoke()
    }
}


/**
 * The decision, in the conversation flow.
 *
 * Shape borrowed from the way agent CLIs ask on a desktop: a title line, the literal question, the
 * risk if the parser found one, then one row per option with its scope written out. Nothing here is
 * collapsed by default — an approval is the one thing on this page that must be read before acting.
 * A quiet footer offers the raw screen for anyone who wants to check the characters themselves.
 */
@Composable
private fun DecisionCard(
    ask: Ask,
    sending: Boolean,
    enabled: Boolean,
    blockedReason: String?,
    onChoose: (AskOption) -> Unit,
    collapsed: Boolean = false,
    onExpand: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = ds()
    NeoCard(
        modifier = modifier.fillMaxWidth(),
        depth = DsElev.rest,
        corner = DsRadius.control,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(DsSpace.m),
            verticalArrangement = Arrangement.spacedBy(DsSpace.s),
        ) {
            if (collapsed) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DsSpace.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.agent_need_decision),
                            style = DsTypography.caption,
                            color = colors.accent,
                        )
                        Text(
                            ask.question,
                            style = DsTypography.body,
                            color = colors.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    NeoButton(
                        label = stringResource(R.string.agent_view_options),
                        onClick = onExpand,
                        tone = NeoButtonTone.Quiet,
                        compact = true,
                    )
                }
            } else {
                DecisionPrompt(ask)
                ApprovalActions(ask, sending, enabled, blockedReason, onChoose)
            }
        }
    }
}

@Composable
private fun DecisionPrompt(ask: Ask) {
    val colors = ds()
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DsSpace.s),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DsSpace.s)) {
            Text(
                stringResource(R.string.agent_need_decision),
                style = DsTypography.caption,
                color = colors.accent,
                modifier = Modifier.semantics { heading() },
            )
            if (ask.confidence != AskConfidence.HIGH) Text(
                stringResource(R.string.agent_recognition_unverified),
                style = DsTypography.caption,
                color = colors.textSoft,
            )
        }
        SelectionContainer { Text(ask.question, style = DsTypography.headline, color = colors.text) }
        ask.risk?.let { risk ->
            Row(horizontalArrangement = Arrangement.spacedBy(DsSpace.s), verticalAlignment = Alignment.Top) {
                NeoIcon(
                    NeoGlyph.Warning,
                    modifier = Modifier.padding(top = DsSpace.xxs).size(14.dp),
                    tint = colors.danger,
                    contentDescription = null,
                )
                Text(risk, style = DsTypography.caption, color = colors.text, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ApprovalActions(ask: Ask, sending: Boolean, enabled: Boolean, blockedReason: String?, onChoose: (AskOption) -> Unit) {
    val colors = ds()
    var pendingStanding by remember(ask) { mutableStateOf<AskOption?>(null) }
    val request: (AskOption) -> Unit = { option ->
        if (requiresStandingConfirmation(option)) pendingStanding = option else onChoose(option)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DsSpace.s)) {
        NeoDivider()
        Text(
            stringResource(R.string.agent_choose_action),
            style = DsTypography.caption,
            color = colors.textFaint,
            modifier = Modifier.semantics { heading() },
        )
        // Keep every option visible, including multiple ALLOW choices with different scopes.
        ask.options.forEach { option ->
            val scope = approvalScopeOf(option)
            ApprovalOption(
                label = if (sending && option == ask.allow) stringResource(R.string.agent_submitting) else option.label,
                scopeLabel = when (scope) {
                    ApprovalScope.ONCE -> stringResource(R.string.agent_scope_once)
                    ApprovalScope.SESSION -> stringResource(R.string.agent_scope_session)
                    ApprovalScope.STANDING -> stringResource(R.string.agent_scope_standing)
                    ApprovalScope.DENY, ApprovalScope.OTHER -> null
                },
                danger = requiresStandingConfirmation(option),
                enabled = enabled,
            ) { request(option) }
        }
        Text(blockedReason ?: stringResource(R.string.agent_approval_review_hint), style = DsTypography.caption, color = colors.textSoft)
    }
    pendingStanding?.let { option ->
        NeoDialog(
            onDismissRequest = { pendingStanding = null },
            title = stringResource(R.string.agent_standing_title),
            subtitle = stringResource(R.string.agent_standing_body, option.label),
            confirmLabel = stringResource(R.string.agent_standing_confirm),
            onConfirm = { pendingStanding = null; onChoose(option) },
            dismissLabel = stringResource(R.string.common_cancel),
            destructive = true,
            confirmEnabled = enabled,
        )
    }
}

/**
 * Full-width approval choice: the whole label must stay readable, so this is a lifted quiet slab
 * rather than a [NeoButton], which can only show one ellipsised line. Standing (long-lived)
 * authorisations keep the danger ink; everything else is text — no accent is added to approving.
 */
@Composable
private fun ApprovalOption(
    label: String,
    scopeLabel: String?,
    danger: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = ds()
    NeoCard(
        modifier = modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
        depth = if (enabled) DsElev.soft else DsElev.flat,
        onClick = if (enabled) onClick else null,
    ) {
        Row(
            Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(horizontal = DsSpace.l, vertical = DsSpace.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DsSpace.s),
        ) {
            Text(
                label,
                style = DsTypography.bodyStrong,
                color = when {
                    !enabled -> colors.textFaint
                    danger -> colors.danger
                    else -> colors.text
                },
                modifier = Modifier.weight(1f),
            )
            // Three buttons that say "Yes" in three different lifetimes are the one place where a
            // missing word costs the user something permanent.
            if (scopeLabel != null) {
                Text(
                    scopeLabel,
                    style = DsTypography.micro,
                    color = when {
                        !enabled -> colors.textFaint
                        danger -> colors.danger
                        else -> colors.textSoft
                    },
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * A screen read with SGR is padded and full of holes: every row is padded to the PTY width and a
 * TUI leaves blank rows between its blocks. Copying that verbatim gives a page of spaces with a
 * sentence in the middle, so runs of blank lines collapse to one and trailing padding goes.
 */
internal fun condenseScreenText(text: String): String {
    val out = ArrayList<String>(text.length / 40 + 4)
    var blanks = 0
    var rules = 0
    for (raw in text.lines()) {
        val line = raw.trimEnd()
        val rule = line.length >= 8 && line.all { it in "─━═┄┈-—_ " }
        if (line.isBlank()) {
            blanks++
            if (blanks > 1) continue
            out.add("")
            rules = 0
            continue
        }
        if (rule) {
            // A TUI draws its frame with dozens of rule rows; one is a separator, twenty is a wall.
            rules++
            if (rules > 1) continue
        } else {
            blanks = 0
            rules = 0
        }
        out.add(line)
    }
    return out.joinToString("\n").trim()
}

@Composable
private fun SelectionSheet(
    text: String,
    resetKey: Any,
    onCopy: (String) -> Unit,
    onOpenLink: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    // Keyed on the page, not on the text: the transcript is polled, and re-keying on every new
    // line reset the state on each refresh, wiping the selection mid-drag. The sheet keeps the
    // snapshot it opened with, so the offsets it copies always index the string it shows.
    var value by remember(resetKey) { mutableStateOf(TextFieldValue(text)) }
    val snapshot = value.text
    val selection = value.selection
    val selected = if (!selection.collapsed) snapshot.substring(selection.min.coerceIn(0, snapshot.length), selection.max.coerceIn(0, snapshot.length)) else ""
    val terminal = LocalTerminalTokens.current
    // The picker is drawn on the terminal material, so the design palette is remapped to the
    // terminal inks for everything inside it: a chassis-dark label on a dark well would be
    // unreadable in the light theme. Layout, callbacks and gating are unchanged.
    val colors = ds().copy(
        baseRaised = terminal.background,
        well = terminal.background,
        text = terminal.text,
        textSoft = terminal.muted,
        textFaint = terminal.muted,
        accent = terminal.accent,
    )
    CompositionLocalProvider(LocalDs provides colors) {
        Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Column(
                Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.88f)
                    .background(terminal.background, RoundedCornerShape(DsRadius.card))
                    .padding(DsSpace.m),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.agent_select_copy_title), style = DsTypography.title, color = colors.text, modifier = Modifier.weight(1f))
                    NeoButton(
                        label = stringResource(R.string.agent_select_all),
                        onClick = { value = value.copy(selection = TextRange(0, snapshot.length)) },
                        tone = NeoButtonTone.Ghost,
                        compact = true,
                    )
                    NeoButton(
                        label = stringResource(R.string.common_copy),
                        onClick = { onCopy(selected) },
                        tone = NeoButtonTone.Ghost,
                        compact = true,
                        enabled = selected.isNotEmpty(),
                    )
                    NeoButton(
                        label = stringResource(R.string.common_close),
                        onClick = onDismiss,
                        tone = NeoButtonTone.Ghost,
                        compact = true,
                    )
                }
                Text(stringResource(R.string.agent_selection_hint), style = DsTypography.caption, color = colors.textSoft)
                // Same reason as the terminal sheet: a link on the screen is what the screen is
                // about, and selecting it by hand on a phone is not a reasonable price.
                val links = remember(snapshot) { urlsIn(snapshot) }
                if (links.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().padding(top = DsSpace.xs),
                        verticalArrangement = Arrangement.spacedBy(DsSpace.xs),
                    ) {
                        links.forEach { link ->
                            NeoButton(
                                label = link,
                                onClick = { onDismiss(); onOpenLink(link) },
                                tone = NeoButtonTone.Quiet,
                                compact = true,
                                icon = NeoGlyph.Link,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(DsSpace.s))
                // Open at the end of the screen: the newest thing the agent printed is the reason
                // anybody opens this, and the top of a PTY snapshot is usually the oldest.
                Box(
                    Modifier.weight(1f).fillMaxWidth()
                        .verticalScroll(rememberScrollState(initial = Int.MAX_VALUE))
                        .padding(DsSpace.s),
                ) {
                    BasicTextField(value = value, onValueChange = { value = it }, readOnly = true, modifier = Modifier.fillMaxWidth(), textStyle = MonoStyle.copy(color = colors.text), cursorBrush = SolidColor(Color.Transparent))
                }
            }
        }
    }
}

/** Floating "back to bottom" affordance. Kept at file level so it is not lexically inside a ColumnScope. */
@Composable
private fun BackToBottomChip(visible: Boolean, unseen: Boolean, onClick: () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(motionMillis(140))) + scaleIn(tween(motionMillis(160)), initialScale = 0.92f),
        exit = fadeOut(tween(motionMillis(110))) + scaleOut(tween(motionMillis(120)), targetScale = 0.92f),
    ) {
        // A solid chip, not a quiet button. The quiet tone is a transparent surface meant to sit on
        // the page chassis; floating over terminal output it let the text underneath read through
        // the label, so the control looked like a rendering glitch.
        Row(
            Modifier
                .shadow(8.dp, CircleShape)
                .clip(CircleShape)
                .background(TerminalBackground)
                .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                .clickable(role = Role.Button, onClick = onClick)
                .defaultMinSize(minHeight = 48.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DsSpace.xs),
        ) {
            NeoIcon(NeoGlyph.ArrowDownToLine, modifier = Modifier.size(14.dp), tint = TerminalText, contentDescription = null)
            Text(
                text = if (unseen) stringResource(R.string.agent_back_to_bottom_new) else stringResource(R.string.agent_back_to_bottom),
                style = DsTypography.caption,
                color = TerminalText,
                maxLines = 1,
            )
        }
    }
}

/**
 * The elapsed clock on the status line.
 *
 * It ticks inside this one label: reading a clock at page level would recompose the whole detail
 * page every second, and reading it once at composition froze the number at the value the header
 * happened to be built with.
 */
@Composable
private fun ElapsedLabel(since: Long) {
    val colors = ds()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    Text(formatElapsed(since, now), style = DsTypography.mono, color = colors.textFaint, maxLines = 1)
}

/** Coarse, human durations: "3 秒", "2 分钟". Nobody wants 137 秒. */
internal fun relativeSeconds(millis: Long): String = when {
    millis < 60_000L -> (millis / 1_000L).toString()
    else -> (millis / 60_000L).toString()
}

private val OPTION_LINE = Regex("^[^\\p{L}\\p{N}]*\\d+[.)]\\s+\\S.*$")

/** Above this a single turn is folded: one agent dump should not bury the next exchange. */

/**
 * Fold budget measured the way the reader sees it: a column is one Latin glyph or half a CJK one,
 * and a phone line holds about 30 of them.
 */
private const val COLUMNS_PER_LINE = 30
private const val COLLAPSED_COLUMNS = COLUMNS_PER_LINE * 18


/**
 * The pane's own selector, offered as a list.
 *
 * The rows and the current choice come from the terminal screen, so this sheet can never show a
 * menu the pane is not drawing. Choosing a row sends no text: it moves the pointer with arrow keys
 * and presses Enter, which is what the TUI would have received from a hardware keyboard.
 *
 * A tap only selects. The keys this sheet sends drive the live pane, and Enter on the wrong row
 * cannot be taken back, so sending is a second, deliberate tap on a visible confirm.
 */
@Composable
private fun ScreenMenuSheet(
    menu: ScreenMenu?,
    onChoose: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ds()
    var selected by remember(menu) { mutableIntStateOf(-1) }
    NeoSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = DsSpace.xl, end = DsSpace.xl, bottom = DsSpace.xxl),
        ) {
            Text(stringResource(R.string.agent_options_title), style = DsTypography.title, color = colors.text)
            Text(
                stringResource(if (menu == null) R.string.agent_options_gone else R.string.agent_options_body),
                style = DsTypography.body,
                color = colors.textSoft,
            )
            Spacer(Modifier.height(DsSpace.m))
            menu?.rows?.forEachIndexed { index, row ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(DsRadius.control))
                        .then(
                            if (index == selected) Modifier.background(colors.accentWash)
                            else Modifier,
                        )
                        .clickable(role = Role.Button) { selected = index }
                        .padding(horizontal = DsSpace.s, vertical = DsSpace.s),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DsSpace.s),
                ) {
                    // The dot marks where the pane's pointer is now; the highlight marks what the
                    // reader just picked, and the two are not always the same row.
                    if (row.selected) {
                        Box(
                            Modifier
                                .size(6.dp)
                                .background(colors.accent, CircleShape),
                        )
                    } else {
                        Spacer(Modifier.size(6.dp))
                    }
                    Text(row.label, style = DsTypography.body, color = colors.text)
                }
            }
            Spacer(Modifier.height(DsSpace.s))
            NeoButton(
                label = stringResource(
                    if (menu == null) R.string.agent_options_close else R.string.agent_options_confirm,
                ),
                onClick = {
                    if (menu == null) onDismiss()
                    else if (selected in menu.rows.indices) onChoose(selected)
                },
                tone = NeoButtonTone.Primary,
                enabled = menu == null || selected in menu.rows.indices,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Ctrl as a letter grid instead of a latch.
 *
 * A latch is a hidden mode: after one tap the next letter means something else, and a stray tap
 * sends a control key to a live agent. The grid makes the whole set visible in one place, and a
 * letter both sends and closes the sheet.
 */
@Composable
private fun CtrlSheet(
    onSend: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ds()
    NeoSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(start = DsSpace.xl, end = DsSpace.xl, bottom = DsSpace.xxl),
        ) {
            Text(stringResource(R.string.agent_ctrl_title), style = DsTypography.title, color = colors.text)
            Spacer(Modifier.height(DsSpace.m))
            ('a'..'z').chunked(7).forEach { row ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(NeoShadowBleed),
                ) {
                    row.forEach { letter ->
                        Box(Modifier.weight(1f)) {
                            NeoKey(
                                label = letter.toString(),
                                onPress = { onSend(letter.toString()) },
                                modifier = Modifier.fillMaxWidth(),
                                stretch = true,
                            )
                        }
                    }
                    repeat(7 - row.size) { Spacer(Modifier.weight(1f)) }
                }
                Spacer(Modifier.height(NeoShadowBleed + 2.dp))
            }
        }
    }
}

/**
 * One line that explains why the terminal above will not get any taller.
 *
 * Silent when there is nothing to say: a permanent band over a grid costs the shell a row and
 * teaches nobody anything.
 */
@Composable
private fun TerminalHistoryBar(
    loading: Boolean,
    failed: Boolean,
    ended: Boolean,
    onLoad: () -> Unit,
) {
    if (!loading && !failed && !ended) return
    val label = when {
        loading -> stringResource(R.string.agent_reading_older)
        failed -> stringResource(R.string.agent_history_retry)
        else -> stringResource(R.string.agent_history_end)
    }
    val actionable = failed && !loading
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(if (actionable) Modifier.clickable(role = Role.Button, onClick = onLoad) else Modifier)
            .padding(horizontal = DsSpace.m),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (loading) {
            NeoSpinner(Modifier.size(12.dp), color = TerminalMuted, strokeWidth = 1.4.dp)
            Spacer(Modifier.width(DsSpace.xs))
        }
        Text(
            label,
            style = DsTypography.caption,
            color = if (actionable) TerminalMuted else TerminalMuted.copy(alpha = 0.55f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The slash commands this agent actually offers.
 *
 * Two sections, because they carry different weight: what the pane is printing right now is
 * authoritative for the version that is running, while the fallback list is a remembered few. When
 * the agent is unrecognised and the screen shows nothing, the sheet says so instead of inventing a
 * list — a wrong command typed into a live agent costs more than an empty panel.
 */
@Composable
private fun CommandSheet(
    cli: AgentCli,
    discovered: List<AgentCommand>,
    curated: List<AgentCommand>,
    replies: List<AgentCommand>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ds()
    NeoSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = DsSpace.xl, end = DsSpace.xl, bottom = DsSpace.xxl),
        ) {
            Text(stringResource(R.string.agent_commands_title), style = DsTypography.title, color = colors.text)
            Text(
                stringResource(R.string.agent_commands_body),
                style = DsTypography.body,
                color = colors.textSoft,
            )
            if (replies.isNotEmpty()) {
                CommandGroup(
                    title = stringResource(R.string.agent_replies_title),
                    commands = replies,
                    onPick = onPick,
                )
            }
            if (discovered.isNotEmpty()) {
                CommandGroup(
                    title = stringResource(R.string.agent_commands_on_screen),
                    commands = discovered,
                    onPick = onPick,
                )
            }
            if (curated.isNotEmpty()) {
                CommandGroup(
                    title = stringResource(R.string.agent_commands_common),
                    commands = curated.filter { candidate -> discovered.none { it.text == candidate.text } },
                    onPick = onPick,
                )
            }
            if (discovered.isEmpty() && curated.isEmpty()) {
                Spacer(Modifier.height(DsSpace.m))
                Text(
                    stringResource(R.string.agent_commands_none),
                    style = DsTypography.body,
                    color = colors.textSoft,
                )
                // Next step: the composer is right behind this sheet, so offer to go type there.
                NeoButton(
                    label = stringResource(R.string.agent_commands_type_it),
                    onClick = onDismiss,
                    tone = NeoButtonTone.Quiet,
                    modifier = Modifier.padding(top = DsSpace.s),
                )
            }
            Spacer(Modifier.height(DsSpace.m))
            Text(
                stringResource(R.string.agent_commands_footer),
                style = DsTypography.micro,
                color = colors.textFaint,
            )
        }
    }
}

@Composable
private fun CommandGroup(
    title: String,
    commands: List<AgentCommand>,
    onPick: (String) -> Unit,
) {
    val colors = ds()
    if (commands.isEmpty()) return
    Spacer(Modifier.height(DsSpace.l))
    Text(title, style = DsTypography.caption, color = colors.textSoft)
    Spacer(Modifier.height(DsSpace.xs))
    NeoCard(Modifier.fillMaxWidth(), depth = DsElev.flat, corner = DsRadius.control) {
        Column(Modifier.fillMaxWidth()) {
            commands.forEachIndexed { index, command ->
                if (index > 0) NeoDivider(inset = DsSpace.m)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onPick(command.text) }
                        // A command row is a tap target first and a label second.
                        .heightIn(min = 56.dp)
                        .padding(horizontal = DsSpace.m, vertical = DsSpace.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        command.text,
                        style = MonoStyle,
                        color = colors.text,
                        modifier = Modifier.widthIn(min = 96.dp),
                    )
                    Text(
                        command.purpose.orEmpty(),
                        style = DsTypography.caption,
                        color = colors.textSoft,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(start = DsSpace.s),
                    )
                }
            }
        }
    }
}

/**
 * A read-only capsule for the permission mode an agent's footer advertises.
 *
 * Colour carries the risk: accept-edits and bypass both let the agent act without asking, and
 * bypass does it for every tool, so it takes the danger tint instead of the accent one. The
 * description says where the word came from and how it usually changes, because a chip nobody can
 * explain is a chip nobody should trust.
 */
@Composable
private fun ModeChip(mode: AgentMode) {
    val colors = ds()
    val (labelRes, ink, wash) = when (mode) {
        AgentMode.ACCEPT_EDITS -> Triple(R.string.agent_mode_accept, colors.text, colors.accentWash)
        AgentMode.PLAN -> Triple(R.string.agent_mode_plan, colors.textSoft, colors.well)
        AgentMode.BYPASS -> Triple(R.string.agent_mode_bypass, colors.danger, colors.danger.copy(alpha = 0.12f))
    }
    val label = stringResource(labelRes)
    val describe = stringResource(R.string.agent_mode_a11y, label)
    Text(
        label,
        style = DsTypography.micro,
        color = ink,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .background(wash, RoundedCornerShape(DsRadius.key))
            .padding(horizontal = DsSpace.s, vertical = DsSpace.xxs)
            .semantics { contentDescription = describe },
    )
}

/**
 * The live grid as escape-coded text, which is what [TerminalDump] paints.
 *
 * The emulator hands over runs and the dump parses SGR, so the styles are written back out: this is
 * the one conversion that keeps the pane's own colours on the live path. Each run starts from a
 * reset instead of trying to diff against the previous one — a run must never inherit a neighbour's
 * style, and the dump already resets at the start of every line.
 */
internal fun paneDumpText(snapshot: VtSnapshot): String {
    // A full-screen program owns the viewport: its grid IS the screen, and the scrollback above it
    // belongs to the shell it replaced.
    val lines = if (snapshot.alternateScreen) snapshot.lines.takeLast(snapshot.rows) else snapshot.lines
    return trimTrailingSpaces(
        lines.joinToString("\n") { line -> line.runs.joinToString("") { run -> run.sgrText() } },
    )
}

private fun VtRun.sgrText(): String {
    val codes = ArrayList<String>(5)
    fg?.let { codes += sgrColour(it, background = false) }
    bg?.let { codes += sgrColour(it, background = true) }
    if (bold) codes += "1"
    if (dim) codes += "2"
    if (italic) codes += "3"
    if (underline) codes += "4"
    if (inverse) codes += "7"
    if (codes.isEmpty()) return text
    return "\u001b[0m\u001b[" + codes.joinToString(";") + "m" + text
}

/** `38;5;n` / `48;5;n` for the palette, `38;2;r;g;b` / `48;2;r;g;b` for truecolour. */
private fun sgrColour(value: Int, background: Boolean): String {
    val base = if (background) 48 else 38
    return if (value and 0x1000000 != 0) {
        "$base;2;${(value shr 16) and 0xFF};${(value shr 8) and 0xFF};${value and 0xFF}"
    } else {
        "$base;5;$value"
    }
}

/** Composer height in lines: a chat reply grows to four, a shell command line stays one. */
internal fun composerMaxLines(paneOnly: Boolean): Int = if (paneOnly) 1 else 4

/**
 * How many key rows the dock keeps. Two normally, one while the keyboard is up, none on a short
 * screen once the draft needs three lines: the composer is the thing being typed into and must stay
 * above the keyboard, so the key bar is what gives way.
 */
internal fun keyBarRows(typing: Boolean, compact: Boolean, composerLines: Int): Int = when {
    !typing -> 2
    compact && composerLines >= 3 -> 0
    else -> 1
}

/**
 * Says out loud that this page owns the pane's keyboard, because the desktop window cannot type.
 * It is also the way out: tapping it gives the keyboard back.
 */
@Composable
private fun TakeoverChip(onRelease: () -> Unit) {
    val colors = ds()
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(DsRadius.pill))
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.agent_menu_takeover_off), onClick = onRelease),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.agent_takeover_chip),
            style = DsTypography.micro,
            color = colors.accent,
            maxLines = 1,
            modifier = Modifier
                .clip(RoundedCornerShape(DsRadius.pill))
                .background(colors.accent.copy(alpha = 0.12f))
                .padding(horizontal = DsSpace.s + 2.dp, vertical = 2.dp),
        )
    }
}
