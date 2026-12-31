#include <jni.h>
#include <string>
#include <vector>
#include <mutex>
#include <cstring>

#if SILENTINK_HAS_LIBRIME
#include <rime_api.h>
#endif

namespace {
std::mutex g_rime_mutex;
bool g_initialized = false;
#if SILENTINK_HAS_LIBRIME
RimeApi* g_api = nullptr;
RimeSessionId g_session = 0;
#endif

std::string jstringToStdString(JNIEnv* env, jstring jstr) {
    if (!jstr) return "";
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return "";
    std::string out(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

std::string escapeJson(const std::string& input) {
    std::string out;
    out.reserve(input.size() + 16);
    for (unsigned char c : input) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out.push_back(static_cast<char>(c));
                }
        }
    }
    return out;
}
}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_io_silentink_ime_rime_RimeNativeBridge_nativeIsLibrimeLinked(JNIEnv*, jclass) {
#if SILENTINK_HAS_LIBRIME
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jboolean JNICALL
Java_io_silentink_ime_rime_RimeNativeBridge_nativeStartup(
    JNIEnv* env,
    jclass,
    jstring jSharedDir,
    jstring jUserDir,
    jboolean jFullCheck
) {
    std::lock_guard<std::mutex> lock(g_rime_mutex);
#if SILENTINK_HAS_LIBRIME
    if (g_initialized) return JNI_TRUE;
    g_api = rime_get_api();
    if (!g_api) return JNI_FALSE;

    static std::string sharedDir = jstringToStdString(env, jSharedDir);
    static std::string userDir = jstringToStdString(env, jUserDir);
    static const char* kAppName = "silentink.ime";
    static const char* kDistName = "SilentInk";
    static const char* kDistCode = "SilentInkIME";
    static const char* kDistVer = "1.0.0";

    RIME_STRUCT(RimeTraits, traits);
    traits.shared_data_dir = sharedDir.c_str();
    traits.user_data_dir = userDir.c_str();
    traits.distribution_name = kDistName;
    traits.distribution_code_name = kDistCode;
    traits.distribution_version = kDistVer;
    traits.app_name = kAppName;
    // STRICT ZERO-LOGGING: Disable all librime file logging completely.
    traits.log_dir = nullptr;
    traits.min_log_level = 3; // FATAL only, never emitted to disk

    g_api->setup(&traits);
    g_api->initialize(&traits);
    if (g_api->start_maintenance(jFullCheck == JNI_TRUE)) {
        g_api->join_maintenance_thread();
    }
    g_session = g_api->create_session();
    g_initialized = (g_session != 0);
    return g_initialized ? JNI_TRUE : JNI_FALSE;
#else
    (void)env; (void)jSharedDir; (void)jUserDir; (void)jFullCheck;
    return JNI_FALSE;
#endif
}

JNIEXPORT void JNICALL
Java_io_silentink_ime_rime_RimeNativeBridge_nativeShutdown(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(g_rime_mutex);
#if SILENTINK_HAS_LIBRIME
    if (!g_initialized || !g_api) return;
    if (g_session != 0) {
        g_api->destroy_session(g_session);
        g_session = 0;
    }
    g_api->finalize();
    g_initialized = false;
#endif
}

JNIEXPORT jboolean JNICALL
Java_io_silentink_ime_rime_RimeNativeBridge_nativeSelectSchema(JNIEnv* env, jclass, jstring jSchemaId) {
    std::lock_guard<std::mutex> lock(g_rime_mutex);
#if SILENTINK_HAS_LIBRIME
    if (!g_initialized || !g_api || g_session == 0) return JNI_FALSE;
    std::string schemaId = jstringToStdString(env, jSchemaId);
    return g_api->select_schema(g_session, schemaId.c_str()) ? JNI_TRUE : JNI_FALSE;
#else
    (void)env; (void)jSchemaId;
    return JNI_FALSE;
#endif
}

JNIEXPORT void JNICALL
Java_io_silentink_ime_rime_RimeNativeBridge_nativeSetOption(
    JNIEnv* env,
    jclass,
    jstring jOption,
    jboolean jValue
) {
    std::lock_guard<std::mutex> lock(g_rime_mutex);
#if SILENTINK_HAS_LIBRIME
    if (!g_initialized || !g_api || g_session == 0) return;
    std::string opt = jstringToStdString(env, jOption);
    g_api->set_option(g_session, opt.c_str(), jValue == JNI_TRUE);
#else
    (void)env; (void)jOption; (void)jValue;
#endif
}

JNIEXPORT jboolean JNICALL
Java_io_silentink_ime_rime_RimeNativeBridge_nativeProcessKey(
    JNIEnv*,
    jclass,
    jint keycode,
    jint mask
) {
    std::lock_guard<std::mutex> lock(g_rime_mutex);
#if SILENTINK_HAS_LIBRIME
    if (!g_initialized || !g_api || g_session == 0) return JNI_FALSE;
    return g_api->process_key(g_session, keycode, mask) ? JNI_TRUE : JNI_FALSE;
#else
    (void)keycode; (void)mask;
    return JNI_FALSE;
#endif
}

JNIEXPORT jboolean JNICALL
Java_io_silentink_ime_rime_RimeNativeBridge_nativeSelectCandidate(JNIEnv*, jclass, jint index) {
    std::lock_guard<std::mutex> lock(g_rime_mutex);
#if SILENTINK_HAS_LIBRIME
    if (!g_initialized || !g_api || g_session == 0) return JNI_FALSE;
    return g_api->select_candidate_on_current_page(g_session, static_cast<size_t>(index))
        ? JNI_TRUE
        : JNI_FALSE;
#else
    (void)index;
    return JNI_FALSE;
#endif
}

JNIEXPORT void JNICALL
Java_io_silentink_ime_rime_RimeNativeBridge_nativeClearComposition(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(g_rime_mutex);
#if SILENTINK_HAS_LIBRIME
    if (!g_initialized || !g_api || g_session == 0) return;
    g_api->clear_composition(g_session);
#endif
}

JNIEXPORT jstring JNICALL
Java_io_silentink_ime_rime_RimeNativeBridge_nativeGetCommitAndContextJson(JNIEnv* env, jclass) {
    std::lock_guard<std::mutex> lock(g_rime_mutex);
#if SILENTINK_HAS_LIBRIME
    if (!g_initialized || !g_api || g_session == 0) {
        return env->NewStringUTF("{}");
    }

    std::string committed;
    RIME_STRUCT(RimeCommit, commit);
    if (g_api->get_commit(g_session, &commit)) {
        if (commit.text) committed = commit.text;
        g_api->free_commit(&commit);
    }

    std::string preedit;
    std::string candidatesJson = "[";
    RIME_STRUCT(RimeContext, ctx);
    if (g_api->get_context(g_session, &ctx)) {
        if (ctx.composition.preedit) {
            preedit = ctx.composition.preedit;
        }
        for (int i = 0; i < ctx.menu.num_candidates; ++i) {
            if (i > 0) candidatesJson += ",";
            const auto& cand = ctx.menu.candidates[i];
            std::string text = cand.text ? cand.text : "";
            std::string comment = cand.comment ? cand.comment : "";
            candidatesJson += "{\"text\":\"" + escapeJson(text) +
                "\",\"comment\":\"" + escapeJson(comment) + "\"}";
        }
        g_api->free_context(&ctx);
    }
    candidatesJson += "]";

    std::string json = "{\"commit\":\"" + escapeJson(committed) +
        "\",\"preedit\":\"" + escapeJson(preedit) +
        "\",\"candidates\":" + candidatesJson + "}";
    return env->NewStringUTF(json.c_str());
#else
    return env->NewStringUTF("{}");
#endif
}

}  // extern "C"
