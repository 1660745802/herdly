package dev.herdwatch.domain

/**
 * Where an agent keeps the log of the conversation it is having.
 *
 * herdr tells us *which* session is running in a pane, but not always where it lives: pi reports a
 * path, Claude Code reports only an id. This turns either into one shell command whose stdout is the
 * end of the log, so the caller needs to know nothing about the CLIs' storage layouts.
 *
 * Nothing here guesses at a session that has not started: a pane with no session reference has no
 * command, and the page says so instead of showing an empty conversation.
 */
object TranscriptSource {

    /**
     * A session reference as the bridge reports it: `source` is the CLI, `kind` is `id` or `path`.
     */
    data class Ref(val agent: String, val kind: String, val value: String)

    /**
     * The shell command that prints the tail of this session's log, or null when the CLI's layout is
     * not known.
     *
     * @param cwd the pane's working directory, used to narrow a search when only an id is known.
     * @param maxBytes how much of the end to read; the transcript view only ever paints the tail.
     */
    fun commandFor(ref: Ref, cwd: String?, maxBytes: Int): String? {
        if (ref.value.isBlank()) return null
        val path = when {
            ref.kind == "path" -> ref.value
            // Claude Code names the file after the session id and buries it under the project's
            // encoded cwd. Searching by id finds it whatever the project directory turned out to be,
            // and the cwd hint comes first because it is the cheap, almost-always-right guess.
            ref.agent == "claude" -> return claudeCommand(ref.value, cwd, maxBytes)
            // Codex stores rollouts under ~/.codex/sessions as rollout-<timestamp>-<id>.jsonl.
            // pi stores ~/.pi/agent/sessions/.../<timestamp>_<id>.jsonl. Both are searchable by id
            // when the bridge reports only the session id instead of a path.
            ref.agent == "codex" -> return findTail(
                ".codex/sessions", "rollout-*${ref.value}*.jsonl", maxBytes,
            )
            ref.agent == "pi" || ref.agent == "π" -> return findTail(
                ".pi/agent/sessions", "*${ref.value}*.jsonl", maxBytes,
            )
            else -> return null
        }
        return "tail -c $maxBytes -- ${shellQuote(path.trim())}".takeIf { path.isNotBlank() }
    }

    /**
     * Command for a polled/incremental read.
     *
     * Unlike [commandFor], this first resolves the log path on the host (falling back to the newest
     * log for the CLI when no session reference is available), then prints a one-line header with
     * the file size and read mode before the bounded content. The header's byte count lets the
     * caller keep a cursor and ask only for bytes appended since the last read.
     *
     * @param afterPath host path from the previous read; enables a delta when it still matches.
     * @param afterBytes byte cursor from the previous read.
     */
    fun readCommandFor(
        ref: Ref?,
        cwd: String?,
        maxBytes: Int,
        agentKind: String?,
        afterPath: String = "",
        afterBytes: Long = 0L,
    ): String? {
        val d = "\$"
        val primary = ref?.takeIf { it.value.isNotBlank() }?.let { refPathScript(it, cwd, d) }
        val fallback = when {
            ref == null -> fallbackPathScript(agentKind.orEmpty(), cwd, d)
            ref.kind == "path" -> null
            else -> fallbackPathScript(ref.agent, cwd, d)
        }
        val resolve = when {
            primary != null && fallback != null ->
                "f=${d}($primary); [ -n \"${d}f\" ] || f=${d}($fallback)"
            primary != null -> "f=${d}($primary)"
            fallback != null -> "f=${d}($fallback)"
            else -> return null
        }
        val deltaCheck = if (afterPath.isNotBlank() && afterBytes > 0) {
            "if [ \"${d}f\" = ${shellQuote(afterPath)} ] && [ \"${d}s\" -ge $afterBytes ]; then\n" +
                // The offset is spliced in as a number: `$((afterBytes + 1))` reads a shell
                // variable the script never sets, so it expanded to `start=1` and every poll
                // re-read the head of the log instead of the bytes appended since the cursor.
                "  mode=delta\n  start=${afterBytes + 1}\n" +
                "elif [ \"${d}s\" -gt $maxBytes ]; then\n  start=${d}((s - $maxBytes + 1))\nfi"
        } else {
            "if [ \"${d}s\" -gt $maxBytes ]; then\n  start=${d}((s - $maxBytes + 1))\nfi"
        }
        return buildString {
            appendLine(resolve)
            appendLine("[ -n \"${d}f\" ] && [ -f \"${d}f\" ] || exit 0")
            appendLine("s=${d}(wc -c < \"${d}f\" 2>/dev/null | tr -d ' ') || exit 0")
            appendLine("[ -n \"${d}s\" ] || exit 0")
            appendLine("mode=full")
            appendLine("start=1")
            appendLine(deltaCheck)
            appendLine("printf '@@HERDWATCH\\t%s\\t%s\\t%s\\n' \"${d}s\" \"${d}mode\" \"${d}f\"")
            appendLine("if [ \"${d}s\" -ge \"${d}start\" ]; then")
            appendLine("  tail -c +\"${d}start\" -- \"${d}f\" | head -c ${d}((s - start + 1))")
            appendLine("fi")
        }
    }

    private fun refPathScript(ref: Ref, cwd: String?, d: String): String? {
        if (ref.value.isBlank()) return null
        return when {
            ref.kind == "path" -> "printf '%s\\n' ${shellQuote(ref.value.trim())}"
            ref.agent == "claude" -> claudeIdPathScript(ref.value, cwd, d)
            ref.agent == "codex" ->
                "find \"${d}HOME/.codex/sessions\" -type f -name " +
                    "${shellQuote("rollout-*${ref.value}*.jsonl")} 2>/dev/null | head -n 1"
            ref.agent == "pi" || ref.agent == "π" ->
                "find \"${d}HOME/.pi/agent/sessions\" -type f -name " +
                    "${shellQuote("*${ref.value}*.jsonl")} 2>/dev/null | head -n 1"
            else -> null
        }
    }

    private fun fallbackPathScript(agent: String, cwd: String?, d: String): String? {
        fun newest(root: String): String =
            "find \"${d}HOME/$root\" -type f -name '*.jsonl' -exec ls -t {} + 2>/dev/null | head -n 1"

        return when (if (agent == "π") "pi" else agent) {
            "claude" -> {
                val projects = "\"${d}HOME/.claude/projects\""
                val search = "find $projects -type f -name '*.jsonl' -exec ls -t {} + 2>/dev/null | head -n 1"
                if (cwd == null) search else {
                    val globs = listOf(slugFor(cwd), slugForDots(cwd)).distinct().joinToString(" ") {
                        "$projects/${shellQuote(it)}/*.jsonl"
                    }
                    val local = "r=${d}(ls -t $globs 2>/dev/null | head -n 1); " +
                        "[ -n \"${d}r\" ] && printf '%s\\n' \"${d}r\" || $search"
                    local
                }
            }
            "codex" -> newest(".codex/sessions")
            "pi" -> newest(".pi/agent/sessions")
            else -> null
        }
    }

    private fun claudeIdPathScript(id: String, cwd: String?, d: String): String {
        val projects = "\"${d}HOME/.claude/projects\""
        val file = shellQuote("$id.jsonl")
        val byCwd = cwd?.let { dir ->
            listOf(slugFor(dir), slugForDots(dir)).distinct().joinToString("\n") { slug ->
                "for f in $projects/${shellQuote(slug)}/$file; do [ -f \"${d}f\" ] && " +
                    "{ printf '%s\\n' \"${d}f\"; exit 0; }; done"
            }
        }
        val search = "find $projects -type f -name $file 2>/dev/null | head -n 1"
        return if (byCwd == null) search else "$byCwd\n$search"
    }

    private fun findTail(homeRelative: String, pattern: String, maxBytes: Int): String {
        val home = "\"${'$'}HOME/$homeRelative\""
        return "find $home -type f -name ${shellQuote(pattern)} 2>/dev/null | head -n 1 | " +
            "while read -r f; do tail -c $maxBytes -- \"${'$'}f\"; done"
    }

    private fun claudeCommand(id: String, cwd: String?, maxBytes: Int): String {
        val projects = "\"${'$'}HOME/.claude/projects\""
        // -newermt is not portable to busybox, and `find` on a path that does not exist writes noise
        // to stderr; 2>/dev/null keeps a missing directory from looking like a broken connection.
        val byCwd = cwd?.let { dir ->
            val slugs = listOf(slugFor(dir), slugForDots(dir)).distinct()
            slugs.joinToString("; ") { slug ->
                "for f in $projects/${shellQuote(slug)}/${shellQuote("$id.jsonl")}; do [ -f \"${'$'}f\" ] && { tail -c $maxBytes -- \"${'$'}f\"; exit 0; }; done"
            }
        }
        val search = "find $projects -type f -name ${shellQuote("$id.jsonl")} 2>/dev/null | head -n 1 | " +
            "while read -r f; do tail -c $maxBytes -- \"${'$'}f\"; done"
        return if (byCwd == null) search else "$byCwd; $search"
    }

    /**
     * Claude Code's project directory name: the cwd with every path separator and dot turned into a
     * dash. `/data/performance_test` becomes `-data-performance_test`. Only used as a fast path; the
     * search behind it is what makes the lookup correct when the guess misses.
     */
    internal fun slugFor(cwd: String): String =
        cwd.trimEnd('/')
            .replace('/', '-')
            .replace('.', '-')
            .let { if (it.startsWith("-")) it else "-$it" }

    /**
     * The other spelling of a project directory: dots kept, underscores flattened.
     *
     * Observed live on a real host (2026-12-14): `~/.claude/projects` held `-data-performance-test`,
     * while this file's guess was `-data-performance_test`. A single underscore in the path was
     * enough to miss the file, and the search behind the guess did not save it either — so the
     * transcript page said the agent had no conversation. Two spellings are tried because the
     * rule differs by version and neither can be assumed: the search by session id is the
     * authority, and the guesses only exist to answer without it.
     */
    internal fun slugForDots(cwd: String): String =
        cwd.trimEnd('/')
            .replace('/', '-')
            .replace('_', '-')
            .let { if (it.startsWith("-")) it else "-$it" }

    /** Local command line: prints the newest log for a CLI whose layout is best found by search. */
    fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
