package io.github.colonelpanic8.freefall

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import io.github.colonelpanic8.freefall.ai.DeepSeekAsr
import io.github.colonelpanic8.freefall.data.AiProvider
import io.github.colonelpanic8.freefall.service.FreefallService
import io.github.colonelpanic8.freefall.skydive.overlay.overlayPermissionGranted
import io.github.colonelpanic8.freefall.ui.FreefallApp
import io.github.colonelpanic8.freefall.ui.FreefallTheme
import io.github.colonelpanic8.freefall.ui.VoiceRecorder
import io.github.colonelpanic8.freefall.ui.VoiceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val freefall get() = application as FreefallApplication
    private var settingsOpen by mutableStateOf(false)
    private var permissionRevision by mutableIntStateOf(0)
    private var pendingPrompt: String? = null
    private var awaitingMicPermission = false
    private var dictating = false
    private var voiceState by mutableStateOf<VoiceState>(VoiceState.Idle)
    private var voiceRecorder: VoiceRecorder? = null

    private val micPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val waiting = awaitingMicPermission
            val prompt = pendingPrompt
            awaitingMicPermission = false
            pendingPrompt = null
            permissionRevision++
            if (!waiting) return@registerForActivityResult
            if (!granted && prompt == null) {
                Toast.makeText(this, "请允许麦克风权限，或者输入一条指令来启动 Freefall。", Toast.LENGTH_LONG).show()
            } else {
                freefall.controller.startOrFollowUp(prompt, ::returnToSharedApp)
            }
        }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            permissionRevision++
        }

    private val voicePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startVoiceRecording()
            } else {
                Toast.makeText(this, "需要麦克风权限才能语音输入，请在系统设置中允许 Freefall 使用麦克风。", Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (intent?.getBooleanExtra(EXTRA_OPEN_SETTINGS, false) == true) {
            settingsOpen = true
        }
        requestNotificationPermissionIfNeeded()
        val controller = freefall.controller
        setContent {
            val settings by controller.settings.state.collectAsState()
            val session by controller.sessionState.collectAsState()
            val account by controller.account.collectAsState()
            val signInState by controller.signInState.collectAsState()
            val screenControl by controller.screenControl.collectAsState()
            val modelImport by controller.modelImport.collectAsState()
            val voice = voiceState
            // Read permissionRevision to re-evaluate overlay grant after returning from Android settings.
            val canDrawOverlay = permissionRevision >= 0 && overlayPermissionGranted(this)

            FreefallTheme(mode = settings.themeMode) {
                FreefallApp(
                    session = session,
                    settings = settings,
                    account = account,
                    signInState = signInState,
                    screenControl = screenControl,
                    canDrawOverlay = canDrawOverlay,
                    shizukuSupported = freefall.shizukuHost != null,
                    settingsOpen = settingsOpen,
                    modelImport = modelImport,
                    voiceState = voice,
                    onOpenSettings = { settingsOpen = true },
                    onCloseSettings = { settingsOpen = false },
                    onStartSignIn = controller::startSignIn,
                    onCancelSignIn = controller::cancelSignIn,
                    onSignOut = controller::signOut,
                    onRequestShizuku = controller::requestShizukuAccess,
                    onRestartShizuku = controller::restartShizukuHelper,
                    onRefreshRoutes = controller::refreshScreenControl,
                    onSavePortal = { port, token ->
                        controller.settings.setPortalPort(port)
                        if (token.isNotBlank()) controller.settings.setPortalToken(token)
                    },
                    onProviderChange = { provider -> controller.changeProvider(provider) },
                    onSaveDeepSeek = { key, baseUrl, model, vision ->
                        controller.endSession()
                        if (key.isNotBlank()) controller.settings.setDeepSeekKey(key)
                        controller.settings.setDeepSeekBaseUrl(baseUrl)
                        controller.settings.setDeepSeekModel(model)
                        controller.settings.setDeepSeekVision(vision)
                    },
                    onLocalContextChange = {
                        controller.endSession()
                        controller.settings.setLocalContextSize(it)
                    },
                    onLocalThreadsChange = {
                        controller.endSession()
                        controller.settings.setLocalThreads(it)
                    },
                    onLocalMaxTokensChange = {
                        controller.endSession()
                        controller.settings.setLocalMaxTokens(it)
                    },
                    onAiMaxStepsChange = {
                        controller.endSession()
                        controller.settings.setAiMaxSteps(it)
                    },
                    onImportModel = { uri ->
                        controller.endSession()
                        controller.importLocalModel(uri)
                    },
                    onLiveMicChange = controller.settings::setLiveMic,
                    onEffortChange = controller.settings::setEffort,
                    onPreferredRouteChange = { first ->
                        controller.settings.setBackends(if (first == "portal") listOf("portal", "shizuku") else listOf("shizuku", "portal"))
                        controller.refreshScreenControl()
                    },
                    onFloatingPillChange = controller.settings::setFloatingPill,
                    onRestModeChange = controller.settings::setRestMode,
                    onTapFeedbackChange = controller.settings::setTapFeedback,
                    onShowInkChange = controller.settings::setShowInk,
                    onClearOnStopChange = controller.settings::setClearOnStop,
                    onThemeModeChange = controller.settings::setThemeMode,
                    onSubmit = ::submit,
                    onDictate = ::launchDictation,
                    onResume = ::returnToSharedApp,
                    onEndSession = controller::endSession,
                    onDismissError = controller::clearErrorBanner,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) {
            settingsOpen = true
        }
    }

    override fun onStart() {
        super.onStart()
        freefall.backgroundSince.value = null
        freefall.shizukuHost?.attach(this)
    }

    override fun onResume() {
        super.onResume()
        permissionRevision++
        FreefallService.retryUpgrade(this)
        freefall.controller.refreshScreenControl()
    }

    override fun onStop() {
        freefall.shizukuHost?.detach(this)
        if (voiceState is VoiceState.Recording) {
            voiceRecorder?.cancel()
            voiceRecorder?.release()
            voiceRecorder = null
            voiceState = VoiceState.Idle
        }
        if (!dictating) freefall.backgroundSince.value = System.currentTimeMillis()
        super.onStop()
    }

    override fun onDestroy() {
        voiceRecorder?.release()
        voiceRecorder = null
        super.onDestroy()
    }

    private fun submit(text: String?) {
        val controller = freefall.controller
        val needsMic =
            controller.settings.current.provider == AiProvider.CHATGPT &&
                !controller.sessionState.value.active &&
                controller.settings.current.liveMic &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        if (needsMic) {
            pendingPrompt = text
            awaitingMicPermission = true
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            controller.startOrFollowUp(text, ::returnToSharedApp)
        }
    }

    private fun launchDictation() {
        when (voiceState) {
            is VoiceState.Recording -> voiceRecorder?.stop()
            VoiceState.Transcribing -> Unit
            VoiceState.Idle -> {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    voicePermission.launch(Manifest.permission.RECORD_AUDIO)
                } else {
                    startVoiceRecording()
                }
            }
        }
    }

    private fun startVoiceRecording() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            voicePermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        voiceRecorder?.release()
        voiceRecorder = null
        val recorder =
            VoiceRecorder(
                context = this,
                onLevel = { level, elapsed ->
                    runOnUiThread {
                        if (!isDestroyed && voiceState is VoiceState.Recording) {
                            voiceState = VoiceState.Recording(elapsed, level)
                        }
                    }
                },
                onFinished = { wav, duration, error ->
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        if (error != null) {
                            voiceState = VoiceState.Idle
                            Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                        } else if (wav == null) {
                            voiceState = VoiceState.Idle
                        } else {
                            transcribeVoice(wav, duration)
                        }
                    }
                },
            )
        if (recorder.start()) {
            voiceRecorder = recorder
            voiceState = VoiceState.Recording(0L, 0f)
        } else {
            recorder.release()
        }
    }

    private fun transcribeVoice(
        wav: ByteArray,
        durationMs: Long,
    ) {
        if (durationMs < 400) {
            voiceState = VoiceState.Idle
            Toast.makeText(this, "说话时间太短，请点击麦克风后再说。", Toast.LENGTH_SHORT).show()
            return
        }
        val settings = freefall.controller.settings
        val apiKey = settings.deepSeekKey()
        if (apiKey.isNullOrBlank()) {
            voiceState = VoiceState.Idle
            Toast.makeText(this, "语音识别需要 DeepSeek API Key，请先在设置中填写（本地模型对话不受影响）。", Toast.LENGTH_LONG).show()
            return
        }
        voiceState = VoiceState.Transcribing
        val baseUrl = settings.current.deepSeekBaseUrl
        lifecycleScope.launch {
            val outcome =
                withContext(Dispatchers.IO) {
                    runCatching { DeepSeekAsr.transcribe(baseUrl, apiKey, wav) }
                }
            voiceState = VoiceState.Idle
            outcome
                .onSuccess { text ->
                    Toast.makeText(this@MainActivity, "已识别：${text.take(30)}", Toast.LENGTH_SHORT).show()
                    submit(text)
                }.onFailure { error ->
                    Toast.makeText(this@MainActivity, error.message ?: "语音识别失败，请重试。", Toast.LENGTH_LONG).show()
                }
        }
    }

    private fun returnToSharedApp() {
        if (!isDestroyed && !isFinishing && !moveTaskToBack(true)) {
            Toast.makeText(this, "请切换到要共享屏幕的应用以继续 Freefall。", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    companion object {
        const val EXTRA_OPEN_SETTINGS = "io.github.colonelpanic8.freefall.OPEN_SETTINGS"
    }
}
