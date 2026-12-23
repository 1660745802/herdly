package dev.herdwatch.domain

import dev.herdwatch.R
import dev.herdwatch.i18n.Str

/**
 * Slash commands, per agent.
 *
 * The rule this file exists to enforce: there is no universal command list. Claude Code, Codex,
 * pi, OpenCode and Gemini each ship their own set, and every release of each CLI changes it, so a
 * single hard-coded list would be wrong for at least four of the five.
 *
 * Two sources, in this order of trust:
 *  1. [discoverCommands] reads the commands the running agent is printing right now — when the
 *     pane shows a help screen or the `/` menu, those entries are authoritative for that version.
 *  2. [curatedCommands] is a small fallback of commands that have been stable across releases,
 *     used only when the screen shows nothing.
 *
 * Nothing here sends anything. A tap puts the text in the composer, because a slash command typed
 * into the wrong pane is still a command someone has to live with.
 */
internal enum class AgentCli(val id: String) {
    CLAUDE("claude"),
    CODEX("codex"),
    PI("pi"),
    OPENCODE("opencode"),
    GEMINI("gemini"),
    UNKNOWN(""),
}

internal data class AgentCommand(
    val text: String,
    val purpose: String? = null,
)

/**
 * Maps whatever Herdr detected onto a known CLI.
 *
 * Detection strings vary by bridge version and by how the agent was launched
 * (`claude`, `Claude Code`, `π`, `gemini-cli`), so matching is forgiving; anything unrecognised
 * stays [AgentCli.UNKNOWN] instead of being guessed into a family. Unknown is not a failure —
 * it means the palette shows only what that pane is actually displaying.
 */
internal fun cliOf(kind: String?): AgentCli {
    val raw = kind?.trim()?.lowercase().orEmpty()
    if (raw.isEmpty()) return AgentCli.UNKNOWN
    // The Greek letter is how the pi agent renders its own name in a terminal.
    if (raw.contains('π') || raw == "pi" || raw.startsWith("pi ")) return AgentCli.PI
    return when {
        raw.startsWith("claude") -> AgentCli.CLAUDE
        raw.startsWith("codex") -> AgentCli.CODEX
        raw.startsWith("opencode") || raw == "oc" -> AgentCli.OPENCODE
        raw.startsWith("gemini") -> AgentCli.GEMINI
        else -> AgentCli.UNKNOWN
    }
}

/** Directories that look like `/word` but are paths, never commands. */
private val pathWords = setOf(
    "bin", "usr", "dev", "var", "tmp", "etc", "home", "opt", "proc", "sys", "run", "srv",
    "root", "mnt", "media", "lib", "lib64", "boot", "sbin", "snap", "nix",
)

/** Leading decoration a TUI puts in front of a menu entry: box drawing, bullets, quotes, spaces. */
private val leadingDecoration = Regex("^[\\s│┃|┆┊>›»•·*●○◦\\-–—]+")

/** `/command` then an optional separator and the purpose. */
private val commandLine = Regex("^/([a-z][a-z0-9:_-]{0,24})(?:[ \\t]+|[ \\t]*[-–—:][ \\t]*)?(.*)$")

/**
 * Commands visible on the current screen.
 *
 * Deliberately conservative: the token must start the line, must not be a known path word, and the
 * remainder must not look like the rest of a path (`/usr/bin/env`). A false positive here means an
 * offer that types garbage into a live agent, so silence beats recall.
 */
internal fun discoverCommands(snapshot: String, limit: Int = 40): List<AgentCommand> {
    val found = LinkedHashMap<String, AgentCommand>()
    for (rawLine in snapshot.lineSequence()) {
        if (found.size >= limit) break
        val line = rawLine.replace(leadingDecoration, "")
        val match = commandLine.find(line) ?: continue
        val word = match.groupValues[1]
        val rest = match.groupValues[2].trim()
        if (word in pathWords) continue
        if (rest.startsWith("/") || rest.startsWith("~")) continue
        val purpose = rest
            .replace(Regex("^[-–—:|]+\\s*"), "")
            .trim()
            .take(90)
            .takeIf { it.isNotEmpty() && it.any { ch -> ch.isLetter() } }
        val existing = found[word]
        if (existing == null || (existing.purpose == null && purpose != null)) {
            found[word] = AgentCommand("/$word", purpose)
        }
    }
    return found.values.toList()
}

/**
 * The fallback list, intentionally short.
 *
 * Only commands that have held across the releases this app has been tested against: a wrong
 * suggestion costs the same as a wrong keystroke, and an exhaustive list that is 20% stale teaches
 * people to stop trusting it.
 */
/**
 * Short answers a blocked agent is usually waiting for.
 *
 * Every one of these goes into the composer, never down the wire: an answer pressed blind can land
 * in the wrong prompt, and the four pixels that carry `1` and `y` are next to each other. The
 * reader still presses send — that is the whole difference between a snippet and a macro.
 *
 * Deliberately tiny and un-numbered by agent: the CLIs differ in wording, but the shapes they wait
 * for (yes/no, an option number, "keep going") have been stable for years, and a wrong snippet is
 * visible in the composer before anything happens.
 */
internal fun replySnippets(): List<AgentCommand> = listOf(
    AgentCommand(Str.get(R.string.agent_reply_continue_text), Str.get(R.string.agent_reply_continue_purpose)),
    AgentCommand("y", Str.get(R.string.agent_reply_yes_purpose)),
    AgentCommand("n", Str.get(R.string.agent_reply_no_purpose)),
    AgentCommand("1", Str.get(R.string.agent_reply_first_purpose)),
    AgentCommand("2", Str.get(R.string.agent_reply_second_purpose)),
)

internal fun curatedCommands(cli: AgentCli): List<AgentCommand> = when (cli) {
    AgentCli.CLAUDE -> listOf(
        AgentCommand("/help", Str.get(R.string.agent_cmd_help_purpose)),
        AgentCommand("/model", Str.get(R.string.agent_cmd_model_purpose)),
        AgentCommand("/compact", Str.get(R.string.agent_cmd_compact_purpose)),
        AgentCommand("/clear", Str.get(R.string.agent_cmd_clear_purpose)),
        AgentCommand("/status", Str.get(R.string.agent_cmd_status_purpose)),
    )

    AgentCli.CODEX -> listOf(
        AgentCommand("/help", Str.get(R.string.agent_cmd_help_purpose)),
        AgentCommand("/model", Str.get(R.string.agent_cmd_model_purpose)),
        AgentCommand("/approvals", Str.get(R.string.agent_cmd_approvals_purpose)),
        AgentCommand("/new", Str.get(R.string.agent_cmd_new_purpose)),
    )

    AgentCli.PI -> listOf(
        AgentCommand("/help", Str.get(R.string.agent_cmd_help_purpose)),
        AgentCommand("/model", Str.get(R.string.agent_cmd_model_purpose)),
        AgentCommand("/clear", Str.get(R.string.agent_cmd_clear_purpose)),
    )

    AgentCli.OPENCODE -> listOf(
        AgentCommand("/help", Str.get(R.string.agent_cmd_help_purpose)),
        AgentCommand("/model", Str.get(R.string.agent_cmd_model_purpose)),
        AgentCommand("/new", Str.get(R.string.agent_cmd_new_purpose)),
        AgentCommand("/undo", Str.get(R.string.agent_cmd_undo_purpose)),
    )

    AgentCli.GEMINI -> listOf(
        AgentCommand("/help", Str.get(R.string.agent_cmd_help_purpose)),
        AgentCommand("/model", Str.get(R.string.agent_cmd_model_purpose)),
        AgentCommand("/clear", Str.get(R.string.agent_cmd_clear_purpose)),
        AgentCommand("/stats", Str.get(R.string.agent_cmd_stats_purpose)),
    )

    // Unknown CLI: show nothing rather than somebody else's commands.
    AgentCli.UNKNOWN -> emptyList()
}
