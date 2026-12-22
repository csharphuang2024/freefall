@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.colonelpanic8.freefall.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.colonelpanic8.freefall.auth.ChatGptAccount
import io.github.colonelpanic8.freefall.control.ScreenControlStatus
import io.github.colonelpanic8.freefall.control.ScreenRouteStatus
import io.github.colonelpanic8.freefall.data.AiProvider
import io.github.colonelpanic8.freefall.data.FreefallSettings
import io.github.colonelpanic8.freefall.data.ModelImportState
import io.github.colonelpanic8.freefall.data.OverlayRestMode
import io.github.colonelpanic8.freefall.data.SettingsSnapshot
import io.github.colonelpanic8.freefall.data.ThemeMode

internal fun Context.openOverlayPermissionSettings() {
    try {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:$packageName".toUri()))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, "请在系统设置中允许 Freefall 显示在其他应用上层。", Toast.LENGTH_LONG).show()
    }
}

@Composable
internal fun SettingsSheet(
    settings: SettingsSnapshot,
    account: ChatGptAccount?,
    screenControl: ScreenControlStatus,
    canDrawOverlay: Boolean,
    shizukuSupported: Boolean,
    modelImport: ModelImportState,
    onDismiss: () -> Unit,
    onProviderChange: (AiProvider) -> Unit,
    onSaveDeepSeek: (String, String, String, Boolean) -> Unit,
    onLocalContextChange: (Int) -> Unit,
    onLocalThreadsChange: (Int) -> Unit,
    onLocalMaxTokensChange: (Int) -> Unit,
    onAiMaxStepsChange: (Int) -> Unit,
    onImportModel: (Uri) -> Unit,
    onEffortChange: (String) -> Unit,
    onPreferredRouteChange: (String) -> Unit,
    onRequestShizuku: () -> Unit,
    onRestartShizuku: () -> Unit,
    onRefreshRoutes: () -> Unit,
    onSavePortal: (Int, String) -> Unit,
    onFloatingPillChange: (Boolean) -> Unit,
    onRestModeChange: (OverlayRestMode) -> Unit,
    onTapFeedbackChange: (Boolean) -> Unit,
    onShowInkChange: (Boolean) -> Unit,
    onClearOnStopChange: (Boolean) -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    onSignOut: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var portalPortText by remember(settings.portalPort) { mutableStateOf(settings.portalPort.toString()) }
    var portalTokenText by remember { mutableStateOf("") }
    var showPortalEditor by remember { mutableStateOf(false) }

    var deepSeekKeyText by remember { mutableStateOf("") }
    var deepSeekBaseText by remember(settings.deepSeekBaseUrl) { mutableStateOf(settings.deepSeekBaseUrl) }
    var deepSeekModelText by remember(settings.deepSeekModel) { mutableStateOf(settings.deepSeekModel) }
    var deepSeekVision by remember(settings.deepSeekVision) { mutableStateOf(settings.deepSeekVision) }

    var localContextText by remember(settings.localContextSize) { mutableStateOf(settings.localContextSize.toString()) }
    var localThreadsText by remember(settings.localThreads) { mutableStateOf(settings.localThreads.toString()) }
    var localMaxTokensText by remember(settings.localMaxTokens) { mutableStateOf(settings.localMaxTokens.toString()) }
    var maxStepsText by remember(settings.aiMaxSteps) { mutableStateOf(settings.aiMaxSteps.toString()) }

    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) onImportModel(uri)
        }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("设置", style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onDismiss) { Text("完成") }
            }

            // 1. AI engine & provider configuration
            SectionLabel("AI 引擎", trailing = "选择控制手机的模型")
            SegmentedRow(
                options =
                    listOf(
                        AiProvider.CHATGPT.name to "ChatGPT",
                        AiProvider.DEEPSEEK.name to "DeepSeek",
                        AiProvider.LOCAL_GGUF.name to "本地 GGUF",
                    ),
                selected = settings.provider.name,
                onSelect = { value ->
                    val provider = AiProvider.valueOf(value)
                    onProviderChange(provider)
                    Toast.makeText(
                        context,
                        "已切换为 ${providerSummary(settings.copy(provider = provider))}，下次会话生效",
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            )
            Text(
                text = "当前生效：${providerSummary(settings)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "切换引擎或修改模型配置会自动结束当前会话，新配置从下一次会话开始生效。语音输入使用 DeepSeek 语音识别（需要填写 DeepSeek API Key）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            when (settings.provider) {
                AiProvider.CHATGPT -> {
                    SectionLabel("推理强度", trailing = "下次会话生效")
                    SegmentedRow(
                        options = FreefallSettings.EFFORTS.map { it to effortLabel(it) },
                        selected = settings.effort,
                        onSelect = onEffortChange,
                    )
                    BorderedCard {
                        if (account != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(account.description, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "ChatGPT 订阅 · Skydive WebRTC",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                OutlinedButton(
                                    onClick = onSignOut,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                ) {
                                    Text("退出登录")
                                }
                            }
                        } else {
                            Text(
                                "尚未登录 ChatGPT，请先在主页使用设备码登录。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                AiProvider.DEEPSEEK -> {
                    BorderedCard {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("DeepSeek API 配置", style = MaterialTheme.typography.titleMedium)
                            OutlinedTextField(
                                value = deepSeekKeyText,
                                onValueChange = { deepSeekKeyText = it },
                                label = { Text(if (settings.hasDeepSeekKey) "API Key（已保存，留空不修改）" else "DeepSeek API Key") },
                                placeholder = { Text("sk-…") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = deepSeekBaseText,
                                onValueChange = { deepSeekBaseText = it },
                                label = { Text("接口地址") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = deepSeekModelText,
                                onValueChange = { deepSeekModelText = it },
                                label = { Text("模型名称") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        deepSeekBaseText = "https://api.deepseek.com"
                                        deepSeekModelText = "deepseek-chat"
                                    },
                                    modifier = Modifier.heightIn(min = 36.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                ) {
                                    Text("deepseek-chat", style = MaterialTheme.typography.labelMedium)
                                }
                                OutlinedButton(
                                    onClick = {
                                        deepSeekBaseText = "https://api.deepseek.com"
                                        deepSeekModelText = "deepseek-reasoner"
                                    },
                                    modifier = Modifier.heightIn(min = 36.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                ) {
                                    Text("deepseek-reasoner", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("发送屏幕截图", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "仅当所填接口/模型支持图片输入时开启；DeepSeek 官方文本模型请保持关闭。",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(checked = deepSeekVision, onCheckedChange = { deepSeekVision = it })
                            }
                            Button(
                                onClick = {
                                    onSaveDeepSeek(deepSeekKeyText, deepSeekBaseText, deepSeekModelText, deepSeekVision)
                                    deepSeekKeyText = ""
                                    Toast.makeText(context, "已保存 DeepSeek 配置", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                            ) {
                                Text("保存 DeepSeek 配置")
                            }
                            Text(
                                "提示：接口兼容 OpenAI /chat/completions 格式，也可填写其他兼容服务地址。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                AiProvider.LOCAL_GGUF -> {
                    BorderedCard {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("本地 GGUF 模型", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (settings.localModelName.isBlank()) {
                                    "尚未导入模型"
                                } else {
                                    "当前模型：${settings.localModelName}"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (settings.localModelName.isBlank()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            )
                            when (modelImport) {
                                ModelImportState.Idle -> Unit
                                is ModelImportState.Busy -> {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                        Text(
                                            modelImport.progress?.let { "正在导入模型… ${(it * 100).toInt()}%" } ?: "正在导入模型…",
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    }
                                }

                                is ModelImportState.Done -> {
                                    Text("已导入：${modelImport.name}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                                }

                                is ModelImportState.Failed -> {
                                    Text("导入失败：${modelImport.message}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                                }
                            }
                            Button(
                                onClick = { picker.launch(arrayOf("*/*")) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                            ) {
                                Text("选择 GGUF 模型文件")
                            }
                            Text(
                                "选择 .gguf 文件后会复制到应用私有目录（大文件需要几十秒），之后即可离线加载。内置 llama.cpp 为文本推理，通过界面控件树理解屏幕；推荐 Qwen3 等支持中文和 JSON 输出的指令模型。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = localContextText,
                                    onValueChange = { localContextText = it.filter(Char::isDigit).take(5) },
                                    label = { Text("上下文长度") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = localThreadsText,
                                    onValueChange = { localThreadsText = it.filter(Char::isDigit).take(2) },
                                    label = { Text("CPU 线程") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            OutlinedTextField(
                                value = localMaxTokensText,
                                onValueChange = { localMaxTokensText = it.filter(Char::isDigit).take(4) },
                                label = { Text("最大回复 Token（64-4096）") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = {
                                    localContextText.toIntOrNull()?.let(onLocalContextChange)
                                    localThreadsText.toIntOrNull()?.let(onLocalThreadsChange)
                                    localMaxTokensText.toIntOrNull()?.let(onLocalMaxTokensChange)
                                    localContextText = settings.localContextSize.toString()
                                    Toast.makeText(context, "已保存本地模型参数", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                            ) {
                                Text("保存本地模型参数")
                            }
                        }
                    }
                }
            }

            if (settings.provider != AiProvider.CHATGPT) {
                SectionLabel("AI 会话")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = maxStepsText,
                        onValueChange = { maxStepsText = it.filter(Char::isDigit).take(2) },
                        label = { Text("最大操作步数（1-20）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            maxStepsText.toIntOrNull()?.let(onAiMaxStepsChange)
                            maxStepsText = settings.aiMaxSteps.toString()
                            Toast.makeText(context, "已保存", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.heightIn(min = 52.dp),
                    ) {
                        Text("保存")
                    }
                }
            }

            // 2. Screen control
            SectionLabel("屏幕控制")
            val primaryBackend = settings.backends.firstOrNull() ?: "shizuku"
            SegmentedRow(
                options = listOf("shizuku" to "优先 Shizuku", "portal" to "优先 Portal"),
                selected = primaryBackend,
                onSelect = onPreferredRouteChange,
            )

            BorderedCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    screenControl.routes.forEachIndexed { index, route ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        RouteStatusRow(route)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (shizukuSupported) {
                            OutlinedButton(
                                onClick = onRequestShizuku,
                                modifier = Modifier.weight(1f).heightIn(min = 40.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                Text("允许 Shizuku", style = MaterialTheme.typography.labelLarge)
                            }
                            OutlinedButton(
                                onClick = onRestartShizuku,
                                modifier = Modifier.heightIn(min = 40.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                Text("重启", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        OutlinedButton(
                            onClick = { showPortalEditor = !showPortalEditor },
                            modifier = Modifier.heightIn(min = 40.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Text("Portal", style = MaterialTheme.typography.labelLarge)
                        }
                    }

                    if (showPortalEditor) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text(
                            "本地 Portal 服务 (127.0.0.1)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = portalPortText,
                                onValueChange = { portalPortText = it.filter(Char::isDigit).take(5) },
                                label = { Text("端口") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(0.35f),
                            )
                            OutlinedTextField(
                                value = portalTokenText,
                                onValueChange = { portalTokenText = it },
                                label = { Text(if (settings.hasPortalToken) "替换令牌" else "Bearer 令牌") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.weight(0.65f),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = onRefreshRoutes) { Text("测试") }
                            Button(
                                onClick = {
                                    val port = portalPortText.toIntOrNull()?.coerceIn(1, 65535) ?: settings.portalPort
                                    onSavePortal(port, portalTokenText)
                                    portalTokenText = ""
                                    showPortalEditor = false
                                    onRefreshRoutes()
                                },
                                modifier = Modifier.heightIn(min = 40.dp),
                            ) {
                                Text("保存 Portal")
                            }
                        }
                    }
                }
            }

            // 3. Overlay
            SectionLabel("屏幕标注悬浮层")
            BorderedCard {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("显示在其他应用上层", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (canDrawOverlay) "已授权 — 标注与悬浮球可用" else "显示标注和悬浮控制球需要此权限",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!canDrawOverlay && Build.VERSION.SDK_INT >= 26) {
                            TextButton(onClick = { context.openOverlayPermissionSettings() }) { Text("允许") }
                        } else {
                            LeadGlyph(LeadGlyphKind.FILLED, MaterialTheme.colorScheme.primary)
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    SettingSwitchRow(
                        title = "悬浮控制球",
                        subtitle = "覆盖在其他应用上的可拖动快捷控制",
                        checked = settings.floatingPill,
                        onCheckedChange = onFloatingPillChange,
                    )
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("收起形态", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "悬浮球闲置 4 秒后的显示方式",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Box(Modifier.fillMaxWidth(0.45f)) {
                            SegmentedRow(
                                options = listOf("BEAD" to "圆点", "PILL" to "胶囊"),
                                selected = settings.restMode.name,
                                onSelect = { onRestModeChange(OverlayRestMode.valueOf(it)) },
                            )
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    SettingSwitchRow(
                        title = "显示点击反馈",
                        subtitle = "点击波纹和滑动轨迹",
                        checked = settings.tapFeedback,
                        onCheckedChange = onTapFeedbackChange,
                    )
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    SettingSwitchRow(
                        title = "显示标注",
                        subtitle = "隐藏屏幕上的标注，但不清除它们",
                        checked = settings.showInk,
                        onCheckedChange = onShowInkChange,
                    )
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    SettingSwitchRow(
                        title = "停止时清除标注",
                        subtitle = "会话结束时移除屏幕上的标记",
                        checked = settings.clearOnStop,
                        onCheckedChange = onClearOnStopChange,
                    )
                }
            }

            // 4. Appearance
            SectionLabel("外观")
            SegmentedRow(
                options = listOf("SYSTEM" to "跟随系统", "LIGHT" to "浅色", "DARK" to "深色"),
                selected = settings.themeMode.name,
                onSelect = { onThemeModeChange(ThemeMode.valueOf(it)) },
            )

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
internal fun SectionLabel(
    title: String,
    trailing: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (trailing != null) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun BorderedCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Box(Modifier.padding(14.dp)) { content() }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
                .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun RouteStatusRow(route: ScreenRouteStatus) {
    val extra = LocalFreefallColors.current
    val (glyph, color) =
        when (route.health) {
            ScreenRouteStatus.Health.READY -> LeadGlyphKind.FILLED to MaterialTheme.colorScheme.primary
            ScreenRouteStatus.Health.SETUP_NEEDED -> LeadGlyphKind.RING to extra.amber
            ScreenRouteStatus.Health.ERROR -> LeadGlyphKind.FILLED to MaterialTheme.colorScheme.error
        }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LeadGlyph(glyph, color)
        Column(Modifier.weight(1f)) {
            Text(route.label, style = MaterialTheme.typography.titleMedium)
            Text(route.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun SegmentedRow(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.surfaceContainerLowest)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
                .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 36.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (isSelected) colors.primaryContainer else colors.surfaceContainerLowest)
                        .clickable { onSelect(value) }
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isSelected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}
