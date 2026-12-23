package dev.herdwatch.domain

/**
 * The permission mode an agent's own interface is currently in, as far as its screen admits.
 *
 * These are the program's words, not ours: Claude Code prints its mode in the footer under the
 * input box (`⏵⏵ accept edits on (shift+tab to cycle)`), and that footer is the only place a
 * client without structured events can read it. Everything is "normal" until the program says
 * otherwise, so the absence of a capsule is the honest default rather than another label.
 */
enum class AgentMode { ACCEPT_EDITS, PLAN, BYPASS }

/**
 * How many non-blank lines from the bottom are considered.
 *
 * The footer sits under the input box, so it is always within a couple of lines of the end. A
 * wider window would start matching the transcript — a plan the agent is *discussing* is not the
 * mode it is *in*, and a chip that says otherwise is worse than no chip.
 */
private const val TAIL_LINES = 8

/**
 * How long a state line may be.
 *
 * Claude's footer is a short line under the input. A sentence in the transcript that happens to
 * contain "plan mode on" is a person talking about a mode, and it is always longer than this.
 */
private const val MODE_LINE_MAX = 80

/**
 * Characters Claude Code puts before a mode it is in, plus the cycling hint.
 *
 * Either one has to be present. Without this, the detector matched any sentence that merely
 * mentioned the phrase — which is precisely the wrong thing for a chip about permissions.
 */
private val MODE_MARKERS = listOf("⏵", "⏸", "▶", "⏯", "(shift+tab")

private val ANSI_ESCAPE = Regex(
    "\u001B(?:\\[[0-?]*[ -/]*[@-~]|\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\))|\u009B[0-?]*[ -/]*[@-~]",
)

/**
 * The mode visible at the bottom of [lines], or null when the screen does not say.
 *
 * Each phrase requires its trailing `on`: `plan mode` appears in ordinary prose, while
 * `plan mode on` is the state line. ANSI colour codes are stripped first so truecolour footers
 * never trip [MODE_LINE_MAX] or split a phrase.
 */
internal fun detectAgentMode(lines: List<String>): AgentMode? {
    val tail = lines.asReversed()
        .asSequence()
        .map { it.replace(ANSI_ESCAPE, "").trim() }
        .filter { it.isNotEmpty() }
        .take(TAIL_LINES)
    for (line in tail) {
        if (line.length > MODE_LINE_MAX) continue
        val text = line.lowercase()
        if (MODE_MARKERS.none { text.contains(it) }) continue
        when {
            "accept edits on" in text -> return AgentMode.ACCEPT_EDITS
            "plan mode on" in text -> return AgentMode.PLAN
            "bypass permissions on" in text -> return AgentMode.BYPASS
        }
    }
    return null
}
