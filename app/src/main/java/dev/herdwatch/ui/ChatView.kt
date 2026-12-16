package dev.herdwatch.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.herdwatch.domain.Turn
import dev.herdwatch.domain.Transcript
import dev.herdwatch.ui.design.DsColors
import dev.herdwatch.ui.design.DsRadius
import dev.herdwatch.ui.design.DsSpace
import dev.herdwatch.ui.design.LocalDs
import dev.herdwatch.ui.design.NeoButton
import dev.herdwatch.ui.design.NeoButtonTone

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
    /** True when the pane holds a shell rather than an agent, which has no conversation at all. */
    paneOnly: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val turns = transcript?.turns.orEmpty()
    val colors = LocalDs.current
    if (transcript == null) {
        ChatPlaceholder(loading = loading, colors = colors, onRefresh = onRefresh, modifier = modifier)
        return
    }
    if (turns.isEmpty()) {
        ChatEmpty(transcript, loading, paneOnly, colors, onRefresh, modifier)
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
    LaunchedEffect(visible.size, state.layoutInfo.totalItemsCount) {
        if (!settled && state.layoutInfo.totalItemsCount > 0) {
            state.scrollToItem(visible.lastIndex.coerceAtLeast(0))
            settled = true
        }
    }
    // A live agent keeps appending. Follow only when the reader is already at the end: pulling a
    // reader back to the bottom while they are reading an earlier turn is the reason chat views get
    // closed.
    LaunchedEffect(visible.size) {
        if (!settled) return@LaunchedEffect
        val atEnd = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let {
            it >= visible.lastIndex
        } ?: true
        if (atEnd && visible.isNotEmpty()) state.animateScrollToItem(visible.lastIndex)
    }
    // Reaching the top is the request for what is above it. `onLoadOlder` is guarded by the view
    // model, so asking on every frame a held list sits at index 0 costs one read, not one per frame.
    LaunchedEffect(state, visible.size) {
        snapshotFlow {
            val info = state.layoutInfo
            info.visibleItemsInfo.firstOrNull()?.index == 0 && info.visibleItemsInfo.isNotEmpty()
        }.collect { atTop -> if (atTop && settled) onLoadOlder() }
    }

    Box(modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = state,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = DsSpace.l, end = DsSpace.l, top = DsSpace.m, bottom = DsSpace.xl,
            ),
            verticalArrangement = Arrangement.spacedBy(DsSpace.s),
        ) {
            items(visible.size, key = { keys[it] }) { index ->
                val turn = visible[index]
                val key = keys[index]
                when (turn.kind) {
                    Turn.Kind.TOOL -> ToolRow(
                        turn = turn,
                        expanded = open[key] == true,
                        onToggle = { open[key] = open[key] != true },
                    )
                    else -> MessageRow(turn)
                }
            }
            item {
                Text(
                    text = sourceLine(transcript, visible.size),
                    style = TextStyle(fontSize = 11.sp),
                    color = colors.textFaint,
                    modifier = Modifier.fillMaxWidth().padding(top = DsSpace.m),
                )
            }
        }

        // Routine refresh is automatic and therefore invisible. A permanent refresh pill spent
        // conversation space on an action the reader should never have to perform. While a read is
        // actually in flight, keep only a tiny timestamp/progress hint at the edge; failures and empty
        // states expose their own explicit retry controls below.
        if (loading || readAt > 0L) {
            Text(
                text = if (loading) "正在读取…" else clockOf(readAt),
                style = TextStyle(fontSize = 11.sp),
                color = colors.textFaint,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = DsSpace.l, bottom = DsSpace.xs)
                    .background(colors.baseRaised, RoundedCornerShape(DsRadius.pill))
                    .padding(horizontal = DsSpace.s, vertical = 3.dp),
            )
        }
    }
}

/** What the header cannot claim once there are rows: nothing. The footer cites the log instead. */
private fun sourceLine(transcript: Transcript?, shown: Int): String {
    val path = transcript?.source.orEmpty()
    val file = path.substringAfterLast('/').ifBlank { path }
    return if (file.isBlank()) "$shown 条 · 来自会话日志" else "$shown 条 · $file"
}

/** "14:07:32" in the phone's own clock: the moment this reading was taken. */
internal fun clockOf(millis: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String =
    java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
        .apply { timeZone = zone }
        .format(java.util.Date(millis))

@Composable
private fun ChatPlaceholder(
    loading: Boolean,
    colors: DsColors,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = if (loading) "正在读取会话…" else "还没有读到会话",
                style = TextStyle(fontSize = 14.sp),
                color = colors.textSoft,
            )
            if (!loading) {
                Spacer(Modifier.height(DsSpace.m))
                NeoButton(label = "读取", onClick = onRefresh, tone = NeoButtonTone.Ghost, compact = true)
            }
        }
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
) {
    val reason = transcript?.failure ?: if (loading) "正在读取会话…" else "会话日志里暂时没有内容"
    Box(modifier.fillMaxSize().padding(DsSpace.xl), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // The headline and the sentence under it used to say the same thing twice, and the
            // sentence prefixed a reason that already reads as a whole sentence ("日志读到了，但
            // 没有…：日志是空的：这个会话还没有任何内容。" — a colon inside a colon, in a page whose
            // whole job at that moment is to explain one fact clearly).
            Text(
                text = if (loading && transcript == null) "正在读取对话" else "这一页暂时没有对话",
                style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
                color = colors.text,
            )
            Spacer(Modifier.height(DsSpace.s))
            Text(
                text = when {
                    loading -> "正在读取会话…"
                    // A shell has no conversation to keep. Saying "this agent has not reported its
                    // session file" sent the reader looking for a missing file when the truth was
                    // simpler: nothing here ever kept a log. The caller passes the distinction in,
                    // because only it knows whether a CLI is running in the pane at all.
                    paneOnly ->
                        "这是一个 shell，不是 agent：它没有会话日志，所以没有可以整理的对话。"
                    reason == Transcript.NO_SESSION ->
                        "这个 agent 还没有向我们报告它的会话文件，所以我们无从知道它说了什么。终端视图里它写下的一切都在，只是没有结构可以整理。"
                    else -> "$reason\n终端视图里这个 agent 打印的一切都在。"
                },
                style = TextStyle(fontSize = 12.sp, lineHeight = 19.sp, textAlign = TextAlign.Center),
                color = colors.textSoft,
            )
            if (!transcript?.source.isNullOrBlank()) {
                Spacer(Modifier.height(DsSpace.xs))
                Text(
                    text = "会话 " + transcript.source.substringAfterLast('/'),
                    style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                    color = colors.textFaint,
                )
            }
            Spacer(Modifier.height(DsSpace.l))
            Row(horizontalArrangement = Arrangement.spacedBy(DsSpace.s)) {
                NeoButton(label = "重新读取", onClick = onRefresh, tone = NeoButtonTone.Ghost, compact = true)
            }
        }
    }
}

@Composable
private fun MessageRow(turn: Turn) {
    val colors = LocalDs.current
    val mine = turn.author == Turn.Author.USER
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (mine) "我" else "agent",
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
                color = if (mine) colors.accent else colors.textFaint,
            )
        }
        Spacer(Modifier.height(DsSpace.xs))
        Box(
            modifier = Modifier
                // The bubble is a faint wash, never a saturated one: a long reply inside a coloured
                // block reads as a quote of itself.
                .background(
                    color = if (mine) colors.accentWash else colors.baseRaised,
                    shape = RoundedCornerShape(DsRadius.card),
                )
                .padding(horizontal = DsSpace.m, vertical = DsSpace.s)
                // Long-press copies the turn. Text selection inside a LazyColumn fights the
                // scroll gesture on a phone, so copy is the whole affordance.
                .pointerInput(turn.text) {
                    detectTapGestures(onLongPress = {
                        clipboard?.setPrimaryClip(ClipData.newPlainText("turn", turn.text))
                        Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                    })
                },
        ) {
            ProseBlockList(turn.text, muted = false)
        }
    }
}

@Composable
private fun ToolRow(turn: Turn, expanded: Boolean, onToggle: () -> Unit) {
    val colors = LocalDs.current
    val label = turn.tool ?: "tool"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = DsSpace.xs),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = if (expanded) "▾" else "▸",
            style = TextStyle(fontSize = 11.sp),
            color = colors.textFaint,
            modifier = Modifier.width(14.dp),
        )
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = label,
                    style = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace),
                    color = colors.accent,
                    modifier = Modifier
                        .background(colors.accentWash, RoundedCornerShape(DsRadius.pill))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                )
                Spacer(Modifier.width(DsSpace.s))
                Text(
                    text = firstLineOfBody(turn),
                    style = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                    color = colors.textSoft,
                    maxLines = if (expanded) Int.MAX_VALUE else 1,
                )
            }
            if (expanded) {
                Spacer(Modifier.height(DsSpace.xs))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(colors.well, RoundedCornerShape(DsRadius.card))
                        .horizontalScroll(rememberScrollState())
                        .padding(DsSpace.s),
                ) {
                    Text(
                        text = turn.text,
                        style = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 17.sp),
                        color = colors.text,
                    )
                }
            }
        }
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
                        .height(1.dp)
                        .background(colors.textFaint.copy(alpha = 0.3f))
                        .padding(vertical = DsSpace.s),
                )
                is ProseBlock.Lines -> LinesBlock(block, colors)
            }
        }
    }
}

@Composable
private fun LinesBlock(block: ProseBlock.Lines, colors: DsColors) {
    val size = when (block.kind) {
        ProseBlock.LineKind.HEADING -> 16.sp
        else -> 14.sp
    }
    val weight = if (block.kind == ProseBlock.LineKind.HEADING) FontWeight.SemiBold else FontWeight.Normal
    val color = when (block.kind) {
        ProseBlock.LineKind.QUOTE -> colors.textSoft
        else -> colors.text
    }
    val lineHeight = (size.value * 1.5f).sp
    Column(verticalArrangement = Arrangement.spacedBy(if (block.ordered || block.kind == ProseBlock.LineKind.ITEM) 2.dp else 4.dp)) {
        for (item in block.items) {
            val annotated = inlineMarkdown(item, colors, size)
            when (block.kind) {
                ProseBlock.LineKind.ITEM -> {
                    Row(verticalAlignment = Alignment.Top) {
                        val bullet = if (!block.ordered) "•" else ""
                        Text(
                            text = bullet,
                            style = TextStyle(fontSize = size, lineHeight = lineHeight),
                            color = colors.textSoft,
                            modifier = Modifier.width(14.dp),
                        )
                        Text(
                            text = annotated,
                            style = TextStyle(fontSize = size, lineHeight = lineHeight, fontWeight = weight),
                            color = color,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                ProseBlock.LineKind.QUOTE -> Row {
                    Box(
                        Modifier
                            .width(2.dp)
                            .height(16.dp)
                            .background(colors.textFaint.copy(alpha = 0.5f)),
                    )
                    Spacer(Modifier.width(DsSpace.s))
                    Text(
                        text = annotated,
                        style = TextStyle(fontSize = (size.value - 1).sp, lineHeight = lineHeight, fontStyle = FontStyle.Italic),
                        color = color,
                        modifier = Modifier.weight(1f),
                    )
                }
                else -> Text(
                    text = annotated,
                    style = TextStyle(fontSize = size, lineHeight = lineHeight, fontWeight = weight),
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
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.wellDeep, RoundedCornerShape(DsRadius.card)),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = DsSpace.s, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = block.language ?: "code",
                style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                color = colors.textFaint,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "复制",
                style = TextStyle(fontSize = 11.sp),
                color = colors.accent,
                modifier = Modifier.clickable {
                    clipboard?.setPrimaryClip(ClipData.newPlainText("code", block.text))
                    Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                }.padding(horizontal = DsSpace.s, vertical = 2.dp),
            )
        }
        // Code scrolls sideways instead of wrapping: a wrapped line of code no longer looks like
        // the line the agent wrote, and indentation is the part that gets destroyed first.
        Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(DsSpace.s)) {
            Text(
                text = block.text,
                style = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 18.sp),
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
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(scroll)
                .background(colors.well, RoundedCornerShape(DsRadius.card))
                .padding(DsSpace.s),
            horizontalArrangement = Arrangement.spacedBy(DsSpace.m),
        ) {
            headers.forEachIndexed { column, header ->
                val width = columnWidth(block, column)
                Column(Modifier.width(width)) {
                    Text(
                        text = header,
                        style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                        color = colors.text,
                    )
                    Spacer(Modifier.height(4.dp))
                    for (row in block.rows) {
                        Text(
                            text = row.getOrElse(column) { "" },
                            style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
                            color = colors.textSoft,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                }
            }
        }
        // A table wider than the phone was cut off with nothing to say so, and a reader taking the
        // screenshot at face value saw cells truncated mid-character ("持平 ("). The table does
        // scroll sideways — but a scrollable row gives no hint that more columns exist, so the
        // page said "the table ends here" when it did not. The line only appears when part of the
        // table is outside the viewport, so a narrow table costs no vertical space.
        if (scroll.maxValue > 0 && scroll.value < scroll.maxValue) {
            Text(
                text = "右侧还有没显示出来的列，横滑表格可看全 →",
                style = TextStyle(fontSize = 11.sp),
                color = colors.textFaint,
                modifier = Modifier.padding(start = DsSpace.s, top = 4.dp),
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
private fun inlineMarkdown(text: String, colors: DsColors, size: androidx.compose.ui.unit.TextUnit): AnnotatedString {
    val uriHandler = LocalUriHandler.current
    return buildAnnotatedString {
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
                        withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = colors.well)) {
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
    }
}
