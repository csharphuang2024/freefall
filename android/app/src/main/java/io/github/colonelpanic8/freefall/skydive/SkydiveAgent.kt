package io.github.colonelpanic8.freefall.skydive

import io.github.colonelpanic8.freefall.auth.obj
import io.github.colonelpanic8.freefall.auth.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.UUID

enum class SessionPhase {
    CONNECTING,
    LISTENING,
    ACTING,
    THINKING,
}

enum class SessionOutcome {
    COMPLETED,
    CANCELLED,
    FAILED,
    UNKNOWN,
}

data class PhoneActionStep(
    val number: Int,
    val kind: String,
    val detail: String,
    val status: String,
    val durationMs: Long = 0L,
    val backend: String = "",
)

data class SessionProgress(
    val phase: SessionPhase,
    val statusLine: String,
    val latestReply: String? = null,
    val steps: List<PhoneActionStep> = emptyList(),
    val effects: Int = 0,
)

data class SessionResult(
    val outcome: SessionOutcome,
    val summary: String,
    val effects: Int,
    val steps: List<PhoneActionStep>,
    val latestReply: String? = null,
)

/**
 * Runs one live Skydive session: stays open for spoken and typed follow-ups until the user,
 * the model (`hangup`), or the service ends it. Screen capture runs concurrently with command delivery.
 */
class SkydiveAgent(
    private val session: SkydiveSession,
    private val nanoTime: () -> Long = System::nanoTime,
    private val currentTimeMillis: () -> Long = System::currentTimeMillis,
) {
    private val control = Any()
    private val corrections = Channel<String>(Channel.UNLIMITED)
    private var execution: Job? = null

    @Volatile var isStopped = false
        private set

    @Volatile var revision = 0L
        private set

    private val steps = mutableListOf<PhoneActionStep>()
    var effects = 0
        private set

    private val inputSummary get() = "共 $effects 次手机操作"
    private val idle
        get() =
            when {
                session.isScreenlessChat -> "可以继续提问"
                else -> session.microphoneProblem?.let { "正在观察屏幕。$it" } ?: "正在观察屏幕，等待您的指令"
            }
    private var uncertain = false
    private val acknowledged = mutableMapOf<String, JsonObject>()
    private val pending = mutableSetOf<String>()
    private var sentRevision = 0L
    private var checking = false
    private var unsupported = 0
    private var serviceLabels = 0
    private var answers = 0
    private var drawings = 0
    private var skippedDrawings = 0
    private var latestReply: String? = null
    private var startNanos = 0L
    private var lastInputNtpMillis = 0L
    private var lastVisibleSince: Long? = null

    @Volatile private var connected = false
    private lateinit var commands: SkydiveCommands
    private lateinit var report: (SessionProgress) -> Unit

    fun sendFollowUp(text: String) {
        require(text.isNotBlank())
        synchronized(control) {
            if (isStopped) return
            revision++
            corrections.trySend(text)
        }
    }

    fun cancel() {
        synchronized(control) {
            isStopped = true
            execution?.cancel()
        }
    }

    suspend fun run(
        goal: String,
        onProgress: (SessionProgress) -> Unit,
    ): SessionResult =
        supervisorScope {
            val work =
                async(start = CoroutineStart.LAZY) {
                    report = onProgress
                    startNanos = nanoTime()
                    progress(SessionPhase.CONNECTING, "正在连接手机屏幕…")
                    commands = SkydiveCommands(session.connect(goal), supportsPinch = session.supportsPinch)
                    connected = true
                    progress(SessionPhase.LISTENING, idle)
                    coroutineScope {
                        val video =
                            launch {
                                session.stream()
                                throw SkydiveFailure("Freefall 停止接收屏幕画面。")
                            }
                        try {
                            var result: SessionResult? = null
                            while (result == null) {
                                result =
                                    select {
                                        corrections.onReceive { correction ->
                                            steer(correction)
                                            null
                                        }
                                        session.events.onReceive { receive(Json.parseToJsonElement(it).jsonObject) }
                                    }
                            }
                            result
                        } finally {
                            video.cancel()
                        }
                    }
                }
            synchronized(control) {
                check(execution == null)
                execution = work
                if (isStopped) work.cancel()
            }
            try {
                work.await()
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                when {
                    !isStopped -> failure("会话超时。")
                    connected -> result(SessionOutcome.COMPLETED, "会话已结束，$inputSummary。")
                    else -> result(SessionOutcome.CANCELLED, "已停止 Freefall。")
                }
            } catch (_: SkydiveDisconnected) {
                disconnected()
            } catch (_: ClosedReceiveChannelException) {
                disconnected()
            } catch (error: SkydiveFailure) {
                failure(checkNotNull(error.message))
            } catch (_: Exception) {
                failure("连接屏幕会话失败，请检查网络和屏幕控制权限。")
            } finally {
                corrections.close()
                withContext(NonCancellable) {
                    work.cancelAndJoin()
                    session.close()
                }
            }
        }

    private fun result(
        outcome: SessionOutcome,
        summary: String,
    ) = if (uncertain) {
        SessionResult(
            SessionOutcome.UNKNOWN,
            "Freefall 丢失了一次手机操作的结果，请先检查屏幕再重试。",
            effects,
            steps.toList(),
            latestReply,
        )
    } else if (outcome == SessionOutcome.COMPLETED && effects == 0 && answers == 0 && serviceLabels == 0 && drawings == 0) {
        val detail =
            session.streamProblem?.let { "$it。" } ?: if (skippedDrawings > 0) "无法显示标注。" else "未收到回复。"
        SessionResult(outcome, "$summary $detail", effects, steps.toList(), latestReply)
    } else {
        SessionResult(outcome, summary, effects, steps.toList(), latestReply)
    }

    private fun failure(reason: String) =
        result(
            SessionOutcome.FAILED,
            if (effects > 0) "$reason 之前已经执行了 $effects 次手机操作，可能已改变手机状态。" else reason,
        )

    private fun disconnected(event: JsonObject? = null): SessionResult {
        val reason = event?.code("reason")
        return when {
            event == null -> failure("连接已断开。")
            reason?.endsWith("_error") == true -> failure("会话因错误关闭（$reason）。")
            else -> result(SessionOutcome.COMPLETED, "会话已关闭${reason?.let { "（$it）" }.orEmpty()}，$inputSummary。")
        }
    }

    private fun JsonObject.code(vararg keys: String): String? {
        val source = obj("error") ?: this
        return keys.firstNotNullOfOrNull { key -> source.str(key)?.takeIf { it != "error" && CODE.matches(it) } }
    }

    private fun progress(
        phase: SessionPhase,
        message: String,
    ) = report(SessionProgress(phase, message, latestReply, steps.toList(), effects))

    private fun send(
        type: String,
        fields: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ): String {
        val eventId = "evt_" + UUID.randomUUID().toString().replace("-", "")
        val event =
            buildJsonObject {
                put("event_id", eventId)
                put("type", type)
                fields()
            }.toString()
        if (event.toByteArray().size > 65536) throw SkydiveFailure("消息超过了 64 KiB 的协议上限。")
        if (!session.send(event)) throw SkydiveDisconnected()
        return eventId
    }

    private fun steer(text: String) {
        commands.discardDrag()
        pending +=
            send("input.text.append") {
                put("text", text)
                put("source", "typed")
                put("submission_id", UUID.randomUUID().toString())
            }
        sentRevision++
        progress(SessionPhase.THINKING, "正在发送消息…")
    }

    private suspend fun receive(event: JsonObject): SessionResult? {
        when (event.str("type")) {
            "ai.status" -> {
                event.str("message")?.takeIf { it.isNotBlank() }?.let { message ->
                    progress(SessionPhase.THINKING, message)
                }
            }

            "input.accepted" -> {
                if (pending.remove(event.str("client_event_id")) && pending.isEmpty()) {
                    progress(SessionPhase.THINKING, "消息已收到")
                }
            }

            "computer.safety.started" -> {
                checking = true
                progress(SessionPhase.THINKING, "正在检查动作…")
            }

            "computer.safety.finished" -> {
                if (event.str("outcome") == "blocked") {
                    val reason = "Freefall 已停止。OpenAI 阻止了该动作。"
                    session.showStopReason(reason)
                    return failure(reason)
                }
                checking = false
            }

            "computer.commands" -> {
                return batch(event["updates"] as? JsonArray ?: return failure("收到无效的命令批次。"))
            }

            "annotations.clear" -> {
                session.draw(commands.clearInk().ink)
            }

            "computer.label.updated" -> {
                val text = event.displayText() ?: event.obj("label")?.displayText()
                if (text != null) serviceLabels++
                if (session.overlayProblem == null) session.showLabel(text)
                if ((answers == 0 || session.isLocalAi) && text != null) {
                    latestReply = text
                    session.showReply(text)
                }
                spoken(text)
            }

            "error" -> {
                val code = event.code("code", "type", "reason")
                val detail = event.str("message") ?: event.obj("error")?.str("message")
                val reason =
                    if (detail != null) {
                        "AI 调用失败：$detail"
                    } else {
                        "会话报告错误${code?.let { "（$it）" }.orEmpty()}。"
                    }
                session.showStopReason(reason)
                return failure(reason)
            }

            "session.closed" -> {
                return disconnected(event)
            }
        }
        return null
    }

    private suspend fun batch(updates: JsonArray): SessionResult? {
        val results = mutableListOf<JsonObject>()
        var terminal: SessionResult? = null
        val precedingBatch = lastInputNtpMillis
        val previousEffects = effects
        val fresh = session.frameAfterInput
        var broken = false
        for (update in updates) {
            currentCoroutineContext().ensureActive()
            val item = update.jsonObject
            if (item.str("op") != "ready") continue
            val id = item.str("command_id")?.takeIf(String::isNotBlank) ?: return failure("命令缺少 ID。")
            val previous = acknowledged[id]
            if (previous != null) {
                results += previous
                if (previous.str("status") != "succeeded") broken = true
                continue
            }
            val command = item.obj("command") ?: return failure("命令缺少内容。")
            val capture = (item["input_video_capture_ntp_ms"] as? JsonPrimitive)?.longOrNull ?: 0
            val visibleSince = session.visibleSinceMillis
            if (lastVisibleSince != visibleSince) {
                commands.discardDrag()
                lastVisibleSince = visibleSince
            }
            val stale = visibleSince == null || (capture > 0 && capture < maxOf(precedingBatch, visibleSince + NTP_EPOCH_MILLIS))
            var output: String? = null
            var succeeded = false
            val type = command.str("type").orEmpty()
            val needsFrame = type in POINTER_COMMANDS || commands.isLocalGesture(command)
            val ready = !needsFrame || (fresh && previousEffects == effects)
            val drawing = type.isSkydiveDrawing()
            val current =
                if (drawing) {
                    visibleSince != null || command.displayText() != null || session.overlayProblem == null
                } else {
                    !broken && ready && !stale
                }
            if (current && !checking && pending.isEmpty() && sentRevision == revision) {
                try {
                    val action = commands.parse(command)
                    succeeded = true
                    when (action) {
                        is ScreenCommand.Draw -> {
                            deliver(action.ink)
                        }

                        is ScreenCommand.Input -> {
                            session.moveCursor(commands.x, commands.y)
                            repeat(action.count) {
                                if (succeeded) succeeded = perform(action, type)
                            }
                        }

                        is ScreenCommand.Wait -> {
                            val correction = withTimeoutOrNull(action.millis) { corrections.receive() }
                            if (correction != null) {
                                steer(correction)
                                succeeded = false
                            }
                        }

                        ScreenCommand.Move -> {
                            session.moveCursor(commands.x, commands.y)
                        }

                        ScreenCommand.Inspect -> {
                            output = "Android (${commands.x}, ${commands.y})"
                        }

                        ScreenCommand.Finished -> {
                            commands.releaseModifiers()
                            commands.discardDrag()
                        }

                        ScreenCommand.Hangup -> {
                            terminal = result(SessionOutcome.COMPLETED, "会话已结束，$inputSummary。")
                        }
                    }
                } catch (error: SkydiveFailure) {
                    succeeded = false
                    terminal = failure(checkNotNull(error.message))
                } catch (error: IllegalArgumentException) {
                    succeeded = false
                    commands.discardDrag()
                    val kind = type.removePrefix("computer.").takeIf(CODE::matches) ?: "无法识别"
                    val skipped = "已跳过 $kind" + (error as? SkydiveRejected)?.let { "：${it.reason}" }.orEmpty()
                    if (drawing) skippedDrawings++
                    steps += PhoneActionStep(steps.size + 1, kind, skipped, "unsupported")
                    if (++unsupported >= UNSUPPORTED_LIMIT) {
                        terminal = failure("连续收到 $UNSUPPORTED_LIMIT 个无法在手机上执行的动作。")
                    } else if (!drawing || command.displayText() == null) {
                        progress(SessionPhase.LISTENING, skipped)
                    }
                }
                if (succeeded) unsupported = 0
            } else {
                commands.discardDrag()
                if (drawing) skippedDrawings++
            }
            if (!succeeded) broken = true
            val receipt =
                buildJsonObject {
                    put("command_id", id)
                    put("status", if (succeeded) "succeeded" else "failed")
                    put("timestamp", (nanoTime() - startNanos) / 1000)
                    if (succeeded) {
                        output?.let { put("output", it) }
                    } else {
                        put("code", "execution_failed")
                    }
                }
            acknowledged[id] = receipt
            results += receipt
            if (terminal != null) break
        }
        if (results.isNotEmpty()) {
            send("computer.command.results") {
                put("results", JsonArray(results))
                put("held_modifiers", JsonArray(commands.heldModifiers.map(::JsonPrimitive)))
            }
        }
        return terminal
    }

    private suspend fun deliver(ink: SkydiveInk) {
        val mark = ink as? SkydiveInk.Mark
        mark?.label?.let {
            answers++
            latestReply = it
            session.showReply(it)
            spoken(it)
        }
        if (mark != null) {
            session.overlayProblem?.let {
                if (mark.label != null) return
                throw SkydiveRejected(it)
            }
        }
        session.draw(ink)?.let { throw SkydiveRejected(it) }
        if (mark != null) drawings++
    }

    private suspend fun perform(
        action: ScreenCommand.Input,
        type: String,
    ): Boolean {
        currentCoroutineContext().ensureActive()
        val rev = sentRevision
        progress(SessionPhase.ACTING, action.detail)
        val before = nanoTime()
        var status = "outcome_unknown"
        try {
            withContext(NonCancellable) {
                if (isStopped || rev != revision || session.visibleSinceMillis == null) {
                    status = "not_dispatched"
                    return@withContext
                }
                action.visual?.let { session.showInput(it) }
                uncertain = true
                session.perform(action.command)
                uncertain = false
                lastInputNtpMillis = currentTimeMillis() + NTP_EPOCH_MILLIS
                effects++
                status = "ok"
            }
            return status == "ok"
        } catch (error: SkydiveFailure) {
            uncertain = false
            status = "not_dispatched"
            throw error
        } finally {
            steps +=
                PhoneActionStep(
                    number = steps.size + 1,
                    kind = action.kind ?: type.removePrefix("computer."),
                    detail = action.detail,
                    status = status,
                    durationMs = (nanoTime() - before) / 1_000_000,
                    backend = session.backend,
                )
            progress(SessionPhase.LISTENING, idle)
        }
    }

    private fun spoken(text: String?) {
        val line = text?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return
        progress(SessionPhase.LISTENING, if (line.length > SPOKEN_LIMIT) line.take(SPOKEN_LIMIT - 1) + "…" else line)
    }

    private companion object {
        const val NTP_EPOCH_MILLIS = 2_208_988_800_000L
        const val UNSUPPORTED_LIMIT = 20
        const val SPOKEN_LIMIT = 160
        val POINTER_COMMANDS = setOf("computer.click", "computer.scroll", "computer.drag", "computer.release")
        val CODE = Regex("[A-Za-z0-9_.:-]{1,64}")
    }
}
