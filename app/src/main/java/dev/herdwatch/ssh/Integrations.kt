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
