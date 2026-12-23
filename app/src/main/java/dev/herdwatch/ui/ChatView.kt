package dev.herdwatch.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.herdwatch.R
import dev.herdwatch.domain.Turn
import dev.herdwatch.domain.Transcript
import dev.herdwatch.ui.design.DsColors
import dev.herdwatch.ui.design.DsMono
import dev.herdwatch.ui.design.DsRadius
import dev.herdwatch.ui.design.DsSpace
import dev.herdwatch.ui.design.DsTypography
import dev.herdwatch.ui.design.LocalDs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import dev.herdwatch.ui.design.NeoButton
import dev.herdwatch.ui.design.NeoButtonTone
import dev.herdwatch.ui.design.NeoEmptyState
import dev.herdwatch.ui.design.NeoGlyph
import dev.herdwatch.ui.design.NeoIcon
import dev.herdwatch.ui.design.NeoSpinner

/**
 * The conversation view: what the agent said and did, instead of what it painted.
 *
 * The terminal shows a column grid that is 100–230 columns wide and a TUI that draws its own input
 * box. On a phone that is unreadable — the reason this view exists. Here every line is laid out for
 * the width of the screen: prose wraps, code scrolls sideways rather than wrapping, tables keep
 * their columns and scroll as a unit, and the agent's tool calls collapse into one line each that
 * can be opened when the reader wants the argument rather than the sentence.
 *
 * Nothing is invented: every row comes from the session log the agent wrote, and the header says
 * which file that was. When the log cannot be read the page does not show an empty conversation; it
 * says why and leaves the reader on the terminal.
 */
@Composable
internal fun ChatView(
    transcript: Transcript?,
    loading: Boolean,
    showThinking: Boolean,
    /** When this reading was taken, so the pill cites a fact instead of promising a behaviour. */
    readAt: Long = 0L,
    onRefresh: () -> Unit,
    /** Fetch more of the session log than the tail currently on screen. */
    onLoadOlder: () -> Unit = {},
    /** True while an older-history read is in flight (renders a quiet top indicator). */
    loadingOlder: Boolean = false,
    /** True once the beginning of the session log has been reached. */
    historyEnded: Boolean = false,
    /** True when the pane holds a shell rather than an agent, which has no conversation at all. */
    paneOnly: Boolean = false,
    /** The pane's agent kind, used to adapt author/tool labels and icons to the agent in use. */
    agentKind: String = "",
    modifier: Modifier = Modifier,
) {
    val turns = transcript?.turns.orEmpty()
    val colors = LocalDs.current
    val profile = remember(agentKind) { chatAgentProfile(agentKind) }
    if (transcript == null) {
        ChatPlaceholder(loading = loading, colors = colors, onRefresh = onRefresh, modifier = modifier)
        return
    }
    if (turns.isEmpty()) {
        ChatEmpty(transcript, loading, paneOnly, colors, onRefresh, modifier, profile)
        return
    }

    val visible = remember(turns, showThinking) {
        turns.filter { showThinking || it.visible }.filter { it.kind != Turn.Kind.THINKING || showThinking }
    }
    // One map of open tool calls for the whole list: a tool is opened to read its argument, and the
    // next refresh must not slam it shut under the reader's thumb.
    val open = remember(transcript?.source) { mutableStateMapOf<String, Boolean>() }
    // Stable identity per turn. The log is read from its tail, so loading older turns prepends rows:
    // with index keys every row changed identity, the list kept its index and jumped to different
    // text, and the reader at the top immediately triggered the next load. Content keys let the
    // list hold the row under the reader's thumb; a counter separates identical turns.
    val keys = remember(visible) {
        val seen = HashMap<String, Int>()
        visible.map { t ->
            // A growing reply keeps its identity: text is only part of the key when no time was logged.
            val base = if (t.at != null) "${t.at}|${t.kind}" else "${t.kind}|${t.text.take(64).hashCode()}"
            val n = seen.merge(base, 1, Int::plus) ?: 1
            "$base#$n"
        }
    }
    val state = rememberLazyListState()

    // The conversation opens where a reader wants it: the newest turn. Jumping before the list has
    // been laid out was the reason it opened at the top — the item count exists on the first frame,
    // the item heights do not, so `animateScrollToItem(last)` had nothing to measure against and
    // the list stayed at index 0.
    var settled by remember(transcript?.source) { mutableStateOf(false) }
    // Whether the reader is riding the bottom of the conversation. It is updated only when a scroll
    // settles, not by comparing "is the footer on screen" on every append: the appended turn pushed
    // the footer out of view before the follow effect ran, so the list concluded the reader had
    // scrolled away and stopped following for good.
    var following by remember(transcript?.source) { mutableStateOf(true) }
    // New turns arrived while the reader was further up: the chip says what the tap will show.
    var unseen by remember(transcript?.source) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val hasTopBanner = loadingOlder || historyEnded
    val bottomIndex = visible.size + if (hasTopBanner) 1 else 0
    LaunchedEffect(visible.size, state) {
        if (!settled) {
            snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > 0 }
            // The source-log footer is the last list item, not the last turn. Wait a few frames
            // for initial measurement so `settled` only arms after landing cleanly at the bottom.
            repeat(4) { withFrameNanos { } }
            landAtEnd(state, animate = false)
            settled = true
        }
    }
    LaunchedEffect(state, settled) {
        if (!settled) return@LaunchedEffect
        var initial = true
        snapshotFlow { state.isScrollInProgress }.collect { scrolling ->
            // The first emission is the value at collection time, before the opening jump has been
            // measured; it says nothing about where the reader is.
            if (initial) {
                initial = false
                return@collect
            }
            if (!scrolling) {
                val atEnd = !state.canScrollForward
                following = atEnd
                if (atEnd) unseen = false
            }
        }
    }
    var lastCount by remember(transcript?.source) { mutableIntStateOf(0) }
    var lastNewest by remember(transcript?.source) { mutableStateOf<Turn?>(null) }
    // A live agent keeps appending. Follow only when the reader is already at the end: pulling a
    // reader back to the bottom while they are reading an earlier turn is the reason chat views get
    // closed. Loading older history or re-reading a wider window rebuilds the turns but ends with
    // the same last turn, so that is not mistaken for new output. Keyed on the count alone: a reply
    // growing in place must not restart and cancel the follow animation.
    LaunchedEffect(turns.size) {
        val newest = turns.lastOrNull()
        val previous = lastNewest
        val appended = previous != null && turns.size > lastCount && newest != null && newest != previous
        lastCount = turns.size
        lastNewest = newest
        if (!settled || !appended) return@LaunchedEffect
        // A list under the reader's finger is not following, whatever it was doing a moment ago:
        // yanking it to the bottom mid-drag is the behaviour this chip exists to avoid.
        if (!following || state.isScrollInProgress) {
            unseen = true
            return@LaunchedEffect
        }
        // Wait for the appended rows to be measured so the footer exists before scrolling to it.
        var frames = 0
        while (state.layoutInfo.totalItemsCount <= bottomIndex && frames < 8) {
            withFrameNanos { }
            frames++
        }
        landAtEnd(state, animate = true)
    }
    val jumpToBottom: () -> Unit = {
        scope.launch {
            following = true
            unseen = false
            var frames = 0
            while (state.layoutInfo.totalItemsCount <= bottomIndex && frames < 8) {
                withFrameNanos { }
                frames++
            }
            landAtEnd(state, animate = true)
        }
    }
    // Reaching the top is the request for what is above it. `onLoadOlder` is guarded by the view
    // model, so asking on every frame a held list sits at index 0 costs one read, not one per frame.
    LaunchedEffect(state, visible.size) {
        snapshotFlow {
            val info = state.layoutInfo
            val v = info.visibleItemsInfo
            v.firstOrNull()?.index == 0 && v.isNotEmpty()
        }.collect { atTop ->
            if (atTop && settled) onLoadOlder()
        }
    }

    Box(modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = state,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                // Clear of the floating back-to-bottom chip when reading earlier turns.
                start = DsSpace.l, end = DsSpace.l, top = DsSpace.m, bottom = DsSpace.xxl + 32.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(DsSpace.l),
        ) {
            if (hasTopBanner) {
                item(key = "chat-history-banner") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = DsSpace.xs),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (loadingOlder) {
                            NeoSpinner(size = 12.dp, color = colors.accent, strokeWidth = 1.6.dp)
                            Spacer(Modifier.width(DsSpace.s))
                            Text(
                                text = stringResource(R.string.agent_chat_loading_older),
                                style = DsTypography.micro,
                                color = colors.textSoft,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.agent_chat_history_ended),
                                style = DsTypography.micro,
                                color = colors.textFaint,
                            )
                        }
                    }
                }
            }
            items(visible.size, key = { keys[it] }) { index ->
                val turn = visible[index]
                val key = keys[index]
                when (turn.kind) {
                    Turn.Kind.TOOL -> ToolRow(
                        turn = turn,
                        expanded = open[key] == true,
                        profile = profile,
                        onToggle = { open[key] = open[key] != true },
                    )
                    Turn.Kind.THINKING -> ThinkingRow(
                        turn = turn,
                        expanded = open[key] == true,
                        onToggle = { open[key] = open[key] != true },
                    )
                    else -> MessageRow(turn, profile)
                }
            }
            item {
                val path = transcript.source
                val file = path.substringAfterLast('/').ifBlank { path }
                Text(
                    text = if (file.isBlank()) {
                        pluralStringResource(R.plurals.agent_chat_source_log, visible.size, visible.size)
                    } else {
                        pluralStringResource(R.plurals.agent_chat_source_file, visible.size, visible.size, file)
                    },
                    style = DsTypography.micro.copy(fontFeatureSettings = "tnum"),
                    color = colors.textFaint,
                    modifier = Modifier.fillMaxWidth().padding(top = DsSpace.s, start = 2.dp),
                )
            }
        }

        // Only show the edge indicator while an initial read is actively in flight; never cover
        // the bottom-right corner permanently with an idle clock pill.
        if (loading) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = DsSpace.l, bottom = DsSpace.s)
                    .clip(RoundedCornerShape(DsRadius.pill))
                    .background(colors.baseRaised)
                    .border(1.dp, colors.rim.copy(alpha = 0.55f), RoundedCornerShape(DsRadius.pill))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NeoSpinner(size = 11.dp, color = colors.accent, strokeWidth = 1.5.dp)
                Spacer(Modifier.width(5.dp))
                Text(
                    text = stringResource(R.string.agent_chat_loading),
                    style = DsTypography.micro.copy(fontFamily = DsMono),
                    color = colors.textFaint,
                )
            }
        }

        // Reading an earlier turn while the agent keeps writing: the terminal has always offered a
        // way back down (and said when there was something new below); the chat view left the
        // reader to scroll by hand and had no sign that anything had arrived.
        // Bottom-start: the reading clock pill owns the bottom-end corner and the two collided on
        // narrow screens when the chip carried "有新内容".
        ChatBackToBottomChip(
            visible = settled && (!following || unseen),
            unseen = unseen,
            onClick = jumpToBottom,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = DsSpace.l, bottom = DsSpace.s),
        )
    }
}

/**
 * Lands the list on its footer.
 *
 * `scrollToItem(last)` is not the same thing: it aligns the item's top with the viewport's top,
 * so the end of the list can stop several rows short and the reader is marked "following" while
 * looking at the middle of the page. `scrollBy` is clamped to the content bounds, which is exactly
 * "as far down as this list goes", whatever its length.
 */
private suspend fun landAtEnd(state: LazyListState, animate: Boolean) {
    if (animate) {
        val last = state.layoutInfo.totalItemsCount - 1
        if (last >= 0) state.animateScrollToItem(last)
    }
    // The exact end, whatever the list's length: `scrollBy` is clamped to the content bounds.
    state.scroll { scrollBy(1_000_000f) }
}

/** The chat-surface counterpart of the terminal's back-to-bottom chip. */
@Composable
private fun ChatBackToBottomChip(
    visible: Boolean,
    unseen: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalDs.current
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Row(
            Modifier
                .clip(RoundedCornerShape(DsRadius.pill))
                .background(colors.baseRaised)
                .border(1.dp, colors.rim.copy(alpha = 0.7f), RoundedCornerShape(DsRadius.pill))
                .clickable(role = Role.Button, onClick = onClick)
                .defaultMinSize(minHeight = 48.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DsSpace.xs),
        ) {
            NeoIcon(
                glyph = NeoGlyph.ArrowDownToLine,
                modifier = Modifier.size(14.dp),
                tint = colors.accent,
                contentDescription = null,
            )
            Text(
                text = if (unseen) {
                    stringResource(R.string.agent_back_to_bottom_new)
                } else {
                    stringResource(R.string.agent_back_to_bottom)
                },
                style = DsTypography.caption,
                color = colors.text,
                maxLines = 1,
            )
        }
    }
}

private val CLOCK_HMS_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
private val CLOCK_HM_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val CAMEL_BOUNDARY = Regex("([a-z0-9])([A-Z])")

/** "14:07:32" in the phone's own clock: the moment this reading was taken. */
internal fun clockOf(millis: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String =
    Instant.ofEpochMilli(millis).atZone(zone.toZoneId()).format(CLOCK_HMS_FORMATTER)

private fun clockHm(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(CLOCK_HM_FORMATTER)

@Composable
private fun ChatPlaceholder(
    loading: Boolean,
    colors: DsColors,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize().padding(DsSpace.xl), contentAlignment = Alignment.Center) {
        NeoEmptyState(
            icon = NeoGlyph.Agent,
            title = stringResource(
                if (loading) R.string.agent_chat_reading_title else R.string.agent_chat_no_session_yet,
            ),
            body = if (loading) stringResource(R.string.agent_chat_reading_session) else null,
            action = if (!loading) {
                {
                    NeoButton(
                        label = stringResource(R.string.agent_chat_read),
                        onClick = onRefresh,
                        tone = NeoButtonTone.Ghost,
                        compact = true,
                    )
                }
            } else null,
        )
    }
}

@Composable
private fun ChatEmpty(
    transcript: Transcript?,
    loading: Boolean,
    paneOnly: Boolean,
    colors: DsColors,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    profile: ChatAgentProfile = chatAgentProfile(""),
) {
    val reason = transcript?.failure
        ?: if (loading) stringResource(R.string.agent_chat_reading_session) else stringResource(R.string.agent_chat_no_content)
    val body = when {
        loading -> stringResource(R.string.agent_chat_reading_session)
        // A shell has no conversation to keep. Saying "this agent has not reported its session
        // file" sent the reader looking for a missing file when the truth was simpler: nothing
        // here ever kept a log.
        paneOnly -> stringResource(R.string.agent_chat_shell_empty)
        reason == Transcript.NO_SESSION -> stringResource(R.string.agent_chat_no_session_file)
        else -> stringResource(R.string.agent_chat_empty_reason, reason)
    }
    Box(modifier.fillMaxSize().padding(horizontal = DsSpace.l, vertical = DsSpace.xl), contentAlignment = Alignment.Center) {
        NeoEmptyState(
            icon = if (paneOnly) NeoGlyph.Shell else profile.glyph,
            title = stringResource(
                if (loading) R.string.agent_chat_reading_title else R.string.agent_chat_empty_title,
            ),
            body = body,
            action = {
                if (loading) {
                    NeoSpinner(size = 20.dp, color = colors.accent, strokeWidth = 1.8.dp)
                }
                if (!transcript?.source.isNullOrBlank()) {
                    Text(
                        text = stringResource(
                            R.string.agent_chat_session_file,
                            transcript.source.substringAfterLast('/'),
                        ),
                        style = DsTypography.micro.copy(fontFamily = DsMono),
                        color = colors.textFaint,
                    )
                }
                if (!loading) {
                    NeoButton(
                        label = stringResource(R.string.agent_chat_reload),
                        onClick = onRefresh,
                        tone = NeoButtonTone.Ghost,
                        icon = NeoGlyph.Refresh,
                        compact = true,
                    )
                }
            },
        )
    }
}

@Composable
private fun ThinkingRow(
    turn: Turn,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val colors = LocalDs.current
    val summary = turn.text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.well.copy(alpha = 0.72f))
                .border(1.dp, colors.rim.copy(alpha = 0.35f), shape)
                .clickable(role = Role.Button, onClick = onToggle)
                .defaultMinSize(minHeight = 48.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NeoIcon(
                glyph = NeoGlyph.Sparkle,
                modifier = Modifier.size(14.dp),
                tint = colors.textFaint,
            )
            Spacer(Modifier.width(DsSpace.s))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.agent_chat_thinking_label),
                        style = DsTypography.micro.copy(fontWeight = FontWeight.Medium),
                        color = colors.textSoft,
                    )
                    if (turn.at != null) {
                        Spacer(Modifier.width(DsSpace.s))
                        Text(
                            text = clockHm(turn.at),
                            style = DsTypography.micro.copy(fontFamily = DsMono, fontFeatureSettings = "tnum"),
                            color = colors.textFaint,
                        )
                    }
                }
                if (summary.isNotBlank() && !expanded) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = summary,
                        style = DsTypography.caption.copy(fontStyle = FontStyle.Italic),
                        color = colors.textFaint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(DsSpace.xs))
            NeoIcon(
                glyph = if (expanded) NeoGlyph.ChevronUp else NeoGlyph.ChevronDown,
                modifier = Modifier.size(16.dp),
                tint = colors.textFaint,
            )
        }
        if (expanded) {
            Spacer(Modifier.height(DsSpace.xs))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(colors.well.copy(alpha = 0.55f))
                    .border(1.dp, colors.rim.copy(alpha = 0.3f), shape)
                    .padding(horizontal = DsSpace.m, vertical = 10.dp),
            ) {
                ProseBlockList(turn.text, muted = true)
            }
        }
    }
}

@Composable
private fun MessageRow(turn: Turn, profile: ChatAgentProfile = chatAgentProfile("")) {
    val colors = LocalDs.current
    val mine = turn.author == Turn.Author.USER
    val context = LocalContext.current
    val copied = stringResource(R.string.agent_chat_copied)
    val shape = if (mine) {
        RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp)
    } else {
        RoundedCornerShape(topStart = 6.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 20.dp)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = if (mine) 0.dp else 2.dp, end = if (mine) 2.dp else 0.dp, bottom = 5.dp),
        ) {
            if (!mine) {
                Box(
                    Modifier
                        .size(18.dp)
                        .clip(RoundedCornerShape(DsRadius.pill))
                        .background(colors.accentWash),
                    contentAlignment = Alignment.Center,
                ) {
                    NeoIcon(
                        glyph = profile.glyph,
                        modifier = Modifier.size(11.dp),
                        tint = colors.accent,
                    )
                }
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = if (mine) {
                    stringResource(R.string.agent_chat_author_you)
                } else {
                    profile.name ?: stringResource(R.string.agent_chat_author_agent)
                },
                style = DsTypography.micro.copy(fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp),
                color = if (mine) colors.accent else colors.textSoft,
            )
            if (turn.at != null) {
                Spacer(Modifier.width(6.dp))
                Text(
                    text = clockHm(turn.at),
                    style = DsTypography.micro.copy(fontFamily = DsMono, fontFeatureSettings = "tnum"),
                    color = colors.textFaint,
                )
            }
        }
        Box(
            modifier = Modifier
                .then(if (mine) Modifier.widthIn(max = 320.dp) else Modifier.fillMaxWidth())
                .clip(shape)
                // The bubble is a faint wash, never a saturated one: a long reply inside a
                // coloured block reads as a quote of itself.
                .background(color = if (mine) colors.accentWash else colors.baseRaised)
                .border(
                    width = 1.dp,
                    color = if (mine) colors.accent.copy(alpha = 0.14f) else colors.rim.copy(alpha = 0.55f),
                    shape = shape,
                )
                // Long-press copies the turn. Text selection inside a LazyColumn fights the
                // scroll gesture on a phone, so copy is the whole affordance.
                .pointerInput(turn.text) {
                    detectTapGestures(onLongPress = {
                        copyToClipboard(context, "turn", turn.text, sensitive = true)
                        Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
                    })
                }
                .padding(horizontal = DsSpace.m, vertical = 10.dp),
        ) {
            ProseBlockList(turn.text, muted = false)
        }
    }
}

@Composable
private fun ToolRow(
    turn: Turn,
    expanded: Boolean,
    profile: ChatAgentProfile = chatAgentProfile(""),
    onToggle: () -> Unit,
) {
    val colors = LocalDs.current
    val rawLabel = turn.tool ?: "tool"
    val label = toolLabel(rawLabel)
    val summary = firstLineOfBody(turn)
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.well)
                .clickable(onClick = onToggle)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.accentWash),
                contentAlignment = Alignment.Center,
            ) {
                NeoIcon(
                    glyph = toolGlyph(rawLabel, profile),
                    modifier = Modifier.size(14.dp),
                    tint = colors.accent,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = label,
                        style = DsTypography.micro.copy(
                            fontFamily = DsMono,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (turn.at != null) {
                        Spacer(Modifier.width(DsSpace.s))
                        Text(
                            text = clockHm(turn.at),
                            style = DsTypography.micro.copy(fontFamily = DsMono, fontFeatureSettings = "tnum"),
                            color = colors.textFaint,
                        )
                    }
                }
                if (summary.isNotBlank() && !expanded) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = summary,
                        style = DsTypography.mono,
                        color = colors.textSoft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(DsSpace.xs))
            NeoIcon(
                glyph = if (expanded) NeoGlyph.ChevronUp else NeoGlyph.ChevronDown,
                modifier = Modifier.size(16.dp),
                tint = colors.textFaint,
            )
        }
        if (expanded) {
            Spacer(Modifier.height(DsSpace.xs))
            val codeShape = RoundedCornerShape(14.dp)
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(codeShape)
                    .background(colors.wellDeep)
                    .border(1.dp, colors.rim.copy(alpha = 0.35f), codeShape)
                    .horizontalScroll(rememberScrollState())
                    .padding(DsSpace.m),
            ) {
                Text(
                    text = turn.text,
                    style = DsTypography.mono.copy(lineHeight = 18.sp),
                    color = colors.text,
                )
            }
        }
    }
}

/** Per-agent presentation: the same transcript reads differently from Claude, Codex, pi or OpenCode. */
internal data class ChatAgentProfile(val name: String?, val glyph: NeoGlyph)

internal fun chatAgentProfile(kind: String): ChatAgentProfile {
    val k = kind.lowercase()
    return when {
        "claude" in k -> ChatAgentProfile("Claude", NeoGlyph.Sparkle)
        "codex" in k -> ChatAgentProfile("Codex", NeoGlyph.Bolt)
        "opencode" in k -> ChatAgentProfile("OpenCode", NeoGlyph.Terminal)
        "antigravity" in k -> ChatAgentProfile("Antigravity", NeoGlyph.Agent)
        "gemini" in k -> ChatAgentProfile("Gemini", NeoGlyph.Sparkle)
        "pi" == k || k == "π" -> ChatAgentProfile("Pi", NeoGlyph.Command)
        "cursor" in k -> ChatAgentProfile("Cursor", NeoGlyph.Pane)
        "copilot" in k -> ChatAgentProfile("Copilot", NeoGlyph.Agent)
        else -> ChatAgentProfile(null, NeoGlyph.Sparkle)
    }
}

/** Tool names vary in casing and separator across agents; show one readable spelling. */
private fun toolLabel(raw: String): String {
    if (raw.isBlank()) return "tool"
    val spaced = raw.replace('_', ' ')
        .replace(CAMEL_BOUNDARY, "$1 $2")
        .trim()
    return spaced.lowercase()
}

private fun toolGlyph(raw: String, profile: ChatAgentProfile): NeoGlyph {
    val k = raw.lowercase()
    return when {
        "bash" in k || "shell" in k || "exec" in k || "command" in k || "terminal" in k -> NeoGlyph.Terminal
        "read" in k || "write" in k || "edit" in k || "patch" in k || "file" in k -> NeoGlyph.Edit
        "grep" in k || "glob" in k || "search" in k || "fetch" in k || "web" in k -> NeoGlyph.Search
        "task" in k || "agent" in k || "todo" in k || "plan" in k -> NeoGlyph.Pane
        "mcp" in k || "server" in k -> NeoGlyph.Bolt
        else -> if (profile.name == null) NeoGlyph.Command else profile.glyph
    }
}

/** `name: what it did` — the row already shows the name in its chip, so the body drops it. */
private fun firstLineOfBody(turn: Turn): String {
    val body = turn.text.substringAfter(": ", turn.text)
    return body.lineSequence().firstOrNull()?.trim().orEmpty()
}

/**
 * A reply's markdown as blocks. Callers hand in raw text; parsing is cached per string because a
 * LazyColumn re-composes rows on every scroll.
 */
@Composable
private fun ProseBlockList(text: String, muted: Boolean) {
    val colors = LocalDs.current
    val blocks = remember(text) { ProseMarkdown.parse(text) }
    Column(verticalArrangement = Arrangement.spacedBy(DsSpace.s)) {
        for (block in blocks) {
            when (block) {
                is ProseBlock.Code -> CodeBlock(block, colors)
                is ProseBlock.Table -> TableBlock(block, colors)
                is ProseBlock.Rule -> Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = DsSpace.s)
                        .height(1.dp)
                        .background(colors.textFaint.copy(alpha = 0.3f)),
                )
                is ProseBlock.Lines -> LinesBlock(block, colors, muted = muted)
            }
        }
    }
}

@Composable
private fun LinesBlock(block: ProseBlock.Lines, colors: DsColors, muted: Boolean = false) {
    val baseStyle = when (block.kind) {
        ProseBlock.LineKind.HEADING -> DsTypography.headline
        ProseBlock.LineKind.QUOTE -> DsTypography.caption.copy(fontStyle = FontStyle.Italic, lineHeight = 19.5.sp)
        else -> DsTypography.body
    }
    val color = when {
        muted -> colors.textSoft
        block.kind == ProseBlock.LineKind.QUOTE -> colors.textSoft
        else -> colors.text
    }
    val gap = when {
        block.kind == ProseBlock.LineKind.HEADING -> 10.dp
        block.kind == ProseBlock.LineKind.QUOTE -> 8.dp
        block.ordered || block.kind == ProseBlock.LineKind.ITEM -> 3.dp
        else -> 6.dp
    }
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        for (item in block.items) {
            val annotated = inlineMarkdown(item, colors)
            when (block.kind) {
                ProseBlock.LineKind.ITEM -> {
                    Row(verticalAlignment = Alignment.Top) {
                        val bullet = if (!block.ordered) "•" else ""
                        Text(
                            text = bullet,
                            style = baseStyle,
                            color = colors.textFaint,
                            modifier = Modifier.width(16.dp),
                        )
                        Text(
                            text = annotated,
                            style = baseStyle,
                            color = color,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                ProseBlock.LineKind.QUOTE -> Row(Modifier.height(IntrinsicSize.Min)) {
                    Box(
                        Modifier
                            .width(3.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp))
                            .background(colors.accent.copy(alpha = 0.45f)),
                    )
                    Spacer(Modifier.width(DsSpace.s))
                    Text(
                        text = annotated,
                        style = baseStyle,
                        color = color,
                        modifier = Modifier.weight(1f),
                    )
                }
                else -> Text(
                    text = annotated,
                    style = baseStyle,
                    color = color,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun CodeBlock(block: ProseBlock.Code, colors: DsColors) {
    val context = LocalContext.current
    val copied = stringResource(R.string.agent_chat_copied)
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.wellDeep)
            .border(1.dp, colors.rim.copy(alpha = 0.4f), shape),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = block.language ?: "code",
                style = DsTypography.micro.copy(fontFamily = DsMono, fontWeight = FontWeight.Medium),
                color = colors.textSoft,
                modifier = Modifier
                    .background(colors.well, RoundedCornerShape(DsRadius.pill))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
            Spacer(Modifier.weight(1f))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(DsRadius.control))
                    .clickable {
                        copyToClipboard(context, "code", block.text, sensitive = true)
                        Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
                    }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NeoIcon(
                    glyph = NeoGlyph.Copy,
                    modifier = Modifier.size(12.dp),
                    tint = colors.accent,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.agent_chat_copy),
                    style = DsTypography.micro.copy(fontWeight = FontWeight.Medium),
                    color = colors.accent,
                )
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(colors.rim.copy(alpha = 0.35f)),
        )
        // Code scrolls sideways instead of wrapping: a wrapped line of code no longer looks like
        // the line the agent wrote, and indentation is the part that gets destroyed first.
        Box(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = DsSpace.m, vertical = 10.dp),
        ) {
            Text(
                text = block.text,
                style = DsTypography.mono.copy(lineHeight = 18.sp),
                color = colors.text,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun TableBlock(block: ProseBlock.Table, colors: DsColors) {
    val headers = remember(block.header) { block.header }
    val scroll = rememberScrollState()
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.well)
                .border(1.dp, colors.rim.copy(alpha = 0.4f), shape)
                .horizontalScroll(scroll)
                .padding(DsSpace.m),
            horizontalArrangement = Arrangement.spacedBy(DsSpace.m),
        ) {
            headers.forEachIndexed { column, header ->
                val width = columnWidth(block, column)
                Column(Modifier.width(width)) {
                    Text(
                        text = header,
                        style = DsTypography.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.text,
                    )
                    Spacer(Modifier.height(6.dp))
                    for (row in block.rows) {
                        Text(
                            text = row.getOrElse(column) { "" },
                            style = DsTypography.caption.copy(lineHeight = 17.sp),
                            color = colors.textSoft,
                            modifier = Modifier.padding(bottom = 5.dp),
                        )
                    }
                }
            }
        }
        // A table wider than the phone was cut off with nothing to say so. The line only appears
        // when part of the table is outside the viewport, so a narrow table costs no height.
        if (scroll.maxValue > 0 && scroll.value < scroll.maxValue) {
            Text(
                text = stringResource(R.string.agent_chat_table_more),
                style = DsTypography.micro,
                color = colors.textFaint,
                modifier = Modifier.padding(start = DsSpace.s, top = 5.dp),
            )
        }
    }
}

/**
 * A column is as wide as its longest cell.
 *
 * The width is a guess by character count, and Chinese counts the same as Latin here, so a column
 * of Chinese text came out about half as wide as the text it had to hold and every cell wrapped.
 * Counting CJK as two characters is what a monospace font does, so the same estimate holds for
 * both scripts — and the cap is what stops one runaway cell from eating the screen.
 */
private fun columnWidth(block: ProseBlock.Table, column: Int): androidx.compose.ui.unit.Dp {
    fun widthOf(cell: String): Int {
        var total = 0
        for (ch in cell) total += if (ch.code in 0x2E80..0x9FFF || ch.code in 0xFF00..0xFFEF) 2 else 1
        return total
    }
    val longest = (block.rows.map { widthOf(it.getOrElse(column) { "" }) } + widthOf(block.header.getOrElse(column) { "" }))
        .maxOrNull() ?: 8
    return (longest.coerceIn(6, 28) * 9).dp
}

/**
 * The index of the `>` that closes a tag starting at [start], or -1 if this is not a tag.
 *
 * Only a handful of tag names count, and an unclosed `<` or a comparison like `a < b` must stay
 * literal: eating the rest of a sentence because it began with an angle bracket is worse than
 * showing the bracket.
 */
private fun htmlTagEnd(text: String, start: Int): Int {
    val close = text.indexOf('>', start + 1)
    if (close < 0 || close - start > 40) return -1
    val name = text.substring(start + 1, close).trimStart('/').substringBefore(' ')
        .substringBefore('>').lowercase()
    return if (name in HTML_TAGS) close else -1
}

private val HTML_TAGS = setOf(
    "ul", "li", "ol", "b", "strong", "i", "em", "code", "pre", "br", "p", "div", "span",
    "table", "tr", "td", "th", "thead", "tbody", "h1", "h2", "h3", "h4", "blockquote", "hr",
)

/**
 * Inline markdown: `code`, **bold**, *italic*, ~~struck~~ and links.
 *
 * Deliberately not a full parser. Agents write links and inline code constantly and those two must
 * work; emphasis is cheap to add. Anything else stays literal, which is what the reader expects of
 * text that failed to be markdown.
 */
@Composable
private fun inlineMarkdown(text: String, colors: DsColors): AnnotatedString {
    val uriHandler = LocalUriHandler.current
    return remember(text, colors, uriHandler) { buildAnnotatedString {
        var i = 0
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) {
                append(plain.toString())
                plain.clear()
            }
        }
        while (i < text.length) {
            when {
                text.startsWith("`", i) -> {
                    val end = text.indexOf('`', i + 1)
                    if (end > i + 1) {
                        flush()
                        withStyle(SpanStyle(fontFamily = DsMono, background = colors.well)) {
                            append(text.substring(i + 1, end))
                        }
                        i = end + 1
                    } else {
                        plain.append(text[i]); i++
                    }
                }
                text.startsWith("**", i) -> {
                    val end = text.indexOf("**", i + 2)
                    if (end > i + 2) {
                        flush()
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                            append(text.substring(i + 2, end))
                        }
                        i = end + 2
                    } else {
                        plain.append(text[i]); i++
                    }
                }
                text.startsWith("~~", i) -> {
                    val end = text.indexOf("~~", i + 2)
                    if (end > i + 2) {
                        flush()
                        withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                            append(text.substring(i + 2, end))
                        }
                        i = end + 2
                    } else {
                        plain.append(text[i]); i++
                    }
                }
                text[i] == '*' && i + 1 < text.length && text[i + 1] != ' ' -> {
                    val end = text.indexOf('*', i + 1)
                    if (end > i + 1) {
                        flush()
                        withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                            append(text.substring(i + 1, end))
                        }
                        i = end + 1
                    } else {
                        plain.append(text[i]); i++
                    }
                }
                // Raw HTML tags. Agents that render their own markdown in the terminal write the
                // tags it produced straight into the transcript, and a reader was looking at
                // `<ul><li><b>首次物化</b>: 54 个文件…` — angle brackets instead of a sentence.
                // Tags are dropped and their inner text kept; `<br>`/`<li>` also end a line.
                text[i] == '<' && htmlTagEnd(text, i) > i -> {
                    flush()
                    val end = htmlTagEnd(text, i)
                    val name = text.substring(i + 1, end).trimStart('/').substringBefore(' ')
                        .substringBefore('>').lowercase()
                    if (name == "br" || name == "li" || name == "p" || name == "div" ||
                        name == "tr" || name == "h1" || name == "h2" || name == "h3"
                    ) {
                        if (plain.isNotEmpty() && plain.last() != '\n') plain.append('\n')
                    }
                    i = end + 1
                }
                // The five entities that actually appear in agent output. Left encoded they read
                // as `&amp;` in the middle of a sentence.
                text.startsWith("&amp;", i) -> { flush(); append('&'); i += 5 }
                text.startsWith("&lt;", i) -> { flush(); append('<'); i += 4 }
                text.startsWith("&gt;", i) -> { flush(); append('>'); i += 4 }
                text.startsWith("&quot;", i) -> { flush(); append('"'); i += 6 }
                text.startsWith("&nbsp;", i) -> { flush(); append(' '); i += 6 }
                text.startsWith("http", i) -> {
                    val url = urlsIn(text.substring(i), limit = 1).firstOrNull()
                    if (url != null && text.startsWith(url, i)) {
                        flush()
                        withLink(
                            LinkAnnotation.Url(
                                url = url,
                                styles = TextLinkStyles(
                                    style = SpanStyle(color = colors.accent, textDecoration = TextDecoration.Underline),
                                ),
                                linkInteractionListener = {
                                    // A phone with no browser (or no handler for this scheme) must
                                    // not take the page down: the link simply does nothing.
                                    runCatching { uriHandler.openUri(url) }
                                },
                            ),
                        ) { append(url) }
                        i += url.length
                    } else {
                        plain.append(text[i]); i++
                    }
                }
                else -> {
                    plain.append(text[i]); i++
                }
            }
        }
        flush()
    } }
}
