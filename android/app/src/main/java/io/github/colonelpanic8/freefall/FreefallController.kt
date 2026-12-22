package io.github.colonelpanic8.freefall

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import io.github.colonelpanic8.freefall.auth.ChatGptAccount
import io.github.colonelpanic8.freefall.auth.ChatGptAccountStore
import io.github.colonelpanic8.freefall.auth.ChatGptSignIn
import io.github.colonelpanic8.freefall.auth.SignInState
import io.github.colonelpanic8.freefall.ai.AiConfig
import io.github.colonelpanic8.freefall.ai.BackgroundVoiceListener
import io.github.colonelpanic8.freefall.ai.LocalLlama
import io.github.colonelpanic8.freefall.auth.SubscriptionAccess
import io.github.colonelpanic8.freefall.data.AiProvider
import io.github.colonelpanic8.freefall.data.ModelImportState
import io.github.colonelpanic8.freefall.control.PortalClient
import io.github.colonelpanic8.freefall.control.PortalHealth
import io.github.colonelpanic8.freefall.control.ScreenControlStatus
import io.github.colonelpanic8.freefall.control.ScreenRouteStatus
import io.github.colonelpanic8.freefall.control.ShizukuControlHost
import io.github.colonelpanic8.freefall.data.FreefallSettings
import io.github.colonelpanic8.freefall.service.FreefallService
import io.github.colonelpanic8.freefall.service.NotificationSnapshot
import io.github.colonelpanic8.freefall.skydive.AndroidSkydiveSession
import io.github.colonelpanic8.freefall.skydive.PhoneActionStep
import io.github.colonelpanic8.freefall.skydive.ScreenRoute
import io.github.colonelpanic8.freefall.skydive.ScreenWebRtcFactory
import io.github.colonelpanic8.freefall.skydive.SessionOutcome
import io.github.colonelpanic8.freefall.skydive.SessionPhase
import io.github.colonelpanic8.freefall.skydive.SessionResult
import io.github.colonelpanic8.freefall.skydive.SkydiveAgent
import io.github.colonelpanic8.freefall.skydive.SkydiveSignaling
import io.github.colonelpanic8.freefall.skydive.overlay.overlayPermissionGranted
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File

data class SessionUiState(
    val active: Boolean = false,
    val phase: SessionPhase = SessionPhase.CONNECTING,
    val statusLine: String = "",
    val latestReply: String? = null,
    val steps: List<PhoneActionStep> = emptyList(),
    val effects: Int = 0,
    val micMuted: Boolean = false,
    val screenless: Boolean = false,
    val lastResult: SessionResult? = null,
    val errorBanner: String? = null,
)

class FreefallController(
    private val app: Context,
    val settings: FreefallSettings,
    val accountStore: ChatGptAccountStore,
    val shizukuHost: ShizukuControlHost?,
    private val webRtcFactory: ScreenWebRtcFactory,
    val backgroundSince: StateFlow<Long?>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val portalHttp by lazy { OkHttpClient() }
    private val signInHelper = ChatGptSignIn(save = accountStore::save)
    private var signInJob: Job? = null

    private val mutableSession = MutableStateFlow(SessionUiState())
    val sessionState: StateFlow<SessionUiState> = mutableSession.asStateFlow()

    private val mutableScreenControl = MutableStateFlow(ScreenControlStatus())
    val screenControl: StateFlow<ScreenControlStatus> = mutableScreenControl.asStateFlow()

    private val mutableModelImport = MutableStateFlow<ModelImportState>(ModelImportState.Idle)
    val modelImport: StateFlow<ModelImportState> = mutableModelImport.asStateFlow()

    val account: StateFlow<ChatGptAccount?> = accountStore.account
    val signInState: StateFlow<SignInState> = signInHelper.state

    private var activeJob: Job? = null
    private var activeAgent: SkydiveAgent? = null
    private var activeSession: AndroidSkydiveSession? = null
    private var backgroundVoice: BackgroundVoiceListener? = null

    @Volatile var backgroundVoiceListening: Boolean = false
        private set
    private val routeErrors = mutableMapOf<String, String>()

    fun refreshScreenControl() {
        scope.launch {
            val routes =
                settings.current.backends.map { id ->
                    if (id == "portal") {
                        probePortalRoute()
                    } else {
                        probeShizukuRoute()
                    }
                }
            mutableScreenControl.value = ScreenControlStatus(routes)
        }
    }

    fun startSignIn() {
        if (signInJob?.isActive == true) return
        signInJob = scope.launch { signInHelper.run() }
    }

    fun cancelSignIn() {
        signInJob?.cancel()
        signInJob = null
        signInHelper.reset()
    }

    fun signOut() {
        cancelSignIn()
        endSession()
        accountStore.clear()
    }

    fun requestShizukuAccess() {
        val host = shizukuHost ?: return
        scope.launch {
            host.requestAccess()
            refreshScreenControl()
        }
    }

    fun restartShizukuHelper() {
        val host = shizukuHost ?: return
        scope.launch {
            runCatching { host.restartHelper() }
            refreshScreenControl()
        }
    }

    fun clearErrorBanner() {
        mutableSession.value = mutableSession.value.copy(errorBanner = null)
    }

    fun providerProblem(): String? =
        when (settings.current.provider) {
            AiProvider.CHATGPT -> if (!accountStore.signedIn) "请先登录 ChatGPT。" else null
            AiProvider.DEEPSEEK -> when {
                settings.deepSeekKey().isNullOrBlank() -> "请先在设置中填写 DeepSeek API Key。"
                settings.current.deepSeekBaseUrl.isBlank() -> "请填写 DeepSeek 接口地址。"
                settings.current.deepSeekModel.isBlank() -> "请填写 DeepSeek 模型名称。"
                else -> null
            }

            AiProvider.LOCAL_GGUF -> {
                val path = settings.current.localModelPath
                if (path.isBlank() || !File(path).isFile) "请先在设置中选择并导入本地 GGUF 模型文件。" else null
            }
        }

    fun changeProvider(provider: AiProvider) {
        endSession()
        settings.setProvider(provider)
        if (provider != AiProvider.LOCAL_GGUF) {
            scope.launch(Dispatchers.IO) { runCatching { LocalLlama.unload() } }
        }
    }

    fun importLocalModel(uri: Uri) {
        scope.launch {
            mutableModelImport.value = ModelImportState.Busy(null)
            try {
                val imported = withContext(Dispatchers.IO) { copyLocalModel(uri) }
                withContext(Dispatchers.IO) { runCatching { LocalLlama.unload() } }
                settings.setLocalModel(imported.path, imported.name)
                mutableModelImport.value = ModelImportState.Done(imported.name)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableModelImport.value = ModelImportState.Failed(error.message ?: "导入模型失败。")
            }
        }
    }

    private class ImportedModel(
        val path: String,
        val name: String,
    )

    private fun copyLocalModel(uri: Uri): ImportedModel {
        val resolver = app.applicationContext.contentResolver
        val displayName =
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: "model.gguf"
        val dir = File(app.applicationContext.filesDir, "models").apply { mkdirs() }
        val target = File(dir, "freefall.gguf")
        val temp = File(dir, "freefall.gguf.part")
        val total = runCatching { resolver.openAssetFileDescriptor(uri, "r")?.length ?: -1L }.getOrDefault(-1L)
        var copied = 0L
        resolver.openInputStream(uri)?.use { input ->
            temp.outputStream().use { output ->
                val buffer = ByteArray(1 shl 20)
                var lastReport = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    copied += read
                    if (total > 0 && copied - lastReport > (16L shl 20)) {
                        lastReport = copied
                        mutableModelImport.value = ModelImportState.Busy((copied.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
                output.flush()
            }
        } ?: throw IllegalStateException("无法读取所选文件。")
        if (temp.length() < 1024 * 1024) {
            temp.delete()
            throw IllegalStateException("所选文件太小或不是有效的 GGUF 模型。")
        }
        if (target.exists()) target.delete()
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
        return ImportedModel(target.absolutePath, displayName)
    }

    fun startOrFollowUp(
        prompt: String?,
        returnToSharedApp: () -> Unit,
    ) {
        val clean = prompt?.trim().orEmpty()
        val runningAgent = activeAgent
        if (runningAgent != null && mutableSession.value.active) {
            if (clean.isNotEmpty()) {
                runningAgent.sendFollowUp(clean)
            }
            returnToSharedApp()
            return
        }
        providerProblem()?.let { problem ->
            mutableSession.value = mutableSession.value.copy(errorBanner = problem)
            return
        }
        mutableSession.value =
            SessionUiState(
                active = true,
                phase = SessionPhase.CONNECTING,
                statusLine = "正在启动 Freefall…",
                micMuted = settings.current.provider == AiProvider.CHATGPT && (!settings.current.liveMic || !hasMicPermission()),
            )
        activeJob =
            scope.launch {
                val promoted = FreefallService.ensureStarted(app)
                if (!promoted) {
                    mutableSession.value =
                        SessionUiState(
                            active = false,
                            errorBanner = "Android 不允许 Freefall 在后台运行。",
                        )
                    return@launch
                }
                val chatOnly = settings.current.provider != AiProvider.CHATGPT && !screenRouteAvailable()
                mutableSession.value = mutableSession.value.copy(screenless = chatOnly)
                val session = createSession(chatOnly)
                val agent = SkydiveAgent(session)
                activeSession = session
                activeAgent = agent
                backgroundVoice?.stop()
                backgroundVoice = createBackgroundVoiceListener()
                backgroundVoice?.start()
                if (!chatOnly) returnToSharedApp()
                try {
                    val result =
                        agent.run(clean) { progress ->
                            mutableSession.value =
                                mutableSession.value.copy(
                                    active = true,
                                    phase = progress.phase,
                                    statusLine = progress.statusLine,
                                    latestReply = progress.latestReply ?: mutableSession.value.latestReply,
                                    steps = progress.steps,
                                    effects = progress.effects,
                                )
                        }
                    mutableSession.value =
                        SessionUiState(
                            active = false,
                            latestReply = result.latestReply ?: mutableSession.value.latestReply,
                            steps = result.steps,
                            effects = result.effects,
                            lastResult = result,
                            errorBanner =
                                result.summary.takeIf {
                                    result.outcome == SessionOutcome.FAILED ||
                                        result.outcome == SessionOutcome.UNKNOWN
                                },
                        )
                } catch (error: CancellationException) {
                    throw error
                } finally {
                    backgroundVoice?.stop()
                    backgroundVoice = null
                    backgroundVoiceListening = false
                    if (activeAgent === agent) {
                        activeAgent = null
                        activeSession = null
                        activeJob = null
                    }
                    FreefallService.stop(app)
                    refreshScreenControl()
                }
            }
    }

    fun endSession() {
        backgroundVoice?.stop()
        backgroundVoice = null
        backgroundVoiceListening = false
        activeAgent?.cancel()
        if (activeAgent == null && mutableSession.value.active) {
            activeJob?.cancel()
            mutableSession.value = mutableSession.value.copy(active = false)
            FreefallService.stop(app)
        }
    }

    fun toggleMute() {
        activeSession?.toggleMute()
    }

    fun interruptSession(reason: String) {
        activeAgent?.cancel()
        mutableSession.value = mutableSession.value.copy(active = false, errorBanner = reason)
    }

    fun isSessionActive(): Boolean = mutableSession.value.active

    fun wantsMicrophone(): Boolean =
        settings.current.liveMic &&
            hasMicPermission() &&
            mutableSession.value.active

    fun notificationSnapshot(): NotificationSnapshot {
        val state = mutableSession.value
        val screenless = state.screenless
        val paused = !screenless && backgroundSince.value == null
        val providerName =
            when (settings.current.provider) {
                AiProvider.CHATGPT -> "ChatGPT"
                AiProvider.DEEPSEEK -> "DeepSeek · ${settings.current.deepSeekModel.take(18)}"
                AiProvider.LOCAL_GGUF -> "本地模型 · ${settings.current.localModelName.substringBeforeLast('.').take(16)}"
            }
        val title =
            when {
                screenless && state.phase == SessionPhase.CONNECTING -> "正在连接 · Freefall"
                backgroundVoiceListening -> "$providerName 后台聆听中 · Freefall"
                screenless -> "$providerName 对话中 · Freefall"
                paused -> "已暂停 · 打开 Freefall"
                state.phase == SessionPhase.CONNECTING -> "正在连接 · Freefall"
                state.phase == SessionPhase.ACTING -> "正在操作 · Freefall"
                state.phase == SessionPhase.THINKING -> "正在思考 · Freefall"
                state.micMuted && settings.current.provider == AiProvider.CHATGPT -> "麦克风关闭 · Freefall"
                settings.current.provider == AiProvider.CHATGPT -> "正在聆听 · Freefall"
                else -> "$providerName 控制中 · Freefall"
            }
        val details =
            when {
                screenless -> state.latestReply ?: state.statusLine.ifBlank { "纯对话模式（未启用屏幕控制）" }
                paused -> state.latestReply ?: "Freefall 在前台时已暂停。"
                else ->
                    state.latestReply ?: state.statusLine.ifBlank {
                        if (settings.current.provider == AiProvider.CHATGPT) "正在向 Skydive 共享屏幕。" else "正在通过 $providerName 控制手机。"
                    }
            }
        return NotificationSnapshot(
            title = title,
            details = details,
            pausedInApp = paused,
            micMuted = state.micMuted,
            canToggleMic = settings.current.provider == AiProvider.CHATGPT && settings.current.liveMic && hasMicPermission(),
        )
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun createBackgroundVoiceListener(): BackgroundVoiceListener? {
        val current = settings.current
        if (current.provider == AiProvider.CHATGPT) return null
        if (!current.liveMic || !hasMicPermission()) return null
        if (settings.deepSeekKey().isNullOrBlank()) return null
        return BackgroundVoiceListener(
            context = app.applicationContext,
            settings = settings,
            backgroundSince = backgroundSince,
            onText = { text -> activeAgent?.sendFollowUp(text) },
            onListeningChanged = { listening -> backgroundVoiceListening = listening },
        )
    }

    private fun microphoneProblem(): String? =
        when {
            settings.current.provider != AiProvider.CHATGPT -> null
            !settings.current.liveMic -> "Freefall 中已关闭麦克风。"
            !hasMicPermission() -> "请允许 Freefall 使用麦克风。"
            FreefallService.microphoneRefused -> "Android 不允许后台使用麦克风。"
            else -> null
        }

    private suspend fun screenRouteAvailable(): Boolean =
        settings.current.backends.any { id ->
            if (id == "portal") {
                portalProblem() == null
            } else {
                shizukuHost?.unavailableReason() == null
            }
        }

    private fun createSession(chatOnly: Boolean = false): AndroidSkydiveSession {
        val current = settings.current
        val routes =
            current.backends.mapNotNull { name ->
                val report: (String?) -> Unit = { err ->
                    if (err == null) routeErrors.remove(name) else routeErrors[name] = err
                }
                if (name == "portal") {
                    ScreenRoute(name = name, transport = portalClient(), problem = ::portalProblem, report = report)
                } else {
                    val host = shizukuHost ?: return@mapNotNull null
                    ScreenRoute(
                        name = name,
                        transport = host.asTransport(),
                        problem = host::unavailableReason,
                        report = report,
                        capture = host::videoFrame,
                        supportsPinch = true,
                        uiDump = host::uiDumpTree,
                    )
                }
            }
        val signaling =
            SkydiveSignaling(
                access = SubscriptionAccess(accountStore),
                effort = current.effort,
                replies = if (overlayPermissionGranted(app)) SkydiveSignaling.Replies.OVERLAY else SkydiveSignaling.Replies.IN_APP,
            )
        val aiConfig =
            when (current.provider) {
                AiProvider.DEEPSEEK -> {
                    AiConfig(
                        provider = AiProvider.DEEPSEEK,
                        apiKey = settings.deepSeekKey(),
                        baseUrl = current.deepSeekBaseUrl,
                        model = current.deepSeekModel,
                        vision = current.deepSeekVision,
                        maxSteps = current.aiMaxSteps,
                    )
                }

                AiProvider.LOCAL_GGUF -> {
                    AiConfig(
                        provider = AiProvider.LOCAL_GGUF,
                        localModelPath = current.localModelPath,
                        localContextSize = current.localContextSize,
                        localThreads = current.localThreads,
                        localMaxTokens = current.localMaxTokens,
                        maxSteps = current.aiMaxSteps,
                    )
                }

                AiProvider.CHATGPT -> null
            }
        return AndroidSkydiveSession(
            context = app,
            factory = webRtcFactory,
            signaler = signaling,
            routes = routes,
            settings = settings,
            backgroundSince = backgroundSince,
            microphone = ::microphoneProblem,
            unavailable = {
                if (current.provider == AiProvider.CHATGPT && !accountStore.signedIn) {
                    "您已退出 ChatGPT 登录，Freefall 已停止。"
                } else {
                    null
                }
            },
            onOpenApp = { openSettings ->
                val intent =
                    Intent(app, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        if (openSettings) putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                    }
                app.startActivity(intent)
            },
            onEndRequested = ::endSession,
            onMuteChanged = { muted ->
                mutableSession.value = mutableSession.value.copy(micMuted = muted)
            },
            ai = aiConfig,
            chatOnly = chatOnly,
        )
    }

    private fun portalClient() =
        PortalClient(
            port = settings.current.portalPort,
            token = { settings.portalToken() ?: error("请在 Freefall 设置中保存 Portal 的令牌。") },
            client = portalHttp,
        )

    private suspend fun portalHealth(): PortalHealth? {
        val token = settings.portalToken() ?: return null
        return PortalClient(settings.current.portalPort, { token }, portalHttp).health()
    }

    private suspend fun portalProblem(): String? =
        when (portalHealth()) {
            null -> "请在设置中保存 Portal 的令牌以使用 Portal。"
            PortalHealth.READY -> null
            PortalHealth.UNAUTHORIZED -> "Portal 拒绝了已保存的令牌。"
            PortalHealth.UNREACHABLE -> "Portal 在 127.0.0.1:${settings.current.portalPort} 上没有响应。"
        }

    private suspend fun probeShizukuRoute(): ScreenRouteStatus {
        val host = shizukuHost
        if (host == null) {
            return ScreenRouteStatus("shizuku", "Shizuku", ScreenRouteStatus.Health.SETUP_NEEDED, "需要 Android 11 或更高版本。")
        }
        val status = host.accessStatus()
        val lastErr = routeErrors["shizuku"]
        return when {
            status != ShizukuControlHost.ALLOWED -> {
                ScreenRouteStatus("shizuku", "Shizuku", ScreenRouteStatus.Health.SETUP_NEEDED, status)
            }

            lastErr != null -> {
                ScreenRouteStatus("shizuku", "Shizuku", ScreenRouteStatus.Health.ERROR, lastErr)
            }

            else -> {
                ScreenRouteStatus("shizuku", "Shizuku", ScreenRouteStatus.Health.READY, status)
            }
        }
    }

    private suspend fun probePortalRoute(): ScreenRouteStatus {
        val problem = portalProblem()
        return when {
            problem == null -> {
                ScreenRouteStatus(
                    "portal",
                    "Portal",
                    ScreenRouteStatus.Health.READY,
                    "已连接端口 ${settings.current.portalPort}。",
                )
            }

            !settings.current.hasPortalToken -> {
                ScreenRouteStatus("portal", "Portal", ScreenRouteStatus.Health.SETUP_NEEDED, problem)
            }

            else -> {
                ScreenRouteStatus("portal", "Portal", ScreenRouteStatus.Health.ERROR, problem)
            }
        }
    }
}
