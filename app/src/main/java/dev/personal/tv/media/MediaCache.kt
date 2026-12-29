package dev.personal.tv.media

import android.content.Context
import android.net.ConnectivityManager
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PriorityTaskManager
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.SeekParameters
import dev.personal.tv.data.DeviceTier
import dev.personal.tv.source.Net
import java.io.File

/**
 * 视频的磁盘缓存，只在主进程用。
 * - [play]：播放和预缓存（当前这集后面的部分、下一集）。满了删最久没用的，上限按剩余空间算。
 * - [downloads]：手机离线下载，不自动删，用户在「下载」页删。
 * 后台下载（预缓存、离线下载）走 [priority]：播放器缺缓冲时先停，等它缓冲够了再接着下，不抢网速（[playerHungry]）。
 */
@OptIn(UnstableApi::class)
object MediaCache {
    private lateinit var app: Context
    val priority = PriorityTaskManager()
    private val db by lazy { StandaloneDatabaseProvider(app) }

    val play: SimpleCache by lazy { SimpleCache(File(app.cacheDir, "media"), LeastRecentlyUsedCacheEvictor(playCap()), db) }
    val downloads: SimpleCache by lazy { SimpleCache(downloadDir(), NoOpCacheEvictor(), db) }
    val database get() = db

    fun init(ctx: Context) { app = ctx.applicationContext }

    private val hungry = HashSet<Any>()

    /**
     * 播放器缺缓冲（[on]）时让后台下载停下，缓冲够了再接着下。
     * 不用 ExoPlayer 自带的「加载中就占优先级」：它边播边补缓冲，几乎一直在加载，后台就永远轮不到。
     */
    @Synchronized
    fun playerHungry(who: Any, on: Boolean) {
        if (on) { if (hungry.add(who)) priority.add(C.PRIORITY_PLAYBACK) }
        else if (hungry.remove(who)) priority.remove(C.PRIORITY_PLAYBACK)
    }

    /** 播放缓存上限：剩余空间的三分之一，低空间设备不强设 300 MB 下限，上限 3 GB */
    private fun playCap(): Long {
        val free = app.cacheDir.usableSpace.coerceAtLeast(0L)
        val third = free / 3
        val cap = 3L shl 30
        val floor = minOf(300L shl 20, free / 2)
        return third.coerceIn(floor, cap).coerceAtLeast(32L shl 20)
    }

    /** 下载放在 App 自己的外部目录（不用存储权限，卸载时一起删）；没有就放内部 */
    internal fun downloadDir(): File = File(app.getExternalFilesDir(null) ?: app.filesDir, "downloads")

    /** 是否已有离线下载数据（电视端未用过下载时避免无谓初始化 DownloadManager） */
    fun hasDownloadData(): Boolean {
        val dir = downloadDir()
        return dir.isDirectory && (dir.list()?.isNotEmpty() == true)
    }

    /** 下载占了多少空间 */
    fun downloadBytes(): Long = runCatching { downloads.cacheSpace }.getOrDefault(0L)

    /** 可安全清理的缓存占用明细（不含片源配置、网盘登录、想看与观看进度、离线下载） */
    data class CacheStats(
        val mediaBytes: Long,
        val posterBytes: Long,
        val doubanBytes: Long,
        val pluginBytes: Long,
    ) {
        val totalBytes: Long get() = mediaBytes + posterBytes + doubanBytes + pluginBytes
    }

    /** 统计各项可清理缓存大小（阻塞 IO，放后台线程调用） */
    fun cacheStats(ctx: Context): CacheStats {
        val c = ctx.applicationContext
        val media = dirSize(File(c.cacheDir, "media"))
        val posters = dirSize(File(c.cacheDir, "posters"))
        val douban = dirSize(File(c.filesDir, "douban"))
        val plugin = dirSize(File(c.cacheDir, "jar")) + dirSize(File(c.cacheDir, "spider-out"))
        return CacheStats(media, posters, douban, plugin)
    }

    /**
     * 一键清理可重建缓存（播放缓冲、海报图、豆瓣接口缓存、插件临时缓存）：
     * 绝不触碰 sources.xml / pan_login / store.json / catalog.json / configs / downloads。
     */
    @kotlin.OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun clearCache(ctx: Context): CacheStats {
        val c = ctx.applicationContext
        // 1. 清理 ExoPlayer 播放缓存（通过 SimpleCache API 逐键移除，不破坏已打开的索引）
        runCatching {
            val cache = play
            cache.keys.toList().forEach { k -> runCatching { cache.removeResource(k) } }
        }
        // 2. 清理 Coil 海报内存与磁盘缓存
        runCatching {
            val loader = coil.Coil.imageLoader(c)
            loader.memoryCache?.clear()
            loader.diskCache?.clear()
        }
        clearDir(File(c.cacheDir, "posters"))
        // 3. 清理豆瓣接口磁盘缓存与插件临时缓存（含优化后 DEX），并回收 :spider 进程以便异常插件免重装恢复
        clearDir(File(c.filesDir, "douban"))
        clearDir(File(c.cacheDir, "jar"))
        clearDir(File(c.codeCacheDir, "jar"))
        clearDir(File(c.cacheDir, "spider-out"))
        dev.personal.tv.source.Lines.clear()
        dev.personal.tv.source.Sites.clear()
        dev.personal.tv.spider.SpiderClient.reset()
        return cacheStats(c)
    }

    fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
        bytes < 1024L * 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
        else -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    }

    private fun dirSize(f: File): Long {
        if (!f.exists()) return 0L
        if (f.isFile) return f.length()
        return f.listFiles()?.sumOf { dirSize(it) } ?: 0L
    }

    private fun clearDir(dir: File) {
        if (!dir.isDirectory) return
        dir.listFiles()?.forEach { child ->
            if (child.isDirectory) clearDir(child)
            runCatching { child.delete() }
        }
    }

    /** 现在是不是按流量计费的网络（手机流量、热点）：这时不预缓存 */
    fun metered(): Boolean = runCatching {
        (app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
    }.getOrDefault(true)

    const val UA = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120 Safari/537.36"

    /** 媒体播放统一 AudioAttributes（配合 handleAudioFocus=true，语音助手/来电时自动让出焦点） */
    val audioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()

    /**
     * 跳转吸附参数（前 3s / 后 1.5s 容差）：
     * 默认 EXACT 遇到 4K H.265 大 GOP（5–10s 一个关键帧）时必须先盲解几百帧再扔掉，导致后退/快进卡顿 2–4 秒；
     * 就近吸附到关键帧可瞬间出画，且后退 10s 不会吸回原位。
     */
    val seekParameters: SeekParameters = SeekParameters(3_000_000L, 1_500_000L)

    /** 供单测与运行时共用的缓冲配置参数（常规 25s 回看内存 / 低配 15s 回看内存，对齐关键帧） */
    internal data class BufferSpec(
        val minMs: Int,
        val maxMs: Int,
        val startMs: Int,
        val rebufferMs: Int,
        val backMs: Int,
        val targetBytes: Int,
    )

    internal fun bufferSpec(lowEnd: Boolean = DeviceTier.lowEnd): BufferSpec = if (lowEnd) {
        BufferSpec(minMs = 12_000, maxMs = 28_000, startMs = 1_200, rebufferMs = 2_000, backMs = 15_000, targetBytes = 40 * 1024 * 1024)
    } else {
        BufferSpec(minMs = 20_000, maxMs = 45_000, startMs = 1_200, rebufferMs = 2_000, backMs = 25_000, targetBytes = 96 * 1024 * 1024)
    }

    /**
     * 按设备档位调优的缓冲控制：
     * - 显式开启回看内存缓冲（常规 25s / 低配 15s，按关键帧保留），按左键后退 10s 直接命中内存，
     *   不再重建夸克/代理连接或重新拉网络；
     * - 起播 1.2s、卡顿恢复 2.0s；限制总缓冲内存（常规 96MB / 低配 40MB），兼顾 4K 原画回看与老盒子防 OOM。
     */
    fun loadControl(lowEnd: Boolean = DeviceTier.lowEnd): LoadControl {
        val s = bufferSpec(lowEnd)
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(s.minMs, s.maxMs, s.startMs, s.rebufferMs)
            .setBackBuffer(s.backMs, true)
            .setTargetBufferBytes(s.targetBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
    }

    fun upstream(headers: Map<String, String>, meter: TransferListener? = null): OkHttpDataSource.Factory {
        val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
        return OkHttpDataSource.Factory(Net.mediaClient).apply { meter?.let { setTransferListener(it) } }
            .setUserAgent(ua ?: UA)
            .setDefaultRequestProperties(headers.filterKeys { !it.equals("User-Agent", true) })
    }

    /**
     * 带缓存的数据源。[background] = 后台下载用：播放器缺缓冲时让路（[priority]）。
     * 缓存坏了（写满、文件被删）就直接走网络，不影响播放。
     */
    fun factory(headers: Map<String, String>, cache: SimpleCache, meter: TransferListener? = null, background: Boolean = false): CacheDataSource.Factory =
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream(headers, meter))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .apply { if (background) setUpstreamPriorityTaskManager(priority).setUpstreamPriority(C.PRIORITY_DOWNLOAD) }
}
