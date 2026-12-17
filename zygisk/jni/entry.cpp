// Zygisk 入口：只对 com.android.systemui 生效。
// 注入后：加载 ShadowHook + LSPlant → 用 InMemoryDexClassLoader 载入内嵌 payload.dex
// → 调用 com.sakur.fluidcloud.zygisk.Entry.install()
#include <cstring>
#include <jni.h>

#include <android/log.h>

#include "zygisk.hpp"
#include "bridge.h"

extern "C" const unsigned char _binary_payload_dex_start[];
extern "C" const unsigned char _binary_payload_dex_end[];

namespace {
constexpr const char *TAG = "FCT-Z";
constexpr const char *TARGET = "com.android.systemui";

void logE(const char *msg) {
    __android_log_print(ANDROID_LOG_ERROR, TAG, "%s", msg);
}

/** 用反射拿系统 ClassLoader，避免依赖具体实现类。 */
jobject systemLoader(JNIEnv *env) {
    jclass c = env->FindClass("java/lang/ClassLoader");
    jmethodID m = env->GetStaticMethodID(c, "getSystemClassLoader", "()Ljava/lang/ClassLoader;");
    return env->CallStaticObjectMethod(c, m);
}

bool startPayload(JNIEnv *env) {
    const auto size = static_cast<jlong>(_binary_payload_dex_end - _binary_payload_dex_start);
    if (size <= 0) {
        logE("empty payload");
        return false;
    }
    jobject buf = env->NewDirectByteBuffer(const_cast<unsigned char *>(_binary_payload_dex_start), size);
    if (!buf) {
        logE("alloc buffer failed");
        return false;
    }
    jclass clc = env->FindClass("dalvik/system/InMemoryDexClassLoader");
    if (!clc) {
        logE("no InMemoryDexClassLoader");
        return false;
    }
    jmethodID ctor = env->GetMethodID(clc, "<init>", "(Ljava/nio/ByteBuffer;Ljava/lang/ClassLoader;)V");
    if (!ctor) {
        logE("no ctor");
        return false;
    }
    jobject loader = env->NewObject(clc, ctor, buf, systemLoader(env));
    if (!loader) {
        logE("loader create failed");
        return false;
    }
    jclass lc = env->FindClass("java/lang/ClassLoader");
    jmethodID loadClass = env->GetMethodID(lc, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;");

    // payload 由 InMemoryDexClassLoader 加载，ART 找不到绑定的 native 库，
    // 所以这里手动 RegisterNatives。
    jstring bridgeName = env->NewStringUTF("com.sakur.fluidcloud.zygisk.Bridge");
    auto bridge = static_cast<jclass>(env->CallObjectMethod(loader, loadClass, bridgeName));
    if (!bridge) {
        logE("Bridge not found");
        return false;
    }
    JNINativeMethod methods[] = {
            {"nativeInit", "()Z", reinterpret_cast<void *>(bridgeInit)},
            {"nativeHook",
             "(Ljava/lang/reflect/Method;Ljava/lang/Object;Ljava/lang/reflect/Method;)"
             "Ljava/lang/reflect/Method;",
             reinterpret_cast<void *>(bridgeHook)},
            {"nativeDeoptimize", "(Ljava/lang/reflect/Method;)Z",
             reinterpret_cast<void *>(bridgeDeoptimize)},
            {"nativeEntryPoint", "(Ljava/lang/reflect/Method;)J",
             reinterpret_cast<void *>(bridgeEntryPoint)},
            {"nativeDeoptimizeAll", "()Z",
             reinterpret_cast<void *>(bridgeDeoptimizeAll)},
    };
    if (env->RegisterNatives(bridge, methods, 5) != 0) {
        logE("RegisterNatives failed");
        return false;
    }
    env->DeleteLocalRef(bridgeName);
    env->DeleteLocalRef(bridge);

    jstring name = env->NewStringUTF("com.sakur.fluidcloud.zygisk.Entry");
    auto entry = static_cast<jclass>(env->CallObjectMethod(loader, loadClass, name));
    if (!entry) {
        logE("Entry not found");
        return false;
    }
    jmethodID install = env->GetStaticMethodID(entry, "install", "()V");
    if (!install) {
        logE("install() missing");
        return false;
    }
    env->CallStaticVoidMethod(entry, install);
    return true;
}

class FctZygisk : public zygisk::ModuleBase {
public:
    void onLoad(zygisk::Api *api, JNIEnv *env) override {
        api_ = api;
        env_ = env;
    }

    void preAppSpecialize(zygisk::AppSpecializeArgs *args) override {
        const char *name = env_->GetStringUTFChars(args->nice_name, nullptr);
        __android_log_print(ANDROID_LOG_INFO, TAG, "pre name=%s", name ? name : "(null)");
        target_ = name != nullptr && (strcmp(name, TARGET) == 0 || strncmp(name, "com.android.systemui:", 21) == 0);
        if (name) env_->ReleaseStringUTFChars(args->nice_name, name);
        if (!target_) {
            // 不是目标进程：让 Zygisk 卸载模块库，省内存
            api_->setOption(zygisk::Option::DLCLOSE_MODULE_LIBRARY);
        }
    }

    void postAppSpecialize(const zygisk::AppSpecializeArgs *) override {
        if (!target_) return;
        __android_log_print(ANDROID_LOG_INFO, TAG, "injected into %s", TARGET);
        if (!startPayload(env_)) {
            logE("payload start failed");
        }
    }

private:
    zygisk::Api *api_ = nullptr;
    JNIEnv *env_ = nullptr;
    bool target_ = false;
};

}  // namespace

REGISTER_ZYGISK_MODULE(FctZygisk)
