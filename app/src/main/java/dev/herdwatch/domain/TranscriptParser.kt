package dev.herdwatch.domain

import dev.herdwatch.R
import dev.herdwatch.i18n.Str
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Turns a session log into turns.
 *
 * Every agent CLI writes its own JSONL, and they disagree about almost everything: what a message
 * is called, where the text lives, whether a tool result arrives as a user message or as its own
 * row. Rather than a parser per tool, this reads the shapes that were observed on real logs and
 * falls back to "one JSON object per line, find the words in it" for anything else. A line it
 * cannot read is skipped, never guessed at: a wrong transcript is worse than a short one.
 *
 * Formats verified against real files on 2026-12-14:
 * - pi (`~/.pi/agent/sessions/**/*.jsonl`): `{"type":"message","message":{"role":..,"content":[..]}}`
 *   with blocks `text` / `thinking` / `toolCall`, and tool results as `role: "toolResult"`.
 * - Claude Code (`~/.claude/projects/**/*.jsonl`): `{"type":"user"|"assistant","message":{..}}`
 *   with blocks `text` / `thinking` / `tool_use` / `tool_result`; plus `system`, `attachment`,
 *   `queue-operation`, `atis-latch`, `last-prompt`, `mode`, `permission-mode` housekeeping rows
 *   that are not conversation.
 */
object TranscriptParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Whether a trailing line is a complete JSON object rather than a half-written row. */
    fun isCompleteRecord(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.length < 2) return false
        return runCatching { json.parseToJsonElement(trimmed) is JsonObject }.getOrDefault(false)
    }

    /**
     * @param text the raw JSONL, possibly cut at the front by the byte cap. A truncated first line
     *   simply fails to parse and is dropped.
     * @param source human-readable origin, shown in the page header.
     */
    fun parse(text: String, source: String, whole: Boolean = false, agent: String? = null): Transcript {
        // OpenCode writes one JSON document rather than JSONL. Try that shape first so a whole
        // transcript is not reduced to "one line that had no message field".
        val openCode = runCatching {
            val root = json.parseToJsonElement(text.trim()).jsonObject
            (root["messages"] as? JsonArray)?.let { parseOpenCode(root, it) }
        }.getOrNull()
        if (openCode != null && openCode.isNotEmpty()) return Transcript(openCode, source, whole = whole)

        val turns = ArrayList<Turn>()
        var rows = 0
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.length < 2 || trimmed[0] != '{') continue
            val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: continue
            rows++
            readRow(obj, agent)?.let(turns::addAll)
        }
        return if (turns.isEmpty()) {
            // Two failures wear one sentence otherwise. A log with nothing in it means the session
            // has not been written yet — send the agent something and it will be. A log of
            // housekeeping rows (`mode`, `cost-state`, `summary`) means the file exists but this
            // build cannot read the conversation out of it, which is a defect here, not a missing
            // message. Measured on a real host (2026-12-14): a Claude Code session file holding six
            // such rows, and a pane whose session id had no file at all, both said "the log has no
            // readable conversation" — so neither the reader nor I could tell which had happened.
            val why = if (rows == 0) {
                Str.get(R.string.repo_transcript_empty)
            } else {
                Str.get(R.string.repo_transcript_unreadable, rows)
            }
            Transcript(emptyList(), source, failure = why, whole = whole)
        } else {
            Transcript(turns, source, whole = whole)
        }
    }

    /** Rows that are housekeeping rather than words. */
    private val ignored = setOf(
        "system", "attachment", "queue-operation", "atis-latch", "last-prompt",
        "mode", "permission-mode", "cost-state", "model_change", "thinking_level_change",
        "custom", "session", "summary", "file-history-snapshot", "structured-result",
    )

    private fun readRow(obj: JsonObject, agent: String?): List<Turn>? {
        val type = obj.string("type") ?: return null
        if (type in ignored) {
            // A `system` row can still be the user's own slash command, which reads as something
            // they typed; everything else in that family is noise.
            if (type == "system") return slashCommand(obj)?.let(::listOf)
            return null
        }
        if (type == "event_msg") return readCodexEvent(obj)
        if (type == "response_item") return readCodexResponseItem(obj)
        if (type == "session_meta" || type == "turn_context" || type == "compacted") return null
        if (agent == "codex" && type in setOf("task_started", "task_complete", "token_count")) return null
        val message = obj["message"] as? JsonObject ?: return null
        val role = message.string("role") ?: return null
        val at = timestamp(obj)
        return when (role) {
            "user" -> userTurns(message, at)
            "assistant" -> readBlocksImpl(message["content"], at, Turn.Author.AGENT)
            // pi reports the tool's answer as its own role; the reader only needs "a tool ran and
            // said this", which is the same shape as a tool result inside a user message.
            // A tool result is data the tool handed back, not something the agent said. It is asked
            // for by name (`result`) so a wall of JSON never appears in the agent's voice.
            "toolResult" -> listOfNotNull(toolResultSummary(message).let { summary ->
                summary?.let { Turn(Turn.Author.AGENT, Turn.Kind.TOOL, it, at, tool = "result", visible = false) }
            })
            else -> null
        }
    }

    private fun userTurns(message: JsonObject, at: Long?): List<Turn> {
        val content = message["content"]
        val blocks = content as? JsonArray
        if (blocks == null) {
            var plain = (content as? JsonPrimitive)?.contentOrNull()?.trim().orEmpty()
            // The CLI's preamble for a slash command (`<local-command-caveat>...</local-command-caveat>`)
            // is a note to the model, not words anyone typed: what follows it, if anything, is the
            // message. A preamble with nothing after it produces no turn at all.
            if (plain.startsWith("<local-command-caveat>")) {
                plain = plain.substringAfter("</local-command-caveat>", "").trim()
                if (plain.isEmpty()) return emptyList()
            }
            // Command scaffolding (`<command-name>/model</command-name>`) is the CLI talking to
            // itself; it is shown as a one-line "ran /model" instead of a wall of markup.
            if (plain.isEmpty()) return emptyList()
            if (plain.startsWith("<command-name>")) {
                val name = plain.substringAfter("<command-name>").substringBefore("</command-name>").trim()
                return if (name.isEmpty()) emptyList() else listOf(Turn(Turn.Author.USER, Turn.Kind.MESSAGE, name, at))
            }
            if (plain.startsWith("<local-command-stdout>")) {
                val out = plain.substringAfter("<local-command-stdout>").substringBefore("</local-command-stdout>").trim()
                return if (out.isEmpty()) emptyList() else listOf(Turn(Turn.Author.AGENT, Turn.Kind.REPLY, out, at))
            }
            return listOf(Turn(Turn.Author.USER, Turn.Kind.MESSAGE, plain, at))
        }
        val turns = ArrayList<Turn>()
        // A message that exists only to carry a tool result is internal. Pi writes one for every
        // command it runs, so treating it as the user speaking put `Script completed` on the page in
        // their voice; it is folded as tool output instead.
        val carried = blocks.mapNotNull { (it as? JsonObject)?.string("type") }
        val toolOnly = carried.isNotEmpty() && carried.all { it == "tool_result" }
        for (block in blocks) {
            val b = block as? JsonObject ?: continue
            when (b.string("type")) {
                "text" -> b.string("text")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    turns += Turn(if (toolOnly) Turn.Author.AGENT else Turn.Author.USER, Turn.Kind.MESSAGE, it, at)
                }
                // A tool result rides inside a user message: the agent sees it, the person wrote
                // nothing. It is folded like any other tool output.
                "tool_result" -> {
                    val summary = toolResultText(b)
                    if (summary.isNotEmpty()) turns += Turn(Turn.Author.AGENT, Turn.Kind.TOOL, summary, at, tool = "result")
                }
            }
        }
        return turns
    }

    private fun slashCommand(obj: JsonObject): Turn? {
        val content = (obj["content"] as? JsonPrimitive)?.contentOrNull().orEmpty()
        if (!content.startsWith("<command-name>")) return null
        val name = content.substringAfter("<command-name>").substringBefore("</command-name>").trim()
        if (name.isEmpty()) return null
        return Turn(Turn.Author.USER, Turn.Kind.MESSAGE, name, timestamp(obj))
    }

    private fun toolResultSummary(message: JsonObject): String? = toolResultText(message)

    private fun toolResultText(container: JsonObject): String {
        val raw = container["content"] ?: return ""
        return when (raw) {
            is JsonPrimitive -> raw.contentOrNull().orEmpty()
            is JsonArray -> raw.mapNotNull { block ->
                (block as? JsonObject)?.string("text")
            }.joinToString("")
            else -> ""
        }
    }

    private fun readBlocksImpl(content: Any?, at: Long?, author: Turn.Author): List<Turn> {
        val array = content as? JsonArray ?: return emptyList()
        val turns = ArrayList<Turn>()
        for (block in array) {
            val b = block as? JsonObject ?: continue
            when (b.string("type")) {
                // A tool result is text too, and reading it as the agent's own words puts a
                // `{"success":true}` on the page in the agent's voice. Observed live on a pi log:
                // both blocks of a `toolResult` row came out as replies, so the conversation read
                // `result / Script completed / agent / 写入成功` — the second half of that is the
                // agent answering a question nobody can see.
                "text" -> b.string("text")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    turns += Turn(author, if (author == Turn.Author.USER) Turn.Kind.MESSAGE else Turn.Kind.REPLY, it, at)
                }
                "thinking" -> b.string("thinking")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    turns += Turn(author, Turn.Kind.THINKING, it, at, visible = false)
                }
                // Claude Code says `tool_use`, pi says `toolCall`; both carry `name` + `input`/`arguments`.
                "tool_use", "toolCall" -> {
                    val name = b.string("name") ?: "tool"
                    val input = b["input"] ?: b["arguments"]
                    turns += Turn(author, Turn.Kind.TOOL, summarise(name, input), at, tool = name)
                }
            }
        }
        return turns
    }

    /**
     * One line for a tool call.
     *
     * The whole point of a conversation view is that a wall of JSON is replaced by the sentence a
     * person would say: `bash: ls -la ~/data`, `read: README.md`. The arguments are looked at by
     * the names that appear across CLIs, and anything unknown falls back to the tool's own name.
     */
    private fun summarise(name: String, input: Any?): String {
        val obj = input as? JsonObject
        val detail = obj?.let { args ->
            listOf("command", "file_path", "path", "pattern", "query", "url", "description", "prompt")
                .firstNotNullOfOrNull { key -> (args[key] as? JsonPrimitive)?.contentOrNull()?.trim()?.takeIf { it.isNotEmpty() } }
        }
        return if (detail == null) name else "$name: ${detail.lineSequence().first()}"
    }

    // ---- Codex rollouts ----------------------------------------------------------------
    // Modern Codex JSONL has `session_meta` / `turn_context` envelopes and conversation items in
    // `event_msg.payload.item_completed` (`UserMessage`, `AgentMessage`, `CommandExecution`, ...).
    // Older builds wrote `response_item` messages, so both are accepted.
    private fun readCodexEvent(obj: JsonObject): List<Turn>? {
        val payload = obj["payload"] as? JsonObject ?: return null
        val at = timestamp(obj)
        val kind = payload.string("type") ?: return null
        val out = ArrayList<Turn>()
        when (kind) {
            "item_completed" -> {
                val item = payload["item"] as? JsonObject ?: return null
                when (item.string("type")) {
                    "UserMessage" -> codexText(item["content"])?.let {
                        out += Turn(Turn.Author.USER, Turn.Kind.MESSAGE, it, at)
                    }
                    "AgentMessage" -> codexText(item["content"])?.let {
                        out += Turn(Turn.Author.AGENT, Turn.Kind.REPLY, it, at)
                    }
                    "Reasoning" -> codexText(item["content"] ?: item["summary"])?.let {
                        out += Turn(Turn.Author.AGENT, Turn.Kind.THINKING, it, at, visible = false)
                    }
                    "CommandExecution" -> {
                        val command = when (val c = item["command"]) {
                            is JsonArray -> c.joinToString(" ") { (it as? JsonPrimitive)?.contentOrNull().orEmpty() }
                            is JsonPrimitive -> c.contentOrNull().orEmpty()
                            else -> ""
                        }.trim()
                        val output = (item["aggregated_output"] as? JsonPrimitive)?.contentOrNull().orEmpty().trim()
                        out += codexTool("bash", command, output, at)
                    }
                    "McpToolCall" -> {
                        val name = item.string("tool") ?: item.string("server") ?: "mcp"
                        val input = item["arguments"] ?: item["result"]
                        out += Turn(Turn.Author.AGENT, Turn.Kind.TOOL, summarise(name, input), at, tool = name)
                    }
                    "FileChange" -> {
                        val paths = (item["changes"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.string("path") }.orEmpty()
                        val detail = paths.joinToString(", ").ifBlank { "files changed" }
                        out += Turn(Turn.Author.AGENT, Turn.Kind.TOOL, "apply_patch: $detail", at, tool = "apply_patch")
                    }
                    "WebSearch" -> {
                        val q = item.string("query").orEmpty()
                        out += Turn(Turn.Author.AGENT, Turn.Kind.TOOL, "web_search: $q", at, tool = "web_search")
                    }
                    "ContextCompaction" -> Unit
                }
            }
            "user_message" -> payload.string("message")?.let { out += Turn(Turn.Author.USER, Turn.Kind.MESSAGE, it, at) }
            "agent_message" -> payload.string("message")?.let { out += Turn(Turn.Author.AGENT, Turn.Kind.REPLY, it, at) }
            "agent_reasoning" -> payload.string("text")?.let {
                out += Turn(Turn.Author.AGENT, Turn.Kind.THINKING, it, at, visible = false)
            }
            "exec_command_end" -> {
                val command = (payload["command"] as? JsonArray)?.joinToString(" ") { (it as? JsonPrimitive)?.contentOrNull().orEmpty() }
                    ?: payload.string("command").orEmpty()
                val output = (payload["stdout"] as? JsonPrimitive)?.contentOrNull().orEmpty() +
                    (payload["stderr"] as? JsonPrimitive)?.contentOrNull().orEmpty()
                out += codexTool("bash", command.trim(), output.trim(), at)
            }
        }
        return out.ifEmpty { null }
    }

    private fun readCodexResponseItem(obj: JsonObject): List<Turn>? {
        val payload = obj["payload"] as? JsonObject ?: return null
        val at = timestamp(obj)
        return when (payload.string("type")) {
            "message" -> {
                val role = payload.string("role") ?: return null
                val text = codexText(payload["content"]) ?: return null
                when (role) {
                    "user" -> listOf(Turn(Turn.Author.USER, Turn.Kind.MESSAGE, text, at))
                    "assistant" -> listOf(Turn(Turn.Author.AGENT, Turn.Kind.REPLY, text, at))
                    else -> null
                }
            }
            "function_call", "custom_tool_call" -> {
                val name = payload.string("name") ?: "tool"
                val args = payload.string("arguments")?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() }
                    ?: payload["input"]
                listOf(Turn(Turn.Author.AGENT, Turn.Kind.TOOL, summarise(name, args), at, tool = name))
            }
            "reasoning" -> codexText(payload["summary"] ?: payload["content"])?.let {
                listOf(Turn(Turn.Author.AGENT, Turn.Kind.THINKING, it, at, visible = false))
            }
            else -> null
        }
    }

    private fun codexText(content: Any?): String? {
        val text = when (content) {
            is JsonPrimitive -> content.contentOrNull()
            is JsonArray -> content.mapNotNull { block ->
                val b = block as? JsonObject ?: return@mapNotNull null
                when (b.string("type")) {
                    "text", "Text", "input_text", "output_text", "summary_text" -> b.string("text")
                    else -> null
                }
            }.joinToString("\n\n")
            else -> null
        }
        return text?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun codexTool(name: String, command: String, output: String, at: Long?): Turn {
        val text = buildString {
            append(name).append(": ").append(command.lineSequence().firstOrNull().orEmpty())
            if (output.isNotBlank()) append("\n").append(output.take(8000))
        }
        return Turn(Turn.Author.AGENT, Turn.Kind.TOOL, text, at, tool = name)
    }

    // ---- OpenCode (whole JSON document) ------------------------------------------------
    private fun parseOpenCode(root: JsonObject, messages: JsonArray): List<Turn> {
        val turns = ArrayList<Turn>()
        for (element in messages) {
            val m = element as? JsonObject ?: continue
            val at = (m["time"] as? JsonObject)?.get("created")?.let { primitiveLong(it) }
            when (m.string("type")) {
                "user" -> m.string("text")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    turns += Turn(Turn.Author.USER, Turn.Kind.MESSAGE, it, at)
                }
                "assistant" -> {
                    val parts = m["content"] as? JsonArray
                    if (parts == null) {
                        m.string("text")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                            turns += Turn(Turn.Author.AGENT, Turn.Kind.REPLY, it, at)
                        }
                        continue
                    }
                    val text = ArrayList<String>()
                    for (part in parts) {
                        val p = part as? JsonObject ?: continue
                        when (p.string("type")) {
                            "text" -> p.string("text")?.trim()?.takeIf { it.isNotEmpty() }?.let(text::add)
                            "tool" -> {
                                val name = p.string("name") ?: "tool"
                                val state = p["state"] as? JsonObject
                                val input = state?.get("input")
                                val output = (state?.get("content") as? JsonArray)?.mapNotNull {
                                    (it as? JsonObject)?.string("text")
                                }?.joinToString("\n")?.trim().orEmpty()
                                val summary = summarise(name, input)
                                turns += Turn(
                                    Turn.Author.AGENT, Turn.Kind.TOOL,
                                    if (output.isBlank()) summary else "$summary\n${output.take(8000)}",
                                    at, tool = name,
                                )
                            }
                        }
                    }
                    if (text.isNotEmpty()) {
                        turns += Turn(Turn.Author.AGENT, Turn.Kind.REPLY, text.joinToString("\n\n"), at)
                    }
                }
            }
        }
        return turns
    }

    private fun primitiveLong(element: JsonElement): Long? =
        (element as? JsonPrimitive)?.contentOrNull()?.toLongOrNull()

    private fun timestamp(obj: JsonObject): Long? {
        val raw = obj.string("timestamp") ?: return null
        return runCatching { java.time.Instant.parse(raw).toEpochMilli() }.getOrNull()
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull()?.takeIf { it.isNotBlank() }

    private fun JsonPrimitive.contentOrNull(): String? =
        if (this is JsonNull) null else content
}
