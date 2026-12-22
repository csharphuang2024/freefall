package io.github.colonelpanic8.freefall.ai

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import io.github.colonelpanic8.freefall.data.FreefallSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Continuous background voice input for DeepSeek / local GGUF sessions.
 * Records only while the user has left Freefall (backgroundSince != null), detects an utterance
 * with simple energy VAD, transcribes it with DeepSeek ASR and forwards the text as a follow-up.
 */
internal class BackgroundVoiceListener(
    context: Context,
    private val settings: FreefallSettings,
    private val backgroundSince: StateFlow<Long?>,
    private val onText: (String) -> Unit,
    private val onListeningChanged: (Boolean) -> Unit,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    @Volatile private var running = false

    @Volatile private var recorder: AudioRecord? = null

    fun start() {
        if (running) return
        running = true
        job = scope.launch { loop() }
    }

    fun stop() {
        if (!running) return
        running = false
        runCatching { recorder?.stop() }
        job?.cancel()
        scope.cancel()
        onListeningChanged(false)
    }

    private suspend fun loop() {
        try {
            while (running) {
                if (!currentCoroutineContext().isActive) break
                if (backgroundSince.value == null) {
                    onListeningChanged(false)
                    delay(250)
                    continue
                }
                onListeningChanged(true)
                captureUtterance()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w("FreefallBgVoice", "background voice stopped: ${error.message}")
        } finally {
            releaseRecorder()
            onListeningChanged(false)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun captureUtterance() {
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
        if (minBuffer <= 0) {
            delay(1000)
            return
        }
        val audio =
            try {
                createRecorder(maxOf(minBuffer, SAMPLE_RATE))
            } catch (error: Exception) {
                Log.w("FreefallBgVoice", "cannot create recorder: ${error.message}")
                delay(1000)
                return
            } ?: run {
                delay(1000)
                return
            }
        recorder = audio
        val chunk = ShortArray(1600)
        val preRoll = ArrayDeque<ByteArray>()
        val pcm = ByteArrayOutputStream()
        var speaking = false
        var speechChunks = 0
        var silenceChunks = 0
        try {
            audio.startRecording()
            if (audio.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                delay(500)
                return
            }
            while (running && currentCoroutineContext().isActive && backgroundSince.value != null) {
                val read = audio.read(chunk, 0, chunk.size)
                if (read <= 0) continue
                val bytes = toBytes(chunk, read)
                val rms = rmsOf(chunk, read)
                if (!speaking) {
                    preRoll.addLast(bytes)
                    if (preRoll.size > 4) preRoll.removeFirst()
                    if (rms >= SPEECH_THRESHOLD) {
                        speechChunks++
                        if (speechChunks >= 2) {
                            speaking = true
                            silenceChunks = 0
                            for (part in preRoll) pcm.write(part)
                            preRoll.clear()
                        }
                    } else {
                        speechChunks = 0
                    }
                } else {
                    pcm.write(bytes)
                    if (rms < SILENCE_THRESHOLD) {
                        silenceChunks++
                    } else {
                        silenceChunks = 0
                    }
                    val tooLong = pcm.size() >= SAMPLE_RATE * 2 * MAX_UTTERANCE_SECONDS
                    if (silenceChunks >= 7 || tooLong) break
                }
            }
        } catch (error: Exception) {
            if (error !is CancellationException) {
                Log.w("FreefallBgVoice", "record failed: ${error.message}")
            }
        } finally {
            runCatching { audio.stop() }
            runCatching { audio.release() }
            recorder = null
        }
        if (!speaking || !running) return
        val raw = pcm.toByteArray()
        if (raw.size < SAMPLE_RATE * 2 / 2) return
        val key = settings.deepSeekKey()?.takeIf { it.isNotBlank() } ?: return
        val wav = buildWav(raw)
        val outcome = runCatching { DeepSeekAsr.transcribe(settings.current.deepSeekBaseUrl, key, wav) }
        outcome
            .onSuccess { text ->
                val clean = text.trim()
                if (clean.isNotEmpty() && running) {
                    onText(clean)
                }
            }.onFailure { error ->
                if (error !is CancellationException) {
                    Log.w("FreefallBgVoice", "transcribe failed: ${error.message}")
                }
            }
    }

    @SuppressLint("MissingPermission")
    private fun createRecorder(bufferSize: Int): AudioRecord? {
        val sources = intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        for (source in sources) {
            val record =
                runCatching {
                    AudioRecord(source, SAMPLE_RATE, CHANNEL, ENCODING, bufferSize)
                }.getOrNull() ?: continue
            if (record.state == AudioRecord.STATE_INITIALIZED) return record
            record.release()
        }
        return null
    }

    private fun releaseRecorder() {
        val current = recorder
        recorder = null
        if (current != null) {
            runCatching { current.stop() }
            runCatching { current.release() }
        }
    }

    private fun toBytes(
        chunk: ShortArray,
        count: Int,
    ): ByteArray {
        val bytes = ByteArray(count * 2)
        for (i in 0 until count) {
            val sample = chunk[i].toInt()
            bytes[i * 2] = (sample and 0xFF).toByte()
            bytes[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
        }
        return bytes
    }

    private fun rmsOf(
        chunk: ShortArray,
        count: Int,
    ): Double {
        var sum = 0.0
        for (i in 0 until count) {
            val sample = chunk[i].toDouble()
            sum += sample * sample
        }
        return sqrt(sum / count)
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
        const val MAX_UTTERANCE_SECONDS = 15
        const val SPEECH_THRESHOLD = 600.0
        const val SILENCE_THRESHOLD = 350.0
    }
}
