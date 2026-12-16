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
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.herdwatch.R
import androidx.compose.runtime.derivedStateOf
import dev.herdwatch.terminal.TerminalCoreState
import dev.herdwatch.terminal.TerminalEvent
import dev.herdwatch.terminal.TerminalInputState
import dev.herdwatch.terminal.TerminalSessionReducer
import dev.herdwatch.terminal.TerminalSessionState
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
import dev.herdwatch.domain.GridRow
import dev.herdwatch.domain.GridSelection
import dev.herdwatch.domain.TerminalGrid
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

/**
 * The two readings of a pane.
 *
 * A terminal answers "what is on its screen right now", pixel for pixel, and is the only reading that
 * works for a shell, vim or any pane with no agent. A conversation answers "what did it tell me, what
 * did it do", laid out for the width of the phone. They are the same pane: switching never reconnects
 * and never changes which pane is open.
 */
/**
 * A heading inside the overflow menu.
 *
 * Eleven flat rows read as a heap — 重命名 next to 分享 at the same weight. Three small caps
 * headings cost one line each and turn the heap into "things about this pane", "who types here",
 * "what is on the screen", so a row can be found instead of scanned for.
 */
@Composable
private fun MenuSection(title: String) {
    val colors = ds()
    Text(
        text = title,
        style = DsTypography.micro,
        color = colors.textFaint,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = DsSpace.l, end = DsSpace.l, top = DsSpace.s, bottom = 2.dp),
    )
}

/**
 * The two readings of a pane, as one segmented control.
 *
 * The rule the segmented shape encodes: exactly one reading is live, and the other is one tap away.
 * A dot on the unselected half means "there are words over there" — a hint, not a count, so it needs
 * no bookkeeping on every poll. The chat half is absent for a pane with no agent rather than shown
 * disabled, because a permanently grey control promises a mode that does not exist.
 */
@Composable
private fun ReadingSelector(
    readings: List<AgentReading>,
    selected: AgentReading,
    dot: Boolean,
    onSelect: (AgentReading) -> Unit,
) {
    val colors = ds()
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(DsRadius.pill))
            .background(colors.well)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (reading in readings) {
            val active = reading == selected
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(DsRadius.pill))
                    .background(if (active) colors.baseRaised else Color.Transparent)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onSelect(reading) }
                    .padding(horizontal = DsSpace.m, vertical = 7.dp),
            ) {
                if (dot && reading == AgentReading.CHAT && !active) {
                    Box(Modifier.size(5.dp).background(colors.accent, CircleShape))
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    text = stringResource(reading.label),
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        // The swap between the two halves is the only motion: a crossfade of weight
                        // is enough to say "this one answered", and anything larger draws the eye
                        // away from the conversation it just opened.
                        letterSpacing = 0.sp,
                    ),
                    color = if (active) colors.text else colors.textSoft,
                )
            }
        }
    }
}

enum class AgentReading(val label: Int) {
    TERMINAL(R.string.agent_reading_terminal),
    CHAT(R.string.agent_reading_chat),
}

private val TerminalBackground: Color @Composable get() = LocalTerminalTokens.current.background
private val TerminalText: Color @Composable get() = LocalTerminalTokens.current.text
private val TerminalMuted: Color @Composable get() = LocalTerminalTokens.current.muted
    /**
     * Where the follow should put the list, or null while it must not move yet.
     *
     * Following a live pane is the page's default, and a wrong answer here is invisible and total:
     * scrolled past the last row the canvas draws nothing at all, so a working agent's terminal
     * reads as a black screen rather than as a list that went one step too far. Two numbers have to
     * agree before the list moves - the row the follow aims at, and the ceiling the list itself was
     * measured with - so the decision lives here, where it can be tested without a device.
     *
     * @param rowCount how many rows the canvas holds now (null before it has drawn once).
     * @param rowsOnScreen how many of them fit in the viewport.
     * @param rowHeightPx the height the page's scroll state uses for one row.
     * @param maxValue the ceiling Compose measured for the current content, or 0 if unmeasured.
     * @param followCeiling the last ceiling the canvas reported, used until it reports again.
     */
    internal fun followTargetPx(
        rowCount: Int?,
        rowsOnScreen: Int,
        rowHeightPx: Int,
        maxValue: Int,
        followCeiling: Int,
    ): Int? {
        // The painted area is `rowsOnScreen + 1` rows tall with an offset inside the first one, so
        // the last useful first-row index is `rowCount - rowsOnScreen - 1`.
        val target = if (rowCount == null) followCeiling
        else (rowCount - rowsOnScreen - 1).coerceAtLeast(0) * rowHeightPx
        // A ceiling in rows outlives the snapshot that produced it, so until the list has been
        // measured against THIS content the answer is "not yet": scrolling now would send the list
        // past the end of the grid, which paints as nothing rather than as an overscroll.
        if (maxValue > 0 && target > maxValue + 2) return null
        return target
    }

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
    /** Same request for the conversation view, whose history is its own log, not the screen. */
    onLoadMoreChat: () -> Unit = {},
    /** Answers whatever selector the pane is drawing (permissions, diffs, pickers). */
    onChooseScreenRow: (ScreenMenu, Int) -> Unit = { _, _ -> },
    onReadingPosition: (String, ReadingPosition) -> Unit,
    /** Reports follow intent plus distance from the content bottom, not an absolute row index. */
    onTerminalFollow: (Boolean, Int) -> Unit = { _, _ -> },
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
    /** Raw-byte VT state. This becomes the terminal fact source as the legacy text reducer is retired. */
    paneTerminal: TerminalCoreState? = null,
    /** True while our own control stream owns this pane's input. */
    paneControlling: Boolean = false,
    onToggleTakeover: (Boolean) -> Unit = {},
    /** The grid the reader really has, so a controlled pane can be resized to the phone. */
    onPaneViewport: (Int, Int) -> Unit = { _, _ -> },
    /** Which reading of the pane is on screen. Terminal is the one that always works. */
    reading: AgentReading = AgentReading.TERMINAL,
    onSelectReading: (AgentReading) -> Unit = {},
    onReloadChat: () -> Unit = {},
    onToggleThinking: (Boolean) -> Unit = {},
) {
    val agent = detail.agent ?: return
    val colors = ds()
    // Reading and thinking are read from the page state so they survive rotation and a poll; the
    // fallback to TERMINAL is a property of the data, not of the reader's choice: a pane whose CLI
    // keeps no log has no conversation to show, and offering the tab anyway would be a lie.
    // The chat tab always opens the chat view, even when the transcript has not loaded yet.
    // Falling back to TERMINAL on a null transcript meant the load-more trigger never fired:
    // the reader tapped 对话, saw the terminal, and had no way to ask for older turns.
    val transcriptAvailable = agent.hasAgent && detail.transcript != null
    val view = if (reading == AgentReading.CHAT) AgentReading.CHAT else AgentReading.TERMINAL
    val showThinking = detail.showThinking
    var confirmStop by remember(agent.key) { mutableStateOf(false) }
    var renaming by remember(agent.key) { mutableStateOf(false) }
    var menu by remember(agent.key) { mutableStateOf(false) }
    var confirmVerification by remember(agent.key) { mutableStateOf(false) }
    var selecting by remember(agent.key) { mutableStateOf(false) }
    // Ctrl opens a grid of letters instead of latching a modifier: a latch is a mode the reader
    // has to remember, and the next stray tap then sends a control key to a live agent.
    var ctrlSheetOpen by remember(agent.key) { mutableStateOf(false) }
    // A prompt waiting for an answer is the one thing on a terminal screen that the reader cannot
    // act on by reading, so it gets a visible control instead of a hidden gesture.
    val screenMenu = remember(detail.text) { parseScreenMenu(detail.text) }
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
    val keyboard = LocalSoftwareKeyboardController.current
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
    // The invisible IME endpoint for a controlled pane. Held so a tap on the grid can focus it and
    // raise the keyboard, exactly as the SSH page does with its own bridge.
    var paneInputView by remember(agent.key) { mutableStateOf<TerminalInputView?>(null) }
    // The permission mode an agent's own footer advertises. Recomputed only when the screen text
    // changes, and absent for shells and for any program that does not print one.
    val agentMode = remember(detail.text, paneOnly) {
        if (paneOnly) null else detectAgentMode(detail.text.lines())
    }
    // Leaving the tail pauses viewport following, not remote reads. A reader must be able to inspect
    // older content while fresh output continues arriving; otherwise "scroll up" silently turns into
    // "stop observing the agent" and the page can no longer tell them that new content exists.
    val readingAway = !stickToBottom
    val pauseUpdates = userPaused || accessibilityPaused
    val autoUpdateStateLabel = stringResource(
        when {
            accessibilityPaused -> R.string.agent_state_talkback_paused
            userPaused -> R.string.agent_state_autoupdate_paused
            else -> R.string.agent_state_autoupdate_on
        },
    )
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
        // The frame must carry something a reader could see. A frame with rows but no glyphs is a
        // blank screen, and preferring it replaced a perfectly readable polled snapshot with an empty
        // grid: `runs` can be non-empty while every run's text is blank (padding, background-only
        // spans), so counting runs said "this frame has content" about a frame with none.
        paneLive.streaming && frame.lines.any { line -> line.runs.any { it.text.isNotBlank() } }
    }
    // The new core owns the live VT snapshot. Keep the old state only as a compatibility fallback
    // while the canvas migration lands; once it is non-null, no rendered text is reparsed by this page.
    val coreLiveSnapshot = paneTerminal?.liveSnapshot
    val liveText = remember(coreLiveSnapshot?.revision, liveSnapshot?.revision, paneTerminal != null) {
        // Once the core is present, the Canvas receives its VtSnapshot directly. Do not turn the
        // snapshot back into text for the legacy reducer; that would reintroduce the very double
        // interpretation this migration is removing.
        if (paneTerminal != null) null else liveSnapshot?.let(::paneDumpText)
    }
    val coreText = remember(coreLiveSnapshot?.revision) { coreLiveSnapshot?.let(::paneDumpText) }
    // Everything the terminal knows, in one place: the transcript as remote content plus anything
    // typed and not yet acknowledged, and where the reader is. Declared before the first effect that
    // feeds it, because an event sent in a `LaunchedEffect` has to have somewhere to land.
    val terminalState = remember(agent.key) { mutableStateOf(TerminalSessionState(paneKey = agent.key)) }
    fun terminalEvent(event: TerminalEvent) {
        terminalState.value = TerminalSessionReducer.reduce(terminalState.value, event)
    }
    /**
     * One control key, echoed locally and then sent.
     *
     * The echo is what the reader watches for; without it the page looked dead between the press and
     * the remote pane's next frame — and on a busy pane that gap is long enough to press twice.
     */
    fun sendKeyBytes(bytes: String) {
        terminalEvent(TerminalEvent.Keystroke(bytes))
        onSendRawBytes(bytes)
    }
    LaunchedEffect(liveText) {
        val text = liveText ?: return@LaunchedEffect
        terminalEvent(
            TerminalEvent.Snapshot(text = text, revision = liveSnapshot?.revision ?: 0L),
        )
    }
    LaunchedEffect(detail.text, detail.loadedAt) {
        // The polled snapshot is the second source of truth, so it only paints when the live stream
        // has not already spoken for this revision. A reader's own echo is not proof of remote
        // output: it lives in `pendingInputs`, which a snapshot leaves untouched.
        if (liveText != null) return@LaunchedEffect
        if (detail.text.isBlank()) return@LaunchedEffect
        terminalEvent(
            TerminalEvent.Snapshot(text = trimTrailingSpaces(detail.text), revision = detail.loadedAt ?: 0L),
        )
    }
    // The reader's row. A plain float, not a ScrollState: the grid is a Canvas with no scrollable
    // container to attach one to, so there was nothing to scroll it — the only writers were the
    // follow below, which is why the page could not be dragged at all.
    var gridRows by remember(agent.key) { mutableFloatStateOf(0f) }
    // How many columns live off each edge of the viewport. Real agent screens are 100+ columns
    // wide and a portrait phone shows about 40, so this is the normal case, not the exception:
    // without a cue the grid reads as cut off rather than scrollable.
    // A tap on the left cue parks a request here; the scroll itself must run in a coroutine.
    var pendingScroll by remember(agent.key) { mutableStateOf<Float?>(null) }
    var hiddenLeft by remember(agent.key) { mutableIntStateOf(0) }
    var hiddenRight by remember(agent.key) { mutableIntStateOf(0) }
    // Which visible rows are cut, so each cue can sit on its own line instead of on the screen's
    // midline.
    var rowsCutLeft by remember(agent.key) { mutableStateOf<List<Int>>(emptyList()) }
    var rowsCutRight by remember(agent.key) { mutableStateOf<List<Int>>(emptyList()) }
    var cutRowsOnScreen by remember(agent.key) { mutableIntStateOf(0) }
    var gridScanner by remember(agent.key) { mutableStateOf<GlyphScanner?>(null) }
    // Everything the terminal knows, in one place: what the transcript says, what has been typed
    // but not yet acknowledged, where the reader is. The page reduces events into this state and
    // paints it; no handler here has to guess whether `detail.text` or the live frame is current.

    val terminalText = remember(agent.key) {
        derivedStateOf {
            terminalState.value.rows.joinToString(separator = "\n") { row ->
                row.runs.joinToString(separator = "") { run -> run.text }
            }
        }
    }
    // What the grid paints. The session's rows are the transcript as this page understands it —
    // remote content plus anything typed and not yet echoed back — so the grid never has to choose
    // between a live frame and a polled read. A blank session (first open, nothing read yet) falls
    // back to the polled text so the page is never an empty well.
    val sessionText = terminalText.value
    val visibleText = if (sessionText.isNotBlank()) trimTrailingSpaces(sessionText) else trimTrailingSpaces(detail.text)
    var gridSelection by remember(agent.key) { mutableStateOf<GridSelection?>(null) }
    var gridSelectionText by remember(agent.key) { mutableStateOf("") }
    val selectionRows = remember(visibleText, paneTerminal?.liveSnapshot?.revision) {
        // Copying must read the same source that is painted. A live VT screen must not silently
        // return text from the older polled snapshot.
        paneTerminal?.liveSnapshot?.lines?.map(::gridRowFromVt)
            ?: TerminalGrid.parse(visibleText)
    }
    LaunchedEffect(selectionRows.size) {
        val current = gridSelection ?: return@LaunchedEffect
        if (current.anchor.second !in selectionRows.indices || current.focus.second !in selectionRows.indices) {
            gridSelection = null
        }
    }
    // A shell arrives already laid out: the remote PTY decided where its lines end, and re-folding
    // them here wraps a line the host had already wrapped — a 120-column `git branch` came out as
    // `hyper/f` + `rameworks/base$`, and `AGENT_os_perf_test.md` came out as `…test.m` + `d`. An
    // agent CLI is the opposite case: it draws its own wide panels, which the phone cannot show
    // without re-folding, so there re-flow stays the default. The switch below still offers the
    // other choice on either page.
    var rawLayout by rememberSaveable(agent.key) { mutableStateOf(paneOnly) }
    // Follow is a row position, not a scroll intent: "at the bottom" means the last rows are on
    // screen, which stays true across a resize, the IME, or a snapshot that shrank. The grid reports
    // its own ceiling because only it knows the measured row height.
    var gridMaxScroll by remember(agent.key) { mutableFloatStateOf(0f) }
    // Rows the reader added by dragging up. The reader's intent is "add this many older rows above
    // what I am reading", because the content itself is re-read at its tail: a fixed row index would
    // point at different text one poll later. Every new snapshot shifts the visible rows down by the
    // rows that appeared at the top, and this offset is what keeps the reader's line on the line.
    var anchorRows by remember(agent.key) { mutableFloatStateOf(0f) }
    // The row the reader thinks of as "the bottom": the end of the pane's content, which is the end
    // of what was read, since rows the host padded onto its viewport are still rows this pane
    // occupies. Aimed at the last INKED row instead, the bottom third of the page stayed empty and
    // the newest output sat in the middle.
    val bottomRow = {
        val scanner = gridScanner
        // The last position the content can actually be scrolled to. Asking for one row past it
        // is asking for something that does not exist, and the page then has no way to say it is
        // at the bottom — the follow never lands, so it never stops believing it is behind.
        if (scanner == null) gridMaxScroll
        else (scanner.rowCount - scanner.rowsOnScreen).coerceAtLeast(0).toFloat()
    }
    fun stopFollowing() {
        if (stickToBottom) {
            stickToBottom = false
            // Whatever the follow had revealed is now the reader's place; start the anchor from
            // where the screen actually is, not from where the follow was aiming.
            anchorRows = (bottomRow() - gridRows).coerceAtLeast(0f)
        }
    }
    LaunchedEffect(pendingScroll) {
        val target = pendingScroll ?: return@LaunchedEffect
        gridRows = target.toInt().toFloat()
        pendingScroll = null
    }
    // The transport speaks exactly one language to this page now: a snapshot with a revision.
    // Live frames and polled reads are both just newer or older content, and the reducer decides.
    val liveRevision = liveSnapshot?.revision
    LaunchedEffect(agent.key, liveRevision, detail.text, detail.loadedAt) {
        val revision = liveRevision?.toLong() ?: (detail.loadedAt ?: 0L)
        val incoming = if (liveText != null) liveText else detail.text
        if (incoming.isNotBlank()) {
            terminalEvent(TerminalEvent.Snapshot(incoming, revision = revision))
        }
        terminalEvent(TerminalEvent.Connection(connected = detail.hostConnected, streaming = paneLive?.streaming == true, error = detail.error))
    }
    LaunchedEffect(agent.key, detail.text, detail.loadedAt) {
        // The first snapshot on re-entry establishes a baseline; display-only changes must not
        // pretend the remote pane produced output.
        if (detail.loadedAt != null) {
            val changed = previousOutput?.let { it != detail.text } == true
            previousOutput = detail.text
            if (!stickToBottom && changed) unseenOutput = true
        }
    }
    // Following means the bottom of the content, not the last row with a character in it. A
    // terminal's newest line is often its prompt, and below the prompt there is nothing but the
    // rest of the screen — but a screen that ends on a short line still ends there, and opening the
    // page so that its last third is empty said the wrong thing about where the pane's bottom is.
    // The one case that must NOT be followed to is a pane that does not fill the viewport: then the
    // tail is the content's own last line and the empty rows below it are honest padding.
    // `gridRows` is a key as well: a drag that stopped on the bottom has to be recognised as such
    // by this effect, and an effect keyed only on the ceiling would never re-run for it.
    LaunchedEffect(gridMaxScroll, stickToBottom, gridScanner, gridRows) {
        if (!stickToBottom) return@LaunchedEffect
        val target = bottomRow()
        // A row index means nothing until the grid has been measured against this content, and the
        // ceiling arrives one frame after the rows do. Asking for the bottom before then sent the
        // screen past the end of the grid, which paints nothing at all: a working agent's terminal
        // read as a black page. One frame of waiting is invisible; a blank screen is not.
        //
        // A ceiling from EARLIER content is not a reason to wait, though: the pane grows, the grid
        // grows with it, and refusing to move until the new ceiling arrived left the newest line cut
        // in half at the bottom of the page while the content above had room to spare.
        if (gridMaxScroll <= 0f && target > 0f) return@LaunchedEffect
        if (kotlin.math.abs(gridRows - target) > 0.5f) gridRows = target
        // Landing on the newest line also means the reader is at the newest line. Without this
        // the page opened on the tail and still believed it was reading somewhere in the past,
        // so every arriving frame was counted as unseen output and the page sat still.
        if (gridRows == target) unseenOutput = false
    }
    // The reader is not following, so their place is their own: hold it as a distance from the
    // bottom, which is the one number that survives a snapshot that grows, shrinks, or re-wraps.
    LaunchedEffect(gridRows, anchorRows, stickToBottom) {
        if (stickToBottom) return@LaunchedEffect
        val target = (bottomRow() - anchorRows).coerceIn(0f, gridMaxScroll.coerceAtLeast(0f))
        if (kotlin.math.abs(gridRows - target) > 0.5f) gridRows = target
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
            if (!currentSending && !currentLoading && !currentPaused) latestRefresh()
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
                onClick = {
                    // A menu is a navigation surface, not part of typing. Keeping the IME open left
                    // only a narrow strip of the terminal visible and made the menu feel like a sheet
                    // stacked on top of another sheet. Dismiss it before showing contextual actions.
                    keyboard?.hide()
                    menu = true
                },
                contentDescription = stringResource(R.string.agent_cd_more_actions),
            )
            NeoMenu(expanded = menu, onDismissRequest = { menu = false }) {
                // The menu is a list of what can be done to this pane, so it opens with the two
                // things that are true of the pane itself and then groups the rest by what they act
                // on. It used to be eleven flat rows with two dividers in arbitrary places, which
                // reads as a pile: 重命名 next to 分享 in the same weight, and the destructive one
                // only told apart by its colour at the very bottom.
                val location = listOfNotNull(
                    agent.hostLabel.takeIf { it.isNotBlank() },
                    (agent.workspaceLabel ?: agent.repo).takeIf { it.isNotBlank() },
                    agent.tabLabel?.takeIf { it.isNotBlank() },
                    agent.paneId,
                ).distinct().joinToString(" \u00b7 ")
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

                MenuSection(stringResource(R.string.agent_menu_section_pane))
                NeoMenuItem(
                    label = stringResource(R.string.agent_rename),
                    icon = NeoGlyph.Edit,
                    onClick = { menu = false; renaming = true },
                    enabled = !detail.sending,
                )
                if (!detail.historyEnded) {
                    // The grid scrolls, but the bridge has no cursor: "further back" is always one
                    // more, wider read. Kept reachable without scrolling first, because a short
                    // buffer never fires the top-of-list request that used to be the only way in.
                    NeoMenuItem(
                        label = stringResource(R.string.agent_history_more),
                        icon = NeoGlyph.ArrowUpToLine,
                        onClick = { menu = false; onLoadOlder() },
                        enabled = !detail.loading,
                    )
                }
                // The re-flowed page is the default because a phone cannot show 230 columns at a
                // readable size. Seeing the pane's own layout is still occasionally the point, so it
                // is a checkbox rather than a label that changes its own text.
                NeoMenuItem(
                    label = stringResource(R.string.agent_menu_raw_layout),
                    icon = NeoGlyph.Expand,
                    checked = rawLayout,
                    onClick = { menu = false; rawLayout = !rawLayout },
                    enabled = detail.text.isNotBlank(),
                )

                NeoMenuDivider()
                MenuSection(stringResource(R.string.agent_menu_section_input))
                // Read-only and takeover are two answers to the same question — who types here — so
                // they sit together and both carry their state instead of one of them being a
                // sentence that says "释放输入" and reads like an action on the remote machine.
                NeoMenuItem(
                    label = stringResource(R.string.agent_menu_read_only_on),
                    icon = NeoGlyph.Eye,
                    checked = readOnly,
                    onClick = { menu = false; readOnly = !readOnly },
                )
                // Owning the keyboard is the one action here that takes something away from another
                // client, so it asks first and says exactly what it costs.
                NeoMenuItem(
                    label = stringResource(R.string.agent_menu_takeover_on),
                    icon = NeoGlyph.Link,
                    checked = paneControlling,
                    onClick = {
                        menu = false
                        if (paneControlling) onToggleTakeover(false) else takeoverConfirm = true
                    },
                    enabled = !readOnly && (paneLive?.streaming == true || paneControlling),
                )

                NeoMenuDivider()
                MenuSection(stringResource(R.string.agent_menu_section_screen))
                NeoMenuItem(
                    label = stringResource(R.string.agent_menu_copy_screen),
                    icon = NeoGlyph.Copy,
                    onClick = {
                        menu = false
                        // "Whole screen" means the whole screen: the condensed form is for the
                        // selection sheet, a bug report needs the blank rows and rules intact.
                        // SGR is dropped because escapes paste as garbage into the next app.
                        clipboard.setText(AnnotatedString(stripAnsi(detail.text)))
                        Toast.makeText(context, copiedScreenToast, Toast.LENGTH_SHORT).show()
                    },
                    enabled = detail.text.isNotBlank(),
                )
                NeoMenuItem(
                    label = stringResource(R.string.agent_menu_select_copy),
                    icon = NeoGlyph.Tray,
                    onClick = {
                        menu = false
                        selecting = true
                    },
                    enabled = detail.text.isNotBlank(),
                )
                NeoMenuItem(
                    label = stringResource(R.string.terminal_share),
                    icon = NeoGlyph.Send,
                    onClick = {
                        menu = false
                        // Same body as the copy above: the screen as a person reads it, with the
                        // SGR escapes removed so it pastes into a chat intact.
                        val body = condenseScreenText(stripAnsi(detail.text))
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
                    enabled = detail.text.isNotBlank(),
                )

                // A shell pane is where an agent gets started. Keeping the entry on the pane itself
                // means you never have to leave the screen you are already looking at.
                if (onStartAgent != null) {
                    NeoMenuDivider()
                    MenuSection(stringResource(R.string.agent_menu_section_agent))
                    NeoMenuItem(
                        label = stringResource(R.string.agent_menu_start_agent),
                        icon = NeoGlyph.Play,
                        onClick = { menu = false; onStartAgent() },
                        enabled = detail.canSend,
                    )
                }
                // The one irreversible row is last, below its own rule, and says so in its colour.
                if (!paneOnly) {
                    NeoMenuDivider()
                    NeoMenuItem(
                        label = stringResource(R.string.agent_menu_stop),
                        icon = NeoGlyph.Stop,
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
            // Extreme landscape uses the same gutter as the normal bar: a mode that reflows the
            // page must not also move the back button.
            Modifier.fillMaxWidth().padding(start = PageBarSpec.start, end = PageBarSpec.end),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NeoIconButton(
                glyph = NeoGlyph.Back,
                onClick = onBack,
                contentDescription = stringResource(R.string.agent_cd_back),
            )
            Text(agent.name, style = DsTypography.title, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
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
                // Same size as the SSH terminal's title and one step under the inbox's: a pushed
                // page names itself in the same voice everywhere. The name is long and the back
                // button is beside it, so it stays at title size rather than display size, but it no
                // longer picks its own type ramp — that is how this page and the terminal drifted
                // apart in the first place.
                Text(agent.name, style = DsTypography.title, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().semantics { heading() })
                // The second line exists only when it has something to say. An idle agent page was
                // drawing an empty row: the status word is omitted for IDLE, no age is shown for
                // IDLE and there is no mode chip, so what was left was a 7dp dot alone on a line —
                // a grey speck under the title with 40dp of nothing to its right.
                val showStatusLine = paneOnly || agent.status != AgentStatus.IDLE || paneControlling || agentMode != null
                if (showStatusLine) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DsSpace.s)) {
                    // No mode tag here: the page says agent or shell in its status word and in the
                    // layout switch below, and the tag was eating the width the breadcrumb needed.
                    val statusWord = if (paneOnly) stringResource(R.string.inbox_pane_shell) else stringResource(agent.status.labelRes)
                    // The lamp is the status word's colour, never its replacement: with nothing
                    // beside it a dot is not a status, it is a defect.
                    if (paneOnly || agent.status != AgentStatus.IDLE) NeoLamp(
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
                        // The whole chip is the way out, and it says so. It used to be a label that
                        // did nothing while the release lived in the overflow menu — a reader who
                        // owned the keyboard had to guess where to give it back.
                        NeoChip(
                            label = stringResource(R.string.agent_takeover_chip),
                            selected = true,
                            onClick = { onToggleTakeover(false) },
                            contentDescription = stringResource(R.string.agent_takeover_release_a11y),
                        )
                    }
                    // The takeover entry used to sit here as a full chip. It is not a status — it is
                    // one action, taken once per session, and it competed for the same line as the
                    // status word and the mode chip: on a phone the row ellipsised exactly the facts
                    // that change. It now lives in the 输入 section of the overflow menu, where the
                    // 只读旁观 / 独占输入 pair already describes the same choice.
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
            // Routine refresh is automatic. Keeping a permanent refresh icon in the title bar made
            // normal polling look like a manual responsibility and spent scarce header width on a
            // recovery action. Explicit retry stays in the inline error state / contextual menu.
            overflowMenu()
        }
        // Status strip floats OVER the terminal instead of pushing it down: a strip that appears
        // and disappears mid-interaction made the grid jump under the reader's finger, and the
        // content below lost height to a message that was often gone a second later.

        // The layout switch sits on the page surface, not inside the dark well: a light segmented
        // control floating on black read as a piece of another product pasted on top.
        //
        // Terminal mode has no switch row. A terminal is judged on how much of the screen the shell
        // gets, and this row cost a full 48dp band above the grid for a control the reader uses once
        // per visit. The way back to the chat layout lives in the overflow menu.
        // While the reader is scrolled up the chip floats over the well; the content keeps a lane
        // free for it so the last line of output is never covered.
        // A tap on a terminal means "I want to type here". The bridge has no "click this cell"
        // request, so the honest reading of that intent is to ask for the keyboard — which in Herdr
        // means taking the input the host lets only one client hold. Everywhere else a tap still
        // means "go back to the newest line", because that is the other thing a reader wants when
        // they have scrolled away from it.
        val onGridTap: (Int, Int) -> Unit = { _, _ ->
            when {
                // The whole row is the target: reading the pane and typing into it were two
                // different gestures on a screen where a terminal has only one.
                paneControlling -> {
                    // Keyboard only. Jumping to the newest line on every touch turned scrolling
                    // up into a fight: one tap to reach for the keyboard and the page snapped back
                    // to the bottom before the keyboard appeared.
                    paneInputView?.requestInput()
                }
                !readOnly && paneLive?.streaming == true -> takeoverConfirm = true
                !stickToBottom -> {
                    stickToBottom = true
                    unseenOutput = false
                }
            }
        }
        // The 回到底部 pill floats over the grid rather than beside it, so the grid reserves a
        // lane for it only while it is showing. Following the tail drops that lane to zero — and
        // the composer sits below this Box, so a page that followed the tail put its newest line
        // flush against the input field, reading as if the output had been cut off. The lane is
        // therefore padded by the canvas itself as bottom padding on the scroll content, which
        // keeps the last line whole without shrinking the viewport's row count.
        val chipLane = if (stickToBottom) 0.dp else 56.dp
        // Two readings of one pane, one at a time. This row costs 36dp of the grid, which is the
        // price of the conversation being reachable at all: a menu item three taps deep was never
        // going to be found, and the row is what makes the page feel like one product instead of a
        // terminal someone bolted a second screen onto.
        //
        // The chat chip hides for a pane with no agent (a shell, vim, tmux) rather than being shown
        // disabled: a permanently greyed control promises a mode that does not exist.
        // The control that changes what is being read has to look like a control.
        //
        // It used to be two plain words with a 2dp underline and nothing else — on a page that is
        // otherwise a wall of monospace it read as a caption, and the reader had to be told it was
        // tappable. A segmented control says "two of these, pick one" before it is touched.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = DsSpace.l, vertical = DsSpace.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ReadingSelector(
                readings = if (agent.hasAgent) listOf(AgentReading.TERMINAL, AgentReading.CHAT) else listOf(AgentReading.TERMINAL),
                selected = view,
                dot = detail.transcript?.isEmpty == false,
                onSelect = onSelectReading,
            )
            Spacer(Modifier.weight(1f))
            if (view == AgentReading.CHAT) {
                // An icon button, not a word: it is a property of the reading, not an action on the
                // pane, and a lone clickable word at the far right read as leftover text.
                NeoIconButton(
                    glyph = if (showThinking) NeoGlyph.EyeOff else NeoGlyph.Eye,
                    onClick = { onToggleThinking(!showThinking) },
                    contentDescription = stringResource(
                        if (showThinking) R.string.agent_chat_hide_thinking else R.string.agent_chat_show_thinking,
                    ),
                )
            }
        }
        // The reading surface is a Box so the status strip can float over it instead of pushing it
        // down: a strip that appeared and disappeared mid-interaction made the grid jump under the
        // reader's finger, and the content below lost height to a message often gone a second later.
        Box(Modifier.fillMaxWidth().weight(1f)) {
        if (view == AgentReading.CHAT) {
            ChatView(
                transcript = detail.transcript,
                loading = detail.transcriptLoading,
                showThinking = showThinking,
                // The reading's own time, from the detail state: it is stamped when the read lands,
                // not when the page recomposes, so the pill does not tick without a new read.
                readAt = detail.transcriptReadAt,
                onRefresh = onReloadChat,
                // The log is read from its tail, so "older" means "fetch a longer tail" - the same
                // idea as the terminal's history, one window per page.
                onLoadOlder = onLoadMoreChat,
                paneOnly = paneOnly,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (view == AgentReading.TERMINAL) NeoWell(
            // Terminal mode goes edge to edge. A rounded card inset from the page edges is a
            // document; the SSH page already paints its shell across the whole screen, and the two
            // pages should feel like the same instrument.
            modifier = Modifier
                .fillMaxSize()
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
                            // Keyed on the reading: the canvas measures its own geometry and parks
                            // itself on the right edge the first time it lays out. Without the key,
                            // coming back from 对话 reused the instance whose "already landed"
                            // flag was set against a layout it no longer had, and the page drew an
                            // empty grid. Switching readings is a new look at the pane, not a
                            // recomposition of the old one.
                            key(view) {
                            TerminalCanvas(
                                text = visibleText,
                                snapshot = paneTerminal?.liveSnapshot,
                                // A real pane is 100–230 columns because the host's terminal is wide,
                                // not because the agent uses them: `pane.read` pads every row out to
                                // the pane width. Clipping the layout to the ink the agent actually drew
                                // is what turns "somebody else's 230-column screen" into a terminal
                                // that fits a phone, so this page asks for the cap.
                                columnsCap = drawnColumns(visibleText).let { if (it <= 0) 0 else it + 2 },
                                tokens = LocalTerminalTokens.current,
                                // The type gives way before the layout does. A 100-column agent
                                // drawn at 13 sp needs about 850 dp of width and a phone has 400; at
                                // 7 sp the same columns fit and are still legible, so the page shrinks
                                // the grid until the agent's own layout is on screen at once. Below the
                                // legible floor the canvas stops shrinking and pans instead.
                                fontSize = TerminalUiState.DEFAULT_FONT_SIZE,
                                // Re-flowed lines were wrapped to this viewport, so there is
                                // nothing past the right edge to open on: landing there showed the
                                // second half of every line first.
                                //
                                // An agent's own layout is opened at its right edge on purpose —
                                // its panels put the answer at the end of the line and the reader
                                // came to read an answer. A shell is the other way round: a prompt
                                // and a command start at column zero, and opening on the right edge
                                // showed a directory listing with its left half cut off. So the
                                // horizontal landing follows the same choice `rawLayout` made.
                                scrollToEnd = rawLayout && !paneOnly,
                                // `fill = false`: a pane whose content is shorter than the page must
                                // sit at the top of it. Filling the parent put the last few lines at
                                // the bottom of a tall black box, which is not what a terminal does —
                                // the grid gets exactly the height of its own rows and the page's
                                // background takes the rest.
                                fill = !rawLayout,
                                // Room under the last line for the composer below this canvas, so
                                // following the tail never leaves the newest line reading as cut.
                                bottomGapRows = 1,
                                modifier = Modifier.padding(bottom = chipLane),
                                scrollRows = gridRows,
                                onScrollRows = { target ->
                                    // The core viewport is updated through onTerminalFollow after this value is applied.
                                    // A drag is the reader taking the page: follow stops, and the
                                    // place they land becomes the anchor every later snapshot is
                                    // measured against.
                                    if (stickToBottom) {
                                        stickToBottom = false
                                    }
                                    gridRows = target.coerceIn(0f, gridMaxScroll.coerceAtLeast(target))
                                    anchorRows = (bottomRow() - gridRows).coerceAtLeast(0f)
                                    val following = kotlin.math.abs(gridRows - bottomRow()) <= 1f
                                    terminalEvent(
                                        TerminalEvent.FollowChanged(
                                            following = following,
                                            firstVisibleRow = gridRows.toInt(),
                                        ),
                                    )
                                    onTerminalFollow(
                                        following,
                                        (bottomRow() - gridRows).coerceAtLeast(0f).toInt(),
                                    )
                                    // Pre-load 5 rows before the top so the content is already there when
                                    // the reader arrives. Waiting for gridRows <= 1f meant they hit
                                    // the ceiling, saw nothing, and waited for a network round-trip.
                                    if (gridRows <= 5f) onLoadMoreHistory()
                                    if (kotlin.math.abs(gridRows - bottomRow()) <= 1f) {
                                        stickToBottom = true
                                        unseenOutput = false
                                        anchorRows = 0f
                                        terminalEvent(
                                            TerminalEvent.FollowChanged(following = true, firstVisibleRow = gridRows.toInt()),
                                        )
                                    }
                                },
                                following = stickToBottom,
                                onScanner = { gridScanner = it },
                                onMaxScrollRows = { ceiling ->
                                    // A page that believes it is following has to be told the
                                    // ceiling moved, or it stops following the moment the keyboard
                                    // opens: the IME shortens the pane, `rowsOnScreen` drops, the
                                    // bottom row moves down — and the follow effect, keyed on the
                                    // ceiling, never runs again because the ceiling unchanged in a
                                    // number that is still one frame stale. Landing here keeps the
                                    // newest line the newest line no matter who resized the page.
                                    gridMaxScroll = ceiling
                                    if (stickToBottom && kotlin.math.abs(gridRows - ceiling) > 0.5f) {
                                        gridRows = ceiling
                                    }
                                },
                                onHorizontalOverflow = { left, right, _ ->
                                    if (hiddenLeft != left) hiddenLeft = left
                                    if (hiddenRight != right) hiddenRight = right
                                },
                                onRowsCut = { left, right, count ->
                                    if (rowsCutLeft != left) rowsCutLeft = left
                                    if (rowsCutRight != right) rowsCutRight = right
                                    if (cutRowsOnScreen != count) cutRowsOnScreen = count
                                },
                                // Double tap is Tab, the key a phone keyboard never has. A single tap
                                // means "type" while we own the input: it raises the IME bridge
                                // rather than leaving the reader looking at a keyboard-less screen.
                                onDoubleTap = if (readOnly) null else ({
                                    terminalEvent(TerminalEvent.Keystroke("	"))
                                    onSendKeys(listOf("tab"))
                                }),
                                // Reading a phone-width screen is the page's default. The agent drew
                                // its layout for a 230-column host terminal, and reproducing that on a
                                // 400 dp phone at a legible size is not possible: the choice is panning
                                // or re-flowing, and a reader wants to read. Re-flow is what this does
                                // unless the reader explicitly asks for the raw layout.
                                wrapProse = !rawLayout,
                                selection = gridSelection,
                                onLongPress = { col, row ->
                                    gridSelection = GridSelection(col to row, col to row)
                                },
                                onSelectDrag = { col, row ->
                                    val current = gridSelection
                                    gridSelection = if (current == null) {
                                        GridSelection(col to row, col to row)
                                    } else {
                                        current.copy(focus = col to row)
                                    }
                                },
                                onSelectionText = { text -> gridSelectionText = text },
                                onTap = if (paneControlling && !readOnly) {
                                    ({ _, _ -> paneInputView?.requestInput() })
                                } else if (readOnly) {
                                    null
                                } else {
                                    ({ col, row -> onGridTap(col, row) })
                                },
                            )
                            }
                        }
                        // Edge cues, drawn only on the rows that are actually cut off — one per run of
                        // such rows, so a page whose only clipped line is the seventh says so on the
                        // seventh line. A single cue pinned to the middle of the screen said "some
                        // content continues" and pointed at a row that very often continued nothing.
                        if (hiddenLeft > 0) {
                            CutBands(
                                rows = rowsCutLeft,
                                rowsOnScreen = cutRowsOnScreen,
                                pointsRight = false,
                                // Double-tap is Tab, so "back to column zero" needs its own gesture:
                                // the cue that only exists while content is hidden that way.
                                onClick = { pendingScroll = 0f },
                            )
                        }
                        if (hiddenRight > 0) {
                            CutBands(rows = rowsCutRight, rowsOnScreen = cutRowsOnScreen, pointsRight = true, onClick = null)
                        }
                        if (detail.loading && detail.text.isNotBlank()) {
                            NeoSpinner(Modifier.align(Alignment.TopEnd).padding(12.dp).size(16.dp), color = TerminalMuted)
                        }
                        Box(Modifier.align(Alignment.BottomEnd).padding(end = DsSpace.s, bottom = DsSpace.s)) {
                            if (gridSelection != null) {
                                Row(
                                    Modifier
                                        .clip(RoundedCornerShape(DsRadius.control))
                                        .background(TerminalBackground.copy(alpha = 0.94f))
                                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(DsRadius.control))
                                        .padding(horizontal = DsSpace.xs, vertical = DsSpace.xxs),
                                    horizontalArrangement = Arrangement.spacedBy(DsSpace.xs),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    NeoButton(
                                        label = stringResource(R.string.common_copy),
                                        onClick = {
                                            if (gridSelectionText.isNotBlank()) {
                                                clipboard.setText(AnnotatedString(gridSelectionText))
                                                Toast.makeText(context, copiedToast, Toast.LENGTH_SHORT).show()
                                            }
                                            gridSelection = null
                                        },
                                        tone = NeoButtonTone.Ghost,
                                        compact = true,
                                        enabled = gridSelectionText.isNotBlank(),
                                    )
                                    NeoButton(
                                        label = stringResource(R.string.common_cancel),
                                        onClick = { gridSelection = null },
                                        tone = NeoButtonTone.Ghost,
                                        compact = true,
                                    )
                                }
                            } else {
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
                        }
                        // Mounted for the page's whole life and switched off with `isEnabled`,
                        // never added on takeover. Mounting it at the moment of the tap asked a
                        // view that had never been in the window to take the keyboard, and the
                        // request was dropped without an error: the reader tapped a screen that
                        // had just become theirs and nothing happened. Enabled whenever this page
                        // may type at all, because who owns the pane is the host's answer, and by
                        // the time it arrives the reader is often already mid-sentence.
                        run {
                            AndroidView(
                                factory = { context -> TerminalInputView(context).also { paneInputView = it } },
                                update = { view ->
                                    view.isEnabled = !readOnly
                                    view.onBytes = { out ->
                                        // Echoed locally before it leaves: the phone must show the
                                        // character the moment the key is pressed, not when the
                                        // remote pane's next frame happens to arrive.
                                        terminalEvent(TerminalEvent.Keystroke(out))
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
            modifier = Modifier.fillMaxWidth(),
        )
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
            AnimatedVisibility(view == AgentReading.TERMINAL && paneControlling && !readOnly) {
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
                            listOf(listOf("Esc" to "__esc", "⇧Tab" to "__shift_tab", "^C" to "__ctrl_c", "⌫" to "__backspace", "↑" to "up", "↓" to "down", "←" to "left", "→" to "right"))
                        } else {
                            listOf(
                            listOf("Esc" to "__esc", "⇧Tab" to "__shift_tab", "Tab" to "tab", "⌫" to "__backspace", "↑" to "up", "↓" to "down", "←" to "left", "→" to "right"),
                            if (paneOnly) {
                                listOf("Ctrl" to "__ctrl", "^C" to "__ctrl_c", "^D" to "__ctrl_d", "PgUp" to "__page_up", "PgDn" to "__page_down", "Enter" to "enter")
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
                                            dark = true,
                                            onPress = {
                                                when (key) {
                                                    "__stop" -> confirmStop = true
                                                    "__ctrl" -> ctrlSheetOpen = true
                                                    // Every control key goes down as bytes. A terminal
                                                    // sends bytes, and the bridge's key vocabulary is
                                                    // optional: routing Esc through a name made it the
                                                    // one key on this strip that stopped working on a
                                                    // bridge without that name, while its neighbours
                                                    // (⇧Tab, ⌫, PgUp) kept working. One rule for the
                                                    // whole strip is also one thing to explain.
                                                    "__shift_tab" -> onSendRawBytes("\u001B[Z")
                                                    "__backspace" -> onSendRawBytes("\u007F") // Del: backspace is a control byte, never a printable one.
                                                    "__page_up" -> onSendRawBytes("\u001B[5~")
                                                    "__page_down" -> onSendRawBytes("\u001B[6~")
                                                    "__esc" -> onSendRawBytes("\u001B")
                                                    "__ctrl_c" -> onSendRawBytes("\u0003")
                                                    "__ctrl_d" -> onSendRawBytes("\u0004")
                                                    "__ctrl_z" -> onSendRawBytes("\u001A")
                                                    "__ctrl_l" -> onSendRawBytes("\u000C")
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
            // The chip may only point at a page this screen is allowed to open. It used to be
            // drawn straight from the queue, so a page opened while its own read was still in
            // flight could carry the previous agent's suggestion.
            detail.nextAttention
                ?.takeIf { detail.hostConnected && !detail.loading }
                ?.let { next ->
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
            // Direct pane ownership only belongs to Terminal. Switching to Chat changes the reading,
            // not ownership: keep the lease, dismiss the terminal IME, and show the natural-language
            // composer so a controlled terminal never turns Chat into a keyboard hint.
            if (view == AgentReading.TERMINAL && paneControlling) {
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
                                if (!readOnly && detail.draft.isNotBlank() && detail.canSend) {
                                    if (view == AgentReading.CHAT) onSendPrompt(detail.draft) else onSendInput(detail.draft)
                                }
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
                        maxLines = 1,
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
                // Control letters are ASCII 1–26 by definition: ctrl-a is 0x01, so the byte is the
                // letter minus its position in the alphabet. Sending the name `ctrl-x` instead made
                // every letter the bridge did not enumerate silently do nothing — the sheet offered
                // 26 keys and only the few the bridge knew were real.
                val code = letter.lowercase().firstOrNull()?.let { it - 'a' + 1 }
                if (code != null && code in 1..26) onSendRawBytes(code.toChar().toString())
            },
            onDismiss = { ctrlSheetOpen = false },
        )
    }
    if (selecting) SelectionSheet(condenseScreenText(stripAnsi(detail.text)), resetKey = agent.key, onOpenLink = { link ->
        openLink(context, link)
    }, onCopy = {
        clipboard.setText(AnnotatedString(it))
        Toast.makeText(context, copiedToast, Toast.LENGTH_SHORT).show()
    }, onDismiss = { selecting = false })
    if (commandsOpen) {
        val cli = cliOf(agent.kind)
        val discovered = remember(detail.text) { discoverCommands(detail.text) }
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
    modifier: Modifier = Modifier,
) {
    val colors = ds()
    val error = detail.error
    val notice = detail.operationNotice
    val verifyRemoteSaid = stringResource(R.string.agent_verify_remote)
    val lamp: Color
    val message: String
    var action: (@Composable () -> Unit)? = null
    when {
        error != null -> {
            lamp = colors.danger
            message = error
            // A refusal to write ("the last write has no receipt") is an error, but re-reading is
            // not the way out of it: the screen may be identical forever, and then no read ever
            // proves anything. Offer the human the confirmation that actually releases the lock,
            // so the one line explaining the refusal is also the line that ends it.
            if (detail.canVerifyOperation) action = {
                NeoButton(
                    // The short label is what has to fit; the full sentence is what a screen
                    // reader says, and the message beside it already spells out the situation.
                    label = stringResource(R.string.agent_verify_remote_action),
                    onClick = onVerify,
                    tone = NeoButtonTone.Ghost,
                    compact = true,
                    modifier = Modifier.semantics {
                        contentDescription = verifyRemoteSaid
                    },
                )
            } else if (detail.hostConnected) action = {
                NeoButton(
                    label = stringResource(R.string.agent_reread),
                    onClick = onRefresh,
                    tone = NeoButtonTone.Ghost,
                    enabled = !detail.loading,
                    compact = true,
                )
            } else {
                // The error says "reconnect first" and this branch had no way to do it: `error`
                // outranks `!hostConnected` in this `when`, so the one control that reconnects was
                // unreachable exactly when the message asked for it.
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
        }

        notice != null -> {
            lamp = if (detail.operationUncertain) colors.warn else colors.ok
            message = notice
            if (detail.canVerifyOperation) action = {
                NeoButton(
                    label = stringResource(R.string.agent_verify_remote_action),
                    onClick = onVerify,
                    tone = NeoButtonTone.Ghost,
                    compact = true,
                    modifier = Modifier.semantics { contentDescription = verifyRemoteSaid },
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
            if (detail.hostConnected) action = {
                NeoButton(
                    label = stringResource(R.string.agent_reread),
                    onClick = onRefresh,
                    tone = NeoButtonTone.Ghost,
                    enabled = !detail.loading,
                    compact = true,
                )
            }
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
    Column(
        modifier.fillMaxWidth().padding(start = DsSpace.m, end = DsSpace.m, top = DsSpace.xs, bottom = DsSpace.xxs),
    ) {
        Row(
            Modifier.fillMaxWidth(),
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
        }
        // The action gets its own row. Sharing one row with the message made the button the
        // message's competitor for width, and the message — the part that explains what went
        // wrong — was the one that got ellipsised down to a fragment.
        if (action != null) {
            Row(
                Modifier.fillMaxWidth().padding(start = DsSpace.s, top = DsSpace.xs),
                horizontalArrangement = Arrangement.End,
            ) {
                action.invoke()
            }
        }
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

/**
 * The cue that a row continues past the edge of the screen.
 *
 * A real agent screen is 100+ columns and a portrait phone shows about 40 of them, so this is on
 * screen almost always. A fade and a chevron rather than a solid bar: a bar reads as "the content
 * stops here", which is the opposite of what a hidden column means. The fade goes to the terminal's
 * own background so it costs no contrast against the text it covers.
 */
@Composable
private fun BoxScope.CutBands(
    rows: List<Int>,
    rowsOnScreen: Int,
    pointsRight: Boolean,
    onClick: (() -> Unit)?,
) {
    if (rows.isEmpty() || rowsOnScreen <= 0) return
    val tokens = LocalTerminalTokens.current
    // One cue per run of consecutive cut rows. A page of prose has one long run (or none); a
    // table whose only wide row is the fourth draws exactly one band over the fourth row, which
    // is the whole point — the reader can see WHICH line continues, not merely that something does.
    val bands = ArrayList<IntRange>()
    var start = rows.first()
    var previous = start
    for (row in rows.drop(1)) {
        if (row == previous + 1) {
            previous = row
        } else {
            bands.add(start..previous)
            start = row
            previous = row
        }
    }
    bands.add(start..previous)
    // Its own measuring box per band, aligned to the top edge, so `offset` can place the band at a
    // fraction of the viewport height without this composable needing to know either the row height
    // or the pixel height of the canvas — the renderer is the only thing that measures those.
    BoxWithConstraints(
        modifier = Modifier.align(if (pointsRight) Alignment.TopEnd else Alignment.TopStart),
    ) {
        val viewport = maxHeight
        bands.forEach { band ->
            Box(
                Modifier
                    .offset(y = viewport * band.first / rowsOnScreen)
                    .height((viewport / rowsOnScreen * (band.last - band.first + 1)).coerceAtLeast(1.dp))
                    .width(20.dp)
                    .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                    .background(
                        Brush.horizontalGradient(
                            if (pointsRight) listOf(Color.Transparent, tokens.background) else
                                listOf(tokens.background, Color.Transparent),
                        ),
                    ),
                contentAlignment = if (pointsRight) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                // `muted` is the token that is allowed to be low-contrast decoration; the arrow must
                // never out-shout the terminal text it sits beside. It sits on its own wash because
                // the agent CLIs draw coloured panels right up to the edge, and a bare grey glyph
                // over a blue panel read as part of that panel rather than as a cue.
                Box(
                    Modifier
                        .padding(horizontal = 2.dp)
                        .clip(RoundedCornerShape(50))
                        .background(tokens.background.copy(alpha = 0.82f))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = if (pointsRight) "›" else "‹",
                        color = tokens.muted,
                        fontSize = 14.sp,
                    )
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
            .heightIn(min = 40.dp)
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

/** Says out loud that this page owns the pane's keyboard, because the desktop window cannot type. */
@Composable
private fun TakeoverChip() {
    val colors = ds()
    Text(
        text = stringResource(R.string.agent_takeover_chip),
        style = DsTypography.micro,
        color = colors.danger,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(DsRadius.pill))
            .background(colors.danger.copy(alpha = 0.12f))
            .padding(horizontal = DsSpace.s + 2.dp, vertical = 2.dp),
    )
}

/**
 * How far the agent CLI actually drew, in columns.
 *
 * A real pane is 100+ columns because the host's terminal is wide, not because the agent uses them:
 * `pane.read` pads every row out to the pane's width, so a line that ends at column 55 still arrives
 * as a 230-cell row. Sizing the grid from those padded widths made the page a window onto the left
 * third of a layout that was not that wide in the first place, and panning became the only way to
 * read a sentence — the complaint was fair.
 *
 * So the width comes from the ink: the furthest a row actually puts a glyph. Blank rows (the pane's
 * own viewport padding, or a program that has not drawn its bottom half) contribute nothing.
 */
internal fun drawnColumns(text: String): Int {
    val rows = TerminalGrid.parse(text)
    return rows.maxOfOrNull { row ->
        row.runs.sumOf { run -> if (run.text.isBlank()) 0 else run.col + run.cells }
    } ?: 0
}

