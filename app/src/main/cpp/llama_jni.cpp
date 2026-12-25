#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "LocalAgentLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#if HAVE_LLAMA_CPP
#include "llama.h"
#endif

namespace {
std::mutex g_mutex;
std::atomic<bool> g_cancel{false};
std::string g_loaded_path;
std::string g_lora_path;
std::string g_last_cache_stats = "cached=0,prefill=0";

jbyteArray to_jbytes(JNIEnv* env, const std::string& s) {
    const jsize len = static_cast<jsize>(s.size());
    jbyteArray arr = env->NewByteArray(len);
    if (arr != nullptr && len > 0) {
        env->SetByteArrayRegion(arr, 0, len, reinterpret_cast<const jbyte*>(s.data()));
    }
    return arr;
}

#if HAVE_LLAMA_CPP
llama_model* g_model = nullptr;
llama_context* g_ctx = nullptr;
const llama_vocab* g_vocab = nullptr;
llama_adapter_lora* g_lora = nullptr;
std::vector<llama_token> g_cached_tokens;
int g_n_ctx = 2048;
int g_n_batch = 512;
int g_n_threads = 4;
int g_n_threads_batch = 6;
std::string g_kv_mode = "f16_auto";

void clear_kv_locked() {
    if (g_ctx != nullptr) {
        llama_memory_clear(llama_get_memory(g_ctx), true);
    }
    g_cached_tokens.clear();
}

void free_lora_locked() {
    if (g_lora != nullptr) {
        if (g_ctx != nullptr) {
            llama_set_adapters_lora(g_ctx, nullptr, 0, nullptr);
        }
        llama_adapter_lora_free(g_lora);
        g_lora = nullptr;
    }
    g_lora_path.clear();
    clear_kv_locked();
}

void free_locked() {
    free_lora_locked();
    if (g_ctx != nullptr) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model != nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_vocab = nullptr;
    g_loaded_path.clear();
    g_last_cache_stats = "cached=0,prefill=0";
}

bool ends_with(const std::string& s, const std::string& suffix) {
    return s.size() >= suffix.size() &&
           s.compare(s.size() - suffix.size(), suffix.size(), suffix) == 0;
}
#endif
} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_localagent_app_core_llm_LlamaCppBridge_nativeIsBackendCompiled(JNIEnv*, jobject) {
#if HAVE_LLAMA_CPP
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_localagent_app_core_llm_LlamaCppBridge_nativeIsLoaded(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
#if HAVE_LLAMA_CPP
    return (g_model != nullptr && g_ctx != nullptr) ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jstring JNICALL
Java_com_localagent_app_core_llm_LlamaCppBridge_nativeLoadedPath(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return env->NewStringUTF(g_loaded_path.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_localagent_app_core_llm_LlamaCppBridge_nativeLoadedLoraPath(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return env->NewStringUTF(g_lora_path.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_localagent_app_core_llm_LlamaCppBridge_nativeLastCacheStats(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return env->NewStringUTF(g_last_cache_stats.c_str());
}

JNIEXPORT jboolean JNICALL
Java_com_localagent_app_core_llm_LlamaCppBridge_nativeLoadModel(
    JNIEnv* env,
    jobject,
    jstring modelPath,
    jint nCtx,
    jint nThreads,
    jint nThreadsBatch
) {
#if HAVE_LLAMA_CPP
    const char* pathChars = env->GetStringUTFChars(modelPath, nullptr);
    if (!pathChars) return JNI_FALSE;
    std::string path(pathChars);
    env->ReleaseStringUTFChars(modelPath, pathChars);

    std::lock_guard<std::mutex> lock(g_mutex);
    free_locked();

    static bool backend_initialized = false;
    if (!backend_initialized) {
        llama_backend_init();
        backend_initialized = true;
    }

    llama_model_params mparams = llama_model_default_params();
    mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
    g_model = llama_model_load_from_file(path.c_str(), mparams);
    if (!g_model) {
        LOGE("Failed to load model: %s", path.c_str());
        return JNI_FALSE;
    }

    g_vocab = llama_model_get_vocab(g_model);
    g_n_ctx = nCtx > 512 ? nCtx : 2048;
    g_n_batch = std::min(512, g_n_ctx);
    g_n_threads = nThreads > 0 ? nThreads : 4;
    g_n_threads_batch = nThreadsBatch > 0 ? nThreadsBatch : std::max(g_n_threads, 6);

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(g_n_ctx);
    cparams.n_batch = static_cast<uint32_t>(g_n_batch);
    cparams.n_ubatch = static_cast<uint32_t>(g_n_batch);
    cparams.n_threads = g_n_threads;
    cparams.n_threads_batch = g_n_threads_batch;

    // Prefer Flash Attention + Q8_0 KV cache to cut mobile RAM bandwidth
    cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
    cparams.type_k = GGML_TYPE_Q8_0;
    cparams.type_v = GGML_TYPE_Q8_0;
    g_ctx = llama_init_from_model(g_model, cparams);
    g_kv_mode = "q8_fa";
    if (!g_ctx) {
        LOGI("Q8_0 KV + Flash Attention unsupported by model; falling back to F16 + Auto FA");
        cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
        cparams.type_k = GGML_TYPE_F16;
        cparams.type_v = GGML_TYPE_F16;
        g_ctx = llama_init_from_model(g_model, cparams);
        g_kv_mode = "f16_auto";
    }
    if (!g_ctx) {
        LOGE("Failed to create llama context for: %s", path.c_str());
        free_locked();
        return JNI_FALSE;
    }

    g_loaded_path = path;
    g_cached_tokens.clear();
    LOGI("Loaded GGUF model: %s (ctx=%d, batch=%d, threads=%d, threads_batch=%d, kv=%s)",
         path.c_str(), g_n_ctx, g_n_batch, g_n_threads, g_n_threads_batch, g_kv_mode.c_str());
    return JNI_TRUE;
#else
    (void)env;
    (void)modelPath;
    (void)nCtx;
    (void)nThreads;
    (void)nThreadsBatch;
    LOGI("nativeLoadModel called but compiled without llama.cpp backend (HAVE_LLAMA_CPP=0)");
    return JNI_FALSE;
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_localagent_app_core_llm_LlamaCppBridge_nativeApplyLora(
    JNIEnv* env,
    jobject,
    jstring loraPath,
    jfloat scale
) {
#if HAVE_LLAMA_CPP
    const char* pathChars = env->GetStringUTFChars(loraPath, nullptr);
    if (!pathChars) return JNI_FALSE;
    std::string path(pathChars);
    env->ReleaseStringUTFChars(loraPath, pathChars);

    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_ctx) {
        LOGE("Cannot apply LoRA: no base model loaded");
        return JNI_FALSE;
    }

    free_lora_locked();
    g_lora = llama_adapter_lora_init(g_model, path.c_str());
    if (!g_lora) {
        LOGE("Failed to init LoRA adapter: %s", path.c_str());
        return JNI_FALSE;
    }

    float s = scale;
    int rc = llama_set_adapters_lora(g_ctx, &g_lora, 1, &s);
    if (rc != 0) {
        LOGE("llama_set_adapters_lora failed rc=%d for %s", rc, path.c_str());
        free_lora_locked();
        return JNI_FALSE;
    }

    g_lora_path = path;
    clear_kv_locked();
    LOGI("Applied LoRA adapter: %s (scale=%.2f)", path.c_str(), scale);
    return JNI_TRUE;
#else
    (void)env;
    (void)loraPath;
    (void)scale;
    return JNI_FALSE;
#endif
}

JNIEXPORT void JNICALL
Java_com_localagent_app_core_llm_LlamaCppBridge_nativeClearLora(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
#if HAVE_LLAMA_CPP
    free_lora_locked();
#endif
}

JNIEXPORT void JNICALL
Java_com_localagent_app_core_llm_LlamaCppBridge_nativeUnloadModel(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
#if HAVE_LLAMA_CPP
    free_locked();
#endif
}

JNIEXPORT void JNICALL
Java_com_localagent_app_core_llm_LlamaCppBridge_nativeCancel(JNIEnv*, jobject) {
    g_cancel.store(true);
}

JNIEXPORT jstring JNICALL
Java_com_localagent_app_core_llm_LlamaCppBridge_nativeApplyChatTemplate(
    JNIEnv* env,
    jobject,
    jobjectArray rolesArr,
    jobjectArray contentsArr,
    jboolean addAssistant
) {
#if HAVE_LLAMA_CPP
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || rolesArr == nullptr || contentsArr == nullptr) {
        return env->NewStringUTF("");
    }
    const char* tmpl = llama_model_chat_template(g_model, nullptr);
    if (tmpl == nullptr || tmpl[0] == '\0') {
        return env->NewStringUTF("");
    }

    const jsize count = env->GetArrayLength(rolesArr);
    if (count <= 0 || count != env->GetArrayLength(contentsArr)) {
        return env->NewStringUTF("");
    }

    std::vector<std::string> roleStrs;
    std::vector<std::string> contentStrs;
    roleStrs.reserve(static_cast<size_t>(count));
    contentStrs.reserve(static_cast<size_t>(count));

    for (jsize i = 0; i < count; ++i) {
        auto jRole = static_cast<jstring>(env->GetObjectArrayElement(rolesArr, i));
        auto jContent = static_cast<jstring>(env->GetObjectArrayElement(contentsArr, i));
        const char* r = jRole ? env->GetStringUTFChars(jRole, nullptr) : nullptr;
        const char* c = jContent ? env->GetStringUTFChars(jContent, nullptr) : nullptr;
        roleStrs.emplace_back(r ? r : "user");
        contentStrs.emplace_back(c ? c : "");
        if (r) env->ReleaseStringUTFChars(jRole, r);
        if (c) env->ReleaseStringUTFChars(jContent, c);
        if (jRole) env->DeleteLocalRef(jRole);
        if (jContent) env->DeleteLocalRef(jContent);
    }

    std::vector<llama_chat_message> msgs;
    msgs.reserve(static_cast<size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        msgs.push_back(llama_chat_message{
            roleStrs[static_cast<size_t>(i)].c_str(),
            contentStrs[static_cast<size_t>(i)].c_str()
        });
    }

    int32_t needed = llama_chat_apply_template(
        tmpl,
        msgs.data(),
        msgs.size(),
        addAssistant == JNI_TRUE,
        nullptr,
        0
    );
    if (needed <= 0) {
        return env->NewStringUTF("");
    }
    std::vector<char> outBuf(static_cast<size_t>(needed) + 1, '\0');
    int32_t written = llama_chat_apply_template(
        tmpl,
        msgs.data(),
        msgs.size(),
        addAssistant == JNI_TRUE,
        outBuf.data(),
        static_cast<int32_t>(outBuf.size())
    );
    if (written <= 0) {
        return env->NewStringUTF("");
    }
    outBuf[static_cast<size_t>(std::min(written, static_cast<int32_t>(outBuf.size() - 1)))] = '\0';
    return env->NewStringUTF(outBuf.data());
#else
    (void)rolesArr;
    (void)contentsArr;
    (void)addAssistant;
    return env->NewStringUTF("");
#endif
}

JNIEXPORT jbyteArray JNICALL
Java_com_localagent_app_core_llm_LlamaCppBridge_nativeGenerateBytes(
    JNIEnv* env,
    jobject,
    jstring prompt,
    jint maxTokens,
    jfloat temperature,
    jboolean usePromptCache,
    jstring grammarStr,
    jint pinnedPrefixChars,
    jobject callback
) {
#if HAVE_LLAMA_CPP
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_ctx || !g_vocab) {
        return to_jbytes(env, "ERROR: No GGUF model is loaded.");
    }

    g_cancel.store(false);
    const char* promptChars = env->GetStringUTFChars(prompt, nullptr);
    if (!promptChars) return to_jbytes(env, "ERROR: Empty prompt.");
    std::string promptStr(promptChars);
    env->ReleaseStringUTFChars(prompt, promptChars);

    std::string grammar;
    if (grammarStr != nullptr) {
        const char* gChars = env->GetStringUTFChars(grammarStr, nullptr);
        if (gChars != nullptr) {
            grammar.assign(gChars);
            env->ReleaseStringUTFChars(grammarStr, gChars);
        }
    }

    jmethodID onTokenBytesMethod = nullptr;
    if (callback != nullptr) {
        jclass cbClass = env->GetObjectClass(callback);
        onTokenBytesMethod = env->GetMethodID(cbClass, "onTokenBytes", "([B)V");
    }

    // Tokenize prompt
    const int n_prompt_max = -llama_tokenize(
        g_vocab,
        promptStr.c_str(),
        static_cast<int32_t>(promptStr.size()),
        nullptr,
        0,
        true,
        true
    );
    if (n_prompt_max <= 0) {
        return to_jbytes(env, "ERROR: Failed to tokenize prompt.");
    }

    std::vector<llama_token> tokens(static_cast<size_t>(n_prompt_max));
    int n_tokens = llama_tokenize(
        g_vocab,
        promptStr.c_str(),
        static_cast<int32_t>(promptStr.size()),
        tokens.data(),
        static_cast<int32_t>(tokens.size()),
        true,
        true
    );
    if (n_tokens <= 0) {
        return to_jbytes(env, "ERROR: Tokenization failed.");
    }
    tokens.resize(static_cast<size_t>(n_tokens));

    // Keep room for generated tokens inside context window while PRESERVING the pinned system prefix!
    const int max_prompt_tokens = std::max(128, g_n_ctx - std::min(512, std::max(128, maxTokens)));
    if (static_cast<int>(tokens.size()) > max_prompt_tokens) {
        int keep_head = 0;
        if (pinnedPrefixChars > 0 && static_cast<size_t>(pinnedPrefixChars) < promptStr.size()) {
            const int head_max = -llama_tokenize(
                g_vocab,
                promptStr.c_str(),
                static_cast<int32_t>(pinnedPrefixChars),
                nullptr,
                0,
                true,
                true
            );
            if (head_max > 0) {
                keep_head = std::min(head_max, max_prompt_tokens / 2);
            }
        }
        const int keep_tail = std::max(64, max_prompt_tokens - keep_head);
        if (keep_head > 0 && keep_head + keep_tail < static_cast<int>(tokens.size())) {
            std::vector<llama_token> clamped;
            clamped.reserve(static_cast<size_t>(keep_head + keep_tail));
            clamped.insert(clamped.end(), tokens.begin(), tokens.begin() + keep_head);
            clamped.insert(clamped.end(), tokens.end() - keep_tail, tokens.end());
            tokens.swap(clamped);
        } else {
            tokens.erase(tokens.begin(), tokens.end() - max_prompt_tokens);
        }
    }
    n_tokens = static_cast<int>(tokens.size());

    // Prompt caching: reuse longest common KV-cache prefix across turns!
    int common = 0;
    llama_memory_t mem = llama_get_memory(g_ctx);
    if (usePromptCache == JNI_TRUE && !g_cached_tokens.empty()) {
        const size_t max_common = std::min(g_cached_tokens.size(), tokens.size());
        while (common < static_cast<int>(max_common) &&
               g_cached_tokens[static_cast<size_t>(common)] == tokens[static_cast<size_t>(common)]) {
            ++common;
        }
        // Always decode at least 1 token so logits exist for sampling
        if (common >= n_tokens) {
            common = n_tokens - 1;
        }
        if (common > 0) {
            if (!llama_memory_seq_rm(mem, 0, common, -1)) {
                // Hybrid/recurrent models may not support partial KV trim -> clean reset
                clear_kv_locked();
                common = 0;
            }
        } else {
            clear_kv_locked();
        }
    } else {
        clear_kv_locked();
    }

    const int prefill_count = n_tokens - common;
    char statsBuf[160];
    std::snprintf(statsBuf, sizeof(statsBuf), "cached=%d,prefill=%d,kv=%s", common, prefill_count, g_kv_mode.c_str());
    g_last_cache_stats = statsBuf;
    LOGI("Prefill starting: total=%d, cached=%d, prefill=%d, batch=%d, kv=%s", n_tokens, common, prefill_count, g_n_batch, g_kv_mode.c_str());

    const auto prefill_start = std::chrono::steady_clock::now();

    // Chunked prompt prefill respecting g_n_batch (fixes llama_decode failed on prompt!)
    for (int pos = common; pos < n_tokens; pos += g_n_batch) {
        if (g_cancel.load()) {
            clear_kv_locked();
            return to_jbytes(env, "");
        }
        const int chunk = std::min(g_n_batch, n_tokens - pos);
        llama_batch batch = llama_batch_get_one(tokens.data() + pos, chunk);
        const int rc = llama_decode(g_ctx, batch);
        if (rc != 0) {
            LOGE("llama_decode failed rc=%d pos=%d chunk=%d total=%d ctx=%d", rc, pos, chunk, n_tokens, g_n_ctx);
            clear_kv_locked();
            char errBuf[192];
            std::snprintf(
                errBuf, sizeof(errBuf),
                "ERROR: llama_decode failed (rc=%d, pos=%d, chunk=%d, total=%d, ctx=%d).",
                rc, pos, chunk, n_tokens, g_n_ctx
            );
            return to_jbytes(env, errBuf);
        }
    }

    const long long prefill_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - prefill_start
    ).count();

    // Track cached tokens for next turn
    g_cached_tokens = tokens;

    // Sampler chain (with optional GBNF grammar constraint for structured JSON/tool retries)
    auto sparams = llama_sampler_chain_default_params();
    llama_sampler* smpl = llama_sampler_chain_init(sparams);
    if (!grammar.empty()) {
        llama_sampler* grmr = llama_sampler_init_grammar(g_vocab, grammar.c_str(), "root");
        if (grmr != nullptr) {
            llama_sampler_chain_add(smpl, grmr);
            LOGI("Attached GBNF grammar sampler (%zu bytes)", grammar.size());
        } else {
            LOGE("Invalid GBNF grammar ignored; continuing unconstrained");
        }
    }
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    const std::vector<std::string> stop_seqs = {
        "<|im_end|>",
        "<end_of_turn>",
        "<|eot_id|>"
    };

    std::string output;
    const int limit = maxTokens > 0 ? maxTokens : 512;
    char buf[256];
    int gen_tokens = 0;
    const auto gen_start = std::chrono::steady_clock::now();

    for (int i = 0; i < limit; ++i) {
        if (g_cancel.load()) break;
        if (static_cast<int>(g_cached_tokens.size()) >= g_n_ctx - 2) break;

        llama_token next = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(g_vocab, next)) break;
        ++gen_tokens;

        // special=false avoids emitting raw control tags into user-facing text
        int n = llama_token_to_piece(g_vocab, next, buf, sizeof(buf), 0, false);
        if (n > 0) {
            std::string piece(buf, static_cast<size_t>(n));
            output.append(piece);

            bool hit_stop = false;
            for (const auto& stop : stop_seqs) {
                if (ends_with(output, stop)) {
                    output.erase(output.size() - stop.size());
                    hit_stop = true;
                    break;
                }
            }
            if (hit_stop) break;

            if (callback != nullptr && onTokenBytesMethod != nullptr) {
                jbyteArray jPiece = to_jbytes(env, piece);
                if (jPiece != nullptr) {
                    env->CallVoidMethod(callback, onTokenBytesMethod, jPiece);
                    env->DeleteLocalRef(jPiece);
                }
            }
        }

        llama_batch batch = llama_batch_get_one(&next, 1);
        const int rc = llama_decode(g_ctx, batch);
        if (rc != 0) {
            LOGE("llama_decode failed during generation rc=%d", rc);
            break;
        }
        g_cached_tokens.push_back(next);
    }

    const long long gen_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - gen_start
    ).count();
    const double tps = (gen_ms > 0 && gen_tokens > 0)
        ? (static_cast<double>(gen_tokens) * 1000.0 / static_cast<double>(gen_ms))
        : 0.0;
    std::snprintf(
        statsBuf, sizeof(statsBuf),
        "cached=%d,prefill=%d,prefill_ms=%lld,gen_tokens=%d,gen_ms=%lld,tps=%.2f,kv=%s",
        common, prefill_count, prefill_ms, gen_tokens, gen_ms, tps, g_kv_mode.c_str()
    );
    g_last_cache_stats = statsBuf;
    LOGI("Generation done: %s", statsBuf);

    llama_sampler_free(smpl);
    return to_jbytes(env, output);
#else
    (void)prompt;
    (void)maxTokens;
    (void)temperature;
    (void)usePromptCache;
    (void)grammarStr;
    (void)pinnedPrefixChars;
    (void)callback;
    return to_jbytes(env, "ERROR: Native llama.cpp backend is not compiled yet. Use a Cloud Release APK or LAN/Mock provider.");
#endif
}

} // extern "C"
