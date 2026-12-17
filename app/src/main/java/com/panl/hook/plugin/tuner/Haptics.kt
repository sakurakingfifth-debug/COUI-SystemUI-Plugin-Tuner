package com.panl.hook.plugin.tuner

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * 4D 振感（触觉反馈）。
 *
 * 优先级：
 *   1. `VibrationEffect.Composition` 原语（API 31+，线性马达会映射成厂商调好的手感）；
 *   2. 原语不支持时退回 `createWaveform`，自己拼一段短波形；
 *   3. 全部失败返回 false，由调用方退回 `View.performHapticFeedback`。
 *
 * 用法类型刻意做了区分：
 *   TICK      滑杆跨格、轻微提示
 *   SELECT    切换 Tab
 *   TOGGLE_ON 开关打开（两段：click + tick，有"合上"的感觉）
 *   TOGGLE_OFF 开关关闭（单段轻 tick）
 *   CONFIRM   普通按钮点击
 *   HEAVY     破坏性操作（重启系统界面、恢复默认）
 *   EDGE      滑杆拖到两端（thud，有"到底"的顿感）
 */
object Haptics {

    enum class Kind { TICK, SELECT, TOGGLE_ON, TOGGLE_OFF, CONFIRM, HEAVY, EDGE }

    private var vib: Vibrator? = null
    /** 逐个原语探测：这台机器 THUD 不一定有，但只要 TICK/CLICK 有一个能用就走合成。 */
    private var hasTick = false
    private var hasClick = false
    private var hasThud = false
    private var hasLowTick = false
    private var ready = false

    fun init(ctx: Context) {
        if (ready) {
            return
        }
        ready = true
        try {
            val app = ctx.applicationContext
            vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                app.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                app.getSystemService(Vibrator::class.java)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val v = vib
                if (v != null) {
                    fun ok(p: Int): Boolean = try {
                        v.areAllPrimitivesSupported(p)
                    } catch (t: Throwable) {
                        false
                    }
                    hasTick = ok(VibrationEffect.Composition.PRIMITIVE_TICK)
                    hasClick = ok(VibrationEffect.Composition.PRIMITIVE_CLICK)
                    hasThud = ok(VibrationEffect.Composition.PRIMITIVE_THUD)
                    hasLowTick = ok(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
                }
            }
        } catch (t: Throwable) {
            vib = null
        }
    }

    /** 滑杆拖到两端时给一记"到底"的顿感。 */
    fun edgeIf(v: Int, min: Int, max: Int) {
        if (v <= min || v >= max) {
            play(Kind.EDGE)
        }
    }

    /** 返回 true 表示已由 4D 振感处理，调用方不必再走 performHapticFeedback。 */
    fun play(kind: Kind): Boolean {
        val v = vib ?: return false
        return try {
            if (!v.hasVibrator()) {
                return false
            }
            val effect = if (hasTick || hasClick || hasThud) compose(kind) else fallback(kind)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                v.vibrate(
                    effect,
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_HARDWARE_FEEDBACK)
                )
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(effect)
            }
            true
        } catch (t: Throwable) {
            false
        }
    }

    private fun compose(kind: Kind): VibrationEffect {
        val c = VibrationEffect.startComposition()
        val tick = VibrationEffect.Composition.PRIMITIVE_TICK
        val click = VibrationEffect.Composition.PRIMITIVE_CLICK
        val thud = VibrationEffect.Composition.PRIMITIVE_THUD
        // 用最接近的一个可用原语；缺哪个就退到 tick/click
        val light = if (hasTick) tick else click
        val mid = if (hasClick) click else light
        val deep = if (hasThud) thud else mid
        when (kind) {
            Kind.TICK -> c.addPrimitive(light, 0.35f)
            Kind.SELECT -> c.addPrimitive(mid, 0.55f)
            Kind.TOGGLE_ON -> {
                c.addPrimitive(mid, 0.70f)
                c.addPrimitive(light, 0.55f, 26)
            }
            Kind.TOGGLE_OFF -> c.addPrimitive(light, 0.40f)
            Kind.CONFIRM -> {
                c.addPrimitive(mid, 0.85f)
                c.addPrimitive(deep, 0.45f, 38)
            }
            Kind.HEAVY -> {
                c.addPrimitive(deep, 1.0f)
                c.addPrimitive(mid, 0.6f, 28)
            }
            Kind.EDGE -> c.addPrimitive(deep, 0.45f)
        }
        return c.compose()
    }

    /**
     * 这台 OPPO 的 Vibrator 不报原语支持（areAllPrimitivesSupported 全 false），
     * 所以真正跑的是这条路：用短波形自己拼"轻/重/顿"的差别。
     * 每段都是 起振 → 留白 → 余震，靠振幅和间隔拉开手感层级。
     */
    private fun fallback(kind: Kind): VibrationEffect = when (kind) {
        // 极轻：滑杆一格
        Kind.TICK -> VibrationEffect.createWaveform(
            longArrayOf(0, 6, 18, 4), intArrayOf(0, 70, 0, 45), -1
        )
        // 切页：比 tick 明显，但不拖尾
        Kind.SELECT -> VibrationEffect.createWaveform(
            longArrayOf(0, 10, 22, 8), intArrayOf(0, 105, 0, 60), -1
        )
        // 打开开关：两段递进，有"合上"的感觉
        Kind.TOGGLE_ON -> VibrationEffect.createWaveform(
            longArrayOf(0, 12, 16, 9, 34, 7),
            intArrayOf(0, 115, 0, 78, 0, 52), -1
        )
        // 关闭开关：单段轻震
        Kind.TOGGLE_OFF -> VibrationEffect.createWaveform(
            longArrayOf(0, 8, 18, 5), intArrayOf(0, 72, 0, 40), -1
        )
        // 普通按钮
        Kind.CONFIRM -> VibrationEffect.createWaveform(
            longArrayOf(0, 15, 20, 11), intArrayOf(0, 150, 0, 90), -1
        )
        // 重启系统界面 / 恢复默认：最重的一档
        Kind.HEAVY -> VibrationEffect.createWaveform(
            longArrayOf(0, 24, 22, 16), intArrayOf(0, 210, 0, 130), -1
        )
        // 滑杆到底：短促的顿感
        Kind.EDGE -> VibrationEffect.createWaveform(
            longArrayOf(0, 12, 20, 10), intArrayOf(0, 125, 0, 70), -1
        )
    }
}
