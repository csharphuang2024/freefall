package io.github.colonelpanic8.freefall.data

import android.content.Context
import androidx.core.content.edit
import io.github.colonelpanic8.freefall.auth.SecretStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

enum class OverlayRestMode {
    BEAD,
    PILL,
}

enum class AiProvider {
    CHATGPT,
    DEEPSEEK,
    LOCAL_GGUF,
}

data class SettingsSnapshot(
    val liveMic: Boolean = true,
    val effort: String = "low",
    val backends: List<String> = listOf("shizuku", "portal"),
    val portalPort: Int = 8080,
    val hasPortalToken: Boolean = false,
    val floatingPill: Boolean = true,
    val restMode: OverlayRestMode = OverlayRestMode.BEAD,
    val tapFeedback: Boolean = true,
    val showInk: Boolean = true,
    val clearOnStop: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val provider: AiProvider = AiProvider.DEEPSEEK,
    val hasDeepSeekKey: Boolean = false,
    val deepSeekBaseUrl: String = "https://api.deepseek.com",
    val deepSeekModel: String = "deepseek-chat",
    val deepSeekVision: Boolean = false,
    val localModelName: String = "",
    val localModelPath: String = "",
    val localContextSize: Int = 4096,
    val localThreads: Int = 4,
    val localMaxTokens: Int = 768,
    val aiMaxSteps: Int = 20,
)

class FreefallSettings(
    context: Context,
    private val secrets: SecretStore = SecretStore(context),
) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(load())
    val state: StateFlow<SettingsSnapshot> = mutable.asStateFlow()

    val current: SettingsSnapshot get() = mutable.value

    fun setLiveMic(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_LIVE_MIC, enabled) }
        mutable.value = mutable.value.copy(liveMic = enabled)
    }

    fun setEffort(effort: String) {
        if (effort !in EFFORTS) return
        prefs.edit { putString(KEY_EFFORT, effort) }
        mutable.value = mutable.value.copy(effort = effort)
    }

    fun setBackends(backends: List<String>) {
        val clean = backends.filter { it == "shizuku" || it == "portal" }.distinct().ifEmpty { listOf("shizuku", "portal") }
        prefs.edit { putString(KEY_BACKENDS, clean.joinToString(",")) }
        mutable.value = mutable.value.copy(backends = clean)
    }

    fun setPortalPort(port: Int) {
        if (port !in 1..65535) return
        prefs.edit { putInt(KEY_PORTAL_PORT, port) }
        mutable.value = mutable.value.copy(portalPort = port)
    }

    fun portalToken(): String? = secrets.read(SECRET_PORTAL_TOKEN)?.takeIf { it.isNotBlank() }

    fun setPortalToken(token: String) {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) {
            secrets.clear(SECRET_PORTAL_TOKEN)
        } else {
            secrets.write(SECRET_PORTAL_TOKEN, trimmed)
        }
        mutable.value = mutable.value.copy(hasPortalToken = trimmed.isNotEmpty())
    }

    fun setFloatingPill(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_FLOATING_PILL, enabled) }
        mutable.value = mutable.value.copy(floatingPill = enabled)
    }

    fun setRestMode(mode: OverlayRestMode) {
        prefs.edit { putString(KEY_REST_MODE, mode.name) }
        mutable.value = mutable.value.copy(restMode = mode)
    }

    fun setTapFeedback(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_TAP_FEEDBACK, enabled) }
        mutable.value = mutable.value.copy(tapFeedback = enabled)
    }

    fun setShowInk(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_SHOW_INK, enabled) }
        mutable.value = mutable.value.copy(showInk = enabled)
    }

    fun setClearOnStop(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_CLEAR_ON_STOP, enabled) }
        mutable.value = mutable.value.copy(clearOnStop = enabled)
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit { putString(KEY_THEME, mode.name) }
        mutable.value = mutable.value.copy(themeMode = mode)
    }

    fun setProvider(provider: AiProvider) {
        prefs.edit { putString(KEY_PROVIDER, provider.name) }
        mutable.value = mutable.value.copy(provider = provider)
    }

    fun deepSeekKey(): String? = secrets.read(SECRET_DEEPSEEK_KEY)?.takeIf { it.isNotBlank() }

    fun setDeepSeekKey(key: String) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) {
            secrets.clear(SECRET_DEEPSEEK_KEY)
        } else {
            secrets.write(SECRET_DEEPSEEK_KEY, trimmed)
        }
        mutable.value = mutable.value.copy(hasDeepSeekKey = trimmed.isNotEmpty())
    }

    fun setDeepSeekBaseUrl(url: String) {
        val clean = url.trim().ifEmpty { "https://api.deepseek.com" }
        prefs.edit { putString(KEY_DEEPSEEK_BASE_URL, clean) }
        mutable.value = mutable.value.copy(deepSeekBaseUrl = clean)
    }

    fun setDeepSeekModel(model: String) {
        val clean = model.trim().ifEmpty { "deepseek-chat" }
        prefs.edit { putString(KEY_DEEPSEEK_MODEL, clean) }
        mutable.value = mutable.value.copy(deepSeekModel = clean)
    }

    fun setDeepSeekVision(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_DEEPSEEK_VISION, enabled) }
        mutable.value = mutable.value.copy(deepSeekVision = enabled)
    }

    fun setLocalModel(path: String, name: String) {
        prefs.edit {
            putString(KEY_LOCAL_MODEL_PATH, path)
            putString(KEY_LOCAL_MODEL_NAME, name)
        }
        mutable.value = mutable.value.copy(localModelPath = path, localModelName = name)
    }

    fun setLocalContextSize(size: Int) {
        val clean = size.coerceIn(1024, 32768)
        prefs.edit { putInt(KEY_LOCAL_CONTEXT, clean) }
        mutable.value = mutable.value.copy(localContextSize = clean)
    }

    fun setLocalThreads(threads: Int) {
        val clean = threads.coerceIn(1, 16)
        prefs.edit { putInt(KEY_LOCAL_THREADS, clean) }
        mutable.value = mutable.value.copy(localThreads = clean)
    }

    fun setLocalMaxTokens(tokens: Int) {
        val clean = tokens.coerceIn(64, 4096)
        prefs.edit { putInt(KEY_LOCAL_MAX_TOKENS, clean) }
        mutable.value = mutable.value.copy(localMaxTokens = clean)
    }

    fun setAiMaxSteps(steps: Int) {
        val clean = steps.coerceIn(1, 50)
        prefs.edit { putInt(KEY_AI_MAX_STEPS, clean) }
        mutable.value = mutable.value.copy(aiMaxSteps = clean)
    }

    /** Per-orientation HUD pill anchor stored as UI state, not portable config. */
    fun loadHudPosition(landscape: Boolean): Pair<Boolean, Float>? {
        val prefix = if (landscape) "hud_land_" else "hud_port_"
        if (!prefs.contains("${prefix}y")) return null
        return prefs.getBoolean("${prefix}right", true) to prefs.getFloat("${prefix}y", 0.16f).coerceIn(0f, 1f)
    }

    fun saveHudPosition(
        landscape: Boolean,
        dockRight: Boolean,
        yFraction: Float,
    ) {
        val prefix = if (landscape) "hud_land_" else "hud_port_"
        prefs.edit {
            putBoolean("${prefix}right", dockRight)
            putFloat("${prefix}y", yFraction.coerceIn(0f, 1f))
        }
    }

    private fun load(): SettingsSnapshot {
        val backends =
            prefs
                .getString(KEY_BACKENDS, "shizuku,portal")
                .orEmpty()
                .split(',')
                .map(String::trim)
                .filter { it == "shizuku" || it == "portal" }
                .distinct()
                .ifEmpty { listOf("shizuku", "portal") }
        val effort = prefs.getString(KEY_EFFORT, "low").orEmpty().takeIf { it in EFFORTS } ?: "low"
        val rest =
            runCatching { OverlayRestMode.valueOf(prefs.getString(KEY_REST_MODE, OverlayRestMode.BEAD.name).orEmpty()) }
                .getOrDefault(OverlayRestMode.BEAD)
        val theme =
            runCatching { ThemeMode.valueOf(prefs.getString(KEY_THEME, ThemeMode.SYSTEM.name).orEmpty()) }
                .getOrDefault(ThemeMode.SYSTEM)
        val provider =
            runCatching { AiProvider.valueOf(prefs.getString(KEY_PROVIDER, AiProvider.DEEPSEEK.name).orEmpty()) }
                .getOrDefault(AiProvider.DEEPSEEK)
        return SettingsSnapshot(
            liveMic = prefs.getBoolean(KEY_LIVE_MIC, true),
            effort = effort,
            backends = backends,
            portalPort = prefs.getInt(KEY_PORTAL_PORT, 8080).coerceIn(1, 65535),
            hasPortalToken = !portalToken().isNullOrBlank(),
            floatingPill = prefs.getBoolean(KEY_FLOATING_PILL, true),
            restMode = rest,
            tapFeedback = prefs.getBoolean(KEY_TAP_FEEDBACK, true),
            showInk = prefs.getBoolean(KEY_SHOW_INK, true),
            clearOnStop = prefs.getBoolean(KEY_CLEAR_ON_STOP, true),
            themeMode = theme,
            provider = provider,
            hasDeepSeekKey = !deepSeekKey().isNullOrBlank(),
            deepSeekBaseUrl = prefs.getString(KEY_DEEPSEEK_BASE_URL, "https://api.deepseek.com").orEmpty().ifBlank { "https://api.deepseek.com" },
            deepSeekModel = prefs.getString(KEY_DEEPSEEK_MODEL, "deepseek-chat").orEmpty().ifBlank { "deepseek-chat" },
            deepSeekVision = prefs.getBoolean(KEY_DEEPSEEK_VISION, false),
            localModelName = prefs.getString(KEY_LOCAL_MODEL_NAME, "").orEmpty(),
            localModelPath = prefs.getString(KEY_LOCAL_MODEL_PATH, "").orEmpty(),
            localContextSize = prefs.getInt(KEY_LOCAL_CONTEXT, 4096).coerceIn(1024, 32768),
            localThreads = prefs.getInt(KEY_LOCAL_THREADS, defaultThreads()).coerceIn(1, 16),
            localMaxTokens = prefs.getInt(KEY_LOCAL_MAX_TOKENS, 768).coerceIn(64, 4096),
            aiMaxSteps = prefs.getInt(KEY_AI_MAX_STEPS, 20).coerceIn(1, 50),
        )
    }

    private fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)

    companion object {
        val EFFORTS = listOf("none", "xlow", "low", "medium", "high")
        val EFFORT_LABELS = mapOf(
            "none" to "无",
            "xlow" to "极低",
            "low" to "低",
            "medium" to "中",
            "high" to "高",
        )
        private const val FILE = "freefall.settings"
        private const val KEY_LIVE_MIC = "live_mic"
        private const val KEY_EFFORT = "effort"
        private const val KEY_BACKENDS = "backends"
        private const val KEY_PORTAL_PORT = "portal_port"
        private const val KEY_FLOATING_PILL = "floating_pill"
        private const val KEY_REST_MODE = "rest_mode"
        private const val KEY_TAP_FEEDBACK = "tap_feedback"
        private const val KEY_SHOW_INK = "show_ink"
        private const val KEY_CLEAR_ON_STOP = "clear_on_stop"
        private const val KEY_THEME = "theme"
        private const val KEY_PROVIDER = "ai_provider"
        private const val KEY_DEEPSEEK_BASE_URL = "deepseek_base_url"
        private const val KEY_DEEPSEEK_MODEL = "deepseek_model"
        private const val KEY_DEEPSEEK_VISION = "deepseek_vision"
        private const val KEY_LOCAL_MODEL_PATH = "local_model_path"
        private const val KEY_LOCAL_MODEL_NAME = "local_model_name"
        private const val KEY_LOCAL_CONTEXT = "local_context_size"
        private const val KEY_LOCAL_THREADS = "local_threads"
        private const val KEY_LOCAL_MAX_TOKENS = "local_max_tokens"
        private const val KEY_AI_MAX_STEPS = "ai_max_steps"
        private const val SECRET_PORTAL_TOKEN = "portal.token"
        private const val SECRET_DEEPSEEK_KEY = "deepseek.api.key"
    }
}
