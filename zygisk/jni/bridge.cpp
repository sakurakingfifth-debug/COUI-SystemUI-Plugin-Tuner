// LSPlant 桥：只暴露 init / hook 两个入口给 Java payload。
// 内联 hook 用静态链接的 Dobby（ShadowHook 2.0.1 在 Android 17 上 INIT_LINKER 失败）。
#include <jni.h>
#include <string_view>

#include <android/log.h>

#include "art_symbols.h"
#include "bridge.h"
#include "dobby.h"
#include "lsplant.hpp"

namespace {
constexpr const char *TAG = "FCT-Z";
ArtSymbols g_syms;
bool g_inited = false;
// void Instrumentation::DeoptimizeEverything(const char*)
using DeoptimizeAllFn = void (*)(const char *);
DeoptimizeAllFn g_deoptimize_all = nullptr;
}  // namespace

jboolean bridgeInit(JNIEnv *env, jclass) {
    if (g_inited) return JNI_TRUE;
    lsplant::InitInfo info{};
    info.inline_hooker = [](void *target, void *hooker) -> void * {
        void *orig = nullptr;
        int r = DobbyHook(target, hooker, &orig);
        return r == 0 ? orig : nullptr;
    };
    info.inline_unhooker = [](void *hooker) -> bool {
        return DobbyDestroy(hooker) == 0;
    };
    info.art_symbol_resolver = [](std::string_view name) -> void * {
        return g_syms.exact(name);
    };
    info.art_symbol_prefix_resolver = [](std::string_view prefix) -> void * {
        return g_syms.prefix(prefix);
    };
    g_inited = lsplant::Init(env, info);
    __android_log_print(ANDROID_LOG_INFO, TAG, "lsplant init=%d", g_inited ? 1 : 0);
    return g_inited ? JNI_TRUE : JNI_FALSE;
}

jobject bridgeHook(JNIEnv *env, jclass, jobject target, jobject hooker, jobject callback) {
    if (!g_inited) return nullptr;
    jobject backup = lsplant::Hook(env, target, hooker, callback);
    if (!backup) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "hook failed");
    }
    return backup;
}

jboolean bridgeDeoptimize(JNIEnv *env, jclass, jobject method) {
    if (!g_inited || !method) return JNI_FALSE;
    bool ok = lsplant::Deoptimize(env, method);
    if (!ok) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "deoptimize failed");
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

jlong bridgeEntryPoint(JNIEnv *env, jclass, jobject method) {
    if (!g_inited || !method) return 0;
    return reinterpret_cast<jlong>(lsplant::GetEntryPoint(env, method));
}

jboolean bridgeDeoptimizeAll(JNIEnv *, jclass) {
    if (!g_inited) return JNI_FALSE;
    if (!g_deoptimize_all) {
        g_deoptimize_all = reinterpret_cast<DeoptimizeAllFn>(g_syms.exact(
                "_ZN3art15instrumentation15Instrumentation20DeoptimizeEverythingEPKc"));
    }
    if (!g_deoptimize_all) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "DeoptimizeEverything not found");
        return JNI_FALSE;
    }
    g_deoptimize_all("fct-hook");
    __android_log_print(ANDROID_LOG_INFO, TAG, "DeoptimizeEverything done");
    return JNI_TRUE;
}
