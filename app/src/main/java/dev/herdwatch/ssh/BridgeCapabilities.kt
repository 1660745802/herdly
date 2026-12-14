package dev.herdwatch.ssh

import dev.herdwatch.domain.AgentSpec
import dev.herdwatch.i18n.Str
import dev.herdwatch.R
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** How far the host or the CLI behind an integration is from being usable from this phone. */
enum class IntegrationState(val wire: String) {
    NOT_INSTALLED("not_installed"),
    CURRENT("current"),
    OUTDATED("outdated");

    companion object {
        /**
         * An unknown word is not "current". A bridge that grows a fourth state must not make the
         * app claim a CLI is installed and up to date, so anything unrecognised reads as
         * [OUTDATED] — the safe side of the two choices that involve acting on the host.
         */
        fun of(raw: String?): IntegrationState =
            entries.firstOrNull { it.wire == raw } ?: OUTDATED
    }
}

/**
 * One CLI the host can drive through herdr, as the host itself reports it.
 *
 * The app used to keep its own list of agent kinds (claude, codex, pi, opencode, gemini) in
 * `domain/AgentKinds.kt`. That list could only ever be wrong: the host knows which integrations
 * exist for the version it is running, and which ones are installed, and this is that answer.
 */
data class Integration(
    val target: String,
    val label: String,
    val command: String,
    val available: Boolean,
    val state: IntegrationState,
) {
    /** True when starting this CLI on the host can work right now. */
    val usable: Boolean get() = available && state != IntegrationState.NOT_INSTALLED
}

/**
 * One integration the host could not report on, kept so the caller can say why.
 *
 * `integration.list` is a whole-surface call: a host that fails it has told us nothing about any
 * single CLI, and inventing a list at that point is how the app ended up guessing in the first
 * place.
 */
sealed interface IntegrationsResult {
    data class Listed(val integrations: List<Integration>) : IntegrationsResult
    /**
     * The host did not give a usable list.
     *
     * @param settled the host answered — "nothing installed", or a reply we cannot read. False
     *   means the question itself failed to arrive (offline, bridge too old to know the method),
     *   which leaves whatever list we already had in place instead of replacing it with nothing.
     */
    data class Unavailable(val reason: String, val settled: Boolean = true) : IntegrationsResult

    companion object {
        /**
         * The domain's view of one row.
         *
         * Lives here rather than in `domain/` so the bridge's wire vocabulary (`target`, `state`)
         * stays out of the domain model: `domain/AgentSpec` is what the app decides with, this
         * file is what the protocol says.
         */
        fun Integration.toSpec(): AgentSpec = AgentSpec(
            target = target,
            label = label,
            command = command,
            available = available,
            state = state,
        )

        /**
         * Parses the `integration_list` reply arm.
         *
         * Entries are skipped rather than defaulted when a required field is missing: a row
         * without a `target` cannot be started, and a row whose `state` is absent would have to
         * be guessed — which is the thing this parser exists to stop. A reply with no parsable
         * rows is reported as [Unavailable] so the UI can say "the host did not answer" instead
         * of showing an empty, convincing list.
         */
        fun parse(result: JsonObject): IntegrationsResult {
            val rows = result["integrations"] as? JsonArray
                ?: return Unavailable(Str.get(R.string.ssh_integrations_malformed))
            val parsed = rows.mapNotNull { element ->
                val row = element as? JsonObject ?: return@mapNotNull null
                val target = row["target"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                Integration(
                    target = target,
                    label = row["label"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: target,
                    command = row["command"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    available = row["available"]?.let { (it as? JsonPrimitive)?.contentOrNull == "true" } ?: false,
                    state = IntegrationState.of(row["state"]?.jsonPrimitive?.contentOrNull),
                )
            }
            return if (parsed.isEmpty()) {
                Unavailable(Str.get(R.string.ssh_integrations_empty))
            } else {
                Listed(parsed)
            }
        }
    }
}

/**
 * What the connected bridge can do, decided by asking it — never by protocol version arithmetic.
 *
 * Every optional method here is a *probe*: the bridge is allowed to answer `unknown_method`, and
 * that answer is a capability fact, not an error. The app feature-detects per method because the
 * schema documents shapes without pinning the request methods that serve them (`manifest_status`
 * exists only as a reply arm), and because a phone can be talking to an older host.
 *
 * A probe must never be able to break a host: the constructor takes the already-known protocol
 * from `ping`, and each later probe is one round trip the repository triggers on demand.
 */
data class BridgeCapabilities(
    val protocol: Int? = null,
    val version: String? = null,
    /** `capabilities.live_handoff` from `ping`; true when the host advertises handoff support. */
    val liveHandoff: Boolean = false,
    /** `true` once `integration.list` answered with a list. */
    val integrationList: Boolean = false,
    /** `true` once `agent.wait` answered (or returned a typed error the bridge owns). */
    val agentWait: Boolean = false,
    /** `true` once a manifest-status method answered; [manifestMethod] names the one that did. */
    val manifestStatus: Boolean = false,
    val manifestMethod: String? = null,
    /** `true` once `agent.explain` answered. */
    val agentExplain: Boolean = false,
    /**
     * The names the bridge accepts for keys, learned from its rejections.
     *
     * Empty means "nothing has been learned yet" — not "the bridge takes no keys". Callers must
     * treat empty as [KeyNameSupport.UNKNOWN] and keep using raw bytes, which always work.
     */
    val acceptedKeys: Set<String> = emptySet(),
) {
    companion object {
        /**
         * Parses `ping`. `capabilities` is an optional object; its absence is an old bridge, not an
         * error, and the protocol number alone never turns a feature on.
         */
        fun fromPing(result: JsonObject): BridgeCapabilities {
            val version = result["version"]?.jsonPrimitive?.contentOrNull
            val protocol = result["protocol"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            val caps = (result["capabilities"] as? JsonObject)
            val live = caps?.get("live_handoff")?.jsonPrimitive?.contentOrNull == "true"
            return BridgeCapabilities(protocol = protocol, version = version, liveHandoff = live)
        }
    }
}

/**
 * Result of asking whether the bridge accepts a key name.
 *
 * Three states, because two cannot express the difference between "the bridge said no" (use raw
 * bytes, and stop asking) and "we have not asked yet" (use raw bytes, and it is fine to learn).
 */
enum class KeyNameSupport { ACCEPTED, REJECTED, UNKNOWN }

/** Keys the app may offer the bridge by name once it has been told they are accepted. */
internal object BridgeKeyNames {
    /** The vocabulary the desktop UI itself sends; matching it keeps one meaning per name. */
    val candidates: Set<String> = setOf(
        "enter", "return", "tab", "backtab", "shift-tab", "escape", "esc", "space",
        "backspace", "delete", "insert", "home", "end",
        "pageup", "pagedown", "up", "down", "left", "right",
        "ctrl-a", "ctrl-b", "ctrl-c", "ctrl-d", "ctrl-e", "ctrl-f", "ctrl-g", "ctrl-h",
        "ctrl-i", "ctrl-j", "ctrl-k", "ctrl-l", "ctrl-m", "ctrl-n", "ctrl-o", "ctrl-p",
        "ctrl-q", "ctrl-r", "ctrl-s", "ctrl-t", "ctrl-u", "ctrl-v", "ctrl-w", "ctrl-x",
        "ctrl-y", "ctrl-z", "ctrl-space", "ctrl-backslash",
    )
}
