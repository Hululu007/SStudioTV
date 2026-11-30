package dev.personal.tv.spider

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import dev.personal.tv.source.JarLoader
import dev.personal.tv.source.LocalServer
import com.github.catvod.crawler.SpiderApi
import java.io.File

/**
 * 插件进程（:spider）。第三方 jar 的加载、调用、本地代理都在这里：
 * 插件崩溃、卡死或者自己 killProcess，只会带走这个进程，界面进程不受影响，下一次调用时系统会重新拉起它。
 */
class SpiderService : Service() {

    override fun onCreate() {
        super.onCreate()
        Thread {
            LocalServer.token = dev.personal.tv.source.LanToken.get(applicationContext)
            LocalServer.start()
        }.start()
        Log.i(TAG, "spider process up, pid=${android.os.Process.myPid()}")
    }

    private val binder = object : ISpiderHost.Stub() {
        override fun call(jar: String, md5: String?, key: String, api: String, ext: String, method: String, args: MutableList<String>?): String {
            val a = args.orEmpty()
            return try {
                val sp = JarLoader.spider(applicationContext, jar, md5?.ifBlank { null }, key, api, ext)
                val r = when (method) {
                    "home" -> sp.homeContent(true)
                    "homeVideo" -> sp.homeVideoContent()
                    "category" -> sp.categoryContent(a[0], a[1], true, HashMap())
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
    }

    override fun onBind(intent: Intent?): IBinder = binder

    companion object {
        private const val TAG = "SpiderService"
        /** binder 单次传输上限约 1MB（还和别的调用共享），大结果走文件 */
        private const val BIG = 256 * 1024
        private val spillSeq = java.util.concurrent.atomic.AtomicLong(0L)
    }
}
