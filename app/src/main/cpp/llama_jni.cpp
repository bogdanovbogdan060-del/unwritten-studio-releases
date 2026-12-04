// JNI bridge between Kotlin (studio.unwritten.app.llm.LlamaNative) and llama.cpp.
// One Session per loaded model. All calls for a session must come from one thread at a time
// (the Kotlin side serialises them on a dedicated dispatcher).
#include <jni.h>
#include <atomic>
#include <chrono>
#include <cstring>
#include <string>
#include <vector>
#include "llama.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "UnwrittenLLM", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "UnwrittenLLM", __VA_ARGS__)
#else
#include <cstdio>
#define LOGI(...) do { fprintf(stderr, __VA_ARGS__); fputc('\n', stderr); } while (0)
#define LOGE(...) do { fprintf(stderr, __VA_ARGS__); fputc('\n', stderr); } while (0)
#endif

namespace {

struct Session {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    int n_ctx = 0;
    int n_batch = 512;
    std::atomic<bool> cancel{false};
    long long prompt_tokens = 0, completion_tokens = 0, millis = 0, stopped_by_limit = 0, error = 0;
};

std::string jstr(JNIEnv * env, jstring s) {
    if (!s) return {};
    // Kotlin passes UTF-8 bytes via String.getBytes in the wrapper; here we accept a jstring and use GetStringUTFChars
    // only for ASCII-safe data. Text payloads arrive as byte arrays (see bytesToString).
    const char * c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

std::string bytesToString(JNIEnv * env, jbyteArray a) {
    if (!a) return {};
    jsize n = env->GetArrayLength(a);
    std::string out(static_cast<size_t>(n), '\0');
    env->GetByteArrayRegion(a, 0, n, reinterpret_cast<jbyte *>(out.data()));
    return out;
}

jbyteArray toBytes(JNIEnv * env, const std::string & s) {
    jbyteArray a = env->NewByteArray(static_cast<jsize>(s.size()));
    env->SetByteArrayRegion(a, 0, static_cast<jsize>(s.size()), reinterpret_cast<const jbyte *>(s.data()));
    return a;
}

std::vector<llama_token> tokenize(const llama_vocab * vocab, const std::string & text, bool add_special) {
    int32_t n = -llama_tokenize(vocab, text.data(), (int32_t) text.size(), nullptr, 0, add_special, true);
    if (n <= 0) n = (int32_t) text.size() + 8;
    std::vector<llama_token> toks(n);
    int32_t got = llama_tokenize(vocab, text.data(), (int32_t) text.size(), toks.data(), n, add_special, true);
    if (got < 0) { toks.resize(-got); got = llama_tokenize(vocab, text.data(), (int32_t) text.size(), toks.data(), -got, add_special, true); }
    toks.resize(got > 0 ? got : 0);
    return toks;
}

std::string piece(const llama_vocab * vocab, llama_token t) {
    char buf[256];
    int32_t n = llama_token_to_piece(vocab, t, buf, sizeof(buf), 0, false);
    if (n < 0) {
        std::string big(-n, '\0');
        n = llama_token_to_piece(vocab, t, big.data(), -n, 0, false);
        return n > 0 ? big.substr(0, n) : std::string();
    }
    return std::string(buf, n);
}

// Length of the longest prefix of s that ends on a complete UTF-8 code point.
size_t completeUtf8(const std::string & s) {
    size_t i = s.size();
    size_t back = 0;
    while (i > 0 && back < 4) {
        unsigned char c = (unsigned char) s[i - 1];
        if ((c & 0xC0) != 0x80) {
            size_t need = (c & 0x80) == 0 ? 1 : (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : (c & 0xF8) == 0xF0 ? 4 : 1;
            return (back + 1 >= need) ? s.size() : i - 1;
        }
        --i; ++back;
    }
    return s.size();
}

bool backendInit = false;

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_studio_unwritten_app_llm_LlamaNative_load(JNIEnv * env, jobject, jstring path, jint nCtx, jint nThreads, jboolean useMmap) {
    if (!backendInit) { llama_backend_init(); backendInit = true; }
    std::string p = jstr(env, path);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.use_mmap = useMmap;
    llama_model * model = llama_model_load_from_file(p.c_str(), mp);
    if (!model) { LOGE("failed to load model %s", p.c_str()); return 0; }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) nCtx;
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_threads = nThreads;
    cp.n_threads_batch = nThreads;
    llama_context * ctx = llama_init_from_model(model, cp);
    if (!ctx) { LOGE("failed to create context (n_ctx=%d)", nCtx); llama_model_free(model); return 0; }
    auto * s = new Session();
    s->model = model; s->ctx = ctx; s->vocab = llama_model_get_vocab(model); s->n_ctx = (int) llama_n_ctx(ctx);
    LOGI("model loaded: %s, ctx=%d, params=%llu", p.c_str(), s->n_ctx, (unsigned long long) llama_model_n_params(model));
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT void JNICALL
Java_studio_unwritten_app_llm_LlamaNative_free(JNIEnv *, jobject, jlong h) {
    auto * s = reinterpret_cast<Session *>(h);
    if (!s) return;
    if (s->ctx) llama_free(s->ctx);
    if (s->model) llama_model_free(s->model);
    delete s;
}

JNIEXPORT jint JNICALL
Java_studio_unwritten_app_llm_LlamaNative_contextSize(JNIEnv *, jobject, jlong h) {
    auto * s = reinterpret_cast<Session *>(h);
    return s ? s->n_ctx : 0;
}

JNIEXPORT jint JNICALL
Java_studio_unwritten_app_llm_LlamaNative_countTokens(JNIEnv * env, jobject, jlong h, jbyteArray text) {
    auto * s = reinterpret_cast<Session *>(h);
    if (!s) return -1;
    return (jint) tokenize(s->vocab, bytesToString(env, text), false).size();
}

/** Formats messages with the model's built-in chat template. roles: "system" | "user" | "assistant". Returns UTF-8 bytes or null. */
JNIEXPORT jbyteArray JNICALL
Java_studio_unwritten_app_llm_LlamaNative_applyTemplate(JNIEnv * env, jobject, jlong h, jobjectArray roles, jobjectArray contents) {
    auto * s = reinterpret_cast<Session *>(h);
    if (!s) return nullptr;
    const char * tmpl = llama_model_chat_template(s->model, nullptr);
    if (!tmpl) return nullptr;
    jsize n = env->GetArrayLength(roles);
    std::vector<std::string> r(n), c(n);
    std::vector<llama_chat_message> msgs(n);
    size_t total = 0;
    for (jsize i = 0; i < n; ++i) {
        r[i] = jstr(env, (jstring) env->GetObjectArrayElement(roles, i));
        c[i] = bytesToString(env, (jbyteArray) env->GetObjectArrayElement(contents, i));
        total += c[i].size();
    }
    for (jsize i = 0; i < n; ++i) msgs[i] = { r[i].c_str(), c[i].c_str() };
    std::vector<char> buf(total * 2 + 1024);
    int32_t len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
    if (len < 0) return nullptr;
    if ((size_t) len > buf.size()) { buf.resize(len + 1); len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size()); }
    return toBytes(env, std::string(buf.data(), len));
}

JNIEXPORT void JNICALL
Java_studio_unwritten_app_llm_LlamaNative_cancel(JNIEnv *, jobject, jlong h) {
    auto * s = reinterpret_cast<Session *>(h);
    if (s) s->cancel = true;
}

/**
 * Generates a completion for an already-templated prompt. Returns the UTF-8 bytes of the generated text.
 * callback (nullable) receives complete UTF-8 chunks as byte[] and may return false to stop early.
 */
JNIEXPORT jbyteArray JNICALL
Java_studio_unwritten_app_llm_LlamaNative_generate(JNIEnv * env, jobject, jlong h, jbyteArray promptBytes, jint maxTokens,
                                                   jfloat temperature, jfloat topP, jint seed, jobjectArray stops, jobject callback) {
    auto * s = reinterpret_cast<Session *>(h);
    if (!s) return nullptr;
    s->cancel = false; s->error = 0; s->stopped_by_limit = 0;
    auto t0 = std::chrono::steady_clock::now();
    std::string prompt = bytesToString(env, promptBytes);
    std::vector<std::string> stopList;
    if (stops) for (jsize i = 0; i < env->GetArrayLength(stops); ++i) stopList.push_back(bytesToString(env, (jbyteArray) env->GetObjectArrayElement(stops, i)));

    llama_memory_clear(llama_get_memory(s->ctx), true);
    std::vector<llama_token> toks = tokenize(s->vocab, prompt, true);
    s->prompt_tokens = (long long) toks.size();
    int budget = s->n_ctx - (int) toks.size() - 4;
    if (budget <= 16) { s->error = 1; LOGE("prompt too long: %zu tokens for ctx %d", toks.size(), s->n_ctx); return nullptr; }
    int limit = maxTokens < budget ? maxTokens : budget;

    for (size_t i = 0; i < toks.size(); i += s->n_batch) {
        int n = (int) std::min<size_t>(s->n_batch, toks.size() - i);
        llama_batch b = llama_batch_get_one(toks.data() + i, n);
        if (llama_decode(s->ctx, b) != 0) { s->error = 2; LOGE("prompt decode failed"); return nullptr; }
        if (s->cancel) return nullptr;
    }

    llama_sampler * smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_penalties(256, 1.08f, 0.0f, 0.0f));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(topP, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(seed < 0 ? LLAMA_DEFAULT_SEED : (uint32_t) seed));
    }

    jclass cbClass = callback ? env->GetObjectClass(callback) : nullptr;
    jmethodID onToken = cbClass ? env->GetMethodID(cbClass, "onToken", "([B)Z") : nullptr;

    std::string out, pending;
    int produced = 0;
    bool stopped = false;
    while (produced < limit && !s->cancel) {
        llama_token tok = llama_sampler_sample(smpl, s->ctx, -1);
        if (llama_vocab_is_eog(s->vocab, tok)) break;
        std::string p = piece(s->vocab, tok);
        out += p; pending += p;
        produced++;
        for (const auto & st : stopList) {
            if (!st.empty() && out.size() >= st.size() && out.find(st, out.size() > st.size() + p.size() ? out.size() - st.size() - p.size() : 0) != std::string::npos) {
                out = out.substr(0, out.rfind(st)); stopped = true; break;
            }
        }
        if (stopped) break;
        if (onToken) {
            size_t ok = completeUtf8(pending);
            if (ok > 0) {
                jbyteArray chunk = toBytes(env, pending.substr(0, ok));
                jboolean cont = env->CallBooleanMethod(callback, onToken, chunk);
                env->DeleteLocalRef(chunk);
                pending.erase(0, ok);
                if (!cont) break;
            }
        }
        llama_batch b = llama_batch_get_one(&tok, 1);
        if (llama_decode(s->ctx, b) != 0) { s->error = 3; LOGE("decode failed at token %d", produced); break; }
    }
    llama_sampler_free(smpl);
    s->completion_tokens = produced;
    s->stopped_by_limit = (produced >= limit) ? 1 : 0;
    s->millis = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count();
    return toBytes(env, out);
}

/** [promptTokens, completionTokens, millis, stoppedByLimit, errorCode] for the last generate() call. */
JNIEXPORT jlongArray JNICALL
Java_studio_unwritten_app_llm_LlamaNative_lastStats(JNIEnv * env, jobject, jlong h) {
    auto * s = reinterpret_cast<Session *>(h);
    jlong v[5] = {0, 0, 0, 0, -1};
    if (s) { v[0] = s->prompt_tokens; v[1] = s->completion_tokens; v[2] = s->millis; v[3] = s->stopped_by_limit; v[4] = s->error; }
    jlongArray a = env->NewLongArray(5);
    env->SetLongArrayRegion(a, 0, 5, v);
    return a;
}

JNIEXPORT jstring JNICALL
Java_studio_unwritten_app_llm_LlamaNative_systemInfo(JNIEnv * env, jobject) {
    return env->NewStringUTF(llama_print_system_info());
}

} // extern "C"
