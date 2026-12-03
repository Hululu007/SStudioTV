package dev.personal.tv.data

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/**
 * 设备性能档位：启动时测一次，供图片解码、预取并发、动效时长按硬件自适应。
 * 目的：在 1GB–1.5GB 内存、四核低频 CPU、慢速 eMMC 的老旧电视/盒子上保持跟手流畅且不 OOM，
 * 同时不改变界面视觉风格。
 */
object DeviceTier {
    @Volatile
    var lowEnd: Boolean = false
        private set

    @Volatile
    var memoryClassMb: Int = 256
        private set

    @Volatile
    var cpuCores: Int = 4
        private set

    internal fun classify(isLowRam: Boolean, memoryClassMb: Int, cpuCores: Int, sdkInt: Int): Boolean =
        isLowRam || memoryClassMb <= 192 || cpuCores <= 2 || (sdkInt < 28 && memoryClassMb <= 256)

    fun init(ctx: Context) {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = runCatching { am?.isLowRamDevice == true }.getOrDefault(false)
        val mem = runCatching { am?.memoryClass ?: 256 }.getOrDefault(256)
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        memoryClassMb = mem
        cpuCores = cores
        lowEnd = classify(isLowRam, mem, cores, Build.VERSION.SDK_INT)
    }

    /** 供单测覆盖档位 */
    internal fun overrideForTest(isLowEnd: Boolean) {
        lowEnd = isLowEnd
    }

    /** 焦点缩放动效时长（ms）：老设备更干脆，连按方向键不拖影 */
    val focusAnimMs: Int get() = if (lowEnd) 90 else 150

    /** 页面/背景淡入时长（ms）：老设备缩短全屏 alpha 混合避免 GPU 掉帧 */
    val crossfadeMs: Int get() = if (lowEnd) 110 else 200
}
