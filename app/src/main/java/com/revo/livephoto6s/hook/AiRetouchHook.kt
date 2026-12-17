package com.revo.livephoto6s.hook

import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 相册「AI 修图师」解锁（ported from AiRetouchUnlock）。
 *
 * 判定链（类名混淆，全部用 DexKit 按字符串定位）：
 *   feature_is_support_ai_retouch
 *     -> OtherSystemStorage.h(configNode) 分发
 *       -> U1() -> Lazy
 *         -> lambda：非分身 && os.graphic.gallery.photoeditor.ai_retoucher && osVersion/product_series
 *
 * A. 判定 lambda 直接返回 true
 * B. 配置分发 h()：键 == feature_is_support_ai_retouch 时返回 true
 */
object AiRetouchHook {

    private const val SYS_FEATURE = "os.graphic.gallery.photoeditor.ai_retoucher"
    private const val CONFIG_KEY = "feature_is_support_ai_retouch"
    private const val LOG_ANCHOR = "[isSupportAiRetouch] unsupported, osVersion:"
    private const val STORAGE_CLASS =
        "com.oplus.gallery.framework.abilities.config.storage.OtherSystemStorage"

    private fun log(msg: String) = XLog.i("aiRetouch: $msg")

    @JvmStatic
    fun install(cl: ClassLoader, apkPath: String) {
        try {
            System.loadLibrary("dexkit")
        } catch (t: Throwable) {
            log("load dexkit failed: $t")
            return
        }
        try {
            DexKitBridge.create(apkPath).use { bridge ->
                var hooked = 0
                hooked += hookSupportLambda(bridge, cl)
                hooked += hookConfigDispatcher(bridge, cl)
                log("done, hooks installed: $hooked")
            }
        } catch (t: Throwable) {
            log("fatal: $t")
        }
    }

    /** A. 判定 lambda 直接返回 true */
    private fun hookSupportLambda(bridge: DexKitBridge, cl: ClassLoader): Int {
        var n = 0
        val done = HashSet<Member>()

        fun tryHook(md: MethodData, why: String) {
            if (md.isConstructor || md.isStaticInitializer) return
            val rt = md.returnTypeName
            if (rt != "boolean" && rt != "java.lang.Boolean" && rt != "java.lang.Object") return
            if (md.paramTypeNames.isNotEmpty()) return
            try {
                val m = md.getMethodInstance(cl)
                if (!done.add(m)) return
                XposedBridge.hookMethod(m, XC_MethodReplacement.returnConstant(true))
                n++
                log("A hooked ($why): ${md.className}.${md.methodName}()")
            } catch (t: Throwable) {
                log("A hook failed ${md.className}.${md.methodName}: $t")
            }
        }

        try {
            bridge.findMethod {
                matcher { usingStrings(SYS_FEATURE) }
            }.forEach { tryHook(it, "feature-string") }
        } catch (t: Throwable) {
            log("anchor1 failed: $t")
        }

        if (n == 0) {
            try {
                bridge.findMethod {
                    matcher { usingStrings(LOG_ANCHOR) }
                }.forEach { logMethod ->
                    val cd = bridge.getClassData(logMethod.className) ?: return@forEach
                    cd.methods.filter { it.isConstructor }.forEach { ctor ->
                        ctor.callers.forEach { caller -> tryHook(caller, "log-anchor") }
                    }
                }
            } catch (t: Throwable) {
                log("anchor2 failed: $t")
            }
        }
        if (n == 0) log("A: no support-lambda found")
        return n
    }

    /** B. 配置分发：键 == CONFIG_KEY 时返回 true */
    private fun hookConfigDispatcher(bridge: DexKitBridge, cl: ClassLoader): Int {
        var n = 0
        try {
            val list = bridge.findMethod {
                matcher {
                    declaredClass(STORAGE_CLASS)
                    usingStrings(CONFIG_KEY)
                }
            }
            for (md in list) {
                if (md.isConstructor || md.isStaticInitializer) continue
                if (md.paramTypeNames.size != 1) continue
                val m = try {
                    md.getMethodInstance(cl)
                } catch (t: Throwable) {
                    continue
                }
                if (Modifier.isAbstract(m.modifiers)) continue

                var getters: List<Method>? = null
                XposedBridge.hookMethod(m, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            if (param.result == true) return
                            val node = param.args[0] ?: return
                            var gs = getters
                            if (gs == null) {
                                gs = findKeyGetters(node.javaClass)
                                getters = gs
                            }
                            if (gs.any { runCatching { it.invoke(node) }.getOrNull() == CONFIG_KEY }) {
                                param.result = true
                            }
                        } catch (_: Throwable) {
                        }
                    }
                })
                n++
                log("B hooked: ${md.className}.${md.methodName}()")
            }
        } catch (t: Throwable) {
            log("B failed: $t")
        }
        if (n == 0) log("B: dispatcher not found")
        return n
    }

    private fun findKeyGetters(c: Class<*>): List<Method> {
        val out = ArrayList<Method>()
        var k: Class<*>? = c
        while (k != null && k != Any::class.java) {
            for (m in k.declaredMethods) {
                if (m.parameterTypes.isEmpty() && m.returnType == String::class.java &&
                    !Modifier.isStatic(m.modifiers) && m.name != "toString"
                ) {
                    m.isAccessible = true
                    out.add(m)
                }
            }
            k = k.superclass
        }
        return out
    }
}
