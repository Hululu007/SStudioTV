package dev.personal.tv

import android.app.Application
import android.os.Build
import android.webkit.WebView
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import dev.personal.tv.data.Catalog
import dev.personal.tv.data.Douban
import dev.personal.tv.data.Store
import dev.personal.tv.source.Net
import dev.personal.tv.source.Sources

class App : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        dev.personal.tv.audio.AudioFx.init(this)
        val proc = currentProcessName()
        // 两个进程都可能用 WebView（插件、嗅探），Android 9+ 要求各用各的数据目录
        if (Build.VERSION.SDK_INT >= 28 && proc != packageName) {
            runCatching { WebView.setDataDirectorySuffix(proc.substringAfter(':')) }
        }
        if (proc.endsWith(":spider")) {
            guardPluginCrashes()
            dev.personal.tv.spider.QuietToasts.install(this)
            runCatching { cacheDir.resolve("spider-out").listFiles()?.forEach { it.delete() } }
        }
        dev.personal.tv.source.ConfigLoader.assets = assets
        dev.personal.tv.source.ConfigLoader.dir = filesDir
        // 片库和本地记录只在主进程用，插件进程不加载
        if (proc == packageName) {
            installCrashLog()
            dev.personal.tv.data.DeviceTier.init(this)
            dev.personal.tv.data.Prefs.init(this)
            dev.personal.tv.media.MediaCache.init(this)
            dev.personal.tv.media.Downloads.init(this)
            dev.personal.tv.source.LanToken.get(this) // 插件进程启动前先生成好
            Douban.init(this)
            dev.personal.tv.data.Stills.init(this)
            Store.init(this)
            Catalog.init(this)
            Sources.init(this)
            dev.personal.tv.source.CrossSources.init(this)
            dev.personal.tv.source.Updater.init(this)
            dev.personal.tv.source.PluginNotes.init(this)
            dev.personal.tv.source.Live.init(this)
            dev.personal.tv.data.SearchIndex.init(this)
            dev.personal.tv.link.TvLinkClient.init(this)
        }
    }

    /** Android 6–8.1 没有 getProcessName()：读 /proc/self/cmdline，避免 :spider 进程误跑主进程初始化 */
    private fun currentProcessName(): String {
        if (Build.VERSION.SDK_INT >= 28) return getProcessName()
        runCatching {
            java.io.File("/proc/self/cmdline").readText().substringBefore('\u0000').trim()
        }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        val pid = android.os.Process.myPid()
        val am = getSystemService(android.app.ActivityManager::class.java)
        return runCatching { am?.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName }.getOrNull() ?: packageName
    }

    /** 记录最近一次主进程未捕获崩溃到本机 filesDir/last-crash.txt（脱敏 URL 查询参数），不吞掉系统默认处理 */
    private fun installCrashLog() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        val file = java.io.File(filesDir, "last-crash.txt")
        val ver = runCatching {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull().orEmpty()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val ts = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                val body = sw.toString().replace(Regex("https?://[^\\s)]+"), "<URL>").take(12_000)
                file.writeText("time=$ts ver=$ver sdk=${Build.VERSION.SDK_INT} thread=${t.name}\n$body")
            }
            prev?.uncaughtException(t, e)
        }
    }

    /**
     * 插件进程里第三方 jar 的未捕获异常（后台线程里拿不到权限、没有 Activity 还要弹框…）不再带走整个进程：
     * 后台线程的记一笔、让那个线程结束；主线程的接住后继续跑消息循环。插件自己 killProcess 的照样会死。
     */
    private fun guardPluginCrashes() {
        val tag = "PluginCrash"
        val main = android.os.Looper.getMainLooper().thread
        val fallback = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            if (t === main) fallback?.uncaughtException(t, e)
            else android.util.Log.w(tag, "插件线程 ${t.name} 崩了，进程留着", e)
        }
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            while (true) {
                try { android.os.Looper.loop() } catch (e: Throwable) {
                    android.util.Log.w(tag, "插件在主线程抛了异常，接住继续", e)
                }
            }
        }
    }

    /** 豆瓣图床不带 Referer 返回 418；海报/剧照无透明通道，启用 RGB_565 显存直接减半 */
    override fun newImageLoader(): ImageLoader {
        val low = dev.personal.tv.data.DeviceTier.lowEnd
        return ImageLoader.Builder(this)
            .okHttpClient {
                Net.client.newBuilder().addInterceptor { chain ->
                    val req = chain.request()
                    if (req.url.host.endsWith("doubanio.com")) {
                        chain.proceed(req.newBuilder().header("Referer", Douban.REFERER).header("User-Agent", Douban.UA).build())
                    } else chain.proceed(req)
                }.build()
            }
            .allowRgb565(true)
            .memoryCache { MemoryCache.Builder(this).maxSizePercent(if (low) 0.14 else 0.20).build() }
            .diskCache { DiskCache.Builder().directory(cacheDir.resolve("posters")).maxSizeBytes((if (low) 100L else 200L) * 1024 * 1024).build() }
            .crossfade(if (low) 0 else 120)
            .build()
    }
}
