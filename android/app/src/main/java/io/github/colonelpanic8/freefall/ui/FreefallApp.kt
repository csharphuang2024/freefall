package io.github.colonelpanic8.freefall.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.colonelpanic8.freefall.SessionUiState
import io.github.colonelpanic8.freefall.auth.ChatGptAccount
import io.github.colonelpanic8.freefall.auth.SignInState
import io.github.colonelpanic8.freefall.control.ScreenControlStatus
import io.github.colonelpanic8.freefall.data.AiProvider
import io.github.colonelpanic8.freefall.data.FreefallSettings
import io.github.colonelpanic8.freefall.data.ModelImportState
import io.github.colonelpanic8.freefall.data.OverlayRestMode
import io.github.colonelpanic8.freefall.data.SettingsSnapshot
import io.github.colonelpanic8.freefall.data.ThemeMode
import io.github.colonelpanic8.freefall.skydive.SessionPhase
import io.github.colonelpanic8.freefall.ui.VoiceState

internal fun providerLabel(provider: AiProvider): String =
    when (provider) {
        AiProvider.CHATGPT -> "ChatGPT"
        AiProvider.DEEPSEEK -> "DeepSeek API"
        AiProvider.LOCAL_GGUF -> "本地 GGUF"
    }

internal fun providerReady(
    settings: SettingsSnapshot,
    account: ChatGptAccount?,
): Boolean =
    when (settings.provider) {
        AiProvider.CHATGPT -> account != null
        AiProvider.DEEPSEEK -> settings.hasDeepSeekKey && settings.deepSeekBaseUrl.isNotBlank() && settings.deepSeekModel.isNotBlank()
        AiProvider.LOCAL_GGUF -> settings.localModelPath.isNotBlank()
    }

internal fun effortLabel(effort: String): String = FreefallSettings.EFFORT_LABELS[effort] ?: effort

internal fun providerSummary(settings: SettingsSnapshot): String =
    when (settings.provider) {
        AiProvider.CHATGPT -> "ChatGPT · ${effortLabel(settings.effort)}"
        AiProvider.DEEPSEEK -> "DeepSeek API · ${settings.deepSeekModel.ifBlank { "未填写模型" }}"
        AiProvider.LOCAL_GGUF -> "本地 GGUF · ${settings.localModelName.ifBlank { "未选择模型" }}"
    }

@Composable
internal fun FreefallApp(
    session: SessionUiState,
    settings: SettingsSnapshot,
    account: ChatGptAccount?,
    signInState: SignInState,
    screenControl: ScreenControlStatus,
    canDrawOverlay: Boolean,
    shizukuSupported: Boolean,
    settingsOpen: Boolean,
    modelImport: ModelImportState,
    voiceState: VoiceState,
    onOpenSettings: () -> Unit,
    onCloseSettings: () -> Unit,
    onStartSignIn: () -> Unit,
    onCancelSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onRequestShizuku: () -> Unit,
    onRestartShizuku: () -> Unit,
    onRefreshRoutes: () -> Unit,
    onSavePortal: (Int, String) -> Unit,
    onProviderChange: (AiProvider) -> Unit,
    onSaveDeepSeek: (String, String, String, Boolean) -> Unit,
    onLocalContextChange: (Int) -> Unit,
    onLocalThreadsChange: (Int) -> Unit,
    onLocalMaxTokensChange: (Int) -> Unit,
    onAiMaxStepsChange: (Int) -> Unit,
    onImportModel: (Uri) -> Unit,
    onLiveMicChange: (Boolean) -> Unit,
    onEffortChange: (String) -> Unit,
    onPreferredRouteChange: (String) -> Unit,
    onFloatingPillChange: (Boolean) -> Unit,
    onRestModeChange: (OverlayRestMode) -> Unit,
    onTapFeedbackChange: (Boolean) -> Unit,
    onShowInkChange: (Boolean) -> Unit,
    onClearOnStopChange: (Boolean) -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    onSubmit: (String?) -> Unit,
    onDictate: () -> Unit,
    onResume: () -> Unit,
    onEndSession: () -> Unit,
    onDismissError: () -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    val readyProvider = providerReady(settings, account)
    val ready = readyProvider && (settings.provider != AiProvider.CHATGPT || screenControl.ready)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            FreefallTopBar(
                session = session,
                onOpenSettings = onOpenSettings,
            )
        },
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding()
                    .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 560.dp).fillMaxSize(),
            ) {
                Column(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    session.errorBanner?.let { error ->
                        ErrorBanner(message = error, onDismiss = onDismissError)
                    }

                    if (session.active) {
                        ActiveSessionContent(session = session, engineLabel = providerSummary(settings), screenless = session.screenless)
                    } else {
                        ReadyAndSetupContent(
                            settings = settings,
                            account = account,
                            signInState = signInState,
                            screenControl = screenControl,
                            canDrawOverlay = canDrawOverlay,
                            shizukuSupported = shizukuSupported,
                            lastReply = session.latestReply,
                            lastSummary = session.lastResult?.summary,
                            onStartSignIn = onStartSignIn,
                            onCancelSignIn = onCancelSignIn,
                            onRequestShizuku = onRequestShizuku,
                            onOpenSettings = onOpenSettings,
                            onLiveMicChange = onLiveMicChange,
                            onPickSuggestion = { draft = it },
                        )
                    }
                }

                // Bottom controls & composer
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (session.active) {
                        val extra = LocalFreefallColors.current
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = onEndSession,
                                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(containerColor = extra.danger, contentColor = Color.White),
                            ) {
                                LeadGlyph(LeadGlyphKind.SQUARE, Color.White)
                                Spacer(Modifier.width(8.dp))
                                Text("结束 Freefall", style = MaterialTheme.typography.labelLarge)
                            }
                            Button(
                                onClick = onResume,
                                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                                shape = CircleShape,
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("继续", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    } else if (ready && settings.provider == AiProvider.CHATGPT && settings.liveMic && draft.isBlank()) {
                        Button(
                            onClick = { onSubmit(null) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            shape = CircleShape,
                        ) {
                            LeadGlyph(LeadGlyphKind.FILLED, MaterialTheme.colorScheme.onPrimary)
                            Spacer(Modifier.width(10.dp))
                            Text("开始监听", style = MaterialTheme.typography.titleMedium)
                        }
                    }

                    when (val voice = voiceState) {
                        is VoiceState.Recording -> VoiceStatusCard(voice)
                        VoiceState.Transcribing -> VoiceTranscribingCard()
                        VoiceState.Idle -> Unit
                    }

                    if (session.active || ready || voiceState !is VoiceState.Idle) {
                        ComposerBar(
                            draft = draft,
                            onDraftChange = { draft = it },
                            placeholder = if (session.active) "继续追问…" else if (settings.provider == AiProvider.CHATGPT) "输入请求…" else "输入指令，例如：打开设置并关闭蓝牙…",
                            onSend = {
                                val text = draft.trim()
                                if (text.isNotEmpty()) {
                                    draft = ""
                                    onSubmit(text)
                                }
                            },
                            onDictate = onDictate,
                            voiceState = voiceState,
                        )
                    }
                }
            }
        }
    }

    if (settingsOpen) {
        SettingsSheet(
            settings = settings,
            account = account,
            screenControl = screenControl,
            canDrawOverlay = canDrawOverlay,
            shizukuSupported = shizukuSupported,
            modelImport = modelImport,
            onDismiss = onCloseSettings,
            onProviderChange = onProviderChange,
            onSaveDeepSeek = onSaveDeepSeek,
            onLocalContextChange = onLocalContextChange,
            onLocalThreadsChange = onLocalThreadsChange,
            onLocalMaxTokensChange = onLocalMaxTokensChange,
            onAiMaxStepsChange = onAiMaxStepsChange,
            onImportModel = onImportModel,
            onEffortChange = onEffortChange,
            onPreferredRouteChange = onPreferredRouteChange,
            onRequestShizuku = onRequestShizuku,
            onRestartShizuku = onRestartShizuku,
            onRefreshRoutes = onRefreshRoutes,
            onSavePortal = onSavePortal,
            onFloatingPillChange = onFloatingPillChange,
            onRestModeChange = onRestModeChange,
            onTapFeedbackChange = onTapFeedbackChange,
            onShowInkChange = onShowInkChange,
            onClearOnStopChange = onClearOnStopChange,
            onThemeModeChange = onThemeModeChange,
            onSignOut = onSignOut,
        )
    }
}

@Composable
private fun FreefallTopBar(
    session: SessionUiState,
    onOpenSettings: () -> Unit,
) {
    val extra = LocalFreefallColors.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        FreefallWordmark()
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (session.active) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        LeadGlyph(
                            kind = if (session.phase == SessionPhase.CONNECTING) LeadGlyphKind.SPINNER else LeadGlyphKind.FILLED,
                            color = extra.amber,
                        )
                        Text(
                            text =
                                when {
                                    session.phase == SessionPhase.CONNECTING -> "正在连接"
                                    session.screenless -> "纯对话"
                                    else -> "已暂停"
                                },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                }
            }
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    Icons.Filled.Settings,
                    contentDescription = "设置",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ReadyAndSetupContent(
    settings: SettingsSnapshot,
    account: ChatGptAccount?,
    signInState: SignInState,
    screenControl: ScreenControlStatus,
    canDrawOverlay: Boolean,
    shizukuSupported: Boolean,
    lastReply: String?,
    lastSummary: String?,
    onStartSignIn: () -> Unit,
    onCancelSignIn: () -> Unit,
    onRequestShizuku: () -> Unit,
    onOpenSettings: () -> Unit,
    onLiveMicChange: (Boolean) -> Unit,
    onPickSuggestion: (String) -> Unit,
) {
    val context = LocalContext.current
    val extra = LocalFreefallColors.current
    val colors = MaterialTheme.colorScheme
    val readyProvider = providerReady(settings, account)

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StatusChip(
            label =
                if (settings.provider == AiProvider.CHATGPT && account != null) {
                    account.plan?.let { "ChatGPT ${it.replaceFirstChar(Char::uppercase)}" } ?: "ChatGPT"
                } else {
                    providerLabel(settings.provider)
                },
            active = readyProvider,
            accent = if (readyProvider) colors.primary else extra.amber,
            onClick = { if (settings.provider == AiProvider.CHATGPT && account == null) onStartSignIn() else onOpenSettings() },
        )
        StatusChip(
            label = screenControl.activeRoute?.label ?: "屏幕控制",
            active = screenControl.ready,
            accent = if (screenControl.ready) colors.primary else extra.amber,
            onClick = {
                if (!screenControl.ready && shizukuSupported) onRequestShizuku() else onOpenSettings()
            },
        )
        StatusChip(
            label = if (canDrawOverlay) "悬浮层已开" else "悬浮层未开",
            active = canDrawOverlay,
            accent = if (canDrawOverlay) colors.primary else colors.onSurfaceVariant,
            onClick = {
                if (!canDrawOverlay && Build.VERSION.SDK_INT >= 26) context.openOverlayPermissionSettings() else onOpenSettings()
            },
        )
    }

    BorderedCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LeadGlyph(
                if (readyProvider) LeadGlyphKind.FILLED else LeadGlyphKind.RING,
                if (readyProvider) colors.primary else extra.amber,
            )
            Column(Modifier.weight(1f)) {
                Text("当前使用引擎", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                Text(providerSummary(settings), style = MaterialTheme.typography.titleMedium)
            }
            Text(
                if (readyProvider) "已生效" else "未配置",
                style = MaterialTheme.typography.labelMedium,
                color = if (readyProvider) colors.primary else extra.amber,
            )
        }
    }

    if (!readyProvider) {
        ProviderSetupCard(
            settings = settings,
            signInState = signInState,
            onStartSignIn = onStartSignIn,
            onCancelSignIn = onCancelSignIn,
            onOpenSettings = onOpenSettings,
        )
    } else if (!screenControl.ready) {
        BorderedCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (settings.provider == AiProvider.CHATGPT) "启用屏幕控制" else "（可选）启用屏幕控制",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    if (settings.provider == AiProvider.CHATGPT) {
                        "Freefall 使用 Shizuku（推荐）或本地 Portal 来读取屏幕并执行点击。"
                    } else {
                        "不启用也能纯文字或语音对话，并可按应用名打开应用；要让 AI 看屏幕、点击和滑动，请启用 Shizuku（推荐）或本地 Portal。"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (shizukuSupported) {
                        Button(onClick = onRequestShizuku, shape = CircleShape, modifier = Modifier.heightIn(min = 40.dp)) {
                            Text("允许 Shizuku")
                        }
                    }
                    OutlinedButton(
                        onClick = onOpenSettings,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, colors.outlineVariant),
                        modifier = Modifier.heightIn(min = 40.dp),
                    ) {
                        Text("配置 Portal")
                    }
                }
            }
        }
    }

    // Live mic + Overlay summary card
    BorderedCard {
        Column {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .toggleable(value = settings.liveMic, role = Role.Switch, onValueChange = onLiveMicChange)
                        .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(DictateIcon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(22.dp))
                Column(Modifier.weight(1f)) {
                    Text("实时麦克风与后台语音", style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            settings.provider == AiProvider.CHATGPT && settings.liveMic -> "在任何应用中直接说话发出请求（ChatGPT 实时语音）"
                            settings.provider == AiProvider.CHATGPT -> "用文字或语音识别输入请求"
                            settings.liveMic -> "会话期间最小化应用后仍可说话，静音后自动识别发送（使用 DeepSeek 语音识别，需要 API Key）"
                            else -> "用文字或右下角语音按钮输入"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                Switch(checked = settings.liveMic, onCheckedChange = null)
            }
            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = colors.outlineVariant)
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FreefallMark(size = 22.dp)
                Column(Modifier.weight(1f)) {
                    Text("屏幕标注悬浮层", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (canDrawOverlay) {
                            if (settings.floatingPill) "标注、点击波纹与悬浮控制球" else "标注与点击波纹"
                        } else {
                            "回复显示在 Freefall 和通知中"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                if (!canDrawOverlay && Build.VERSION.SDK_INT >= 26) {
                    TextButton(onClick = { context.openOverlayPermissionSettings() }) { Text("允许") }
                } else {
                    Text(
                        if (settings.provider == AiProvider.CHATGPT) effortLabel(settings.effort) else providerLabel(settings.provider),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                        modifier =
                            Modifier
                                .clip(CircleShape)
                                .border(1.dp, colors.outlineVariant, CircleShape)
                                .clickable(onClick = onOpenSettings)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }

    if (readyProvider && screenControl.ready) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf("解释当前屏幕", "打开时钟", "指出 Wi-Fi 设置").forEach { sample ->
                Surface(
                    onClick = { onPickSuggestion(sample) },
                    shape = CircleShape,
                    color = colors.surfaceContainerLowest,
                    border = BorderStroke(1.dp, colors.outlineVariant),
                ) {
                    Text(
                        text = sample,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurface,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }

    if (!lastReply.isNullOrBlank()) {
        ReplyCard(reply = lastReply, label = "上次回复")
    }
    if (!lastSummary.isNullOrBlank()) {
        Text(
            text = lastSummary,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        )
    }
}

@Composable
private fun ProviderSetupCard(
    settings: SettingsSnapshot,
    signInState: SignInState,
    onStartSignIn: () -> Unit,
    onCancelSignIn: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    when (settings.provider) {
        AiProvider.CHATGPT -> {
            SignInCard(
                signInState = signInState,
                onStartSignIn = onStartSignIn,
                onCancelSignIn = onCancelSignIn,
            )
        }

        AiProvider.DEEPSEEK -> {
            BorderedCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("配置 DeepSeek API", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "在设置中填写 DeepSeek API Key、接口地址和模型名称，即可使用 DeepSeek 控制手机。DeepSeek 为文本模型，Freefall 会通过界面控件树让它理解屏幕。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onOpenSettings,
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text("打开设置配置 DeepSeek", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        AiProvider.LOCAL_GGUF -> {
            BorderedCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("配置本地 GGUF 模型", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "在设置中选择手机上的 .gguf 模型文件并导入，即可完全离线运行本地模型。内置 llama.cpp，无需启动其他服务。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onOpenSettings,
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text("打开设置选择 GGUF 模型", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun SignInCard(
    signInState: SignInState,
    onStartSignIn: () -> Unit,
    onCancelSignIn: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    BorderedCard {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("使用 ChatGPT 登录", style = MaterialTheme.typography.titleMedium)
            when (signInState) {
                SignInState.Idle -> {
                    Text(
                        "Freefall 通过您的 ChatGPT 订阅直接连接 OpenAI Skydive。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                    Button(
                        onClick = onStartSignIn,
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text("使用设备码登录", style = MaterialTheme.typography.labelLarge)
                    }
                }

                SignInState.Requesting -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("正在请求登录码…", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                is SignInState.Waiting -> {
                    Text(
                        "在浏览器中输入此一次性验证码以批准 Freefall：",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = colors.surfaceContainerLowest,
                        border = BorderStroke(1.dp, colors.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SelectionContainer {
                            Text(
                                text = signInState.userCode,
                                style = DeviceCodeTextStyle,
                                color = colors.onSurface,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { copyText(context, signInState.userCode, "登录码") },
                            shape = CircleShape,
                            border = BorderStroke(1.dp, colors.outlineVariant),
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                        ) {
                            Text("复制验证码")
                        }
                        Button(
                            onClick = {
                                copyText(context, signInState.userCode, "登录码")
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, signInState.verificationUrl.toUri()))
                                }
                            },
                            shape = CircleShape,
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                        ) {
                            Text("打开浏览器")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Text("等待批准…", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        }
                        TextButton(onClick = onCancelSignIn) { Text("取消") }
                    }
                }

                is SignInState.Failed -> {
                    Text(signInState.message, style = MaterialTheme.typography.bodyMedium, color = colors.error)
                    Button(
                        onClick = onStartSignIn,
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    ) {
                        Text("重试")
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveSessionContent(
    session: SessionUiState,
    engineLabel: String,
    screenless: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    BorderedCard {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text =
                    when {
                        session.phase == SessionPhase.CONNECTING -> "正在连接…"
                        screenless -> "纯对话模式"
                        else -> "共享已暂停"
                    },
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                text = "当前引擎：$engineLabel",
                style = MaterialTheme.typography.labelMedium,
                color = colors.primary,
            )
            Text(
                text =
                    when {
                        session.phase == SessionPhase.CONNECTING -> session.statusLine.ifBlank { "正在连接…" }
                        screenless -> "未启用 Shizuku / Portal：AI 可以回答问题和按名称打开应用，但看不到屏幕，不能点击或滑动。"
                        else -> "当 Freefall 在前台时，AI 看不到屏幕也听不到您。点击“继续”或发送追问即可返回目标应用。"
                    },
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            if (session.phase != SessionPhase.CONNECTING && session.statusLine.isNotBlank()) {
                Text(
                    text = session.statusLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }

    session.latestReply?.takeIf { it.isNotBlank() }?.let { reply ->
        ReplyCard(reply = reply, label = "最新回复")
    }

    if (session.steps.isNotEmpty()) {
        var expanded by rememberSaveable { mutableStateOf(false) }
        BorderedCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "手机操作（${session.steps.size}）",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                    Icon(
                        if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                    )
                }
                if (expanded) {
                    HorizontalDivider(color = colors.outlineVariant)
                    session.steps.takeLast(30).forEach { step ->
                        Text(
                            text = "#${step.number} [${step.status}] ${step.detail}",
                            style = ActionLogTextStyle,
                            color = if (step.status == "ok") colors.onSurface else colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplyCard(
    reply: String,
    label: String,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var copied by remember(reply) { mutableStateOf(false) }
    BorderedCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = colors.primary)
                TextButton(
                    onClick = {
                        copyText(context, reply, "Freefall 回复")
                        copied = true
                    },
                ) {
                    Text(if (copied) "已复制" else "复制")
                }
            }
            SelectionContainer {
                Text(reply, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
            }
        }
    }
}

@Composable
private fun ErrorBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = colors.errorContainer,
        border = BorderStroke(1.dp, colors.error),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss) {
                Text("忽略", color = colors.onErrorContainer)
            }
        }
    }
}

@Composable
private fun StatusChip(
    label: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (active) colors.primaryContainer.copy(alpha = 0.45f) else colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
        modifier = Modifier.heightIn(min = 32.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            LeadGlyph(if (active) LeadGlyphKind.FILLED else LeadGlyphKind.RING, accent)
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ComposerBar(
    draft: String,
    onDraftChange: (String) -> Unit,
    placeholder: String,
    onSend: () -> Unit,
    onDictate: () -> Unit,
    voiceState: VoiceState,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = onDraftChange,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            placeholder = { Text(placeholder, color = colors.onSurfaceVariant) },
            maxLines = 3,
            shape = RoundedCornerShape(24.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSend() }),
            colors =
                OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = colors.surfaceContainerLowest,
                    unfocusedContainerColor = colors.surfaceContainerLowest,
                    focusedBorderColor = colors.primary,
                    unfocusedBorderColor = colors.outlineVariant,
                ),
        )
        val hasText = draft.isNotBlank()
        val recording = voiceState is VoiceState.Recording
        val transcribing = voiceState is VoiceState.Transcribing
        Surface(
            onClick = if (hasText) onSend else onDictate,
            enabled = !transcribing,
            shape = CircleShape,
            color =
                when {
                    recording -> colors.error
                    hasText -> colors.primary
                    else -> colors.surfaceContainerHigh
                },
            border = if (hasText || recording) null else BorderStroke(1.dp, colors.outlineVariant),
            modifier = Modifier.size(52.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                when {
                    transcribing -> {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = colors.primary)
                    }

                    recording -> {
                        Box(
                            modifier =
                                Modifier
                                    .size(16.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color.White),
                        )
                    }

                    hasText -> {
                        Icon(
                            imageVector = SendIcon,
                            contentDescription = "发送",
                            tint = colors.onPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    else -> {
                        Icon(
                            imageVector = DictateIcon,
                            contentDescription = "语音输入",
                            tint = colors.onSurface,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceStatusCard(state: VoiceState.Recording) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = colors.errorContainer,
        border = BorderStroke(1.dp, colors.error),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(colors.error))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = "正在录音  ${formatVoiceDuration(state.elapsedMs)}",
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onErrorContainer,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                    repeat(18) { index ->
                        val threshold = (index + 1) / 18f
                        val active = state.level >= threshold * 0.75f
                        Box(
                            modifier =
                                Modifier
                                    .width(4.dp)
                                    .height((6 + (index % 5) * 2).dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(if (active) colors.error else colors.onErrorContainer.copy(alpha = 0.25f)),
                        )
                    }
                }
                Text(
                    text = "再次点击右侧红色按钮停止并识别",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onErrorContainer,
                )
            }
        }
    }
}

@Composable
private fun VoiceTranscribingCard() {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            Text("正在识别语音…", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private fun formatVoiceDuration(elapsedMs: Long): String {
    val seconds = (elapsedMs / 1000).coerceAtLeast(0)
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

private fun copyText(
    context: Context,
    value: String,
    label: String,
) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
    Toast.makeText(context, "已复制$label", Toast.LENGTH_SHORT).show()
}
