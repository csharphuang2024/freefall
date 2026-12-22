package io.github.colonelpanic8.freefall.control

import android.app.UiAutomation
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Fixed touch, key, text, and navigation primitives injected via UiAutomation inside the Shizuku shell helper. */
@RequiresApi(30)
internal object ShizukuPrimitives {
    private const val TAP_MILLIS = 50L
    private const val FRAME_MILLIS = 16L
    private const val PINCH_SETTLE_MILLIS = 32L
    private const val MAX_UI_NODES = 220
    private const val MAX_UI_CHARS = 20_000
    private val allowedGlobals = setOf(1, 2, 4, 8)
    private val componentPattern = Regex("[A-Za-z0-9_.$]+")
    private val allowedKeys =
        setOf(
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_MOVE_END,
            KeyEvent.KEYCODE_DEL,
            KeyEvent.KEYCODE_TAB,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
        )

    class Failure(
        detail: String,
    ) : Exception(detail)

    fun run(
        automation: UiAutomation,
        method: String,
        params: JsonObject,
    ): JsonObject {
        if (method == "ui/dump") {
            return buildJsonObject {
                put("ok", true)
                put("tree", dumpUi(automation))
            }
        }
        when (method) {
            "tap" -> {
                val x = params.int("x")
                val y = params.int("y")
                gesture(automation, x, y, x, y, TAP_MILLIS)
            }

            "swipe" -> {
                val duration = params.int("duration").toLong()
                require(duration in 1..2_000) { "滑动时长无效" }
                gesture(automation, params.int("startX"), params.int("startY"), params.int("endX"), params.int("endY"), duration)
            }

            "pinch" -> {
                val duration = params.int("duration").toLong()
                require(duration in 1..2_000) { "缩放时长无效" }
                pinch(
                    automation,
                    params.int("startAX"),
                    params.int("startAY"),
                    params.int("endAX"),
                    params.int("endAY"),
                    params.int("startBX"),
                    params.int("startBY"),
                    params.int("endBX"),
                    params.int("endBY"),
                    duration,
                )
            }

            "global" -> {
                val action = params.int("action")
                require(action in allowedGlobals) { "不支持的全局操作" }
                if (!automation.performGlobalAction(action)) throw Failure("the system refused the action")
            }

            "keyboard/key" -> {
                val code = params.int("key_code")
                require(code in allowedKeys) { "不支持的按键" }
                val now = SystemClock.uptimeMillis()
                key(automation, KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
                key(automation, KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
            }

            "keyboard/input" -> {
                input(
                    automation,
                    String(Base64.decode(params.string("base64_text"), Base64.DEFAULT), Charsets.UTF_8),
                    params.getValue("clear").jsonPrimitive.boolean,
                )
            }

            "app/start" -> {
                val packageName = params.string("package")
                val className = params.string("class")
                require(componentPattern.matches(packageName) && componentPattern.matches(className)) { "Invalid app component" }
                startApp(packageName, className)
            }

            else -> {
                throw IllegalArgumentException("不支持的命令")
            }
        }
        return buildJsonObject { put("ok", true) }
    }

    private fun gesture(
        automation: UiAutomation,
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
        durationMillis: Long,
    ) {
        val downTime = SystemClock.uptimeMillis()
        if (!inject(automation, motion(downTime, downTime, MotionEvent.ACTION_DOWN, startX.toFloat(), startY.toFloat()))) {
            throw Failure("touch was not accepted")
        }
        var x = startX.toFloat()
        var y = startY.toFloat()
        try {
            val steps = (durationMillis / FRAME_MILLIS).coerceAtLeast(1)
            for (step in 1..steps) {
                val due = downTime + durationMillis * step / steps
                SystemClock.sleep((due - SystemClock.uptimeMillis()).coerceAtLeast(0))
                x = startX + (endX - startX) * step.toFloat() / steps
                y = startY + (endY - startY) * step.toFloat() / steps
                if (step < steps && (startX != endX || startY != endY)) {
                    check(inject(automation, motion(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x, y)))
                }
            }
            check(inject(automation, motion(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y)))
        } catch (_: Exception) {
            inject(automation, motion(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, x, y))
            throw Failure("the gesture was only partly delivered")
        }
    }

    private fun pinch(
        automation: UiAutomation,
        startAX: Int,
        startAY: Int,
        endAX: Int,
        endAY: Int,
        startBX: Int,
        startBY: Int,
        endBX: Int,
        endBY: Int,
        durationMillis: Long,
    ) {
        val propA =
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        val propB =
            MotionEvent.PointerProperties().apply {
                id = 1
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        val oneProp = arrayOf(propA)
        val twoProps = arrayOf(propA, propB)
        var ax = startAX.toFloat()
        var ay = startAY.toFloat()
        var bx = startBX.toFloat()
        var by = startBY.toFloat()
        var activePointers = 0
        val downTime = SystemClock.uptimeMillis()
        if (!inject(automation, multiMotion(downTime, downTime, MotionEvent.ACTION_DOWN, oneProp, arrayOf(pointerCoords(ax, ay))))) {
            throw Failure("touch was not accepted")
        }
        activePointers = 1
        try {
            SystemClock.sleep(FRAME_MILLIS)
            val pointerDown = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            check(
                inject(
                    automation,
                    multiMotion(
                        downTime,
                        SystemClock.uptimeMillis(),
                        pointerDown,
                        twoProps,
                        arrayOf(pointerCoords(ax, ay), pointerCoords(bx, by)),
                    ),
                ),
            )
            activePointers = 2
            val moveStart = SystemClock.uptimeMillis()
            val steps = (durationMillis / FRAME_MILLIS).coerceAtLeast(1)
            for (step in 1..steps) {
                val due = moveStart + durationMillis * step / steps
                SystemClock.sleep((due - SystemClock.uptimeMillis()).coerceAtLeast(0))
                val fraction = step.toFloat() / steps
                ax = startAX + (endAX - startAX) * fraction
                ay = startAY + (endAY - startAY) * fraction
                bx = startBX + (endBX - startBX) * fraction
                by = startBY + (endBY - startBY) * fraction
                check(
                    inject(
                        automation,
                        multiMotion(
                            downTime,
                            SystemClock.uptimeMillis(),
                            MotionEvent.ACTION_MOVE,
                            twoProps,
                            arrayOf(pointerCoords(ax, ay), pointerCoords(bx, by)),
                        ),
                    ),
                )
            }
            // Hold briefly at the end coordinates so velocity trackers see near-zero release velocity.
            SystemClock.sleep(PINCH_SETTLE_MILLIS)
            check(
                inject(
                    automation,
                    multiMotion(
                        downTime,
                        SystemClock.uptimeMillis(),
                        MotionEvent.ACTION_MOVE,
                        twoProps,
                        arrayOf(pointerCoords(ax, ay), pointerCoords(bx, by)),
                    ),
                ),
            )
            val pointerUp = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            check(
                inject(
                    automation,
                    multiMotion(
                        downTime,
                        SystemClock.uptimeMillis(),
                        pointerUp,
                        twoProps,
                        arrayOf(pointerCoords(ax, ay), pointerCoords(bx, by)),
                    ),
                ),
            )
            activePointers = 1
            SystemClock.sleep(FRAME_MILLIS)
            check(
                inject(
                    automation,
                    multiMotion(
                        downTime,
                        SystemClock.uptimeMillis(),
                        MotionEvent.ACTION_UP,
                        oneProp,
                        arrayOf(pointerCoords(ax, ay)),
                    ),
                ),
            )
        } catch (_: Exception) {
            val cancelProps = if (activePointers >= 2) twoProps else oneProp
            val cancelCoords =
                if (activePointers >= 2) {
                    arrayOf(pointerCoords(ax, ay), pointerCoords(bx, by))
                } else {
                    arrayOf(pointerCoords(ax, ay))
                }
            inject(automation, multiMotion(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, cancelProps, cancelCoords))
            throw Failure("the pinch gesture was only partly delivered")
        }
    }

    private fun pointerCoords(
        x: Float,
        y: Float,
    ) = MotionEvent.PointerCoords().apply {
        this.x = x
        this.y = y
        pressure = 1f
        size = 1f
    }

    private fun multiMotion(
        downTime: Long,
        eventTime: Long,
        action: Int,
        properties: Array<MotionEvent.PointerProperties>,
        coords: Array<MotionEvent.PointerCoords>,
    ) = MotionEvent.obtain(
        downTime,
        eventTime,
        action,
        properties.size,
        properties,
        coords,
        0,
        0,
        1f,
        1f,
        0,
        0,
        InputDevice.SOURCE_TOUCHSCREEN,
        0,
    )

    private fun motion(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
    ) = MotionEvent.obtain(downTime, eventTime, action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }

    private fun inject(
        automation: UiAutomation,
        event: MotionEvent,
    ): Boolean =
        try {
            automation.injectInputEvent(event, true)
        } finally {
            event.recycle()
        }

    private fun key(
        automation: UiAutomation,
        event: KeyEvent,
    ) {
        val sourced = KeyEvent.changeFlags(event, event.flags).apply { source = InputDevice.SOURCE_KEYBOARD }
        if (!automation.injectInputEvent(sourced, true)) throw Failure("the key was not accepted")
    }

    private fun input(
        automation: UiAutomation,
        text: String,
        clear: Boolean,
    ) {
        val focused = automation.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
        if (clear) {
            val field = focused ?: throw Failure("no text field is focused")
            setFieldText(field, text)
            return
        }
        val events = runCatching { KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray()) }.getOrNull()
        if (events != null && events.isNotEmpty()) {
            for (event in events) {
                val sourced = KeyEvent.changeFlags(event, event.flags).apply { source = InputDevice.SOURCE_KEYBOARD }
                if (!automation.injectInputEvent(sourced, true)) throw Failure("typing was only partly delivered")
            }
            return
        }
        // Non-ASCII text (for example Chinese) cannot be injected as key events; use accessibility text replacement.
        val field = focused ?: throw Failure("没有聚焦的输入框，无法输入这段文字")
        val existing = field.text?.toString().orEmpty()
        setFieldText(field, existing + text)
    }

    private fun startApp(
        packageName: String,
        className: String,
    ) {
        val fullClass = if (className.startsWith(".")) packageName + className else className
        val component = packageName + "/" + fullClass
        val process =
            try {
                ProcessBuilder("/system/bin/am", "start", "-n", component)
                    .redirectErrorStream(true)
                    .also { it.environment()["PATH"] = "/system/bin:/system/xbin:/vendor/bin" }
                    .start()
            } catch (error: Exception) {
                throw Failure("无法启动应用：${error.message ?: "启动进程失败"}")
            }
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val exit = process.waitFor()
        if (exit != 0 ||
            output.contains("Error", ignoreCase = true) ||
            output.contains("Exception") ||
            output.contains("does not exist", ignoreCase = true) ||
            output.contains("错误")
        ) {
            throw Failure("无法启动应用：${output.trim().take(200)}")
        }
    }

    private fun setFieldText(
        field: AccessibilityNodeInfo,
        text: String,
    ) {
        val arguments = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) throw Failure("the field did not accept new text")
    }

    private fun dumpUi(automation: UiAutomation): String {
        val nodes = mutableListOf<JsonObject>()
        var packageName = ""
        var windowTitle = ""
        var totalChars = 0
        val roots = mutableListOf<AccessibilityNodeInfo>()
        runCatching {
            automation.windows?.forEach { window ->
                if (window.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    window.root?.let { root ->
                        roots += root
                        if (windowTitle.isEmpty()) windowTitle = window.title?.toString().orEmpty()
                    }
                }
            }
        }
        if (roots.isEmpty()) {
            automation.rootInActiveWindow?.let { roots += it }
        }
        fun visit(
            node: AccessibilityNodeInfo,
            depth: Int,
        ) {
            if (depth > 40 || nodes.size >= MAX_UI_NODES || totalChars >= MAX_UI_CHARS) return
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val text = node.text?.toString()?.trim()?.replace(Regex("\\s+"), " ")?.take(120).orEmpty()
            val desc = node.contentDescription?.toString()?.trim()?.replace(Regex("\\s+"), " ")?.take(120).orEmpty()
            val id = node.viewIdResourceName?.substringAfterLast('/').orEmpty().take(60)
            val cls = node.className?.toString()?.substringAfterLast('.').orEmpty().take(50)
            val clickable = node.isClickable
            val editable = node.isEditable
            val scrollable = node.isScrollable
            val checkable = node.isCheckable
            val checked = node.isChecked
            val enabled = node.isEnabled
            if (packageName.isEmpty()) packageName = node.packageName?.toString().orEmpty()
            if (text.isNotEmpty() || desc.isNotEmpty() || clickable || editable || scrollable || checkable) {
                val item =
                    buildJsonObject {
                        put("text", text)
                        put("desc", desc)
                        if (id.isNotEmpty()) put("id", id)
                        put("cls", cls)
                        putJsonArray("bounds") {
                            add(bounds.left)
                            add(bounds.top)
                            add(bounds.right)
                            add(bounds.bottom)
                        }
                        if (clickable) put("clickable", true)
                        if (editable) put("editable", true)
                        if (scrollable) put("scrollable", true)
                        if (checkable) put("checkable", true)
                        if (checked) put("checked", true)
                        if (!enabled) put("enabled", false)
                    }
                nodes += item
                totalChars += item.toString().length
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                visit(child, depth + 1)
                if (nodes.size >= MAX_UI_NODES || totalChars >= MAX_UI_CHARS) return
            }
        }
        roots.forEach { visit(it, 0) }
        return buildJsonObject {
            put("package", packageName)
            if (windowTitle.isNotEmpty()) put("window", windowTitle.take(100))
            put("nodes", JsonArray(nodes))
        }.toString()
    }

    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content
}
