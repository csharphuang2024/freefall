package io.github.colonelpanic8.freefall

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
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
import io.github.colonelpanic8.freefall.data.AiProvider
import io.github.colonelpanic8.freefall.service.FreefallService
import io.github.colonelpanic8.freefall.skydive.overlay.overlayPermissionGranted
import io.github.colonelpanic8.freefall.ui.FreefallApp
import io.github.colonelpanic8.freefall.ui.FreefallTheme

class MainActivity : ComponentActivity() {
    private val freefall get() = application as FreefallApplication
    private var settingsOpen by mutableStateOf(false)
    private var permissionRevision by mutableIntStateOf(0)
    private var pendingPrompt: String? = null
    private var awaitingMicPermission = false
    private var dictating = false
    private var speechRecognizer: SpeechRecognizer? = null
    private var recognizerReady = false
    private val speechHandler = Handler(Looper.getMainLooper())
    private val triedRecognizers = mutableSetOf<String>()
    private var candidateComponents: List<ComponentName> = emptyList()
    private var candidateIndex = 0

    private val speechTimeout =
        Runnable {
            if (dictating && !recognizerReady) {
                onRecognizerUnavailable()
            }
        }

    private val recognitionListener =
        object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                recognizerReady = true
                speechHandler.removeCallbacks(speechTimeout)
            }

            override fun onBeginningOfSpeech() {
                recognizerReady = true
                speechHandler.removeCallbacks(speechTimeout)
            }

            override fun onRmsChanged(rmsdB: Float) = Unit

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() = Unit

            override fun onError(error: Int) {
                speechHandler.removeCallbacks(speechTimeout)
                if (error == SpeechRecognizer.ERROR_CLIENT && startNextRecognizer()) return
                dictating = false
                val message =
                    if (error == SpeechRecognizer.ERROR_CLIENT) {
                        "系统语音识别服务不可用。请使用输入法键盘上的语音输入，或在系统设置中更换语音识别服务。"
                    } else {
                        speechErrorText(error)
                    }
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            }

            override fun onResults(results: Bundle?) {
                speechHandler.removeCallbacks(speechTimeout)
                dictating = false
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val text = matches?.firstOrNull { it.isNotBlank() }?.trim()
                if (text.isNullOrEmpty()) {
                    Toast.makeText(this@MainActivity, "没有听清，请重试。", Toast.LENGTH_LONG).show()
                } else {
                    submit(text)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) = Unit

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        }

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

    private val speechPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                beginSpeechRecognition()
            } else {
                dictating = false
                Toast.makeText(this, "请允许麦克风权限后再使用语音输入。", Toast.LENGTH_LONG).show()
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
                    onProviderChange = controller.settings::setProvider,
                    onSaveDeepSeek = { key, baseUrl, model, vision ->
                        if (key.isNotBlank()) controller.settings.setDeepSeekKey(key)
                        controller.settings.setDeepSeekBaseUrl(baseUrl)
                        controller.settings.setDeepSeekModel(model)
                        controller.settings.setDeepSeekVision(vision)
                    },
                    onLocalContextChange = controller.settings::setLocalContextSize,
                    onLocalThreadsChange = controller.settings::setLocalThreads,
                    onLocalMaxTokensChange = controller.settings::setLocalMaxTokens,
                    onAiMaxStepsChange = controller.settings::setAiMaxSteps,
                    onImportModel = controller::importLocalModel,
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
        if (!dictating) freefall.backgroundSince.value = System.currentTimeMillis()
        super.onStop()
    }

    override fun onDestroy() {
        speechHandler.removeCallbacks(speechTimeout)
        speechRecognizer?.destroy()
        speechRecognizer = null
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
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            dictating = true
            speechPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        beginSpeechRecognition()
    }

    private fun beginSpeechRecognition() {
        speechHandler.removeCallbacks(speechTimeout)
        speechRecognizer?.destroy()
        speechRecognizer = null
        triedRecognizers.clear()
        candidateComponents = recognitionServices()
        candidateIndex = 0
        dictating = true
        val defaultComponent = defaultRecognitionComponent()
        if (SpeechRecognizer.isRecognitionAvailable(this) && startRecognizer(null)) {
            defaultComponent?.let { triedRecognizers += it.flattenToShortString() }
        } else if (!startNextRecognizer()) {
            dictating = false
            toastNoRecognizer()
        }
    }

    private fun recognitionServices(): List<ComponentName> =
        runCatching {
            packageManager
                .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
                .mapNotNull { it.serviceInfo }
                .filter { it.exported }
                .sortedBy { service ->
                    when {
                        service.packageName == "io.github.jackwener.dsh" -> 0
                        service.permission.isNullOrEmpty() -> 1
                        else -> 2
                    }
                }.mapNotNull { ComponentName(it.packageName, it.name) }
        }.getOrDefault(emptyList())

    private fun defaultRecognitionComponent(): ComponentName? =
        runCatching {
            Settings.Secure.getString(contentResolver, "voice_recognition_service")
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let(ComponentName::unflattenFromString)

    private fun startNextRecognizer(): Boolean {
        speechHandler.removeCallbacks(speechTimeout)
        speechRecognizer?.destroy()
        speechRecognizer = null
        while (candidateIndex < candidateComponents.size) {
            val component = candidateComponents[candidateIndex++]
            if (!triedRecognizers.add(component.flattenToShortString())) continue
            if (startRecognizer(component)) return true
        }
        dictating = false
        return false
    }

    private fun startRecognizer(component: ComponentName?): Boolean {
        val recognizer =
            try {
                if (component == null) {
                    SpeechRecognizer.createSpeechRecognizer(this)
                } else {
                    SpeechRecognizer.createSpeechRecognizer(this, component)
                }
            } catch (_: Exception) {
                null
            } ?: return false
        speechRecognizer = recognizer
        recognizerReady = false
        recognizer.setRecognitionListener(recognitionListener)
        val intent =
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "zh-CN")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "想让 Freefall 在手机上做什么？")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
        return try {
            recognizer.startListening(intent)
            speechHandler.postDelayed(speechTimeout, RECOGNIZER_START_TIMEOUT_MS)
            true
        } catch (_: Exception) {
            recognizer.destroy()
            if (speechRecognizer === recognizer) speechRecognizer = null
            false
        }
    }

    private fun onRecognizerUnavailable() {
        speechHandler.removeCallbacks(speechTimeout)
        if (startNextRecognizer()) return
        dictating = false
        toastNoRecognizer()
    }

    private fun toastNoRecognizer() {
        Toast.makeText(
            this,
            "系统语音识别服务不可用。请使用输入法键盘上的语音输入，或在系统设置中更换语音识别服务。",
            Toast.LENGTH_LONG,
        ).show()
    }

    private fun speechErrorText(error: Int): String =
        when (error) {
            SpeechRecognizer.ERROR_AUDIO -> "录音出错，请重试。"
            SpeechRecognizer.ERROR_CLIENT -> "语音识别客户端出错，请重试。"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "没有麦克风权限，无法使用语音输入。"
            SpeechRecognizer.ERROR_NETWORK -> "语音识别需要网络连接。"
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "语音识别网络超时。"
            SpeechRecognizer.ERROR_NO_MATCH -> "没有听清，请重试。"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "语音识别服务正忙，请稍后再试。"
            SpeechRecognizer.ERROR_SERVER -> "语音识别服务出错，请稍后再试。"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "没有检测到语音，请重试。"
            else -> "语音识别失败（$error）。"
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
        private const val RECOGNIZER_START_TIMEOUT_MS = 4000L
    }
}
