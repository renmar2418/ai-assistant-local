#include <jni.h>
#include <android/log.h>
#include <atomic>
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

#if HAVE_LLAMA_CPP
llama_model* g_model = nullptr;
llama_context* g_ctx = nullptr;
const llama_vocab* g_vocab = nullptr;
int g_n_ctx = 4096;
int g_n_threads = 4;

void free_locked() {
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

JNIEXPORT jboolean JNICALL
Java_com_localagent_app_core_llm_LlamaCppBridge_nativeLoadModel(
    JNIEnv* env,
    jobject,
    jstring modelPath,
    jint nCtx,
    jint nThreads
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
    g_model = llama_model_load_from_file(path.c_str(), mparams);
    if (!g_model) {
        LOGE("Failed to load model: %s", path.c_str());
        return JNI_FALSE;
    }

    g_vocab = llama_model_get_vocab(g_model);
    g_n_ctx = nCtx > 256 ? nCtx : 2048;
    g_n_threads = nThreads > 0 ? nThreads : 4;

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(g_n_ctx);
    cparams.n_threads = g_n_threads;
    cparams.n_threads_batch = g_n_threads;
    cparams.n_batch = 256;

    g_ctx = llama_init_from_model(g_model, cparams);
    if (!g_ctx) {
        LOGE("Failed to create llama context for: %s", path.c_str());
        free_locked();
        return JNI_FALSE;
    }

    g_loaded_path = path;
    LOGI("Loaded GGUF model: %s (ctx=%d, threads=%d)", path.c_str(), g_n_ctx, g_n_threads);
    return JNI_TRUE;
#else
    (void)env;
    (void)modelPath;
    (void)nCtx;
    (void)nThreads;
    LOGI("nativeLoadModel called but compiled without llama.cpp backend (HAVE_LLAMA_CPP=0)");
    return JNI_FALSE;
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
Java_com_localagent_app_core_llm_LlamaCppBridge_nativeGenerate(
    JNIEnv* env,
    jobject,
    jstring prompt,
    jint maxTokens,
    jfloat temperature,
    jobject callback
) {
#if HAVE_LLAMA_CPP
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_ctx || !g_vocab) {
        return env->NewStringUTF("ERROR: No GGUF model is loaded.");
    }

    g_cancel.store(false);
    const char* promptChars = env->GetStringUTFChars(prompt, nullptr);
    if (!promptChars) return env->NewStringUTF("ERROR: Empty prompt.");
    std::string promptStr(promptChars);
    env->ReleaseStringUTFChars(prompt, promptChars);

    jmethodID onTokenMethod = nullptr;
    if (callback != nullptr) {
        jclass cbClass = env->GetObjectClass(callback);
        onTokenMethod = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)V");
    }

    // Clear KV cache for clean stateless generation per request
    llama_memory_clear(llama_get_memory(g_ctx), true);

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
        return env->NewStringUTF("ERROR: Failed to tokenize prompt.");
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
    if (n_tokens < 0) {
        return env->NewStringUTF("ERROR: Tokenization failed.");
    }
    tokens.resize(static_cast<size_t>(n_tokens));

    // Truncate oldest tokens if prompt exceeds context window margin
    const int max_prompt_tokens = g_n_ctx - 128;
    if (static_cast<int>(tokens.size()) > max_prompt_tokens && max_prompt_tokens > 0) {
        tokens.erase(tokens.begin(), tokens.end() - max_prompt_tokens);
    }

    llama_batch batch = llama_batch_get_one(tokens.data(), static_cast<int32_t>(tokens.size()));
    if (llama_decode(g_ctx, batch) != 0) {
        return env->NewStringUTF("ERROR: llama_decode failed on prompt.");
    }

    auto sparams = llama_sampler_chain_default_params();
    llama_sampler* smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    std::string output;
    const int limit = maxTokens > 0 ? maxTokens : 512;
    char buf[256];

    for (int i = 0; i < limit; ++i) {
        if (g_cancel.load()) break;
        llama_token next = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(g_vocab, next)) break;

        int n = llama_token_to_piece(g_vocab, next, buf, sizeof(buf) - 1, 0, true);
        if (n > 0) {
            buf[n] = '\0';
            output.append(buf, static_cast<size_t>(n));
            if (callback != nullptr && onTokenMethod != nullptr) {
                jstring jPiece = env->NewStringUTF(buf);
                env->CallVoidMethod(callback, onTokenMethod, jPiece);
                env->DeleteLocalRef(jPiece);
            }
        }

        batch = llama_batch_get_one(&next, 1);
        if (llama_decode(g_ctx, batch) != 0) break;
    }

    llama_sampler_free(smpl);
    return env->NewStringUTF(output.c_str());
#else
    (void)prompt;
    (void)maxTokens;
    (void)temperature;
    (void)callback;
    return env->NewStringUTF("ERROR: Native llama.cpp backend is not compiled yet. Run scripts/setup-llama-cpp.ps1 and rebuild, or use OpenAI-compatible LAN / Mock provider.");
#endif
}

} // extern "C"
