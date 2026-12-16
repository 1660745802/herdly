package dev.herdwatch.ssh

import dev.herdwatch.R
import dev.herdwatch.i18n.Str

import dev.herdwatch.model.Agent
import dev.herdwatch.model.HerdPane
import dev.herdwatch.model.HerdStructure
import dev.herdwatch.model.HerdTab
import dev.herdwatch.model.HerdWorkspace
import dev.herdwatch.model.PaneText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

class HerdrRpcException(val code: String?, message: String) : Exception(message)

data class Snapshot(
    val version: String?,
    val protocol: Int?,
    val agents: List<Agent>,
    val structure: HerdStructure,
)

object BridgeCodec {
    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    fun errorOf(line: String): String? = runCatching {
        val root = json.parseToJsonElement(line).jsonObject
        val err = root["error"]?.jsonObject ?: return null
        val code = err["code"]?.jsonPrimitive?.contentOrNull
        val msg = err["message"]?.jsonPrimitive?.contentOrNull ?: Str.get(R.string.codec_unknown_error)
        if (code.isNullOrBlank()) msg else "$msg ($code)"
    }.getOrNull()

    /** Returns the `result` object, or throws a readable exception. */
    fun resultOf(line: String, expectedId: String? = null): JsonObject {
        val root = json.parseToJsonElement(line).jsonObject
        val id = root["id"]?.jsonPrimitive?.contentOrNull
        if (expectedId != null && id != null && id != expectedId) {
            throw HerdrRpcException(null, Str.get(R.string.codec_id_mismatch, expectedId, id))
        }
        root["error"]?.jsonObject?.let { err ->
            val code = err["code"]?.jsonPrimitive?.contentOrNull
            val msg = err["message"]?.jsonPrimitive?.contentOrNull ?: Str.get(R.string.codec_unknown_error)
            throw HerdrRpcException(code, msg)
        }
        return root["result"]?.jsonObject
            ?: throw HerdrRpcException(null, Str.get(R.string.codec_no_result))
    }

    fun parsePing(result: JsonObject): Pair<String?, Int?> {
        val version = result["version"]?.jsonPrimitive?.contentOrNull
        val protocol = result["protocol"]?.jsonPrimitive?.intOrNull
        return version to protocol
    }

    fun parseSnapshot(result: JsonObject, hostId: String, hostLabel: String): Snapshot {
        // The bridge wraps the payload: {"type":"session_snapshot","snapshot":{...}}.
        // Accept a flat payload too so older/newer shapes don't silently yield zero agents.
        val body = result["snapshot"]?.jsonObject ?: result
        val workspaceNames = body["workspaces"]?.jsonArray
            ?.mapNotNull { it as? JsonObject }
            ?.mapNotNull { w ->
                val id = w["workspace_id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                id to (w["label"]?.jsonPrimitive?.contentOrNull ?: id)
            }?.toMap().orEmpty()
        val tabNames = body["tabs"]?.jsonArray
            ?.mapNotNull { it as? JsonObject }
            ?.mapNotNull { t ->
                val id = t["tab_id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                id to (t["label"]?.jsonPrimitive?.contentOrNull ?: t["number"]?.jsonPrimitive?.contentOrNull ?: id)
            }?.toMap().orEmpty()

        val agents = body["agents"]?.jsonArray?.mapNotNull { el ->
            val a = el as? JsonObject ?: return@mapNotNull null
            val paneId = a.string("pane_id") ?: a.string("terminal_id") ?: return@mapNotNull null
            val statusRaw = a.string("agent_status") ?: "unknown"
            val cwd = a.string("cwd") ?: a.string("foreground_cwd")
            val wsId = a.string("workspace_id")
            val kind = a.string("display_agent") ?: a.string("agent") ?: "unknown"
            // Prefer a human label (user name or terminal title) over the agent kind,
            // otherwise every pi/claude row reads just "pi"/"claude".
            //
            // A title is only worth trusting if the CLI actually set one. Some CLIs (kiro-cli
            // among them) never do: `terminal_title` stays at whatever the shell prompt left
            // there, so the row ends up named `user@host: ~/dir` — the login banner of a
            // machine, presented as the name of an agent. A title that is clearly a shell prompt
            // is therefore discarded and the kind is used instead, which at least says "kiro"; a
            // real title like `π - build` survives untouched.
            val title = a.string("terminal_title_stripped")
                ?: a.string("terminal_title")
            val usableTitle = title?.takeUnless { looksLikeShellPrompt(it) }
            val name = a.string("name")
                ?: usableTitle
                ?: a.string("display_agent")
                ?: a.string("agent")
                ?: paneId
            Agent(
                hostId = hostId,
                hostLabel = hostLabel,
                paneId = paneId,
                name = name,
                kind = kind,
                status = dev.herdwatch.model.AgentStatus.from(statusRaw),
                cwd = cwd,
                workspaceLabel = wsId?.let { workspaceNames[it] ?: it },
                tabLabel = a.string("tab_id")?.let { tabNames[it] },
                stateChangeSeq = a.long("state_change_seq") ?: 0L,
                completionSeq = a.long("completion_seq") ?: 0L,
                focused = a.bool("focused") ?: false,
                stateLabels = stringMap(a["state_labels"]),
                tokens = stringMap(a["tokens"]),
                rawStatus = statusRaw,
            )
        }.orEmpty().distinctBy { it.paneId }

        return Snapshot(
            version = body.string("version"),
            protocol = body["protocol"]?.jsonPrimitive?.intOrNull,
            agents = agents,
            structure = parseStructure(body),
        )
    }

    private fun stringMap(el: kotlinx.serialization.json.JsonElement?): Map<String, String> =
        (el as? JsonObject)?.mapValues { it.value.jsonPrimitive.contentOrNull ?: "" }.orEmpty()

    private fun parseStructure(body: JsonObject): HerdStructure {
        val workspaces = body["workspaces"]?.jsonArray?.mapNotNull { el ->
            val w = el as? JsonObject ?: return@mapNotNull null
            val id = w.string("workspace_id") ?: return@mapNotNull null
            HerdWorkspace(
                id = id,
                label = w.string("label") ?: id,
                number = w.long("number")?.toInt() ?: 0,
                focused = w.bool("focused") ?: false,
                tabCount = w.long("tab_count")?.toInt() ?: 0,
                paneCount = w.long("pane_count")?.toInt() ?: 0,
                repoName = (w["worktree"] as? JsonObject)?.string("repo_name"),
                worktreePath = (w["worktree"] as? JsonObject)?.string("checkout_path"),
                linkedWorktree = (w["worktree"] as? JsonObject)?.bool("is_linked_worktree") ?: false,
            )
        }.orEmpty()

        val tabs = body["tabs"]?.jsonArray?.mapNotNull { el ->
            val t = el as? JsonObject ?: return@mapNotNull null
            val id = t.string("tab_id") ?: return@mapNotNull null
            HerdTab(
                id = id,
                workspaceId = t.string("workspace_id") ?: return@mapNotNull null,
                label = t.string("label") ?: id,
                number = t.long("number")?.toInt() ?: 0,
                focused = t.bool("focused") ?: false,
                paneCount = t.long("pane_count")?.toInt() ?: 0,
                status = dev.herdwatch.model.AgentStatus.from(t.string("agent_status")),
            )
        }.orEmpty()

        val panes = body["panes"]?.jsonArray?.mapNotNull { el ->
            val p = el as? JsonObject ?: return@mapNotNull null
            val id = p.string("pane_id") ?: return@mapNotNull null
            val session = p["agent_session"] as? JsonObject
            val paneTitle = p.string("terminal_title_stripped")
                ?: p.string("terminal_title")
            HerdPane(
                id = id,
                terminalId = p.string("terminal_id") ?: id,
                workspaceId = p.string("workspace_id") ?: return@mapNotNull null,
                tabId = p.string("tab_id") ?: return@mapNotNull null,
                // Same rule as an agent row: a shell's own prompt is a working directory, not a
                // name. Falling through to the cwd below names two panes in the same directory
                // identically anyway, so the caller can decide how to tell them apart.
                title = p.string("label")
                    ?: p.string("title")
                    ?: p.string("display_agent")
                    ?: paneTitle?.takeUnless { looksLikeShellPrompt(it) }
                    ?: id,
                agentKind = p.string("display_agent") ?: p.string("agent"),
                status = dev.herdwatch.model.AgentStatus.from(p.string("agent_status")),
                revision = p.long("revision") ?: 0L,
                cwd = p.string("foreground_cwd") ?: p.string("cwd"),
                restoreError = p.string("restore_error"),
                sessionKind = session?.string("kind"),
                sessionValue = session?.string("value"),
            )
        }.orEmpty()

        return HerdStructure(workspaces, tabs, panes)
    }

    fun parsePaneRead(result: JsonObject): PaneText {
        val read = result["read"]?.jsonObject
            ?: throw HerdrRpcException(null, Str.get(R.string.codec_no_read))
        val text = read.string("text").orEmpty()
        return PaneText(
            text = text,
            revision = read.long("revision"),
            truncated = read.bool("truncated") ?: false,
        )
    }

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull

    /**
     * Whether a terminal title is really a shell prompt rather than an agent's own name.
     *
     * Observed live: some CLIs never set a title, so `session.snapshot` reports the shell's
     * `user@host: ~/path` banner (or a bare `user@host`). Showing that as an agent name told the
     * reader the name of the computer instead of the name of the agent.
     *
     * The test is deliberately narrow: only the two shapes a login prompt takes. A real agent
     * title such as `π - hyper` or `Claude Code` must never be rewritten on a guess.
     */
    private fun looksLikeShellPrompt(title: String): Boolean {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return true
        // `user@host` with no spaces is the barest prompt form.
        if ("@" in trimmed && ' ' !in trimmed) return true
        // `user@host: /path` or `user@host: ~/path` — what the real kiro pane reported.
        val head = trimmed.substringBefore(':')
        return '@' in head && ' ' !in head && trimmed.contains(':')
    }

    private fun JsonObject.long(key: String): Long? =
        this[key]?.jsonPrimitive?.longOrNull
    private fun JsonObject.bool(key: String): Boolean? =
        this[key]?.jsonPrimitive?.booleanOrNull
}
