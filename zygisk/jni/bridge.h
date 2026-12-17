#pragma once

#include <jni.h>

jboolean bridgeInit(JNIEnv *env, jclass clazz);
jobject bridgeHook(JNIEnv *env, jclass clazz, jobject target, jobject hooker, jobject callback);
jboolean bridgeDeoptimize(JNIEnv *env, jclass clazz, jobject method);
jlong bridgeEntryPoint(JNIEnv *env, jclass clazz, jobject method);
jboolean bridgeDeoptimizeAll(JNIEnv *env, jclass clazz);
