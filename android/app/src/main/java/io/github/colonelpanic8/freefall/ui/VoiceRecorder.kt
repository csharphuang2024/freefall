package io.github.colonelpanic8.freefall.ui

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

sealed interface VoiceState {
    data object Idle : VoiceState

    data class Recording(
        val elapsedMs: Long,
        val level: Float,
    ) : VoiceState

    data object Transcribing : VoiceState
}

/** Records 16 kHz mono 16-bit PCM in-app and returns a WAV file, independent of system recognizers. */
internal class VoiceRecorder(
    context: Context,
    private val onLevel: (Float, Long) -> Unit,
    private val onFinished: (wav: ByteArray?, durationMs: Long, error: String?) -> Unit,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    @Volatile private var stopRequested = false

    @Volatile private var cancelled = false

    fun start(): Boolean {
        if (job?.isActive == true) return false
        stopRequested = false
        cancelled = false
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
        if (minBuffer <= 0) {
            onFinished(null, 0, "当前设备不支持录音。")
            return false
        }
        val bufferSize = maxOf(minBuffer, SAMPLE_RATE)
        val recorder = createRecorder(bufferSize)
        if (recorder == null) {
            onFinished(null, 0, "无法启动麦克风，请检查麦克风权限或是否被其他应用占用。")
            return false
        }
        job = scope.launch { recordLoop(recorder) }
        return true
    }

    fun stop() {
        stopRequested = true
    }

    fun cancel() {
        cancelled = true
        stopRequested = true
    }

    fun release() {
        cancel()
        scope.cancel()
    }

    @SuppressLint("MissingPermission")
    private fun createRecorder(bufferSize: Int): AudioRecord? {
        val sources = intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        for (source in sources) {
            val recorder =
                runCatching {
                    AudioRecord(source, SAMPLE_RATE, CHANNEL, ENCODING, bufferSize)
                }.getOrNull() ?: continue
            if (recorder.state == AudioRecord.STATE_INITIALIZED) return recorder
            recorder.release()
        }
        return null
    }

    private fun recordLoop(recorder: AudioRecord) {
        val pcm = ByteArrayOutputStream()
        val chunk = ShortArray(1600)
        val start = System.currentTimeMillis()
        try {
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                if (!cancelled) onFinished(null, 0, "麦克风没有开始录音，可能被其他应用占用。")
                return
            }
            var lastReport = 0L
            while (!stopRequested) {
                val read = recorder.read(chunk, 0, chunk.size)
                if (read <= 0) continue
                val bytes = ByteArray(read * 2)
                var sum = 0.0
                for (i in 0 until read) {
                    val sample = chunk[i].toInt()
                    sum += sample.toDouble() * sample.toDouble()
                    bytes[i * 2] = (sample and 0xFF).toByte()
                    bytes[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
                }
                pcm.write(bytes)
                val elapsed = System.currentTimeMillis() - start
                if (elapsed - lastReport >= 80) {
                    lastReport = elapsed
                    val level = (sqrt(sum / read) / 9000.0).toFloat().coerceIn(0f, 1f)
                    onLevel(level, elapsed)
                }
                if (elapsed >= MAX_RECORD_MS) break
            }
        } catch (error: Exception) {
            if (!cancelled) onFinished(null, 0, "录音失败：${error.message ?: "未知错误"}")
            return
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }
        if (cancelled) {
            onFinished(null, 0, null)
            return
        }
        val duration = System.currentTimeMillis() - start
        val raw = pcm.toByteArray()
        if (raw.size < SAMPLE_RATE * 2 / 4) {
            onFinished(null, duration, "说话时间太短，请点击麦克风后再说。")
            return
        }
        onFinished(buildWav(raw), duration, null)
    }

    private fun buildWav(pcm: ByteArray): ByteArray {
        val total = pcm.size + 44
        val buffer = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray())
        buffer.putInt(total - 8)
        buffer.put("WAVE".toByteArray())
        buffer.put("fmt ".toByteArray())
        buffer.putInt(16)
        buffer.putShort(1.toShort())
        buffer.putShort(1.toShort())
        buffer.putInt(SAMPLE_RATE)
        buffer.putInt(SAMPLE_RATE * 2)
        buffer.putShort(2.toShort())
        buffer.putShort(16.toShort())
        buffer.put("data".toByteArray())
        buffer.putInt(pcm.size)
        buffer.put(pcm)
        return buffer.array()
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val MAX_RECORD_MS = 60_000L
    }
}
