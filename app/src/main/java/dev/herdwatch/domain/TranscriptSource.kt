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
            else -> return null
        }
        return "tail -c $maxBytes -- ${shellQuote(path.trim())}".takeIf { path.isNotBlank() }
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
