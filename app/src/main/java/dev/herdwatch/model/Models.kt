package dev.herdwatch.model

import dev.herdwatch.R

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
enum class AuthType { PASSWORD, KEY }

@Serializable
data class HostConfig(
    val id: String,
    val label: String,
    val host: String,
    val port: Int = 22,
    val user: String,
    val authType: AuthType = AuthType.PASSWORD,
    val secret: String = "",
    val passphrase: String = "",
    val session: String = "",
    val herdrCommand: String = "herdr",
    val fingerprint: String? = null,
    /**
     * A second address for the same machine, typically the public one that sits next to a LAN one.
     *
     * The two share credentials, pin and everything else: it is one host that can be reached two
     * ways. The primary address is tried first, the fallback only when the primary cannot be
     * reached at the transport level — so a phone at home never spends mobile data on the public
     * route, and the same config still works outside.
     */
    val fallbackHost: String = "",
    /** `0` means "same port as the primary address". */
    val fallbackPort: Int = 0,
    /**
     * The address that last carried a live session, as `HostEndpoint.toString()` renders it.
     *
     * A route hint, not configuration: it only reorders [endpoints] so the address that worked
     * last time is dialled first. Without it, a phone on mobile data spends the whole connect
     * timeout on a LAN address that cannot answer before it ever tries the public one.
     */
    val lastGoodEndpoint: String = "",
) {
    /** Addresses to try, in order: the one that worked last time, then its siblings. */
    val endpoints: List<HostEndpoint>
        get() {
            val all = listOfNotNull(
                HostEndpoint(host, port),
                fallbackHost.trim().takeIf { it.isNotBlank() }
                    ?.let { HostEndpoint(it, if (fallbackPort in 1..65535) fallbackPort else port) },
            // Typing the same address twice must not dial it twice on failure: the second attempt
            // fails for the same reason and only doubles the wait before the user sees an error.
            ).distinct()
            if (all.size < 2) return all
            val preferred = all.firstOrNull { it.toString() == lastGoodEndpoint } ?: return all
            return listOf(preferred) + all.filterNot { it == preferred }
        }

    val hasFallback: Boolean get() = fallbackHost.isNotBlank()
}

/** One `host:port` a [HostConfig] can be reached on. */
data class HostEndpoint(val host: String, val port: Int) {
    override fun toString(): String = if (port == 22) host else "$host:$port"
}

@Serializable
enum class AgentStatus {
    WAITING,   // blocked — a human is required
    WORKING,   // working
    REVIEW,    // done, not yet reviewed
    IDLE,      // idle
    UNKNOWN;   // present but unclassifiable — never bury it

    /** Localized label id; UI resolves it with stringResource, no Context needed here. */
    val labelRes: Int
        get() = when (this) {
            WAITING -> R.string.status_waiting
            WORKING -> R.string.status_working
            REVIEW -> R.string.status_review
            IDLE -> R.string.status_idle
            UNKNOWN -> R.string.status_unknown
        }

    companion object {
        fun from(raw: String?): AgentStatus = when (raw?.lowercase()) {
            "blocked" -> WAITING
            "working" -> WORKING
            "done" -> REVIEW
            "idle" -> IDLE
            else -> UNKNOWN
        }
    }
}

@Serializable
data class Agent(
    val hostId: String,
    val hostLabel: String,
    val paneId: String,
    val name: String,
    val kind: String,
    val status: AgentStatus,
    val cwd: String?,
    val workspaceLabel: String?,
    val tabLabel: String? = null,
    val stateChangeSeq: Long,
    val completionSeq: Long,
    val focused: Boolean,
    val rawStatus: String,
    val stateLabels: Map<String, String> = emptyMap(),
    val tokens: Map<String, String> = emptyMap(),
    val sinceMillis: Long = System.currentTimeMillis(),
    /**
     * First line of the question this agent is currently asking, read from a small pane tail
     * during the foreground poll so the inbox can say WHAT waits, not just THAT it waits.
     * Triage only: never approval evidence — the detail page still does its own wide read and
     * policy checks. In-memory only; a remembered question must not outlive the read that saw it.
     */
    @Transient
    val previewQuestion: String? = null,
) {
    val key: String get() = "$hostId:$paneId"
    val repo: String
        get() = cwd?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "—"

    /**
     * A pane is the unit of the detail page, but only some panes have an agent in them. A shell,
     * vim or tmux pane has no conversation to read, so it renders terminal-only instead of
     * pretending to be an empty chat.
     */
    val hasAgent: Boolean get() = kind.isNotBlank()
}

data class HerdWorkspace(
    val id: String,
    val label: String,
    val number: Int,
    val focused: Boolean,
    val tabCount: Int,
    val paneCount: Int,
    val repoName: String? = null,
    val worktreePath: String? = null,
    val linkedWorktree: Boolean = false,
)

data class HerdTab(
    val id: String,
    val workspaceId: String,
    val label: String,
    val number: Int,
    val focused: Boolean,
    val paneCount: Int,
    val status: AgentStatus,
)

data class HerdPane(
    val id: String,
    val terminalId: String,
    val workspaceId: String,
    val tabId: String,
    val title: String,
    val agentKind: String?,
    val status: AgentStatus,
    val revision: Long,
    val cwd: String?,
    val restoreError: String?,
    val sessionKind: String?,
    val sessionValue: String?,
)

data class HerdStructure(
    val workspaces: List<HerdWorkspace> = emptyList(),
    val tabs: List<HerdTab> = emptyList(),
    val panes: List<HerdPane> = emptyList(),
) {
    fun panesOf(tabId: String) = panes.filter { it.tabId == tabId }
    fun tabsOf(workspaceId: String) = tabs.filter { it.workspaceId == workspaceId }
}

/**
 * Builds the detail target for a pane that has no agent. Same page, same reading, same input — it
 * simply has no chat side, which is a property of the pane, not a degraded state.
 */
fun paneDetailAgent(host: HostRuntime, pane: HerdPane): Agent {
    val tab = host.structure.tabs.firstOrNull { it.id == pane.tabId }
    val workspace = host.structure.workspaces.firstOrNull { it.id == pane.workspaceId }
    return Agent(
        hostId = host.host.id,
        hostLabel = host.host.label,
        paneId = pane.id,
        // The terminal title of a shell is the whole "user@host" string; the directory it sits in
        // is the name a person actually recognises.
        name = pane.cwd?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: pane.title.ifBlank { pane.id },
        kind = pane.agentKind.orEmpty(),
        status = pane.status,
        cwd = pane.cwd,
        workspaceLabel = workspace?.label,
        tabLabel = tab?.label,
        stateChangeSeq = 0,
        completionSeq = 0,
        focused = false,
        rawStatus = pane.sessionKind.orEmpty(),
    )
}

data class PaneText(
    val text: String,
    val revision: Long?,
    val truncated: Boolean,
)

data class PaneScroll(
    val offsetFromBottom: Int,
    val maxOffsetFromBottom: Int,
    val viewportRows: Int,
)

data class ScrollbackRead(
    val olderRows: List<String>,
    val reachedTop: Boolean,
)

data class Ask(
    val question: String,
    val options: List<AskOption>,
    val allow: AskOption?,
    val deny: AskOption?,
    val risk: String?,
    val confidence: AskConfidence,
    val source: String,
    /**
     * The lines the question was actually read from: the option block, the few lines above it that
     * carry the command, and the cancel hint below. A TUI repaints clocks and token counters all
     * day; comparing whole screens turned every repaint into a refusal. This is the part that has
     * to be identical for an approval to still mean what the user read.
     */
    val region: String = "",
)

data class AskOption(
    val label: String,
    val keys: List<String>,
    val kind: AskKind,
)

enum class AskKind { ALLOW, DENY, OTHER }

enum class AskConfidence { HIGH, MEDIUM, NONE }

sealed interface ConnState {
    data object Idle : ConnState
    data object Connecting : ConnState
    data object Connected : ConnState
    /**
     * [message] is the human sentence; [technical] keeps the transport's own words for the Details
     * panel. Collapsing them into one string made the card print a multi-line dump with the
     * fingerprint cut in half, while the diagnostic panel lost the raw cause.
     */
    /**
     * [kind] exists so the UI never has to compare translated copy to decide what a failure means.
     * A machine that accepts SSH but has no Herdr bridge is not a broken connection — its terminal
     * works fine — and only a typed cause lets the card say that.
     */
    data class Failed(
        val message: String,
        val technical: String? = null,
        val kind: FailureKind = FailureKind.OTHER,
    ) : ConnState
}

enum class FailureKind { BRIDGE, AUTH, KEY, NETWORK, OTHER }

data class HostRuntime(
    val host: HostConfig,
    val conn: ConnState = ConnState.Idle,
    val agentCount: Int = 0,
    val waitingCount: Int = 0,
    val lastSyncAt: Long? = null,
    val fingerprint: String? = null,
    val structure: HerdStructure = HerdStructure(),
    /**
     * Set when the host presented a different key than the saved pin. The user must decide whether
     * to trust the new key; without this the card only said "connection failed" and the only way
     * forward was the nuclear "reset every fingerprint" switch in Settings.
     */
    val keyMismatch: KeyMismatch? = null,
    /**
     * Set on the very first connection: the host presented a key we have never seen. Nothing is
     * sent to it until the user compares this fingerprint with the one their administrator reads
     * out, so this is a decision, not a notification.
     */
    val pendingKey: PendingHostKey? = null,
    /** The address the live connection is actually using, when it differs from the primary one. */
    val activeAddress: String? = null,
) {
    /** True when SSH reached the machine but `herdr` bridge is absent — degraded to pure SSH mode. */
    val isPureSsh: Boolean
        get() = (conn as? ConnState.Failed)?.kind == FailureKind.BRIDGE
}

/** A host key awaiting the user's confirmation, with the algorithm name OpenSSH would print. */
data class PendingHostKey(val fingerprint: String, val keyType: String? = null)

/** Both sides of a host-key change, so the decision can be made by comparing them. */
data class KeyMismatch(val expected: String, val actual: String)

sealed interface Screen {
    data object Inbox : Screen
    data object Hosts : Screen
    data object Settings : Screen
    data class Detail(val agentKey: String) : Screen
    data class Structure(val hostId: String) : Screen
    data class Terminal(val hostId: String) : Screen
}
