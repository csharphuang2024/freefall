package io.github.colonelpanic8.freefall.ai

import android.graphics.Bitmap
import android.util.Base64
import io.github.colonelpanic8.freefall.auth.str
import io.github.colonelpanic8.freefall.data.AiProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import java.io.Closeable

/**
 * In-process replacement for the OpenAI Skydive WebRTC brain. It speaks the small subset of the
 * Skydive event protocol consumed by [io.github.colonelpanic8.freefall.skydive.SkydiveAgent]
 * while driving a chat-completions model (DeepSeek API or embedded llama.cpp) in a tool loop.
 */
internal class AiBridge(
    private val config: AiConfig,
    private val observe: suspend () -> AiObservation,
    private val waitUntilBackground: suspend () -> Unit = {},
    private val isVisible: () -> Boolean = { true },
    private val resolveApps: (String) -> List<LaunchableApp> = { emptyList() },
    private val launchApp: suspend (LaunchableApp) -> Boolean = { false },
    private val chatOnly: Boolean = false,
) : Closeable {
    val events = Channel<String>(Channel.UNLIMITED)
    private val inputs = Channel<String>(Channel.UNLIMITED)
    private val results = Channel<CommandResult>(Channel.UNLIMITED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val client: AiCompletionClient =
        when (config.provider) {
            AiProvider.DEEPSEEK -> {
                OpenAiCompatibleClient(
                    baseUrl = config.baseUrl,
                    apiKey = config.apiKey.orEmpty(),
                    model = config.model,
                    maxTokens = 2048,
                    vision = config.vision,
                )
            }

            AiProvider.LOCAL_GGUF -> LocalLlamaClient(config)

            else -> error("AiBridge 只支持 DeepSeek 或本地 GGUF 模式。")
        }

    @Volatile private var closed = false
    private var loopJob: Job? = null
    private var commandCounter = 0L
    private var latestUi: UiSnapshot? = null
    private var screenWidth = 0
    private var screenHeight = 0
    private var imageWidth = 0
    private var imageHeight = 0
    private val chatHistory = ArrayDeque<String>()

    fun start(goal: String) {
        inputs.trySend(goal)
        loopJob =
            scope.launch {
                try {
                    runLoop()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    emitError(error.message ?: "AI 会话发生异常。")
                }
            }
    }

    /** Handles events sent by SkydiveAgent in place of a WebRTC data channel. */
    fun onAgentSend(raw: String): Boolean {
        if (closed) return false
        val event = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return false
        when (event.str("type")) {
            "input.text.append" -> {
                val text = event.str("text").orEmpty()
                val eventId = event.str("event_id")
                if (eventId != null) {
                    emit(
                        buildJsonObject {
                            put("type", "input.accepted")
                            put("client_event_id", eventId)
                        },
                    )
                }
                if (text.isNotBlank()) inputs.trySend(text)
            }

            "computer.command.results" -> {
                val array = event["results"] as? JsonArray ?: return true
                for (entry in array) {
                    val item = entry as? JsonObject ?: continue
                    results.trySend(
                        CommandResult(
                            id = item.str("command_id").orEmpty(),
                            status = item.str("status").orEmpty(),
                            output = item.str("output"),
                        ),
                    )
                }
            }
        }
        return true
    }

    override fun close() {
        if (closed) return
        closed = true
        loopJob?.cancel()
        scope.cancel()
        runCatching { client.close() }
        events.close()
    }

    private fun emit(value: JsonObject) {
        events.trySend(value.toString())
    }

    private fun emitLabel(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        emit(
            buildJsonObject {
                put("type", "computer.label.updated")
                putJsonObject("label") { put("text", clean) }
            },
        )
    }

    private fun emitStatus(message: String) {
        emit(
            buildJsonObject {
                put("type", "ai.status")
                put("message", message)
            },
        )
    }

    private fun emitError(message: String) {
        emit(
            buildJsonObject {
                put("type", "error")
                putJsonObject("error") {
                    put("code", "ai_error")
                    put("message", message.take(500))
                }
            },
        )
    }

    private suspend fun runLoop() {
        var goal = inputs.receive()
        val history = ArrayDeque<String>()
        while (!closed && currentCoroutineContext().isActive) {
            while (true) {
                val next = inputs.tryReceive().getOrNull() ?: break
                if (next.isNotBlank()) {
                    goal = next
                    history.clear()
                }
            }
            val preempted = runTurn(goal, history)
            if (closed) return
            if (!preempted.isNullOrBlank()) {
                goal = preempted
                history.clear()
                continue
            }
            val next = inputs.receive()
            if (!closed) {
                goal = next
                history.clear()
            }
        }
    }

    /** Runs one user request. Returns a new user request if it arrived mid-turn, otherwise null. */
    private suspend fun runTurn(
        goal: String,
        history: ArrayDeque<String>,
    ): String? {
        if (chatOnly) {
            if (!closed) {
                val simpleApp = simpleOpenAppRequest(goal)
                if (simpleApp != null && launchApp(simpleApp)) {
                    delay(900)
                    emitLabel("已打开「${simpleApp.label}」。")
                    return null
                }
            }
            emitStatus(
                if (config.provider == AiProvider.LOCAL_GGUF) {
                    "本地模型正在思考（首次加载模型可能需要一会儿）…"
                } else {
                    "DeepSeek 正在思考…"
                },
            )
            val reply =
                try {
                    client.complete(AiPrompts.CHAT_ONLY_SYSTEM, buildChatUserPrompt(goal), null)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    emitError(error.message ?: "模型调用失败。")
                    return null
                }
            inputs.tryReceive().getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
            val text = extractChatText(reply)
            if (text.isNotBlank()) {
                chatHistory += "用户：${goal.take(600)}"
                chatHistory += "助手：${text.take(1200)}"
                while (chatHistory.size > 12) chatHistory.removeFirst()
                emitLabel(text)
            } else {
                emitLabel("模型没有返回内容，请重试。")
            }
            return null
        }
        waitUntilBackground()
        if (!closed) {
            val simpleApp = simpleOpenAppRequest(goal)
            if (simpleApp != null && launchApp(simpleApp)) {
                delay(900)
                emitLabel("已打开「${simpleApp.label}」。")
                return null
            }
        }
        var step = 0
        var invalidReplies = 0
        while (!closed && step < config.maxSteps) {
            inputs.tryReceive().getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
            waitUntilBackground()
            if (!isVisible()) {
                repeat(3) {
                    waitUntilBackground()
                }
            }
            val observation =
                try {
                    observe()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    val reason = error.message ?: "无法读取当前屏幕。"
                    if (reason.contains("禁止屏幕截图") &&
                        history.any { it.startsWith("打开应用") && it.endsWith("成功") }
                    ) {
                        emitLabel("应用已打开，但当前画面禁止截图，我无法继续查看屏幕。")
                        return null
                    }
                    emitError(reason)
                    return null
                }
            val snapshot = parseUiSnapshot(observation.uiJson)
            latestUi = snapshot
            screenWidth = observation.screenWidth
            screenHeight = observation.screenHeight
            imageWidth = observation.imageWidth
            imageHeight = observation.imageHeight
            val reply: String
            try {
                val image =
                    if (config.sendsImages && config.vision) {
                        encodeJpeg(observation.bitmap)
                    } else {
                        null
                    }
                val userPrompt = buildUserPrompt(goal, observation, snapshot, history)
                emitStatus(
                    if (config.provider == AiProvider.LOCAL_GGUF) {
                        "本地模型正在思考（首次加载模型可能需要一会儿）…"
                    } else {
                        "DeepSeek 正在思考…"
                    },
                )
                reply =
                    try {
                        client.complete(AiPrompts.SYSTEM, userPrompt, image)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        emitError(error.message ?: "模型调用失败。")
                        return null
                    }
            } finally {
                observation.close()
            }
            inputs.tryReceive().getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
            val parsed = parseModelReply(reply)
            if (parsed == null) {
                invalidReplies++
                if (invalidReplies >= 3) {
                    emitError("模型连续返回了无法解析的内容，请换用更强的模型或检查参数。")
                    return null
                }
                history += "你上一次输出不是合法 JSON 对象，请严格只输出 JSON。"
                while (history.size > config.maxHistoryLines) history.removeFirst()
                step++
                continue
            }
            invalidReplies = 0
            if (parsed.say.isNotBlank()) emitLabel(parsed.say)
            inputs.tryReceive().getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
            var anyAction = false
            var canFinish = parsed.done
            for (action in parsed.actions) {
                inputs.tryReceive().getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
                val type = action.str("type").orEmpty()
                val description = describeAction(action)
                if (isOpenAppType(type)) {
                    val query = openAppQuery(action)
                    if (query.isBlank()) {
                        history += "$description：失败（没有指定应用名称）"
                        canFinish = false
                        while (history.size > config.maxHistoryLines) history.removeFirst()
                        continue
                    }
                    val target = resolveApps(query).firstOrNull()
                    if (target == null) {
                        history += "打开应用「${query.take(40)}」：失败（手机上没有找到这个应用，请尝试准确的应用名称或包名）"
                        canFinish = false
                        while (history.size > config.maxHistoryLines) history.removeFirst()
                        continue
                    }
                    anyAction = true
                    val ok = launchApp(target)
                    history += "打开应用「${target.label}」：${if (ok) "成功" else "失败"}"
                    while (history.size > config.maxHistoryLines) history.removeFirst()
                    if (ok) {
                        delay(900)
                    } else {
                        canFinish = false
                    }
                    continue
                }
                val command = buildCommand(action)
                if (command == null) {
                    history += "$description：无法执行（${if (type == "tap_text") "界面中未找到匹配文本" else "参数不合法或超出屏幕"}）"
                    canFinish = false
                    while (history.size > config.maxHistoryLines) history.removeFirst()
                    continue
                }
                anyAction = true
                val result = sendAndAwait(command)
                if (result == null) {
                    emitError("等待手机执行动作超时。")
                    return null
                }
                val ok = result.status == "succeeded"
                history += "$description：${if (ok) "成功" else "失败"}"
                while (history.size > config.maxHistoryLines) history.removeFirst()
            }
            if (canFinish && parsed.done) {
                if (!anyAction && parsed.say.isBlank()) emitLabel("已完成。")
                return null
            }
            if (!anyAction) {
                if (parsed.say.isBlank()) emitLabel("这一步没有可执行的动作。")
                return null
            }
            step++
        }
        if (!closed && step >= config.maxSteps) emitLabel("已达到最大操作步数（${config.maxSteps} 步），先停在这里。")
        return null
    }

    private suspend fun sendAndAwait(command: JsonObject): CommandResult? {
        val id = "ai_cmd_${++commandCounter}"
        val update =
            buildJsonObject {
                put("op", "ready")
                put("command_id", id)
                put("command", command)
            }
        emit(
            buildJsonObject {
                put("type", "computer.commands")
                put("updates", JsonArray(listOf(update)))
            },
        )
        return withTimeoutOrNull(COMMAND_TIMEOUT_MS) {
            var result = results.receive()
            while (result.id != id) result = results.receive()
            result
        }
    }

    private fun buildCommand(action: JsonObject): JsonObject? {
        val type = action.str("type").orEmpty()
        return when (type) {
            "tap" -> {
                val x = action.intValue("x") ?: return null
                val y = action.intValue("y") ?: return null
                val longPress = action.boolValue("long_press") || action.boolValue("longPress")
                click(x, y, longPress)
            }

            "tap_text" -> {
                val query = action.str("text") ?: action.str("query") ?: action.str("label") ?: return null
                val node = latestUi?.findTapTarget(query) ?: return null
                click(node.centerX, node.centerY, longPress = false)
            }

            "swipe" -> {
                val x1 = action.intValue("x1") ?: action.intValue("x") ?: return null
                val y1 = action.intValue("y1") ?: action.intValue("y") ?: return null
                val x2 = action.intValue("x2") ?: action.intValue("to_x") ?: return null
                val y2 = action.intValue("y2") ?: action.intValue("to_y") ?: return null
                if (!inBounds(x1, y1) || !inBounds(x2, y2)) return null
                buildJsonObject {
                    put("type", "computer.drag")
                    put("button", "left")
                    putJsonObject("from") {
                        put("x", imageX(x1))
                        put("y", imageY(y1))
                    }
                    putJsonObject("to") {
                        put("x", imageX(x2))
                        put("y", imageY(y2))
                    }
                }
            }

            "text" -> {
                val text = action.str("text") ?: action.str("content") ?: return null
                if (text.isEmpty()) return null
                buildJsonObject {
                    put("type", "computer.text")
                    put("text", text)
                }
            }

            "key" -> {
                val raw = (action.str("key") ?: action.str("name"))?.trim()?.lowercase() ?: return null
                val name =
                    when (raw) {
                        "back", "escape", "esc" -> "escape"
                        "home" -> "home"
                        "enter", "return" -> "enter"
                        "delete", "backspace" -> "delete"
                        "tab" -> "tab"
                        "up", "arrowup" -> "up"
                        "down", "arrowdown" -> "down"
                        "left", "arrowleft" -> "left"
                        "right", "arrowright" -> "right"
                        else -> return null
                    }
                buildJsonObject {
                    put("type", "computer.hotkey")
                    put("name", name)
                }
            }

            "scroll" -> {
                val direction = (action.str("direction") ?: "down").trim().lowercase()
                val dy =
                    when (direction) {
                        "down", "up_page", "next" -> -1
                        "up", "down_page", "previous" -> 1
                        else -> return null
                    }
                buildJsonObject {
                    put("type", "computer.scroll")
                    put("dx", 0)
                    put("dy", dy)
                }
            }

            "wait" -> {
                val ms = action.intValue("ms") ?: action.intValue("duration") ?: 500
                buildJsonObject {
                    put("type", "computer.sleep")
                    put("ms", ms.coerceIn(0, 5000))
                }
            }

            "draw" -> {
                val text = action.str("text") ?: action.str("label") ?: return null
                val x = action.intValue("x") ?: return null
                val y = action.intValue("y") ?: return null
                if (text.isBlank() || !inBounds(x, y)) return null
                buildJsonObject {
                    put("type", "computer.ink")
                    put("tool", "text1")
                    put("text", text.take(200))
                    put("x", imageX(x))
                    put("y", imageY(y))
                    put("color", "primary")
                }
            }

            else -> null
        }
    }

    private fun click(
        x: Int,
        y: Int,
        longPress: Boolean,
    ): JsonObject? {
        if (!inBounds(x, y)) return null
        return buildJsonObject {
            put("type", "computer.click")
            put("button", if (longPress) "right" else "left")
            put("x", imageX(x))
            put("y", imageY(y))
        }
    }

    private fun inBounds(
        x: Int,
        y: Int,
    ): Boolean = screenWidth > 0 && screenHeight > 0 && x in 0 until screenWidth && y in 0 until screenHeight

    private fun imageX(x: Int): Int = (x.toLong() * imageWidth / screenWidth).toInt().coerceIn(0, (imageWidth - 1).coerceAtLeast(0))

    private fun imageY(y: Int): Int = (y.toLong() * imageHeight / screenHeight).toInt().coerceIn(0, (imageHeight - 1).coerceAtLeast(0))

    private fun buildUserPrompt(
        goal: String,
        observation: AiObservation,
        snapshot: UiSnapshot?,
        history: ArrayDeque<String>,
    ): String =
        buildString {
            append("用户指令：").append(goal).append("\n\n")
            append("当前屏幕物理尺寸：").append(observation.screenWidth).append(" x ").append(observation.screenHeight)
            append(" 像素（所有动作坐标必须使用这个物理像素坐标系）\n\n")
            append("当前界面控件树：\n")
            if (snapshot != null) {
                append(snapshot.describe(config.maxUiChars))
            } else {
                append("（当前无法读取控件树；")
                if (config.sendsImages) append("请看附带的屏幕截图。") else append("请根据已知信息回复或向用户说明。")
                append("）\n")
            }
            append("\n之前的操作记录：\n")
            if (history.isEmpty()) {
                append("（无）\n")
            } else {
                for (line in history) append("- ").append(line.take(240)).append('\n')
            }
            append("\n请只输出一个 JSON 对象作为下一步，不要输出思考过程。")
            if (config.provider == AiProvider.LOCAL_GGUF) {
                append(" /no_think")
            }
        }

    private fun encodeJpeg(bitmap: Bitmap): String {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 60, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun buildChatUserPrompt(goal: String): String =
        buildString {
            if (chatHistory.isNotEmpty()) {
                append("之前的对话：\n")
                for (line in chatHistory) append(line).append('\n')
                append('\n')
            }
            append("用户：").append(goal)
            if (config.provider == AiProvider.LOCAL_GGUF) append("\n/no_think")
        }

    private fun extractChatText(raw: String): String {
        val cleaned = raw.replace(Regex("<think>[\\s\\S]*?</think>"), "").trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start >= 0 && end > start) {
            val json = runCatching { Json.parseToJsonElement(cleaned.substring(start, end + 1)).jsonObject }.getOrNull()
            val say = (json?.get("say") as? JsonPrimitive)?.contentOrNull
            if (!say.isNullOrBlank()) return say.trim().take(4000)
        }
        return cleaned.take(4000)
    }

    private fun isOpenAppType(type: String): Boolean =
        type in setOf("open_app", "launch_app", "openapp", "app", "open")

    private fun openAppQuery(action: JsonObject): String =
        (action.str("name") ?: action.str("app") ?: action.str("text") ?: action.str("label") ?: action.str("package") ?: "").trim()

    private fun simpleOpenAppRequest(goal: String): LaunchableApp? {
        val cleaned = goal.trim().trimEnd('。', '！', '!', '.', '？', '?')
        val patterns =
            listOf(
                Regex("^(?:请|帮我|麻烦你?|给我)?\\s*(?:打开|启动|开启|运行|进入|点开)\\s*(?:一下)?\\s*[「“\"']?([^「」“”\"'，,。.!！?？\\s]{1,20})[」”\"']?(?:这个)?(?:应用|app|App|APP)?$"),
                Regex("^(?:please\\s+)?(?:open|launch|start)\\s+([^\\s]{1,20})$", RegexOption.IGNORE_CASE),
            )
        val match = patterns.firstNotNullOfOrNull { it.find(cleaned) } ?: return null
        val query = match.groupValues[1].trim()
        if (query.isEmpty()) return null
        if (Regex("并|然后|再|把|将|关闭|搜索|发送|给|里面|中的|怎么|如何").containsMatchIn(query)) return null
        return resolveApps(query).firstOrNull()
    }

    private fun describeAction(action: JsonObject): String {
        val type = action.str("type").orEmpty()
        fun text(key: String, max: Int = 60): String = (action.str(key).orEmpty()).take(max)
        return when (type) {
            "tap" -> {
                val press = if (action.boolValue("long_press") || action.boolValue("longPress")) "长按" else "点击"
                "$press (${action.intValue("x") ?: "?"}, ${action.intValue("y") ?: "?"})"
            }

            "tap_text" -> "点击文字「${text("text").ifBlank { text("query") }}」"
            "swipe" ->
                "滑动 (${action.intValue("x1") ?: action.intValue("x") ?: "?"}, ${action.intValue("y1") ?: action.intValue("y") ?: "?"}) → " +
                    "(${action.intValue("x2") ?: "?"}, ${action.intValue("y2") ?: "?"})"

            "text" -> "输入文字「${text("text")}」"
            "key" -> "按键「${action.str("key") ?: action.str("name") ?: "?"}」"
            "scroll" -> "滚动「${action.str("direction") ?: "down"}」"
            "wait" -> "等待 ${action.intValue("ms") ?: 500} 毫秒"
            "draw" -> "标注「${text("text")}」(${action.intValue("x") ?: "?"}, ${action.intValue("y") ?: "?"})"
            "open_app", "launch_app", "openapp", "app", "open" -> "打开应用「${openAppQuery(action).take(40)}」"
            else -> "动作「$type」"
        }
    }

    private data class CommandResult(
        val id: String,
        val status: String,
        val output: String?,
    )

    private data class ModelReply(
        val say: String,
        val done: Boolean,
        val actions: List<JsonObject>,
    )

    private fun parseModelReply(raw: String): ModelReply? {
        val withoutThinking = raw.replace(Regex("<think>[\\s\\S]*?</think>"), "").trim()
        val cleaned = withoutThinking.ifBlank { raw.trim() }
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val json = cleaned.substring(start, end + 1)
        val root = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull() ?: return null
        val say = (root["say"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().take(4000)
        val rawActions = root["actions"] as? JsonArray
        val actions = rawActions?.mapNotNull { it as? JsonObject }.orEmpty()
        val done = (root["done"] as? JsonPrimitive)?.booleanOrNull ?: (actions.isEmpty() && say.isNotBlank())
        return ModelReply(say, done, actions)
    }

    private fun JsonObject.intValue(key: String): Int? =
        (this[key] as? JsonPrimitive)?.let { primitive ->
            primitive.intOrNull ?: primitive.contentOrNull?.trim()?.toDoubleOrNull()?.toInt()
        }

    private fun JsonObject.boolValue(key: String): Boolean =
        (this[key] as? JsonPrimitive)?.booleanOrNull ?: (this[key] as? JsonPrimitive)?.contentOrNull == "true"

    private companion object {
        const val COMMAND_TIMEOUT_MS = 25_000L
    }
}
