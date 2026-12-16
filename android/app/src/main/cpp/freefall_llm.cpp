#include <jni.h>
#include <android/log.h>

#include "llama.h"

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "FreefallLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr size_t kMaxOutputChars = 32 * 1024;

struct Engine {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    uint32_t n_ctx = 0;
};

std::mutex g_mutex;
bool g_backend_ready = false;

void throw_io(JNIEnv * env, const std::string & message) {
    jclass clazz = env->FindClass("java/io/IOException");
    if (clazz != nullptr) {
        env->ThrowNew(clazz, message.c_str());
    }
}

std::string jstring_to_utf8(JNIEnv * env, jstring value) {
    if (value == nullptr) return {};
    const jsize length = env->GetStringLength(value);
    const jchar * chars = env->GetStringChars(value, nullptr);
    if (chars == nullptr) return {};
    std::string out;
    out.reserve(static_cast<size_t>(length) * 3);
    for (jsize i = 0; i < length; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < length) {
            const uint32_t low = chars[i + 1];
            if (low >= 0xDC00 && low <= 0xDFFF) {
                cp = 0x10000 + ((cp - 0xD800) << 10) + (low - 0xDC00);
                ++i;
            }
        }
        if (cp < 0x80) {
            out.push_back(static_cast<char>(cp));
        } else if (cp < 0x800) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp < 0x10000) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }
    env->ReleaseStringChars(value, chars);
    return out;
}

jstring utf8_to_jstring(JNIEnv * env, const std::string & value) {
    std::vector<jchar> out;
    out.reserve(value.size());
    size_t i = 0;
    while (i < value.size()) {
        const uint8_t c = static_cast<uint8_t>(value[i]);
        uint32_t cp = 0xFFFD;
        int extra = 0;
        if (c < 0x80) {
            cp = c;
        } else if ((c & 0xE0) == 0xC0) {
            cp = c & 0x1F;
            extra = 1;
        } else if ((c & 0xF0) == 0xE0) {
            cp = c & 0x0F;
            extra = 2;
        } else if ((c & 0xF8) == 0xF0) {
            cp = c & 0x07;
            extra = 3;
        }
        bool valid = true;
        for (int k = 1; k <= extra; ++k) {
            if (i + k >= value.size() || (static_cast<uint8_t>(value[i + k]) & 0xC0) != 0x80) {
                valid = false;
                break;
            }
            cp = (cp << 6) | (static_cast<uint8_t>(value[i + k]) & 0x3F);
        }
        if (!valid) {
            out.push_back(0xFFFD);
            i += 1;
            continue;
        }
        i += 1 + static_cast<size_t>(extra);
        if (cp <= 0xFFFF) {
            out.push_back(static_cast<jchar>(cp));
        } else if (cp <= 0x10FFFF) {
            cp -= 0x10000;
            out.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            out.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        } else {
            out.push_back(0xFFFD);
        }
    }
    return env->NewString(out.data(), static_cast<jsize>(out.size()));
}

void append_piece(const llama_vocab * vocab, llama_token token, std::string & out) {
    char buf[256];
    int32_t n = llama_token_to_piece(vocab, token, buf, static_cast<int32_t>(sizeof(buf)), 0, false);
    if (n < 0) {
        std::vector<char> big(static_cast<size_t>(-n) + 1);
        n = llama_token_to_piece(vocab, token, big.data(), static_cast<int32_t>(big.size()), 0, false);
        if (n > 0) out.append(big.data(), static_cast<size_t>(n));
    } else if (n > 0) {
        out.append(buf, static_cast<size_t>(n));
    }
}

std::string apply_template(
    const llama_model * model,
    const std::string & system,
    const std::string & user) {
    llama_chat_message messages[2] = {
        {"system", system.c_str()},
        {"user", user.c_str()},
    };
    const char * model_template = llama_model_chat_template(model, nullptr);
    const char * templates[2] = {model_template, "chatml"};
    for (const char * tmpl : templates) {
        if (tmpl == nullptr) continue;
        size_t capacity = 2 * (system.size() + user.size()) + 4096;
        std::vector<char> buf(capacity);
        int32_t needed = llama_chat_apply_template(
            tmpl, messages, 2, true, buf.data(), static_cast<int32_t>(buf.size()));
        if (needed < 0) continue;
        if (static_cast<size_t>(needed) > buf.size()) {
            buf.resize(static_cast<size_t>(needed) + 1);
            needed = llama_chat_apply_template(
                tmpl, messages, 2, true, buf.data(), static_cast<int32_t>(buf.size()));
            if (needed < 0) continue;
        }
        return std::string(buf.data(), static_cast<size_t>(std::min<size_t>(needed, buf.size())));
    }
    return "<|im_start|>system\n" + system + "<|im_end|>\n<|im_start|>user\n" + user +
        "<|im_end|>\n<|im_start|>assistant\n";
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_colonelpanic8_freefall_ai_LocalLlama_nativeLoadModel(
    JNIEnv * env,
    jobject /* thiz */,
    jstring path,
    jint n_ctx,
    jint n_threads,
    jint n_gpu_layers) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_backend_ready) {
        llama_backend_init();
        g_backend_ready = true;
    }
    const std::string model_path = jstring_to_utf8(env, path);
    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = n_gpu_layers;
    llama_model * model = llama_model_load_from_file(model_path.c_str(), mparams);
    if (model == nullptr) {
        throw_io(env, "无法加载 GGUF 模型文件，请确认文件完整且为有效的 GGUF 模型。");
        return 0;
    }
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(n_ctx);
    cparams.n_batch = 512;
    cparams.n_ubatch = 512;
    cparams.n_threads = n_threads;
    cparams.n_threads_batch = n_threads;
    llama_context * ctx = llama_init_from_model(model, cparams);
    if (ctx == nullptr) {
        llama_model_free(model);
        throw_io(env, "无法创建推理上下文，可能是内存不足；请调小上下文长度后重试。");
        return 0;
    }
    Engine * engine = new Engine();
    engine->model = model;
    engine->ctx = ctx;
    engine->vocab = llama_model_get_vocab(model);
    engine->n_ctx = llama_n_ctx(ctx);
    return reinterpret_cast<jlong>(engine);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_colonelpanic8_freefall_ai_LocalLlama_nativeFree(
    JNIEnv * /* env */,
    jobject /* thiz */,
    jlong handle) {
    std::lock_guard<std::mutex> lock(g_mutex);
    Engine * engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr) return;
    if (engine->ctx != nullptr) llama_free(engine->ctx);
    if (engine->model != nullptr) llama_model_free(engine->model);
    delete engine;
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_colonelpanic8_freefall_ai_LocalLlama_nativeGenerate(
    JNIEnv * env,
    jobject /* thiz */,
    jlong handle,
    jstring system_prompt,
    jstring user_prompt,
    jint max_tokens,
    jfloat temperature,
    jfloat top_p,
    jint seed) {
    std::lock_guard<std::mutex> lock(g_mutex);
    Engine * engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr || engine->ctx == nullptr) {
        throw_io(env, "本地模型尚未加载。");
        return nullptr;
    }
    const std::string system = jstring_to_utf8(env, system_prompt);
    const std::string user = jstring_to_utf8(env, user_prompt);
    const std::string prompt = apply_template(engine->model, system, user);

    int32_t n_tokens = llama_tokenize(
        engine->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
        nullptr, 0, true, true);
    if (n_tokens < 0) n_tokens = -n_tokens;
    if (n_tokens <= 0) {
        throw_io(env, "提示词分词失败。");
        return nullptr;
    }
    std::vector<llama_token> tokens(static_cast<size_t>(n_tokens));
    const int32_t got = llama_tokenize(
        engine->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
        tokens.data(), n_tokens, true, true);
    if (got < 0) {
        throw_io(env, "提示词分词失败。");
        return nullptr;
    }
    tokens.resize(static_cast<size_t>(got));

    int32_t max_new = std::max(1, static_cast<int32_t>(max_tokens));
    const uint32_t n_ctx = engine->n_ctx;
    if (static_cast<uint32_t>(max_new) >= n_ctx) {
        max_new = static_cast<int32_t>(n_ctx / 2);
    }
    const size_t keep = n_ctx > static_cast<uint32_t>(max_new) ? n_ctx - static_cast<uint32_t>(max_new) : n_ctx / 2;
    if (tokens.size() > keep && keep > 1) {
        const size_t drop = tokens.size() - keep;
        tokens.erase(tokens.begin() + 1, tokens.begin() + 1 + static_cast<std::ptrdiff_t>(drop));
    }
    if (static_cast<uint32_t>(tokens.size()) + static_cast<uint32_t>(max_new) > n_ctx) {
        max_new = static_cast<int32_t>(n_ctx) - static_cast<int32_t>(tokens.size());
        if (max_new < 1) {
            throw_io(env, "提示词超出模型上下文长度，请调大上下文长度或精简内容。");
            return nullptr;
        }
    }

    llama_memory_clear(llama_get_memory(engine->ctx), true);
    const uint32_t n_batch = std::max<uint32_t>(1, llama_n_batch(engine->ctx));
    for (size_t i = 0; i < tokens.size(); i += n_batch) {
        const int32_t chunk = static_cast<int32_t>(std::min<size_t>(n_batch, tokens.size() - i));
        llama_batch batch = llama_batch_get_one(tokens.data() + i, chunk);
        const int32_t rc = llama_decode(engine->ctx, batch);
        if (rc != 0) {
            LOGE("llama_decode(prompt) failed: %d", rc);
            throw_io(env, rc == 1 ? "上下文长度不足，请调大上下文长度后重试。" : "本地模型推理失败。");
            return nullptr;
        }
    }

    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler * sampler = llama_sampler_chain_init(sparams);
    if (sampler == nullptr) {
        throw_io(env, "无法创建采样器。");
        return nullptr;
    }
    if (temperature <= 0.001f) {
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(sampler, llama_sampler_init_top_p(top_p > 0.f ? top_p : 0.9f, 1));
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(static_cast<uint32_t>(seed)));
    }

    std::string output;
    output.reserve(1024);
    for (int32_t i = 0; i < max_new; ++i) {
        const llama_token id = llama_sampler_sample(sampler, engine->ctx, -1);
        if (llama_vocab_is_eog(engine->vocab, id)) break;
        append_piece(engine->vocab, id, output);
        llama_sampler_accept(sampler, id);
        if (output.size() > kMaxOutputChars) break;
        if (i + 1 >= max_new) break;
        llama_batch batch = llama_batch_get_one(const_cast<llama_token *>(&id), 1);
        const int32_t rc = llama_decode(engine->ctx, batch);
        if (rc != 0) break;
    }
    llama_sampler_free(sampler);
    return utf8_to_jstring(env, output);
}
