package io.github.colonelpanic8.freefall.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** DeepSeek speech-to-text tool API: POST {base}/v1/tools/asr with a 16-bit PCM WAV file. */
internal object DeepSeekAsr {
    private val http =
        OkHttpClient
            .Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(150, TimeUnit.SECONDS)
            .build()

    suspend fun transcribe(
        baseUrl: String,
        apiKey: String,
        wav: ByteArray,
    ): String =
        withContext(Dispatchers.IO) {
            val key = apiKey.trim()
            if (key.isEmpty()) throw IOException("语音识别需要 DeepSeek API Key，请先在设置中填写。")
            val endpoint = endpoint(baseUrl)
            val body =
                MultipartBody
                    .Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("file", "voice.wav", wav.toRequestBody("audio/wav".toMediaType()))
                    .build()
            val request =
                Request
                    .Builder()
                    .url(endpoint)
                    .header("Authorization", "Bearer $key")
                    .header("User-Agent", "Freefall-CN/1.0")
                    .post(body)
                    .build()
            val (code, text) =
                try {
                    http.newCall(request).execute().use { response -> response.code to response.body.string() }
                } catch (error: IOException) {
                    throw IOException("无法连接语音识别服务：${error.message ?: "网络错误"}")
                }
            if (code !in 200..299) {
                val detail =
                    runCatching {
                        val root = Json.parseToJsonElement(text).jsonObject
                        val error = root["error"] as? JsonObject
                        (error?.get("message") as? JsonPrimitive)?.contentOrNull
                            ?: (root["message"] as? JsonPrimitive)?.contentOrNull
                    }.getOrNull()
                val hint =
                    when (code) {
                        400 -> "音频格式不被支持"
                        401 -> "DeepSeek API Key 无效或已过期"
                        402 -> "DeepSeek 账户余额不足"
                        413 -> "录音文件过大"
                        429 -> "语音识别请求过于频繁，请稍后再试"
                        503, 504 -> "语音识别服务繁忙，请稍后再试"
                        else -> "语音识别失败"
                    }
                throw IOException("$hint（HTTP $code）${detail?.let { "：$it" }.orEmpty()}")
            }
            val recognized =
                runCatching {
                    (Json.parseToJsonElement(text).jsonObject["text"] as? JsonPrimitive)?.contentOrNull
                }.getOrNull()
            recognized?.trim()?.takeIf { it.isNotEmpty() } ?: throw IOException("没有识别到语音内容，请重试。")
        }

    private fun endpoint(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/').ifEmpty { "https://api.deepseek.com" }
        return when {
            base.endsWith("/tools/asr") -> base
            base.endsWith("/v1") -> "$base/tools/asr"
            else -> "$base/v1/tools/asr"
        }
    }
}
