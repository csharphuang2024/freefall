package io.github.colonelpanic8.freefall.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

internal interface AiCompletionClient {
    suspend fun complete(
        system: String,
        user: String,
        imageBase64Jpeg: String?,
    ): String

    fun close() {}
}

/** OpenAI-compatible `/chat/completions` client used for DeepSeek and compatible endpoints. */
internal class OpenAiCompatibleClient(
    baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val maxTokens: Int = 1024,
    private val vision: Boolean = false,
) : AiCompletionClient {
    private val endpoint =
        baseUrl.trim().trimEnd('/').let { url ->
            if (url.endsWith("/chat/completions")) url else "$url/chat/completions"
        }

    private val http =
        OkHttpClient
            .Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(150, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

    override suspend fun complete(
        system: String,
        user: String,
        imageBase64Jpeg: String?,
    ): String =
        withContext(Dispatchers.IO) {
            val body =
                buildJsonObject {
                    put("model", model)
                    put("temperature", 0.2)
                    put("max_tokens", maxTokens)
                    put("stream", false)
                    putJsonArray("messages") {
                        addJsonObject {
                            put("role", "system")
                            put("content", system)
                        }
                        addJsonObject {
                            put("role", "user")
                            if (vision && imageBase64Jpeg != null) {
                                putJsonArray("content") {
                                    addJsonObject {
                                        put("type", "text")
                                        put("text", user)
                                    }
                                    addJsonObject {
                                        put("type", "image_url")
                                        putJsonObject("image_url") {
                                            put("url", "data:image/jpeg;base64,$imageBase64Jpeg")
                                        }
                                    }
                                }
                            } else {
                                put("content", user)
                            }
                        }
                    }
                }
            val requestBuilder =
                Request
                    .Builder()
                    .url(endpoint)
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "Freefall-CN/1.0")
                    .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            if (apiKey.isNotBlank()) requestBuilder.header("Authorization", "Bearer $apiKey")
            val request = requestBuilder.build()
            val (code, text) =
                try {
                    http.newCall(request).execute().use { response ->
                        response.code to response.body.string()
                    }
                } catch (error: IOException) {
                    throw IOException("无法连接 AI 接口（$endpoint）：${error.message ?: "网络错误"}")
                }
            if (code !in 200..299) {
                val detail = extractError(text)
                val hint =
                    when (code) {
                        401 -> "API Key 无效或已过期"
                        402 -> "账户余额不足"
                        403 -> "没有访问该模型的权限"
                        404 -> "接口地址或模型名称不正确"
                        429 -> "请求过于频繁或额度已用尽"
                        else -> "接口返回错误"
                    }
                throw IOException("$hint（HTTP $code）${detail?.let { "：$it" }.orEmpty()}")
            }
            val content =
                runCatching {
                    Json
                        .parseToJsonElement(text)
                        .jsonObject
                        .getValue("choices")
                        .jsonArray
                        .first()
                        .jsonObject
                        .getValue("message")
                        .jsonObject
                        .get("content")
                        ?.jsonPrimitive
                        ?.contentOrNull
                }.getOrNull()
            if (content.isNullOrBlank()) throw IOException("AI 接口没有返回有效内容。")
            content
        }

    private fun extractError(raw: String): String? =
        runCatching {
            val root = Json.parseToJsonElement(raw).jsonObject
            val error = root["error"] as? JsonObject
            val message = (error?.get("message") as? JsonPrimitive)?.contentOrNull ?: (root["message"] as? JsonPrimitive)?.contentOrNull
            message?.take(200)
        }.getOrNull()

    override fun close() {
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
