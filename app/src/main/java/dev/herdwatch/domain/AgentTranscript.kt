package dev.herdwatch.domain

/**
 * One line of an agent's conversation, as a reader would tell it.
 *
 * The terminal shows what the agent is *painting*: box drawing, spinners, the TUI's own input box.
 * This is the other half — what was said and what was done — read from the log the agent writes for
 * itself. The same events arrive in a different shape per CLI, so this is the common denominator and
 * nothing more: an author, a kind, and text that may be markdown or a one-line summary of a tool call.
 */
data class Turn(
    val author: Author,
    val kind: Kind,
    val text: String,
    /** Unix epoch millis, when the log recorded one. */
    val at: Long? = null,
    /** For tool calls: which tool, so the row can say `bash` instead of showing a wall of JSON. */
    val tool: String? = null,
    /** False when the log itself says this was not shown to the user (thinking, system prompts). */
    val visible: Boolean = true,
) {
    enum class Author { USER, AGENT }
    enum class Kind {
        /** Something a person typed, or a tool result the agent can see as input. */
        MESSAGE,

        /** The agent's own answer, markdown. */
        REPLY,

        /** A tool call, summarised on one line. */
        TOOL,

        /** The agent's reasoning, collapsed by default because it is not what it said. */
        THINKING,
    }
}

/**
 * A parsed session log.
 *
 * [source] is shown to the reader as-is, because a conversation view that does not say where it
 * came from is asking to be trusted without evidence. When nothing could be read, [turns] is empty
 * and [failure] says why — the page then stays on the terminal rather than inventing a transcript.
 */
data class Transcript(
    val turns: List<Turn>,
    val source: String,
    val failure: String? = null,
    /**
     * Whether this reading reached the beginning of the log.
     *
     * The log is read from its tail, so the first turn on screen is usually not the agent's first
     * turn. Only a reading that came back shorter than the window it asked for proves the reader
     * has arrived at the start; a full window may or may not have cut one.
     */
    val whole: Boolean = false,
    /** Host path of the log this read came from, when the host reported one. */
    val filePath: String = "",
    /**
     * Byte cursor for the next incremental read. For a complete log this is its size; when the
     * file ends in a half-written JSONL row, it stops just before that row so the next read picks
     * the row up once it is complete.
     */
    val fileBytes: Long = 0L,
    /** True when [turns] only contains lines appended after a previous cursor. */
    val delta: Boolean = false,
) {
    val isEmpty: Boolean get() = turns.isEmpty()

    companion object {
        /**
         * The failure for "the agent itself has no session file to read".
         *
         * Distinct from "the file exists but holds nothing we can parse", because the page says
         * different things to the reader in each case: one is a capability the CLI has not given us,
         * the other is a log that has not been written yet.
         */
        const val NO_SESSION = "no_session_file"
    }
}
