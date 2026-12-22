package io.github.colonelpanic8.freefall.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** JNI bridge to the bundled llama.cpp CPU engine. */
internal object LocalLlama {
    init {
        System.loadLibrary("freefall_llm")
    }

    private var handle = 0L
    private var loadedPath = ""
    private var loadedContext = 0
    private var loadedThreads = 0
    private var loadedStamp = 0L

    @Synchronized
    fun generate(
        modelPath: String,
        contextSize: Int,
        threads: Int,
        system: String,
        user: String,
        maxTokens: Int,
    ): String {
        ensureLoaded(modelPath, contextSize, threads)
        val current = handle
        if (current == 0L) throw IOException("本地模型尚未加载。")
        val result =
            nativeGenerate(
                current,
                system,
                user,
                maxTokens,
                0.2f,
                0.9f,
                (System.currentTimeMillis() and 0x7FFFFFFF).toInt(),
            )
        return result ?: throw IOException("本地模型没有返回内容。")
    }

    @Synchronized
    fun ensureLoaded(
        modelPath: String,
        contextSize: Int,
        threads: Int,
    ) {
        val file = File(modelPath)
        if (!file.isFile) throw IOException("找不到 GGUF 模型文件，请在设置中重新选择。")
        val absolutePath = file.absolutePath
        val stamp = file.length() * 31L + file.lastModified()
        if (handle != 0L &&
            absolutePath == loadedPath &&
            contextSize == loadedContext &&
            threads == loadedThreads &&
            stamp == loadedStamp
        ) {
            return
        }
        if (handle != 0L) {
            nativeFree(handle)
            handle = 0L
            loadedPath = ""
            loadedStamp = 0L
        }
        val loaded = nativeLoadModel(absolutePath, contextSize, threads, 0)
        if (loaded == 0L) throw IOException("无法加载 GGUF 模型，请确认文件完整且为有效的 GGUF 模型。")
        handle = loaded
        loadedPath = absolutePath
        loadedContext = contextSize
        loadedThreads = threads
        loadedStamp = stamp
    }

    @Synchronized
    fun unload() {
        if (handle != 0L) {
            nativeFree(handle)
            handle = 0L
            loadedPath = ""
            loadedStamp = 0L
        }
    }

    private external fun nativeLoadModel(
        path: String,
        nCtx: Int,
        nThreads: Int,
        nGpuLayers: Int,
    ): Long

    private external fun nativeGenerate(
        handle: Long,
        system: String,
        user: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        seed: Int,
    ): String?

    private external fun nativeFree(handle: Long)
}

internal class LocalLlamaClient(
    private val config: AiConfig,
) : AiCompletionClient {
    override suspend fun complete(
        system: String,
        user: String,
        imageBase64Jpeg: String?,
    ): String =
        withContext(Dispatchers.IO) {
            if (imageBase64Jpeg != null) throw IOException("内置本地 GGUF 文本模型不支持图片输入。")
            LocalLlama.generate(
                config.localModelPath,
                config.localContextSize,
                config.localThreads,
                system,
                user,
                config.localMaxTokens,
            )
        }
}
