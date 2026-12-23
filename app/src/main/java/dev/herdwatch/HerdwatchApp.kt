package dev.herdwatch

import android.app.Application
import dev.herdwatch.data.HostStore
import dev.herdwatch.data.HerdRepository
import dev.herdwatch.data.PaneHistoryCache
import dev.herdwatch.data.PreferencesStore
import dev.herdwatch.i18n.Str
import dev.herdwatch.ui.TerminalSessions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class HerdwatchApp : Application() {
    lateinit var repository: HerdRepository
        private set
    lateinit var hostStore: HostStore
        private set
    lateinit var preferencesStore: PreferencesStore
        private set

    /**
     * SSH sessions live here, not in an Activity or a ViewModel.
     *
     * Backgrounding the app, rotating the phone or having the Activity recreated must not drop a
     * socket: those all destroy the ViewModel, and one of them (a low-memory trim) is exactly the
     * kind of thing that happens while the user is in another app. The process is held by
     * [ConnectionService]; this scope outlives every window.
     */
    private val terminalScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Local copy of agent/terminal history shared by all pages and sessions, encrypted at rest. */
    internal val paneHistoryCache: PaneHistoryCache by lazy {
        // Purge any legacy plaintext history left in filesDir by older versions.
        val legacyDir = File(filesDir, "pane-history")
        if (legacyDir.exists()) {
            terminalScope.launch(Dispatchers.IO) { runCatching { legacyDir.deleteRecursively() } }
        }
        PaneHistoryCache(
            dir = File(cacheDir, "pane-history"),
            scope = terminalScope,
            encrypt = dev.herdwatch.data.SecretBox::encrypt,
            decrypt = dev.herdwatch.data.SecretBox::decrypt,
        )
    }

    val terminalSessions: TerminalSessions by lazy {
        TerminalSessions(
            scope = terminalScope,
            onFingerprintTrusted = { hostId, fingerprint ->
                // TerminalController invokes this on Dispatchers.IO and relies on failures
                // propagating so it never reconnects without a durable pin.
                repository.updateFingerprint(hostId, fingerprint)
            },
            applicationContext = this,
            historyCache = paneHistoryCache,
        )
    }

    /** Shown in Settings and compared against the latest GitHub release tag. */
    val appVersion: String by lazy {
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
            ?.substringBefore('-')
            ?: "0.0.0"
    }

    override fun onCreate() {
        super.onCreate()
        hostStore = HostStore(this)
        preferencesStore = PreferencesStore(this)
        Str.install(this)
        repository = HerdRepository(hostStore)
    }
}
