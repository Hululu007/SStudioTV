package dev.personal.tv.spider

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import dev.personal.tv.source.JarLoader
import dev.personal.tv.source.LocalServer
import dev.personal.tv.source.VodJson
import com.github.catvod.crawler.SpiderApi
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * 插件进程（:spider）。第三方 jar 的加载、调用、本地代理都在这里：
 * 插件崩溃、卡死或者自己 killProcess，只会带走这个进程，界面进程不受影响，下一次调用时系统会重新拉起它。
 *
 * 所有插件调用都卸载到独立工作线程池并加硬超时，避免慢站点把 Android 进程默认 15 个 Binder 线程全部堵死；
 * 若忽略中断的僵尸插件线程堆积过多，主动自重启释放坏死的第三方插件状态。
 */
class SpiderService : Service() {

    private val workerSeq = AtomicInteger(0)
    private val workerPool = Executors.newCachedThreadPool { r ->
        Thread(r, "spider-work-${workerSeq.incrementAndGet()}").apply { isDaemon = true }
    }
    private val stuckWorkers = AtomicInteger(0)
    private val restarting = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        Thread {
            LocalServer.token = dev.personal.tv.source.LanToken.get(applicationContext)
            LocalServer.start()
        }.start()
        Log.i(TAG, "spider process up, pid=${android.os.Process.myPid()}")
    }

    private fun timeoutFor(method: String): Long = when (method) {
        "search" -> 16_000L
        "manual", "isVideo" -> 6_000L
        "play", "action" -> 25_000L
        else -> 22_000L
    }

    private val binder = object : ISpiderHost.Stub() {
        override fun call(jar: String, md5: String?, key: String, api: String, ext: String, method: String, args: MutableList<String>?): String {
            val a = args.orEmpty()
            val limitMs = timeoutFor(method)
            val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
            val finished = java.util.concurrent.atomic.AtomicBoolean(false)
            val future = workerPool.submit(Callable {
                try {
                    val sp = JarLoader.spider(applicationContext, jar, md5?.ifBlank { null }, key, api, ext)
                    val r = when (method) {
                        "home" -> sp.homeContent(true)
                        "homeVideo" -> sp.homeVideoContent()
                        "category" -> sp.categoryContent(a[0], a[1], true, VodJson.decodeExtend(a.getOrNull(2)))
                        "search" -> sp.searchContent(a[0], false)
                        "detail" -> sp.detailContent(listOf(a[0]))
                        "play" -> sp.playerContent(a[0], a[1], a.drop(2))
                        "action" -> sp.action(a[0])
                        "manual" -> sp.manualVideoCheck().toString()
                        "isVideo" -> sp.isVideoFormat(a[0]).toString()
                        else -> error("未知方法 $method")
                    }.orEmpty().let {
                        // 插件给的「proxy://do=bili&…」是本地代理的简写（影视仓的约定），换成真的地址，不然播放器不认
                        if (method == "play" && "proxy://" in it) it.replace("proxy://", "http://127.0.0.1:${SpiderApi.port}/proxy?") else it
                    }
                    // 仅在调试日志记录原文（且脱敏敏感头/查询参数），避免正式包 logcat 泄露网盘 Cookie 与鉴权 URL
                    if (method == "play") Log.d(TAG, "play $api → len=${r.length}")
                    if (method == "detail") Log.d(TAG, "detail $api → len=${r.length}")
                    if (r.length > BIG) {
                        val seq = spillSeq.incrementAndGet()
                        val f = File(cacheDir, "spider-out").apply { mkdirs() }.let { File(it, "${System.nanoTime()}-$seq.json") }
                        f.writeText(r)
                        "F" + f.absolutePath
                    } else "0$r"
                } finally {
                    finished.set(true)
                    if (timedOut.getAndSet(false)) stuckWorkers.decrementAndGet()
                }
            })
            return try {
                future.get(limitMs, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                future.cancel(true)
                val stuck = if (!finished.get() && timedOut.compareAndSet(false, true)) {
                    val cur = stuckWorkers.incrementAndGet()
                    // 极端竞态：刚好在 compareAndSet 之后退出
                    if (finished.get() && timedOut.compareAndSet(true, false)) stuckWorkers.decrementAndGet() else cur
                } else stuckWorkers.get()
                Log.w(TAG, "$method $api 超时 (${limitMs}ms)，当前仍在卡死的插件线程=$stuck")
                if (stuck >= MAX_STUCK_WORKERS && restarting.compareAndSet(false, true)) {
                    Log.e(TAG, "僵尸插件线程过多 ($stuck)，主动重启 :spider 进程自愈")
                    Thread {
                        runCatching { LocalServer.releasePrimary() }
                        runCatching { Thread.sleep(150) }
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }.start()
                }
                "1站点响应超时（${limitMs / 1000}s）"
            } catch (e: Throwable) {
                val root = generateSequence(e) { it.cause }.last()
                Log.w(TAG, "$method $api", e)
                "1${root.javaClass.simpleName}: ${root.message.orEmpty().take(300)}"
            }
        }

        override fun releasePort() {
            Thread { LocalServer.releasePrimary() }.start()
        }

        override fun port(): Int {
            LocalServer.start() // 回到前台时把 9978 拿回来
            return SpiderApi.port
        }

        override fun shutdown() {
            if (!restarting.compareAndSet(false, true)) return
            Log.i(TAG, "收到重置指令，释放端口并干净退出 :spider 进程")
            Thread({
                runCatching { LocalServer.releasePrimary() }
                runCatching { Thread.sleep(100) }
                android.os.Process.killProcess(android.os.Process.myPid())
            }, "spider-shutdown").start()
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    companion object {
        private const val TAG = "SpiderService"
        /** binder 单次传输上限约 1MB（还和别的调用共享），大结果走文件 */
        private const val BIG = 256 * 1024
        /** 无视中断持续卡死的僵尸插件线程上限，超过后自重启 :spider */
        private const val MAX_STUCK_WORKERS = 12
        private val spillSeq = java.util.concurrent.atomic.AtomicLong(0L)
    }
}
