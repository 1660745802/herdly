package dev.herdwatch.domain

import dev.herdwatch.R
import dev.herdwatch.i18n.Str
import dev.herdwatch.model.Ask
import dev.herdwatch.model.AskConfidence
import dev.herdwatch.model.AskKind
import dev.herdwatch.model.AskOption

/**
 * Best-effort parser for the last screen of a pane.
 *
 * This is deliberately conservative: when it is not sure, it returns null and the UI only
 * offers "open the screen". A wrong option is worse than no option at all.
 */
object AskParser {

    // Strip CSI, BEL/ST-terminated OSC, DCS/APC/PM, 8-bit C1 CSI/OSC, and Unicode BiDi overrides
    // so terminal control codes cannot desync the visual screen from parsed approval evidence.
    private val ansi = Regex(
        "\u001B(?:\\[[0-?]*[ -/]*[@-~]|\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)|[PX^_][^\u001B]*\u001B\\\\)|\u009B[0-?]*[ -/]*[@-~]|\u009D[^\u0007\u009C]*(?:\u0007|\u009C)|[\u202A-\u202E\u2066-\u2069]",
    )
    private val optionLine = Regex("""^\s*(?:[❯>●○▸▹])?\s*(\d{1,2})[.)]\s+(.{1,160})$""")
    private val yesNo = Regex("""(?:\[|\(|\b)(y/n|Y/n|y/N|Y/N|yes/no)(?:\]|\)|\b)""", RegexOption.IGNORE_CASE)
    private val pressEnter = Regex("""press\s+enter\s+to\s+confirm|enter\s+to\s+confirm.*esc\s+to\s+cancel""", RegexOption.IGNORE_CASE)

    private val allowWords = listOf(
        "yes", "allow", "approve", "proceed", "accept", "continue", "run", "ok",
        "允许", "同意", "继续", "确认", "是",
    )
    // Bare "don't" / "do not" must NOT be in denyWords: standing grants like "Don't ask again"
    // would be misclassified as DENY and bypass standing-approval confirmation.
    private val denyWords = listOf(
        "no", "deny", "reject", "cancel", "abort", "stop",
        "don't allow", "do not allow", "don't run", "do not run",
        "don't proceed", "do not proceed", "don't approve", "do not approve",
        "don't execute", "do not execute",
        "拒绝", "取消", "停止", "否",
    )

    fun parse(rawText: String): Ask? {
        val text = rawText.replace(ansi, "").replace("\r", "")
        val lines = text.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        if (lines.isEmpty()) return null
        val tail = lines.takeLast(50)

        parseEnterEsc(tail)?.let { return it }
        parseNumbered(tail)?.let { return it }
        parseYesNo(tail)?.let { return it }
        return null
    }

    private fun unbox(line: String): String {
        var t = line.trim()
        while (t.isNotEmpty() && (t[0] == '│' || t[0] == '┃')) t = t.substring(1).trim()
        while (t.isNotEmpty() && (t.last() == '│' || t.last() == '┃')) t = t.substring(0, t.length - 1).trim()
        return t
    }

    private fun parseNumbered(lines: List<String>): Ask? {
        val unboxed = lines.map(::unbox)
        // Find the last contiguous run of numbered option lines.
        var end = -1
        for (i in unboxed.indices.reversed()) {
            if (optionLine.matches(unboxed[i])) { end = i; break }
        }
        if (end < 0) return null
        var start = end
        while (start - 1 >= 0 && (optionLine.matches(unboxed[start - 1]) || unboxed[start - 1].isBlank())) {
            start--
        }
        val block = unboxed.subList(start, end + 1)
            .mapNotNull { line -> optionLine.matchEntire(line)?.let { it.groupValues[1] to it.groupValues[2].trim() } }
        if (block.size < 2) return null
        // Do not present an old menu above newer output, or a partially captured menu.
        if (block.map { it.first.toInt() } != (1..block.size).toList()) return null
        if (unboxed.drop(end + 1).any { it.isNotBlank() && !isNavigationHint(it) }) return null

        // Only treat it as a prompt when there is a question-ish line above, or a cancel hint.
        val above = unboxed.subList(maxOf(0, start - 5), start).filter { it.isNotBlank() }
        val context = above.joinToString(" ")
        val looksLikePrompt = above.isNotEmpty() && (
            context.contains("?", ignoreCase = false) ||
                context.contains("want", true) || context.contains("allow", true) ||
                context.contains("proceed", true) || context.contains("confirm", true) ||
                context.contains("cancel", true) || context.contains("permission", true) ||
                context.contains("esc", true) || context.any { it in "？请" }
            )
        if (!looksLikePrompt) return null

        val options = block.map { (num, label) ->
            AskOption(
                label = label,
                keys = listOf(num),
                kind = classify(label),
            )
        }
        val allow = options.firstOrNull { it.kind == AskKind.ALLOW }
        val deny = options.firstOrNull { it.kind == AskKind.DENY }
        if (allow == null && deny == null) return null

        val question = above.lastOrNull {
            !it.startsWith("─") && !it.startsWith("╭") && !it.startsWith("│") && !isBoxBorder(it)
        } ?: Str.get(R.string.ask_default_question)
        // "Always allow for this session" is not a standing grant. Calling both by the same name
        // taught people to dismiss the warning, which is the opposite of its job.
        val texts = block.map { it.second.lowercase() }
        fun anyOf(vararg words: String) = texts.any { t -> words.any { t.contains(it) } }
        val risk = when {
            anyOf("don't ask again", "do not ask again", "never ask", "permanently", "永久", "不再询问") ->
                Str.get(R.string.ask_risk_standing)
            anyOf("this session", "for the session", "本次会话", "本会话") ->
                Str.get(R.string.ask_risk_session)
            anyOf("always", "总是允许") -> Str.get(R.string.ask_risk_standing)
            else -> null
        }
        val regionStart = contextStart(lines, start)
        return Ask(
            question = question,
            options = options,
            allow = allow,
            deny = deny,
            risk = risk,
            confidence = AskConfidence.HIGH,
            source = "numbered-menu",
            region = lines.subList(regionStart, lines.size).joinToString("\n"),
        )
    }

    private fun parseYesNo(lines: List<String>): Ask? {
        val last = lines.takeLast(8)
        val idx = last.indexOfLast { yesNo.containsMatchIn(it) }
        if (idx < 0 || last.drop(idx + 1).any { !isNavigationHint(it) }) return null
        val line = last[idx]
        val question = if (yesNo.replace(line, "").trim().isBlank()) {
            last.take(idx).lastOrNull() ?: Str.get(R.string.ask_default_question)
        } else line
        val yes = AskOption(Str.get(R.string.ask_yes), listOf("y"), AskKind.ALLOW)
        val no = AskOption(Str.get(R.string.ask_no), listOf("n"), AskKind.DENY)
        return Ask(
            question = question,
            options = listOf(yes, no),
            allow = yes,
            deny = no,
            risk = null,
            confidence = AskConfidence.MEDIUM,
            source = "yes-no",
            region = last.subList(maxOf(0, idx - 5), last.size).joinToString("\n"),
        )
    }

    private fun parseEnterEsc(lines: List<String>): Ask? {
        val last = lines.takeLast(6)
        val idx = last.indexOfLast { pressEnter.containsMatchIn(it) }
        if (idx < 0 || last.drop(idx + 1).any { !isNavigationHint(it) }) return null
        val allow = AskOption(Str.get(R.string.ask_confirm), listOf("enter"), AskKind.ALLOW)
        val deny = AskOption(Str.get(R.string.common_cancel), listOf("esc"), AskKind.DENY)
        return Ask(
            question = last.take(idx).lastOrNull() ?: Str.get(R.string.ask_default_question),
            options = listOf(allow, deny),
            allow = allow,
            deny = deny,
            risk = null,
            confidence = AskConfidence.MEDIUM,
            source = "enter-esc",
            region = last.subList(maxOf(0, idx - 5), last.size).joinToString("\n"),
        )
    }

    private fun contextStart(lines: List<String>, optionStart: Int): Int {
        val defaultStart = maxOf(0, optionStart - 5)
        // Boxed prompts (Claude Code / Codex permission cards) often hold multi-line commands or
        // diffs taller than 5 lines. When the lines above the options sit inside a box, walk up to
        // the box top (capped at 24 lines) so the entire command stays inside the verified region.
        val probe = lines.subList(defaultStart, optionStart)
        val boxed = probe.any { line ->
            val t = line.trim()
            t.startsWith("│") || t.startsWith("┃") || t.startsWith("╰") || t.startsWith("└") ||
                t.startsWith("╭") || t.startsWith("┌")
        }
        if (!boxed) return defaultStart
        val floor = maxOf(0, optionStart - 24)
        var i = optionStart - 1
        while (i > floor) {
            val t = lines[i].trim()
            if (t.startsWith("╭") || t.startsWith("┌")) return i
            i--
        }
        return floor
    }

    private fun isBoxBorder(line: String): Boolean {
        val t = line.trim()
        return t.isNotEmpty() && t.all { it in "─━═╭╮╯╰┌┐└┘├┤┬┴┼ " }
    }

    private fun isNavigationHint(line: String): Boolean {
        val hint = line.trim().lowercase()
        if (isBoxBorder(hint)) return true
        return hint.length <= 100 && (
            hint.startsWith("esc to cancel") || hint.startsWith("escape to cancel") ||
                hint.startsWith("enter to select") || hint.startsWith("use arrow keys") ||
                hint.startsWith("↑/↓")
            )
    }

    private fun classify(label: String): AskKind {
        val s = label.trim().lowercase()
        fun beginsWithWord(word: String): Boolean {
            if (!s.startsWith(word)) return false
            // English substrings such as 'token', 'runner' and 'yesterday' are not choices.
            return word.any { it.code > 127 } || s.length == word.length || !s[word.length].isLetterOrDigit()
        }
        if (denyWords.any(::beginsWithWord)) return AskKind.DENY
        if (allowWords.any(::beginsWithWord)) return AskKind.ALLOW
        return AskKind.OTHER
    }
}

/**
 * Options that grant a standing permission deserve a second look even when the
 * parser labelled them as a normal allow. Kept here (not in the UI) so it is unit-tested.
 */
fun requiresStandingConfirmation(option: AskOption): Boolean =
    approvalScopeOf(option) == ApprovalScope.STANDING

private val sessionScopeWords = listOf(
    "this session", "for this session", "本次会话", "本会话", "这次会话",
)

private val permanentScopeWords = listOf(
    "don't ask", "do not ask", "never ask", "permanently", "without asking",
    "不再询问", "无需询问", "永久", "记住",
)

private val standingScopeWords = permanentScopeWords + listOf(
    "always allow", "always", "allow all", "for all",
    "总是允许", "全部允许",
)

/**
 * How long an approval lasts, read off the option's own wording.
 *
 * The screen is the only source of truth here: the same CLI ships "Yes", "Yes, and don't ask again
 * for this command" and "…for this session" as three separate buttons, and they mean three
 * different things. Naming that difference is the whole job — the app must never decide a scope on
 * the user's behalf.
 */
enum class ApprovalScope { ONCE, SESSION, STANDING, DENY, OTHER }

fun approvalScopeOf(option: AskOption): ApprovalScope {
    if (option.kind == AskKind.DENY) return ApprovalScope.DENY
    val t = option.label.lowercase()
    // Explicit permanent phrasing ("don't ask again", "permanently", "never ask") is always
    // STANDING, even if the same label also mentions a session. Ordinary "allow for this session"
    // or "always allow for this session" stays SESSION so red dialogs keep their signal.
    if (permanentScopeWords.any { t.contains(it) }) return ApprovalScope.STANDING
    if (sessionScopeWords.any { t.contains(it) }) return ApprovalScope.SESSION
    if (standingScopeWords.any { t.contains(it) }) return ApprovalScope.STANDING
    if (option.kind == AskKind.ALLOW) return ApprovalScope.ONCE
    return ApprovalScope.OTHER
}
