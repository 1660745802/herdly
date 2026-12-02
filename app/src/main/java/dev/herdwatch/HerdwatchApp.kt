package dev.herdwatch

import android.app.Application
import dev.herdwatch.data.HostStore
import dev.herdwatch.data.HerdRepository
import dev.herdwatch.data.PreferencesStore
import dev.herdwatch.i18n.Str
import dev.herdwatch.ui.TerminalController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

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
    val terminalSessions: TerminalController by lazy {
        TerminalController(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            onFingerprintTrusted = { hostId, fingerprint -> repository.updateFingerprint(hostId, fingerprint) },
            applicationContext = this,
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
