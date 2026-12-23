package dev.herdwatch.ui

import dev.herdwatch.domain.GridSelection

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll


import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import android.widget.Toast
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.sp
import dev.herdwatch.R
import dev.herdwatch.term.VtRun
import dev.herdwatch.term.VtProgramStatus
import dev.herdwatch.model.AgentStatus
import dev.herdwatch.ui.theme.agentStatusColor
import dev.herdwatch.ui.design.PageBarSpec
import dev.herdwatch.ui.design.DsMono
import dev.herdwatch.ui.design.NeoLamp
import dev.herdwatch.ui.design.NeoSheet
import dev.herdwatch.ui.design.DsElev
import dev.herdwatch.ui.design.DsRadius
import dev.herdwatch.ui.design.DsSpace
import dev.herdwatch.ui.design.DsTypography
import dev.herdwatch.ui.design.NeoButton
import dev.herdwatch.ui.design.NeoButtonTone
import dev.herdwatch.ui.design.NeoDialog
import dev.herdwatch.ui.design.NeoGlyph
import dev.herdwatch.ui.design.NeoIcon
import dev.herdwatch.ui.design.NeoIconButton
import dev.herdwatch.ui.design.NeoMenu
import dev.herdwatch.ui.design.NeoMenuItem
import dev.herdwatch.ui.design.NeoSpinner
import dev.herdwatch.ui.design.NeoShadowBleed
import dev.herdwatch.ui.design.NeoWell
import dev.herdwatch.ui.design.ds
import dev.herdwatch.term.VtSnapshot
import dev.herdwatch.ui.theme.LocalTerminalTokens
import kotlin.math.roundToInt
import dev.herdwatch.ui.motionMillis

/**
 * A real interactive SSH shell. Herdr is not involved: this renders the PTY stream directly,
 * so any SSH host works here. Supervision (agent status, approvals, snapshots) stays on the
 * Herdr pages.
 */
/**
 * A Herdr pane on this machine, offered from inside the shell. Navigating to it is all this does:
 * the pane belongs to Herdr, so "attaching" our PTY to it would be a different process pretending
 * to be the same one.
 */
data class PaneShortcut(
    val paneId: String,
    val label: String,
    /** Status string resource, resolved at draw time so the sheet follows the app language. */
    val statusRes: Int?,
    val attention: Boolean,
)

/** Glyph run used to derive the monospace advance width without per-glyph rounding. */
private const val PROBE_COLUMNS = 40

/** How long the grid must hold still before the PTY is told about a new size. */
private const val RESIZE_SETTLE_MS = 220L

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TerminalScreen(
    state: TerminalUiState,
    onBack: () -> Unit,
    onReconnect: () -> Unit,
    onInput: (String, Boolean) -> Unit,
    onKey: (String) -> Unit,
    onResize: (Int, Int) -> Unit,
    onFontSize: (Float) -> Unit,
    onFollow: () -> Unit,
    onTrustFingerprint: () -> Unit,
    /** Ends this session for real; leaving the page only detaches. */
    onCloseSession: () -> Unit = onBack,
    /** Opens the host editor. Default no-op so existing call sites compile; App.kt must wire it. */
    onEditHost: () -> Unit = {},
    /** Herdr panes on this host; empty on a machine without a bridge. */
    panes: List<PaneShortcut> = emptyList(),
    onOpenPane: (String) -> Unit = {},
) {
    val term = LocalTerminalTokens.current
    val clipboard = LocalClipboardManager.current
    // The system keyboard is the terminal keyboard. The extra Esc/Ctrl/arrows strip starts out of
    // the way and can be opened when needed; it is not a replacement command composer.
    // The key row IS the product on a phone: Esc, Tab and Ctrl are why you opened a terminal here
    // instead of a chat box. Hiding it behind an icon meant a first-time user never found Ctrl-C.
    var keyboardExpanded by rememberSaveable { mutableStateOf(true) }
    var gridScrolledUp by remember { mutableStateOf(false) }
    var terminalInputView by remember { mutableStateOf<TerminalInputView?>(null) }
    val requestTerminalInput = { if (state.connected) terminalInputView?.requestInput() }
    val showKeyboardLabel = stringResource(R.string.terminal_show_keyboard)
    val selectLabel = stringResource(R.string.terminal_select_text)
    val hideKeysDesc = stringResource(R.string.terminal_keys_collapse_desc)
    val showKeysDesc = stringResource(R.string.terminal_keys_expand_desc)

    // Clipboard paste goes out through the ordinary key/write path. When the remote turned on
    // bracketed paste (DECSET 2004) a multi-line payload is wrapped so editors receive it
    // atomically instead of running each line as its own command.
    val pasteFromClipboard = paste@{
        val text = clipboard.getText()?.text ?: return@paste
        if (text.isEmpty() || !state.connected) return@paste
        onKey(bracketedPastePayload(text, state.snapshot?.bracketedPaste == true))
        onFollow()
    }

    // Ctrl is latched for the next key, whichever keyboard sends it. Putting the latch inside the
    // key bar meant "Ctrl then c" only worked for the on-screen key — the system keyboard, which is
    // the one most people actually type on, ignored the latch entirely.
    var ctrlLatched by rememberSaveable { mutableStateOf(false) }
    var altLatched by rememberSaveable { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    // Search state. The buffer is the whole snapshot the app already holds, so a lookup is a scan
    // of rows we are drawing anyway — no request, no cursor, and it works offline.
    // Visibility and query persist together: restoring the text without the bar (or vice versa)
    // left an orphaned state after process death.
    var findOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var matchAt by remember { mutableIntStateOf(0) }
    val searchLines = remember(state.snapshot?.revision, findOpen) {
        if (!findOpen) emptyList() else state.snapshot?.let { snap ->
            if (snap.alternateScreen) snap.lines.takeLast(snap.rows) else snap.lines
        }.orEmpty()
    }
    // Flatten each row once per snapshot. Streaming output replaces the snapshot every frame, so
    // rebuilding the text of thousands of lines for every query keystroke made find feel heavy.
    val searchText = remember(searchLines) {
        searchLines.map { line -> line.runs.joinToString("") { it.text } }
    }
    val matches = remember(searchText, query) {
        if (query.isBlank()) emptyList() else searchText.indices.filter { index ->
            searchText[index].contains(query, ignoreCase = true)
        }
    }
    val activeLine = if (matches.isEmpty()) -1 else matches[matchAt.coerceIn(0, matches.lastIndex)]
    // Back closes the find bar before it leaves the page: the bar is a transient tool over the
    // buffer, and leaving the terminal because a search was open threw away the reader's context.
    BackHandler(enabled = findOpen) {
        findOpen = false
        query = ""
    }
    // One funnel for every key source: the on-screen bar, the system keyboard and hardware keys.
    // Ctrl+C has to mean the same thing whichever of them produced the "c".
    // A BEL is the program asking for attention. A phone cannot beep politely, so it ticks —
    // the same signal a key press gives, which is enough to look up from whatever else you were
    // reading without becoming a notification.
    val bellFeedback = LocalHapticFeedback.current
    var lastBell by remember { mutableLongStateOf(state.snapshot?.bellCount ?: 0L) }
    LaunchedEffect(state.snapshot?.bellCount) {
        val now = state.snapshot?.bellCount ?: 0L
        if (now > lastBell) bellFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
        lastBell = now
    }

    val sendKey: (String) -> Unit = { sequence ->
        val wasCtrl = ctrlLatched
        val wasAlt = altLatched
        // Both latches clear on the next key, whatever that key was: a modifier that stayed latched
        // after an arrow key would quietly corrupt the following command.
        ctrlLatched = false
        altLatched = false
        onKey(applyTerminalModifiers(sequence, ctrl = wasCtrl, alt = wasAlt))
    }

    // Read IME visibility before windowInsetsPadding(ime) consumes it below, so the two-row key
    // bar collapses to one row while the soft keyboard is up instead of crushing the viewport.
    val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    // The status bar inset belongs to this page, not to the app scaffold: the terminal paints its
    // own background edge to edge, so insetting the whole tree would leave a light band above it.
    Column(
        Modifier.fillMaxSize().background(term.background)
            .windowInsetsPadding(WindowInsets.statusBars),
    ) {
        TerminalBar(
            state = state,
            onBack = onBack,
            onReconnect = onReconnect,
            onFontSize = onFontSize,
            onPaste = pasteFromClipboard,
            keysExpanded = keyboardExpanded,
            onToggleKeys = { keyboardExpanded = !keyboardExpanded },
            onFind = { findOpen = true },
            onKey = { seq -> onKey(seq); onFollow() },
            onFollow = onFollow,
            onClose = { onCloseSession() },
            panes = panes,
            onOpenPane = onOpenPane,
        )
        // A tap opens the keyboard; a double tap sends Tab, the key a shell needs most and the one
        // no phone keyboard offers by default. Termius and Blink both teach this pair.
        var lastTapAt by remember { mutableLongStateOf(0L) }
        val tapHaptics = LocalHapticFeedback.current
        Box(
            Modifier.weight(1f).fillMaxWidth().combinedClickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
                onClickLabel = showKeyboardLabel,
                onLongClickLabel = selectLabel,
                // Selection inside a LazyColumn that also answers taps never reliably won the gesture
                // round in testing, so a long press does the one thing a reader wants there — opens
                // the buffer as selectable text — instead of starting a selection nobody could drag.
                onLongClick = {
                    tapHaptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    selecting = true
                },
                onClick = {
                    val now = System.currentTimeMillis()
                    if (now - lastTapAt in 1..280L) {
                        lastTapAt = 0L
                        if (state.connected) {
                            tapHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onKey("	")
                            onFollow()
                        }
                    } else {
                        lastTapAt = now
                        requestTerminalInput()
                    }
                },
            ),
        ) {
            val snapshot = state.snapshot
            if (snapshot != null && snapshot.lines.isNotEmpty()) {
                // Two-finger pinch resizes the text, exactly as it does in every mature terminal on
                // a phone. One finger must keep scrolling the buffer, so the gesture only takes
                // over once a second pointer is down.
                val currentFont = rememberUpdatedState(state.fontSize)
                val pinch = Modifier.pointerInput(Unit) {
                    awaitEachGesture {
                        var base = 0f
                        var accumulated = 1f
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.count { it.pressed }
                            if (pressed >= 2) {
                                if (base == 0f) {
                                    base = currentFont.value
                                    accumulated = 1f
                                }
                                accumulated *= event.calculateZoom()
                                // Snap to half points: pinching otherwise persisted a new preference
                                // and re-laid out the grid on every pointer event.
                                val next = ((base * accumulated).coerceIn(9f, 22f) * 2f).roundToInt() / 2f
                                onFontSize(next)
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                Box(pinch) {
                TerminalGrid(
                    snapshot = snapshot,
                    fontSize = state.fontSize,
                    followRequests = state.followRequests,
                    onResize = onResize,
                    onFollow = onFollow,
                    onScrolledUp = { gridScrolledUp = it },
                    query = if (findOpen) query else "",
                    activeLine = if (findOpen) activeLine else -1,
                )
                }
            } else if (state.error == null || state.connected) {
                // With a failure card in the middle, the empty-state text behind it printed the
                // same target twice and left a stray cursor block at the top of the screen.
                EmptyTerminal(state)
            }
            if (state.connecting) {
                Row(
                    Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
                        .background(term.muted.copy(alpha = 0.16f), RoundedCornerShape(DsRadius.key))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NeoSpinner(Modifier.size(12.dp), color = term.accent, strokeWidth = 1.6.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.terminal_connecting), color = term.text, style = DsTypography.caption)
                }
            }
            // Transient input-backpressure notice: the session is alive, some keys were dropped.
            // No animation — it appears and clears with state, so reduced motion is respected.
            state.inputNotice?.let { notice ->
                Box(
                    Modifier.align(Alignment.TopCenter).padding(top = 12.dp, start = 20.dp, end = 20.dp)
                        .background(term.risk.copy(alpha = 0.14f), RoundedCornerShape(DsRadius.key))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(notice, color = term.text, style = DsTypography.caption)
                }
            }
            // This transparent field is only an IME bridge. The remote PTY draws the actual cursor
            // and input, so there must be no local command field, Send button, or duplicated text.
            TerminalImeCapture(
                enabled = state.connected,
                sessionNonce = state.sessionNonce,
                applicationCursorKeys = state.snapshot?.applicationCursorKeys == true,
                bracketedPaste = state.snapshot?.bracketedPaste == true,
                onKey = { sendKey(it); onFollow() },
                onView = { terminalInputView = it },
                modifier = Modifier.align(Alignment.BottomStart),
            )
            // The two terminal-only controls float over the grid's bottom edge instead of taking a
            // permanent 48dp row away from the PTY. The system keyboard itself opens by tapping
            // anywhere in the grid.
            Row(
                Modifier.align(Alignment.BottomEnd)
                    .padding(end = DsSpace.s, bottom = DsSpace.xxs),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TerminalScrollPill(visible = gridScrolledUp, onFollow = onFollow)
                Spacer(Modifier.width(DsSpace.xxs))
                TerminalOverlayPill(
                    glyph = NeoGlyph.Keyboard,
                    description = if (keyboardExpanded) hideKeysDesc else showKeysDesc,
                    onClick = {
                        val next = !keyboardExpanded
                        keyboardExpanded = next
                        if (next) requestTerminalInput()
                    },
                    active = keyboardExpanded,
                )
            }
            state.error?.takeIf { !state.connected }?.let { message ->
                Column(
                    // A card painted with the page's own background was invisible: only the text
                    // and the button floated. A raised ink wash plus a hairline makes it a panel.
                    Modifier.align(Alignment.Center).padding(20.dp)
                        .clip(RoundedCornerShape(DsRadius.card))
                        .background(term.text.copy(alpha = 0.05f))
                        .border(1.dp, term.muted.copy(alpha = 0.22f), RoundedCornerShape(DsRadius.card))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // The title and the one primary button follow the failure class: a wrong
                    // password or an OTP prompt is fixed by editing the connection, never by
                    // dialling the same credentials again.
                    Text(stringResource(terminalErrorTitleRes(state.problem)), color = term.risk, style = DsTypography.headline)
                    Text(message, color = term.text, style = DsTypography.body)
                    terminalErrorHintRes(state.problem, state.exitStatus)?.let { hint ->
                        Text(stringResource(hint), color = term.muted, style = DsTypography.caption)
                    }
                    if (state.retrying) {
                        // Say that the app is already working on it: a bare error plus a button makes
                        // the user think nothing happens until they tap.
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            NeoSpinner(Modifier.size(12.dp), color = term.accent, strokeWidth = 1.6.dp)
                            Spacer(Modifier.width(DsSpace.s))
                            Text(
                                stringResource(R.string.terminal_retrying, state.retryAttempt),
                                color = term.muted,
                                style = DsTypography.caption,
                            )
                        }
                    }
                    when (terminalErrorAction(state.problem)) {
                        TerminalErrorAction.EDIT_HOST -> NeoButton(
                            label = stringResource(R.string.terminal_edit_connection),
                            onClick = onEditHost,
                            tone = NeoButtonTone.Primary,
                        )
                        TerminalErrorAction.RECONNECT -> NeoButton(
                            label = stringResource(
                                if (state.retrying) R.string.common_reconnect_now else R.string.common_reconnect,
                            ),
                            onClick = onReconnect,
                            tone = NeoButtonTone.Primary,
                        )
                    }
                }
            }
        }
        if (findOpen) {
            TerminalFindBar(
            query = query,
            onQuery = { query = it; matchAt = 0 },
            matches = matches.size,
            position = if (matches.isEmpty()) 0 else matchAt + 1,
            onPrev = { if (matches.isNotEmpty()) matchAt = (matchAt - 1 + matches.size) % matches.size },
            onNext = { if (matches.isNotEmpty()) matchAt = (matchAt + 1) % matches.size },
            onClose = { findOpen = false; query = "" },
        )
    }

        Box(Modifier.fillMaxWidth().background(term.background)) {
            Column(
                Modifier.fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                    .padding(horizontal = 10.dp),
            ) {
                // The key bar toggle lives in the overflow menu and a small floating action sits
                // on the grid itself. A whole row above the keys ("Hide keys · 47×28") spent 48dp
                // on a debug readout and pushed the terminal up for no benefit.
                AnimatedVisibility(
                    visible = keyboardExpanded,
                    enter = fadeIn(tween(motionMillis(120))) + expandVertically(tween(motionMillis(160))),
                    exit = fadeOut(tween(motionMillis(100))) + shrinkVertically(tween(motionMillis(140))),
                ) {
                    TerminalKeys(
                        onKey = sendKey,
                        enabled = state.connected,
                        ctrl = ctrlLatched,
                        onToggleCtrl = { ctrlLatched = !ctrlLatched },
                        alt = altLatched,
                        onToggleAlt = { altLatched = !altLatched },
                        // Collapse to one row when the soft keyboard is open so the terminal keeps
                        // usable height; restore both rows as soon as the keyboard closes.
                        secondRow = !imeOpen,
                        applicationCursorKeys = state.snapshot?.applicationCursorKeys == true,
                    )
                }
                Spacer(Modifier.size(6.dp))
            }
        }
    }

    state.pendingFingerprint?.let { fingerprint ->
        HostFingerprintDialog(
            fingerprint = fingerprint,
            keyType = state.pendingKeyType,
            hostLabel = state.hostLabel.ifBlank { state.target },
            onCancel = onBack,
            onTrust = onTrustFingerprint,
        )
    }
    val uiContext = LocalContext.current
    // A terminal is watched, not tapped: keep the screen awake for as long as the session is up,
    // the same way an SSH client on a desktop never dims while a build is running.
    val hostView = LocalView.current
    DisposableEffect(state.connected) {
        hostView.keepScreenOn = state.connected
        onDispose { hostView.keepScreenOn = false }
    }
    if (selecting) {
        val buffer = snapshotTextForCopy(state.snapshot)
        TerminalSelectionSheet(
            text = buffer,
            fontSize = state.fontSize,
            onCopy = {
                copyToClipboard(uiContext, "terminal", it, sensitive = true)
                Toast.makeText(uiContext, uiContext.getString(R.string.terminal_copied), Toast.LENGTH_SHORT).show()
            },
            onOpen = { link ->
                selecting = false
                openLink(uiContext, link)
            },
            onDismiss = { selecting = false },
        )
    }
}

@Composable
private fun TerminalBar(
    state: TerminalUiState,
    onBack: () -> Unit,
    onReconnect: () -> Unit,
    onFontSize: (Float) -> Unit,
    onPaste: () -> Unit,
    keysExpanded: Boolean,
    onToggleKeys: () -> Unit,
    onFind: () -> Unit,
    onKey: (String) -> Unit,
    onFollow: () -> Unit,
    onClose: () -> Unit,
    panes: List<PaneShortcut> = emptyList(),
    onOpenPane: (String) -> Unit = {},
) {
    val term = LocalTerminalTokens.current
    val shareContext = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var paneSheet by remember { mutableStateOf(false) }
    // Reconnect tears down the shell and wipes the buffer. While a session is live a stray tap on
    // the header icon must not kill a running build, so it routes through a confirmation; when
    // already disconnected it reconnects immediately.
    var confirmReconnect by remember { mutableStateOf(false) }
    // Same rule as ending a session from the machine list: a live shell holds work on the far
    // side, so one tap in a menu must not drop it without asking. A dead session ends directly.
    var confirmClose by remember { mutableStateOf(false) }
    val fontSizeLabel = stringResource(R.string.terminal_font_size, state.fontSize.roundToInt())
    Row(
        Modifier.fillMaxWidth()
            .padding(start = PageBarSpec.start, end = PageBarSpec.end, top = PageBarSpec.top, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NeoIconButton(
            glyph = NeoGlyph.Back,
            onClick = onBack,
            contentDescription = stringResource(R.string.terminal_back_desc),
            tint = term.text,
        )
        // The title column owns all the leftover width and everything inside it ellipsises.
        // Letting the column shrink to its content instead gave the target ~60dp ("li…"), because
        // the pip and the two icon buttons were measured first.
        Column(Modifier.weight(1f)) {
            Text(
                state.hostLabel.ifBlank { state.target },
                color = term.text,
                // One ramp for every page that names itself: the inbox speaks loudest, a pushed
                // page (this one, the agent page, settings, structure) one step under it. This page
                // used to pick its own size, which is exactly how it drifted from the agent page.
                style = DsTypography.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                // No mode tag: this page is the ssh terminal — a badge saying so spent the width
                // that the ssh target needed, and the agent page dropped its badge for the same
                // reason. What is left is state plus one identifying line.
                ConnectionPip(state)
                // The program's own status report (OSC 7501), beside the connection pip because both
                // answer "what is happening now". Shown only while a record exists: no chip means
                // the program said nothing, which is not the same as it saying "idle".
                val status = state.snapshot?.status
                if (status != null) {
                    Spacer(Modifier.width(DsSpace.xs))
                    // The chip replaces the name slot rather than sharing it. Three facts on a
                    // 360dp row cut whichever came last: first "working · …", then "已连". The
                    // program's state is the one worth the width; the machine is the line above.
                    ProgramStatusChip(status, Modifier.weight(1f, fill = false))
                } else {
                // One slot for two facts, because there is only room for one: what the program calls
                // itself (OSC 0/2 — vim, tmux, less all set it) when it has a name, otherwise the
                // ssh target. Printing both halved each and left "dev@…" and "vim model…".
                // Just the account: the machine name is the line above and the full target is one
                // tap away in the machine list. `user@192.0.2.10:22` never fit and always
                // ended in an ellipsis, which reads as a truncation bug rather than a choice.
                // bash publishes `user@host:cwd` as the title on every prompt, which is not a
                // program name and made this slot truncate itself ("dev@build-h…"). Titles
                // that look like a prompt are ignored; vim's `vim model.py` and tmux's session
                // name are what this slot is for.
                val programTitle = state.snapshot?.title
                    ?.takeIf { it.isNotBlank() && !SHELL_PROMPT_TITLE.containsMatchIn(it) }
                val subline = programTitle ?: state.target.substringBefore('@')
                Spacer(Modifier.width(DsSpace.xs))
                Text(
                    subline,
                    style = DsTypography.micro,
                    color = term.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                }
            }
        }
        // Icon only: the word "Reconnect" between the pip and the overflow menu had no room at
        // 360dp and wrapped into two overlapping lines.
        NeoIconButton(
            glyph = NeoGlyph.Refresh,
            onClick = { if (state.connected) confirmReconnect = true else onReconnect() },
            contentDescription = stringResource(R.string.terminal_reconnect_short),
            tint = term.text,
            enabled = !state.connecting,
        )
        Box {
            NeoIconButton(
                glyph = NeoGlyph.More,
                onClick = { menu = true },
                contentDescription = stringResource(R.string.terminal_options_desc),
                tint = term.text,
            )
            NeoMenu(expanded = menu, onDismissRequest = { menu = false }) {
                NeoMenuItem(
                    label = stringResource(R.string.terminal_font_larger),
                    onClick = { onFontSize(state.fontSize + 1f) },
                )
                NeoMenuItem(
                    label = stringResource(R.string.terminal_font_smaller),
                    onClick = { onFontSize(state.fontSize - 1f) },
                )
                NeoMenuItem(
                    label = fontSizeLabel,
                    onClick = { onFontSize(TerminalUiState.DEFAULT_FONT_SIZE) },
                    checked = state.fontSize == TerminalUiState.DEFAULT_FONT_SIZE,
                )
                NeoMenuItem(
                    label = stringResource(
                        if (keysExpanded) R.string.terminal_keys_hide_always else R.string.terminal_keys_show_always,
                    ),
                    onClick = { menu = false; onToggleKeys() },
                    checked = keysExpanded,
                )
                NeoMenuItem(
                    label = stringResource(R.string.terminal_paste),
                    onClick = { menu = false; onPaste() },
                )
                NeoMenuItem(
                    label = stringResource(R.string.terminal_find),
                    onClick = { menu = false; onFind() },
                )
                NeoMenuItem(
                    label = stringResource(R.string.terminal_jump_to_newest),
                    onClick = { menu = false; onFollow() },
                )
                // PgUp/PgDn live here as worded items so the on-screen key row can keep every cap
                // >=48dp wide; the sequences are the same ones the keys used to send.
                NeoMenuItem(
                    label = stringResource(R.string.terminal_page_up),
                    onClick = { menu = false; onKey("\u001B[5~") },
                )
                NeoMenuItem(
                    label = stringResource(R.string.terminal_page_down),
                    onClick = { menu = false; onKey("\u001B[6~") },
                )
                NeoMenuItem(
                    label = stringResource(R.string.terminal_share),
                    onClick = {
                        menu = false
                        val body = snapshotTextForCopy(state.snapshot)
                        if (body.isNotBlank()) {
                            val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                                .setType("text/plain")
                                .putExtra(android.content.Intent.EXTRA_TEXT, body)
                            shareContext.startActivity(
                                android.content.Intent.createChooser(
                                    send,
                                    shareContext.getString(R.string.terminal_share),
                                ),
                            )
                        }
                    },
                )
                // The shell and the supervisor are two views of one machine; without this you had to
                // walk back to Machines and open the tree to reach a pane that is one tap away.
                if (panes.isNotEmpty()) {
                    NeoMenuItem(
                        label = stringResource(R.string.terminal_panes, panes.size),
                        onClick = { menu = false; paneSheet = true },
                    )
                }
                // Leaving the page keeps the session alive now, so ending one needs its own,
                // deliberate item — otherwise the only way to free a phone's slot is to kill the app.
                NeoMenuItem(
                    label = stringResource(R.string.terminal_close_session),
                    onClick = { menu = false; if (state.connected) confirmClose = true else onClose() },
                    danger = true,
                )
            }
        }
    }
    if (paneSheet) {
        NeoSheet(onDismissRequest = { paneSheet = false }) {
            // NeoSheet's own column has no inset, so every sheet pays for its own.
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = DsSpace.l)) {
            Text(
                stringResource(R.string.terminal_panes_title),
                style = DsTypography.title,
                color = ds().text,
            )
            Text(
                stringResource(R.string.terminal_panes_hint),
                style = DsTypography.caption,
                color = ds().textSoft,
            )
            panes.forEach { pane ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(DsRadius.well))
                        .clickable { paneSheet = false; onOpenPane(pane.paneId) }
                        .padding(horizontal = DsSpace.s, vertical = DsSpace.s),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DsSpace.s),
                ) {
                    NeoLamp(
                        // Waiting is the only reason this list needs a lamp; everything else is
                        // "running or idle", which the status word already says.
                        color = if (pane.attention) agentStatusColor(AgentStatus.WAITING) else ds().textFaint,
                        size = 7.dp,
                        modifier = Modifier.clearAndSetSemantics { },
                    )
                    Text(
                        pane.label,
                        style = DsTypography.body,
                        color = ds().text,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    pane.statusRes?.let {
                        Text(stringResource(it), style = DsTypography.caption, color = ds().textSoft)
                    }
                }
            }
            }
        }
    }
    if (confirmReconnect) {
        NeoDialog(
            onDismissRequest = { confirmReconnect = false },
            title = stringResource(R.string.terminal_reconnect_confirm_title),
            subtitle = stringResource(R.string.terminal_reconnect_confirm_body),
            confirmLabel = stringResource(R.string.terminal_reconnect_short),
            onConfirm = { confirmReconnect = false; onReconnect() },
            dismissLabel = stringResource(R.string.common_cancel),
            destructive = true,
        )
    }
    if (confirmClose) {
        NeoDialog(
            onDismissRequest = { confirmClose = false },
            title = stringResource(
                R.string.hosts_end_title,
                state.hostLabel.ifBlank { state.target },
            ),
            subtitle = stringResource(R.string.hosts_end_body),
            confirmLabel = stringResource(R.string.terminal_close_session),
            onConfirm = { confirmClose = false; onClose() },
            dismissLabel = stringResource(R.string.common_cancel),
            destructive = true,
        )
    }
}

/**
 * The program's own words about itself, toned by consequence: `blocked`/`error` are the states
 * where the user is the blocker, `working` is the only one worth an accent.
 *
 * The state word is never translated — it comes from the program, and inventing a different word
 * on the client side is exactly the guessing this protocol exists to remove.
 */
@Composable
private fun ProgramStatusChip(status: VtProgramStatus, modifier: Modifier = Modifier) {
    val colors = ds()
    val ink = when (status.state) {
        "blocked", "error" -> colors.danger
        "working" -> colors.accent
        else -> colors.textSoft
    }
    val detail = status.progress?.let { stringResource(R.string.terminal_program_status_progress, it) }
        ?: status.kind
        ?: status.title?.takeIf { it.isNotBlank() }
        ?: status.message?.takeIf { it.isNotBlank() }
    val label = if (detail == null) {
        status.state
    } else {
        stringResource(R.string.terminal_program_status_detail, status.state, detail)
    }
    Text(
        label,
        style = DsTypography.micro,
        color = ink,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .background(ink.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
            .padding(horizontal = DsSpace.s, vertical = DsSpace.xxs),
    )
}

@Composable
private fun ConnectionPip(state: TerminalUiState, modifier: Modifier = Modifier) {
    val term = LocalTerminalTokens.current
    val color = when {
        state.connecting -> term.muted
        state.connected -> ds().ok
        else -> term.risk
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).background(color, RoundedCornerShape(DsRadius.pill)))
        Spacer(Modifier.width(5.dp))
        Text(
            when {
                state.connecting -> stringResource(R.string.terminal_state_connecting)
                state.connected -> stringResource(R.string.terminal_state_connected)
                else -> stringResource(R.string.terminal_state_disconnected)
            },
            color = term.muted,
            style = DsTypography.micro,
            maxLines = 1,
        )
    }
}

@Composable
private fun EmptyTerminal(state: TerminalUiState) {
    val term = LocalTerminalTokens.current
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(state.target, color = term.text, style = DsTypography.body)
        Spacer(Modifier.size(8.dp))
        Text(
            state.error ?: if (state.connecting) {
                stringResource(R.string.terminal_ssh_starting)
            } else {
                stringResource(R.string.terminal_no_output)
            },
            color = term.muted,
            style = DsTypography.body,
        )
    }
}

@Composable
private fun TerminalGrid(
    snapshot: VtSnapshot,
    fontSize: Float,
    followRequests: Long,
    onResize: (Int, Int) -> Unit,
    onFollow: () -> Unit,
    onScrolledUp: (Boolean) -> Unit,
    /** Text to mark inside the buffer; blank means no search is active. */
    query: String = "",
    /** Line the search is currently on, so the grid can jump to it. */
    activeLine: Int = -1,
) {
    val term = LocalTerminalTokens.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val lineHeightSp = fontSize * 1.3f
    val lineHeight = with(density) { lineHeightSp.sp.toDp() }

    // Measure the real advance width once per font size from a long run: a single-glyph result is
    // rounded to whole pixels, and that error accumulates over a 200-column ssh session.
    val probeStyle = TextStyle(fontFamily = DsMono, fontSize = fontSize.sp)
    val charWidthPx = remember(fontSize, probeStyle, measurer, density) {
        (measurer.measure("M".repeat(PROBE_COLUMNS), probeStyle).size.width.toFloat() / PROBE_COLUMNS)
            .coerceAtLeast(1f)
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // TerminalCanvas insets its own grid horizontally by 6dp on each side; measure against the
        // width the PTY actually gets so the resize sent to the host matches what can be drawn.
        val usableWidth = (maxWidth - 12.dp).coerceAtLeast(0.dp)
        val cols = (usableWidth / with(density) { charWidthPx.toDp() }).toInt().coerceAtLeast(20)
        // Keep the tallest height only for a fixed column count: that is what stops the IME
        // animating in from firing a resize (and host redraw) on every frame. A rotation or split
        // screen changes cols, and that is a real layout change: the retained height must be
        // dropped so the new rows are computed instead of leaving a strip of blank rows.
        var tallestHeight by remember(fontSize, cols) { mutableStateOf(0.dp) }
        LaunchedEffect(maxHeight, fontSize, cols) {
            if (maxHeight > tallestHeight) tallestHeight = maxHeight
        }
        val gridHeight = if (maxHeight > tallestHeight) maxHeight else tallestHeight
        val rows = (gridHeight / lineHeight).toInt().coerceAtLeast(1)
        LaunchedEffect(cols, rows) {
            delay(RESIZE_SETTLE_MS)
            onResize(cols, rows)
        }

        val fullScreen = snapshot.alternateScreen
        // A full-screen program owns the viewport; its scrollback (if any from before it started)
        // is not part of what it is painting, so render only the active grid rows.
        val displaySnapshot = remember(snapshot) {
            if (fullScreen) {
                snapshot.copy(
                    lines = snapshot.lines.takeLast(snapshot.rows),
                    scrollbackCount = 0,
                )
            } else {
                snapshot
            }
        }

        var scrollRows by remember { mutableFloatStateOf(0f) }
        var maxScrollRows by remember { mutableFloatStateOf(0f) }
        val viewportRows = (maxHeight / lineHeight).toInt().coerceAtLeast(1)
        val following = scrollRows >= maxScrollRows - 0.5f
        LaunchedEffect(following) { onScrolledUp(!following) }

        // Search result navigation: bring the active match to the top like the previous list did.
        LaunchedEffect(activeLine, fullScreen) {
            if (activeLine >= 0) {
                scrollRows = activeLine.toFloat().coerceIn(0f, maxScrollRows)
            }
        }
        LaunchedEffect(followRequests, fullScreen) {
            scrollRows = if (fullScreen) {
                alternateScreenScrollRow(snapshot.cursorRow, viewportRows, maxScrollRows)
            } else {
                maxScrollRows
            }
        }
        // In alternate screen (vim, tmux, less), opening the soft keyboard shrinks the visible
        // viewport while keeping PTY rows stable. Keep the cursor row scrolled into view so typing
        // `:wq` or commands at the bottom of the screen is never hidden behind the keyboard.
        LaunchedEffect(fullScreen, snapshot.cursorRow, viewportRows, maxScrollRows) {
            if (!fullScreen || maxScrollRows <= 0f) return@LaunchedEffect
            val top = scrollRows
            val bottom = top + viewportRows - 1f
            val cursor = snapshot.cursorRow.toFloat()
            if (cursor < top || cursor > bottom) {
                scrollRows = alternateScreenScrollRow(snapshot.cursorRow, viewportRows, maxScrollRows)
            }
        }

        TerminalCanvas(
            text = "",
            tokens = term,
            snapshot = displaySnapshot,
            fontSize = fontSize,
            modifier = Modifier.fillMaxSize(),
            scrollRows = scrollRows,
            onScrollRows = { scrollRows = it },
            following = following,
            fill = true,
            onMaxScrollRows = { maxLines ->
                maxScrollRows = maxLines
                if (following) scrollRows = maxLines
            },
            columnsCap = 0,
            wrapProse = false,
            searchQuery = query,
            activeSearchRow = activeLine,
        )
    }
}

/**
 * Find inside the buffer the app already holds.
 *
 * Deliberately not a remote search: the app has every row it draws, so matching is instant, works
 * offline, and cannot disturb the session. Position is shown as "3 / 12" because "3 matches" leaves
 * the user wondering where they are.
 */
@Composable
internal fun TerminalFindBar(
    query: String,
    onQuery: (String) -> Unit,
    matches: Int,
    position: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
) {
    val term = LocalTerminalTokens.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = DsSpace.s, vertical = DsSpace.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f)
                .clip(RoundedCornerShape(DsRadius.key))
                .background(term.text.copy(alpha = 0.07f))
                .padding(horizontal = DsSpace.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NeoIcon(NeoGlyph.Search, Modifier.size(14.dp), tint = term.muted)
            Spacer(Modifier.width(DsSpace.xs))
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = DsTypography.body.copy(color = term.text),
                cursorBrush = SolidColor(term.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onNext() }),
                modifier = Modifier.weight(1f).focusRequester(focus),
                decorationBox = { inner ->
                    if (query.isEmpty()) {
                        Text(
                            stringResource(R.string.terminal_find_hint),
                            color = term.muted,
                            style = DsTypography.body,
                        )
                    }
                    inner()
                },
            )
        }
        if (query.isNotEmpty()) {
            Text(
                if (matches == 0) stringResource(R.string.terminal_find_none) else "$position / $matches",
                color = term.muted,
                style = DsTypography.caption,
                modifier = Modifier.padding(horizontal = DsSpace.xs),
            )
        }
        NeoIconButton(
            glyph = NeoGlyph.ChevronUp,
            onClick = onPrev,
            contentDescription = stringResource(R.string.terminal_find_prev),
            tint = term.text,
            enabled = matches > 0,
        )
        NeoIconButton(
            glyph = NeoGlyph.ChevronDown,
            onClick = onNext,
            contentDescription = stringResource(R.string.terminal_find_next),
            tint = term.text,
            enabled = matches > 0,
        )
        NeoIconButton(
            glyph = NeoGlyph.Close,
            onClick = onClose,
            contentDescription = stringResource(R.string.terminal_find_close),
            tint = term.text,
        )
    }
}

/**
 * The terminal key bar. Row one is the everyday set; row two holds the destructive/rare keys so they
 * are harder to hit by accident. Holding a repeatable key emits a short burst rather than a stream,
 * so a long hold cannot flood a remote prompt.
 */
@OptIn(ExperimentalFoundationApi::class)
/** Jump-to-latest, shown only while the user is reading further up. */
@Composable
private fun TerminalScrollPill(visible: Boolean, onFollow: () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(motionMillis(120))),
        exit = fadeOut(tween(motionMillis(100))),
    ) {
        TerminalOverlayPill(
            glyph = NeoGlyph.ChevronDown,
            description = stringResource(R.string.terminal_scroll_to_bottom),
            onClick = onFollow,
        )
    }
}

/**
 * One control in the strip under the grid: icon only, translucent terminal ink. The visible pill
 * stays 40dp so it does not read heavier, but the touch target is 48dp to meet the touch floor.
 *
 * Icon-only is safe because both actions also exist in the overflow menu with words (key bar
 * show/hide, jump to newest), and the pill carries a full contentDescription for TalkBack.
 */
@Composable
private fun TerminalOverlayPill(
    glyph: NeoGlyph,
    description: String,
    onClick: () -> Unit,
    active: Boolean = false,
) {
    val tokens = LocalTerminalTokens.current
    Box(
        Modifier
            .size(48.dp)
            .clickable(role = Role.Button, onClickLabel = description, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(DsRadius.key))
                .background(tokens.text.copy(alpha = if (active) 0.14f else 0.07f)),
            contentAlignment = Alignment.Center,
        ) {
            NeoIcon(glyph = glyph, modifier = Modifier.size(18.dp), tint = if (active) tokens.accent else tokens.muted)
        }
    }
}

@Composable
private fun TerminalKeys(
    onKey: (String) -> Unit,
    enabled: Boolean,
    secondRow: Boolean,
    applicationCursorKeys: Boolean,
    ctrl: Boolean,
    onToggleCtrl: () -> Unit,
    alt: Boolean,
    onToggleAlt: () -> Unit,
) {
    val ctrlDesc = stringResource(R.string.terminal_key_ctrl)
    val shiftTabLabel = stringResource(R.string.terminal_key_shift_tab)
    // A key bar that scrolls sideways hid PgDn behind the screen edge with no hint that anything
    // was there. Keys now share the row width, so every key is visible and tappable at once.

    // Split so each row fits a 360dp screen without scrolling: row 1 edits the line,
    // row 2 sends signals and moves through history/scrolling. Ctrl lives at the head of row 1.
    val primary = listOf(
        TerminalKey("Esc", "\u001B", R.string.terminal_key_escape, repeatable = false),
        TerminalKey("Tab", "	", R.string.terminal_key_tab, repeatable = false),
        // Shift+Tab (back-tab): cycles permission modes in agent CLIs, tabs in tmux.
        TerminalKey(shiftTabLabel, "\u001B[Z", R.string.terminal_key_shift_tab_a11y, repeatable = false),
        TerminalKey("⌫", "", R.string.terminal_key_backspace),
        TerminalKey("←", arrowKeySequence('D', applicationCursorKeys), R.string.terminal_key_left),
        TerminalKey("→", arrowKeySequence('C', applicationCursorKeys), R.string.terminal_key_right),
    )
    // Six caps including Alt: on a 360dp screen each stays >=48dp wide. PgUp/PgDn moved to the
    // overflow menu as worded items — eight caps squeezed every target below the touch floor.
    val secondary = listOf(
        TerminalKey("^C", "\u0003", R.string.terminal_key_ctrl_c, repeatable = false),
        TerminalKey("^D", "\u0004", R.string.terminal_key_ctrl_d, repeatable = false),
        TerminalKey("^Z", "\u001A", R.string.terminal_key_ctrl_z, repeatable = false),
        TerminalKey("↑", arrowKeySequence('A', applicationCursorKeys), R.string.terminal_key_up),
        TerminalKey("↓", arrowKeySequence('B', applicationCursorKeys), R.string.terminal_key_down),
    )

    // Ctrl is applied once, on the page, so the bar and the system keyboard cannot disagree.
    val fire: (String) -> Unit = onKey

    // Keys are lifted surfaces sitting side by side. With a 4dp gap the next key's fill painted
    // over the previous key's highlight, so the second row looked cut off; the gap now includes the
    // shadow's own bleed.
    Column(
        Modifier.fillMaxWidth().padding(vertical = NeoShadowBleed),
        verticalArrangement = Arrangement.spacedBy(NeoShadowBleed + 2.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(NeoShadowBleed),
        ) {
            TerminalKeyButton(
                label = "Ctrl",
                description = ctrlDesc,
                enabled = enabled,
                latched = ctrl,
                repeatable = false,
                onPress = onToggleCtrl,
                modifier = Modifier.weight(1f),
            )
            primary.forEach { key ->
                val description = stringResource(key.descriptionRes)
                TerminalKeyButton(
                    label = key.label,
                    description = description,
                    enabled = enabled,
                    latched = false,
                    repeatable = key.repeatable,
                    onPress = { fire(key.sequence) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (secondRow) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(NeoShadowBleed),
            ) {
                // Alt prefixes the next key with ESC, which is how vim, tmux and readline reach
                // their second layer (`Alt+b`, `Alt+.`). It sits on row 2 because row 1 is full.
                TerminalKeyButton(
                    label = "Alt",
                    description = stringResource(R.string.terminal_key_alt),
                    enabled = enabled,
                    latched = alt,
                    repeatable = false,
                    onPress = onToggleAlt,
                    modifier = Modifier.weight(1f),
                )
                secondary.forEach { key ->
                    val description = stringResource(key.descriptionRes)
                    TerminalKeyButton(
                        label = key.label,
                        description = description,
                        enabled = enabled,
                        latched = false,
                        repeatable = key.repeatable,
                        onPress = { fire(key.sequence) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TerminalKeyButton(
    label: String,
    description: String,
    enabled: Boolean,
    latched: Boolean,
    repeatable: Boolean,
    onPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val term = LocalTerminalTokens.current
    val scope = rememberCoroutineScope()
    // A key bar is a keyboard replacement, and keyboards tick. Without feedback a thumb cannot tell
    // a missed press from a slow remote, which on a 48dp row is the difference between typing and
    // guessing.
    val haptics = LocalHapticFeedback.current
    // Auto-repeat must stop the instant the finger lifts. The burst runs in a Job that is cancelled
    // when the press interaction ends, so releasing ← no longer keeps the cursor travelling. The
    // 60-count cap stays only as a backstop for a pointer that never reports a release.
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    var repeatJob by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(pressed) {
        if (!pressed) {
            repeatJob?.cancel()
            repeatJob = null
        }
    }
    val fill = if (latched) term.accent.copy(alpha = 0.24f) else term.text.copy(alpha = if (enabled) 0.07f else 0.03f)
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 40.dp)
            .clip(RoundedCornerShape(DsRadius.key))
            .background(fill)
            .semantics {
                contentDescription = description
                role = Role.Button
            }
            .combinedClickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onPress()
                },
                onLongClick = {
                    if (repeatable) {
                        // A long press is a repeat, not a burst: people hold ← to cross a long
                        // line. The Job is cancelled on release (above); the cap is a backstop.
                        repeatJob = scope.launch {
                            repeat(60) {
                                onPress()
                                delay(55)
                            }
                        }
                    }
                },
            )
            .padding(horizontal = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = DsTypography.micro,
            color = if (enabled) term.text else term.muted,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** A key-bar button: the label stays a terminal term, the description is localized. */
private data class TerminalKey(
    val label: String,
    val sequence: String,
    val descriptionRes: Int,
    val repeatable: Boolean = true,
)

/** DECCKM switches cursor keys from CSI to SS3 sequences. */
internal fun terminalFocusRow(snapshot: VtSnapshot, fullScreen: Boolean): Int =
    if (fullScreen) 0 else snapshot.scrollbackCount + snapshot.cursorRow

internal fun arrowKeySequence(final: Char, applicationCursorKeys: Boolean): String {
    require(final in "ABCD") { "unsupported cursor key: $final" }
    return if (applicationCursorKeys) "\u001bO$final" else "\u001b[$final"
}

@Composable
private fun TerminalImeCapture(
    enabled: Boolean,
    sessionNonce: Long,
    applicationCursorKeys: Boolean,
    bracketedPaste: Boolean,
    onKey: (String) -> Unit,
    onView: (TerminalInputView) -> Unit,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        factory = { context -> TerminalInputView(context).also(onView) },
        update = { view ->
            view.isEnabled = enabled
            view.onBytes = onKey
            view.applicationCursorKeys = { applicationCursorKeys }
            view.bracketedPaste = { bracketedPaste }
            // A new SSH channel must not inherit the previous line, composition, or a commit the
            // keyboard queued for the old session.
            if (view.tag != sessionNonce) {
                view.tag = sessionNonce
                view.resetSession()
            }
            onView(view)
        },
        // The bridge is a transport, not content: TalkBack must not stop on an invisible editor.
        modifier = modifier.size(1.dp).alpha(0.01f).clearAndSetSemantics { },
    )
}

/**
 * Applies latched Ctrl and Alt modifiers to an outgoing key sequence.
 *
 * Supports Ctrl+A..Z, standard ASCII control punctuation (`@`/Space -> NUL, `[` -> ESC,
 * `\` -> FS, `]` -> GS, `^` -> RS, `_` -> US), and xterm Ctrl+Arrow (`CSI 1;5A..D`).
 */
internal fun applyTerminalModifiers(sequence: String, ctrl: Boolean, alt: Boolean): String {
    val body = if (!ctrl) {
        sequence
    } else if (sequence.length == 1) {
        val ch = sequence[0]
        when {
            ch in 'a'..'z' -> (ch - 'a' + 1).toChar().toString()
            ch in 'A'..'Z' -> (ch - 'A' + 1).toChar().toString()
            ch == '@' || ch == ' ' -> "\u0000"
            ch == '[' -> "\u001B"
            ch == '\\' -> "\u001C"
            ch == ']' -> "\u001D"
            ch == '^' -> "\u001E"
            ch == '_' -> "\u001F"
            else -> sequence
        }
    } else if (sequence.length == 3 && sequence[0] == '\u001B' && (sequence[1] == '[' || sequence[1] == 'O') && sequence[2] in "ABCD") {
        "\u001B[1;5${sequence[2]}"
    } else {
        sequence
    }
    return if (alt) "\u001B$body" else body
}

/** Keeps [cursorRow] visible inside a shrunk alternate-screen viewport (e.g. while IME is open). */
internal fun alternateScreenScrollRow(cursorRow: Int, viewportRows: Int, maxScrollRows: Float): Float {
    val target = (cursorRow - viewportRows + 1).coerceAtLeast(0).toFloat()
    return target.coerceIn(0f, maxScrollRows.coerceAtLeast(0f))
}

/**
 * Clipboard payload as it must be written to the PTY.
 *
 * With bracketed paste on (DECSET 2004, mirrored on [VtSnapshot.bracketedPaste]) every paste is
 * wrapped in ESC[200~ .. ESC[201~ so the remote application can distinguish pasted text from keys.
 * Embedded ESC bytes are stripped before wrapping so untrusted clipboard text cannot inject an
 * early `ESC[201~` end marker and break out into immediate command execution.
 */
internal fun bracketedPastePayload(text: String, bracketedPaste: Boolean): String {
    if (!bracketedPaste) return text
    val sanitized = text
        .replace("\u001b[201~", "")
        .replace("\u001b[200~", "")
        .replace("\u001b", "")
    return "\u001b[200~$sanitized\u001b[201~"
}

/**
 * First connection to a host without a saved pin: non-dismissible until the user decides.
 *
 * The guard is deliberate: a scrim tap or the back key may neither trust an unknown key nor drop
 * the session quietly. [NeoDialog] routes both of those through `onDismissRequest` — and so does
 * its own `dismissLabel` button — which is why that callback stays a no-op and the two actions are
 * rendered explicitly here. Cancel is then the only way out and Trust the only way forward.
 */
@Composable
private fun HostFingerprintDialog(
    fingerprint: String,
    keyType: String?,
    hostLabel: String,
    onCancel: () -> Unit,
    onTrust: () -> Unit,
) {
    val colors = ds()
    NeoDialog(
        onDismissRequest = {},
        title = stringResource(R.string.terminal_fingerprint_title),
    ) {
        Text(
            stringResource(R.string.terminal_fingerprint_body, hostLabel),
            style = DsTypography.body,
            color = colors.textSoft,
        )
        Text(
            // Name the algorithm: a host has several keys and ssh-keygen prints this word too.
            dev.herdwatch.ssh.hostKeyLabel(keyType).takeIf { it.isNotBlank() }?.let {
                stringResource(R.string.terminal_fingerprint_label_typed, it)
            } ?: stringResource(R.string.terminal_fingerprint_fingerprint_label),
            style = DsTypography.micro,
            color = colors.textSoft,
        )
        NeoWell(fill = colors.well, depth = DsElev.flat, corner = DsRadius.control) {
            SelectionContainer {
                Text(
                    fingerprint,
                    style = DsTypography.mono,
                    color = colors.text,
                    modifier = Modifier.padding(horizontal = DsSpace.m, vertical = DsSpace.s),
                )
            }
        }
        Text(
            stringResource(R.string.terminal_fingerprint_security),
            style = DsTypography.body,
            color = colors.textSoft,
        )
        // Same rule as the key-change dialog: a security decision gets full-width buttons so the
        // label is never ellipsised in English or at a large font scale.
        Column(
            Modifier.fillMaxWidth().padding(top = DsSpace.xs),
            verticalArrangement = Arrangement.spacedBy(DsSpace.xs),
        ) {
            NeoButton(
                label = stringResource(R.string.terminal_fingerprint_trust),
                onClick = onTrust,
                tone = NeoButtonTone.Primary,
                modifier = Modifier.fillMaxWidth(),
            )
            NeoButton(
                label = stringResource(R.string.terminal_fingerprint_cancel),
                onClick = onCancel,
                tone = NeoButtonTone.Ghost,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Maps a run's xterm colour index (or packed truecolour) to a Compose colour. */
internal fun xtermColor(value: Int, default: Color): Color {
    if (value and 0x01000000 != 0) {
        return Color(0xFF000000L or (value and 0xFFFFFF).toLong())
    }
    return when (value) {
        in 0..15 -> TERM_PALETTE[value]
        in 16..231 -> {
            val i = value - 16
            val r = i / 36
            val g = (i % 36) / 6
            val b = i % 6
            Color(0xFF000000L or (cube(r) shl 16) or (cube(g) shl 8) or cube(b))
        }
        in 232..255 -> {
            val level = 8 + (value - 232) * 10
            Color(0xFF000000L or (level.toLong() shl 16) or (level.toLong() shl 8) or level.toLong())
        }
        else -> default
    }
}

private fun cube(v: Int): Long = if (v == 0) 0 else (55 + v * 40).toLong()

private val TERM_PALETTE = listOf(
    Color(0xFF1B1F27), Color(0xFFE06C75), Color(0xFF98C379), Color(0xFFE5C07B),
    Color(0xFF61AFEF), Color(0xFFC678DD), Color(0xFF56B6C2), Color(0xFFC7CCD6),
    Color(0xFF5C6370), Color(0xFFFF7B86), Color(0xFFB5E890), Color(0xFFFFD68A),
    Color(0xFF7CC4FF), Color(0xFFDDA0F0), Color(0xFF6FD3DE), Color(0xFFFFFFFF),
)

/** Renders one terminal line, preserving per-run colour and emphasis. */
internal fun dev.herdwatch.term.VtLine.annotated(
    defaultText: Color,
    defaultBackground: Color,
    query: String = "",
    strong: Boolean = false,
    mark: Color = defaultText,
): AnnotatedString {
    val plain = runs.joinToString("") { it.text }
    return buildAnnotatedString {
        runs.forEach { run ->
            withStyle(run.spanStyle(defaultText, defaultBackground)) { append(run.text) }
        }
        if (query.isNotBlank()) {
            // Search has to be visible on the screen it searches: the hit keeps the program's own
            // colour and gains a wash behind it; the line the user is on is the bright one.
            var from = 0
            while (true) {
                val at = plain.indexOf(query, from, ignoreCase = true)
                if (at < 0) break
                addStyle(
                    SpanStyle(background = mark.copy(alpha = if (strong) 0.45f else 0.18f)),
                    at,
                    at + query.length,
                )
                from = at + query.length
            }
        }
    }
}

internal fun VtRun.spanStyle(defaultText: Color, defaultBackground: Color = Color.Transparent): SpanStyle {
    val foreground = fg?.let { xtermColor(it, defaultText) } ?: defaultText
    val background = bg?.let { xtermColor(it, defaultBackground) } ?: defaultBackground
    val effectiveForeground = if (inverse) background else foreground
    val effectiveBackground = if (inverse) foreground else background
    // Same floor as the snapshot renderer: keep the remote program's hue, fix the lightness it
    // assumed a different background for. Truecolor is already exact and must not drift.
    val trueColour = (fg?.let { it and 0x01000000 != 0 } == true) ||
        (bg?.let { it and 0x01000000 != 0 } == true)
    val legible = if (trueColour || effectiveBackground.alpha == 0f) {
        effectiveForeground
    } else {
        ensureContrast(effectiveForeground, effectiveBackground)
    }
    return SpanStyle(
        color = if (dim) legible.copy(alpha = 0.7f) else legible,
        background = effectiveBackground,
        fontWeight = if (bold) androidx.compose.ui.text.font.FontWeight.Bold else null,
        fontStyle = if (italic) androidx.compose.ui.text.font.FontStyle.Italic else null,
        textDecoration = if (underline) androidx.compose.ui.text.style.TextDecoration.Underline else null,
    )
}

/**
 * The buffer as one block of selectable text.
 *
 * Every row is kept, including blank ones — a copy that silently drops empty lines stops being the
 * screen. Trailing padding is trimmed per line, because a 120-column PTY pads every row.
 */
/** `user@host:cwd`, the title bash republishes on every prompt. */
private val SHELL_PROMPT_TITLE = Regex("^[^\\s@]+@[^\\s:]+:")

internal fun snapshotTextForCopy(snapshot: dev.herdwatch.term.VtSnapshot?): String {
    val rows = snapshot?.lines
        ?.map { line -> line.runs.joinToString("") { run -> run.text }.trimEnd() }
        ?.dropLastWhile { it.isEmpty() }
        .orEmpty()
    // A 24-row screen is mostly padding. A run of empty rows is layout, not content, so it collapses
    // to a single blank line — otherwise a copied prompt arrives with half a page of nothing after it.
    val kept = ArrayList<String>(rows.size)
    var blanks = 0
    for (row in rows) {
        if (row.isEmpty()) {
            blanks++
            if (blanks > 1) continue
        } else {
            blanks = 0
        }
        kept.add(row)
    }
    return kept.joinToString("\n")
}

@Composable
private fun TerminalSelectionSheet(
    text: String,
    fontSize: Float,
    onCopy: (String) -> Unit,
    onOpen: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val term = LocalTerminalTokens.current
    NeoSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = DsSpace.xl, end = DsSpace.xl, bottom = DsSpace.xxl),
        ) {
            Text(stringResource(R.string.terminal_select_title), style = DsTypography.title, color = ds().text)
            Spacer(Modifier.size(DsSpace.s))
            // The buffer is shown on the terminal's own surface: white-on-white mono is unreadable,
            // and the point of picking text out of a terminal is that it still looks like one.
            val lineHeightDp = fontSize * 1.32f
            // Height follows the content up to a ceiling. A scroll container measured with an
            // unbounded child fills whatever it is given, which left a tall dark panel holding two
            // lines of prompt.
            val bufferHeight = (text.lines().size * lineHeightDp + DsSpace.m.value * 2).dp
                .coerceIn(56.dp, 360.dp)
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(bufferHeight)
                    .clip(RoundedCornerShape(DsRadius.control))
                    .background(term.background)
                    .padding(DsSpace.m),
            ) {
                SelectionContainer {
                    Text(
                        text,
                        style = TextStyle(
                            // Same mono as the grid: the platform monospace does not guarantee CJK
                            // double-width cells, so a selected Chinese buffer mis-aligned columns.
                            fontFamily = DsMono,
                            fontSize = fontSize.sp,
                            lineHeight = lineHeightDp.sp,
                        ),
                        color = term.text,
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                    )
                }
            }
            // Links that appear on a terminal are usually the reason the screen matters (a review,
            // a CI job). Opening one must not require selecting the text by hand.
            val links = remember(text) { urlsIn(text) }
            links.forEach { link ->
                Spacer(Modifier.size(DsSpace.s))
                NeoButton(
                    label = link,
                    onClick = { onOpen(link) },
                    tone = NeoButtonTone.Quiet,
                    modifier = Modifier.fillMaxWidth(),
                    icon = NeoGlyph.Link,
                )
            }
            Spacer(Modifier.size(DsSpace.m))
            NeoButton(
                label = stringResource(R.string.terminal_copy_all),
                onClick = { onCopy(text) },
                tone = NeoButtonTone.Quiet,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
