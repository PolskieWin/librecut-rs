#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <cstdint>
#include <cstring>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

#if defined(LIBRECUT_HAS_WHISPER) && LIBRECUT_HAS_WHISPER == 1
#include "whisper.h"
#endif

#define LOG_TAG "LibreCutWhisper"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::string json_escape(const char* input) {
    if (!input) return "";
    std::string out;
    for (const unsigned char* p = reinterpret_cast<const unsigned char*>(input); *p; ++p) {
        switch (*p) {
            case '"':  out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (*p < 0x20) {
                    char buf[8];
                    snprintf(buf, sizeof(buf), "\\u%04x", *p);
                    out += buf;
                } else {
                    out += static_cast<char>(*p);
                }
        }
    }
    return out;
}

std::string trim_copy(const std::string& s) {
    size_t start = 0;
    while (start < s.size() && (s[start] == ' ' || s[start] == '\t' || s[start] == '\n' || s[start] == '\r')) {
        ++start;
    }
    size_t end = s.size();
    while (end > start && (s[end - 1] == ' ' || s[end - 1] == '\t' || s[end - 1] == '\n' || s[end - 1] == '\r')) {
        --end;
    }
    return s.substr(start, end - start);
}

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_org_libre_cut_engine_ai_AutoCaptionEngine_nativeIsWhisperBuilt(
    JNIEnv*,
    jobject
) {
#if defined(LIBRECUT_HAS_WHISPER) && LIBRECUT_HAS_WHISPER == 1
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_libre_cut_engine_ai_AutoCaptionEngine_nativeTranscribePcm(
    JNIEnv* env,
    jobject,
    jstring j_model_path,
    jfloatArray j_pcm_16k,
    jstring j_language
) {
    if (!j_model_path || !j_pcm_16k) {
        return env->NewStringUTF("{\"ok\":false,\"error\":\"Null model path or PCM buffer\"}");
    }

#if defined(LIBRECUT_HAS_WHISPER) && LIBRECUT_HAS_WHISPER == 1
    const char* model_path = env->GetStringUTFChars(j_model_path, nullptr);
    const char* lang_cstr = j_language ? env->GetStringUTFChars(j_language, nullptr) : nullptr;
    jsize n_samples = env->GetArrayLength(j_pcm_16k);
    if (n_samples <= 0) {
        if (model_path) env->ReleaseStringUTFChars(j_model_path, model_path);
        if (lang_cstr) env->ReleaseStringUTFChars(j_language, lang_cstr);
        return env->NewStringUTF("{\"ok\":true,\"segments\":[]}");
    }

    std::vector<float> pcm(static_cast<size_t>(n_samples));
    env->GetFloatArrayRegion(j_pcm_16k, 0, n_samples, pcm.data());

    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false; // Keep GPU free for real-time Vulkan/GLES video compositing

    whisper_context* ctx = whisper_init_from_file_with_params(model_path, cparams);
    if (!ctx) {
        LOGE("whisper_init_from_file_with_params failed for %s", model_path ? model_path : "(null)");
        if (model_path) env->ReleaseStringUTFChars(j_model_path, model_path);
        if (lang_cstr) env->ReleaseStringUTFChars(j_language, lang_cstr);
        return env->NewStringUTF("{\"ok\":false,\"error\":\"Failed to load Whisper model file\"}");
    }

    whisper_full_params wparams = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    unsigned int hw = std::thread::hardware_concurrency();
    wparams.n_threads = static_cast<int>(std::clamp(hw > 2 ? hw / 2 : 2u, 2u, 4u));
    wparams.print_progress = false;
    wparams.print_realtime = false;
    wparams.print_special = false;
    wparams.print_timestamps = false;
    wparams.translate = false;
    wparams.no_context = true;
    wparams.single_segment = false;
    wparams.language = (lang_cstr && std::strlen(lang_cstr) > 0) ? lang_cstr : "auto";

    int rc = whisper_full(ctx, wparams, pcm.data(), static_cast<int>(pcm.size()));
    std::ostringstream oss;
    if (rc != 0) {
        whisper_free(ctx);
        if (model_path) env->ReleaseStringUTFChars(j_model_path, model_path);
        if (lang_cstr) env->ReleaseStringUTFChars(j_language, lang_cstr);
        oss << "{\"ok\":false,\"error\":\"whisper_full failed with code " << rc << "\"}";
        return env->NewStringUTF(oss.str().c_str());
    }

    int n_segments = whisper_full_n_segments(ctx);
    oss << "{\"ok\":true,\"segments\":[";
    bool first = true;
    for (int i = 0; i < n_segments; ++i) {
        const char* raw_text = whisper_full_get_segment_text(ctx, i);
        std::string cleaned = trim_copy(raw_text ? raw_text : "");
        if (cleaned.empty()) continue;
        // Whisper timestamps are in 10ms ticks -> convert to microseconds
        int64_t t0_us = std::max<int64_t>(0, whisper_full_get_segment_t0(ctx, i) * 10000LL);
        int64_t t1_us = std::max<int64_t>(t0_us + 200000LL, whisper_full_get_segment_t1(ctx, i) * 10000LL);
        if (!first) oss << ",";
        first = false;
        oss << "{\"start_us\":" << t0_us
            << ",\"end_us\":" << t1_us
            << ",\"text\":\"" << json_escape(cleaned.c_str()) << "\"}";
    }
    oss << "]}";

    whisper_free(ctx);
    if (model_path) env->ReleaseStringUTFChars(j_model_path, model_path);
    if (lang_cstr) env->ReleaseStringUTFChars(j_language, lang_cstr);
    return env->NewStringUTF(oss.str().c_str());
#else
    return env->NewStringUTF(
        "{\"ok\":false,\"error\":\"whisper.cpp native engine not compiled in this local build\"}"
    );
#endif
}
