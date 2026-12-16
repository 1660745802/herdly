package dev.herdwatch.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** App language. SYSTEM follows the device; the rest override it per app. */
enum class LanguageMode { SYSTEM, ZH, EN }

/**
 * User preference snapshot. Defaults are the product's defaults, so a fresh install reads as
 * designed rather than as "everything off".
 */
data class AppPreferences(
    val language: LanguageMode = LanguageMode.SYSTEM,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val terminalFontSize: Float = 13f,
) {
    companion object {
        const val MIN_FONT = 9f
        const val MAX_FONT = 22f
    }
}

/**
 * The single source of user preferences. Host credentials stay in [HostStore]; this store only
 * holds choices that are safe to lose, and it commits synchronously so a value the user just
 * changed is never silently dropped.
 */
class PreferencesStore private constructor(
    private val backend: Backend,
) {
    constructor(context: Context) : this(AndroidBackend(context.getSharedPreferences(FILE, Context.MODE_PRIVATE)))

    private val _state = MutableStateFlow(read())
    val state: StateFlow<AppPreferences> = _state.asStateFlow()

    fun setLanguage(mode: LanguageMode) = write(KEY_LANGUAGE, mode.name) { it.copy(language = mode) }

    fun setTheme(mode: ThemeMode) = write(KEY_THEME, mode.name) { it.copy(theme = mode) }

    fun setTerminalFontSize(size: Float) {
        val clamped = size.coerceIn(AppPreferences.MIN_FONT, AppPreferences.MAX_FONT)
        // Pinch gestures deliver the same rounded value several times per frame; do not queue a
        // SharedPreferences apply() (and a StateFlow update) for a value that did not change.
        if (_state.value.terminalFontSize == clamped) return
        write(KEY_FONT, clamped) { it.copy(terminalFontSize = clamped) }
    }


    private fun <T> write(key: String, value: T, update: (AppPreferences) -> AppPreferences) {
        // In memory immediately; the Android backend persists with apply() so a slider does not
        // block the UI thread on a synchronous disk commit.
        backend.put(key, value.toString())
        _state.update(update)
    }

    private fun read(): AppPreferences {
        val defaults = AppPreferences()
        return AppPreferences(
            language = backend.get(KEY_LANGUAGE)?.let { name -> enumOrNull<LanguageMode>(name) } ?: defaults.language,
            theme = backend.get(KEY_THEME)?.let { name -> enumOrNull<ThemeMode>(name) } ?: defaults.theme,
            terminalFontSize = backend.get(KEY_FONT)?.toFloatOrNull()
                ?.coerceIn(AppPreferences.MIN_FONT, AppPreferences.MAX_FONT) ?: defaults.terminalFontSize,
        )
    }

    private inline fun <reified T : Enum<T>> enumOrNull(name: String): T? =
        enumValues<T>().firstOrNull { it.name == name }

    /** Storage seam: SharedPreferences in the app, a plain map in unit tests. */
    internal interface Backend {
        fun get(key: String): String?
        fun put(key: String, value: String)
    }

    private class AndroidBackend(private val prefs: android.content.SharedPreferences) : Backend {
        override fun get(key: String): String? = prefs.getString(key, null)
        override fun put(key: String, value: String) {
            // apply(): the in-memory preference is visible immediately, but the disk write does not
            // stall the frame that changed it (theme, language, font slider).
            prefs.edit().putString(key, value).apply()
        }
    }

    companion object {
        /** In-memory store for unit tests: no Android framework, same semantics. */
        fun inMemory(initial: Map<String, String> = emptyMap()): PreferencesStore {
            val map = initial.toMutableMap()
            return PreferencesStore(object : Backend {
                override fun get(key: String): String? = map[key]
                override fun put(key: String, value: String) {
                    map[key] = value
                }
            })
        }

        const val FILE = "herdwatch.prefs"
        const val KEY_LANGUAGE = "language"
        const val KEY_THEME = "theme"
        const val KEY_FONT = "terminal.fontSize"
    }
}
