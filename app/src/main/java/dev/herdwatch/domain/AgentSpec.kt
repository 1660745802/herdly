package dev.herdwatch.domain

import dev.herdwatch.ssh.IntegrationState

/**
 * A terminal session this host can start, as the host itself describes it.
 *
 * The app used to carry its own list of CLIs and its own resume flags, which meant a host running
 * an agent the list had never heard of could not be started from the phone at all, and a version of
 * one the list did know was still guessed at. This record is what `integration.list` reports, so
 * the answer comes from the machine that will run the command.
 *
 * @param target the bridge's identifier (`pi`, `claude`, `kiro`, …) — what `agent.start` takes.
 * @param label how the host names it; falls back to [target] so a row is never nameless.
 * @param command the executable the host would run, shown so the reader can tell two similarly
 *   named agents apart before starting one.
 * @param available whether the host can currently launch it (an installed but broken CLI is not).
 * @param state installed / current / outdated; anything unrecognised reads as [IntegrationState.OUTDATED]
 *   so a newer bridge can never make the app claim a CLI is present.
 */
data class AgentSpec(
    val target: String,
    val label: String,
    val command: String = "",
    val available: Boolean = true,
    val state: IntegrationState = IntegrationState.CURRENT,
) {
    /** Startable now. Outdated is still startable: it exists, it is just not the newest build. */
    val usable: Boolean get() = available && state != IntegrationState.NOT_INSTALLED

    /** Needs attention before it will work — surfaced as a hint, never as a silent failure. */
    val needsInstall: Boolean get() = state == IntegrationState.NOT_INSTALLED

    /** There is a newer build; starting still works, so this is a notice, not a blocker. */
    val outdated: Boolean get() = state == IntegrationState.OUTDATED

    /**
     * The arguments that continue this agent's most recent session, or empty when we do not know.
     *
     * Anything not listed returns empty on purpose: a wrong resume flag can make a CLI fail to
     * start at all, and "starts a fresh session" is a recoverable surprise while "does not start"
     * is not. This table is the only place a per-CLI flag is written down, so adding an agent means
     * adding a row here or accepting the fresh-session default.
     */
    fun resumeArgs(): List<String> = RESUME_FLAGS[target.lowercase()].orEmpty()

    /**
     * Names this target answers to. The bridge's identifiers are not always what a pane reports:
     * a pane shows `kiro-cli`, the integration is registered as `kiro`, and Pi panes are frequently
     * titled `π`. Matching is by prefix, so `claude-code` still finds `claude`.
     */
    fun matches(kind: String): Boolean {
        val normalised = kind.trim().lowercase()
        if (normalised.isEmpty()) return false
        val names = ALIASES[target.lowercase()] ?: setOf(target.lowercase())
        return names.any { normalised == it || normalised.startsWith(it) }
    }

    companion object {
        /** The resume flag of each CLI we know, keyed by integration target. */
        private val RESUME_FLAGS: Map<String, List<String>> = mapOf(
            "claude" to listOf("--continue"),
            "codex" to listOf("resume", "--last"),
            "pi" to listOf("--continue"),
            "opencode" to listOf("--continue"),
            "gemini" to listOf("--resume", "latest"),
        )

        /** Extra names a pane may show for a target: the glyph form and the binary name. */
        private val ALIASES: Map<String, Set<String>> = mapOf(
            "pi" to setOf("pi", "π"),
            "kiro" to setOf("kiro", "kiro-cli", "kiro_cli"),
            "qodercli" to setOf("qodercli", "qoder"),
            "antigravity_cli" to setOf("antigravity_cli", "antigravity", "antigravity-cli"),
            "copilot" to setOf("copilot", "gh-copilot"),
        )

        /**
         * The known-target list used when the host will not report one.
         *
         * Deliberately the bridge's own enumeration rather than a subset: a host that cannot
         * answer `integration.list` is most likely an older bridge, and an older bridge still
         * starts the CLIs it was built with. Offering these is a fallback, and the sheet says
         * they are unverified instead of presenting them as facts from the host.
         */
        val KNOWN_TARGETS: List<String> = listOf(
            "claude", "codex", "pi", "opencode", "gemini", "kimi", "cursor", "qwen",
            "copilot", "devin", "droid", "kilo", "omp", "hermes", "grok",
            "qodercli", "mastracode", "antigravity_cli", "kiro",
        )

        /**
         * Every spec the host might run, in a stable order.
         *
         * Installed ones first because that is what the reader is choosing between; unavailable
         * ones stay in the list rather than disappearing, because "it is not installed here" is the
         * answer to "why is my agent missing", and a vanished row answers nothing.
         */
        fun ordered(specs: List<AgentSpec>): List<AgentSpec> = specs
            .distinctBy { it.target }
            .sortedWith(compareBy<AgentSpec> { !it.usable }.thenBy { it.label.lowercase() })

        /** The spec a pane's reported kind belongs to, if any. */
        fun of(kind: String, specs: List<AgentSpec>): AgentSpec? = specs.firstOrNull { it.matches(kind) }

        /** The fallback list: known targets, unverified, all assumed startable. */
        fun fallback(): List<AgentSpec> = KNOWN_TARGETS.map { AgentSpec(target = it, label = it) }
    }
}
