package dev.personal.tv.spider

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.DeadObjectException
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 界面进程这一侧：绑定 :spider 进程，把调用转过去。全部是阻塞调用，别在主线程用。
 */
object SpiderClient {
    private const val TAG = "SpiderClient"

    private val connLock = Any()
    @Volatile private var host: ISpiderHost? = null
    private var connectingLatch: CountDownLatch? = null
    private var bound = false
    private var generation = 0L
    private var lastRebindAt = 0L
    private val rebindScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
    private lateinit var app: Context

    /** 插件进程退出时通知（源调试页显示原因） */
    @Volatile var onDeath: ((String) -> Unit)? = null

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, b: IBinder) {
            val stub = ISpiderHost.Stub.asInterface(b)
            val myGen: Long
            synchronized(connLock) {
                myGen = ++generation
                host = stub
                connectingLatch?.countDown()
                connectingLatch = null
            }
            val linked = runCatching {
                b.linkToDeath({
                    val stale = synchronized(connLock) {
                        if (generation != myGen) true else {
                            host = null
                            if (connectingLatch == null) connectingLatch = CountDownLatch(1)
                            false
                        }
                    }
                    if (!stale) scheduleRebind(delayMs = 500L, reportDeath = true)
                }, 0)
            }.isSuccess
            if (!linked) {
                markDisconnected(myGen)
                scheduleRebind(delayMs = 200L, reportDeath = false)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            markDisconnected()
        }

        /** 系统放弃了这个绑定（进程反复崩溃）：不会再自己连回来，要重新绑 */
        override fun onBindingDied(name: ComponentName?) {
            markDisconnected()
            scheduleRebind(delayMs = 200L, reportDeath = false)
        }
    }

    private fun markDisconnected(expectedGen: Long? = null) {
        synchronized(connLock) {
            if (expectedGen != null && generation != expectedGen) return
            host = null
            if (connectingLatch == null) connectingLatch = CountDownLatch(1)
        }
    }

    /** 合并同一波重连请求，避免多个并发线程互相 unbind 打断正在建立的新绑定 */
    private fun scheduleRebind(delayMs: Long, reportDeath: Boolean) {
        if (!rebindScheduled.compareAndSet(false, true)) return
        Thread({
            try {
                if (delayMs > 0) runCatching { Thread.sleep(delayMs) }
                if (reportDeath) {
                    val why = exitReason()
                    Log.w(TAG, "spider process died: $why")
                    onDeath?.invoke(why)
                }
                if (host == null) rebind(force = true)
            } finally {
                rebindScheduled.set(false)
            }
        }, "spider-rebind").start()
    }

    /**
     * 插件进程死了马上重新绑定。只等系统自己重启不行：短时间里崩两次（插件原生崩溃），系统会把重启推到半小时以后，
     * 这期间所有插件调用都是「插件进程没起来」。解绑会撤掉那个排队的重启，再绑就是立刻起一个新进程。
     */
    private fun rebind(force: Boolean = false) {
        synchronized(connLock) {
            if (host != null) return
            val now = System.currentTimeMillis()
            if (!force && now - lastRebindAt < 2_000L) return
            lastRebindAt = now
            if (bound) {
                runCatching { app.unbindService(conn) }
                bound = false
            }
            if (connectingLatch == null) connectingLatch = CountDownLatch(1)
            bindLocked(app)
        }
    }

    private fun bindLocked(ctx: Context) {
        app = ctx.applicationContext
        if (bound) return
        if (connectingLatch == null && host == null) connectingLatch = CountDownLatch(1)
        bound = app.bindService(Intent(app, SpiderService::class.java), conn, Context.BIND_AUTO_CREATE)
    }

    /** 仅记录 ApplicationContext，不立即拉起 :spider 进程 */
    fun init(ctx: Context) {
        synchronized(connLock) { app = ctx.applicationContext }
    }

    /** App 启动首帧后预热拉起插件进程（本地代理也随之起来） */
    fun bind(ctx: Context) {
        synchronized(connLock) { bindLocked(ctx) }
    }

    private fun host(): ISpiderHost {
        host?.let { return it }
        val firstLatch = synchronized(connLock) {
            host?.let { return it }
            if (!bound) bindLocked(app)
            connectingLatch ?: CountDownLatch(1).also { connectingLatch = it }
        }
        // 插件进程刚被杀时，系统重新拉起要一两秒；等不到就触发一次去重重绑再等
        if (!firstLatch.await(10, TimeUnit.SECONDS) && host == null) {
            rebind(force = false)
            val secondLatch = synchronized(connLock) {
                host?.let { return it }
                connectingLatch ?: CountDownLatch(1).also { connectingLatch = it }
            }
            if (!secondLatch.await(10, TimeUnit.SECONDS)) error("插件进程没起来")
        }
        return host ?: error("插件进程没起来")
    }

    /** 读/解析类方法在遇到 :spider 刚被系统回收或自愈重启时，自动重连并透明重试一次 */
    internal fun isRetryableOnDead(method: String): Boolean = method != "action"

    fun call(jar: String, md5: String?, key: String, api: String, ext: String, method: String, vararg args: String): String {
        val argList = args.toList()
        val r: String? = try {
            host().call(jar, md5.orEmpty(), key, api, ext, method, argList)
        } catch (e: DeadObjectException) {
            markDisconnected()
            if (isRetryableOnDead(method)) {
                Log.w(TAG, "$key.$method 遇到插件进程断开，正在自动重连并重试一次")
                rebind(force = true)
                try {
                    host().call(jar, md5.orEmpty(), key, api, ext, method, argList)
                } catch (e2: DeadObjectException) {
                    markDisconnected()
                    scheduleRebind(delayMs = 200L, reportDeath = false)
                    error("插件进程退出了（插件崩溃或自行结束）")
                } catch (e2: RemoteException) {
                    Log.w(TAG, "IPC 重试失败 $key.$method", e2)
                    error("插件通信失败：${e2.javaClass.simpleName}")
                }
            } else {
                scheduleRebind(delayMs = 200L, reportDeath = false)
                error("插件进程退出了（插件崩溃或自行结束）")
            }
        } catch (e: RemoteException) {
            Log.w(TAG, "IPC 失败 $key.$method", e)
            error("插件通信失败：${e.javaClass.simpleName}")
        }
        if (r == null) error("插件没有返回结果")
        return when (r.firstOrNull()) {
            '0' -> r.substring(1)
            'F' -> File(r.substring(1)).let { f -> try { f.readText() } finally { f.delete() } }
            else -> error(r.drop(1))
        }
    }

    /** 界面回到前台时调用（IO 线程）：已绑定插件进程时才把 9978 拿回来，避免冷启动抢跑 */
    fun reclaimPort(): Int {
        if (!bound && host == null) return 0
        return runCatching { host().port() }.getOrDefault(0)
    }

    /** 界面退到后台时调用（IO 线程） */
    fun releasePort() {
        val h = host ?: return
        runCatching { h.releasePort() }
    }

    /**
     * 切换片源或清理缓存时干净回收 :spider 进程：
     * 先递增代际并解绑服务，再通知 :spider 释放端口自退，避免不同片源的原生插件（wexguard/ftguard）与静态 Proxy/Init 互相污染，
     * 且先解绑可防止系统误判为绑定服务频繁崩溃而触发 30 分钟退避重启。
     */
    fun reset() {
        val prev = synchronized(connLock) {
            generation++
            val h = host
            host = null
            connectingLatch?.countDown()
            connectingLatch = null
            if (bound && ::app.isInitialized) {
                runCatching { app.unbindService(conn) }
                bound = false
            }
            h
        }
        if (prev != null) {
            Thread({ runCatching { prev.shutdown() } }, "spider-reset").start()
        }
    }

    /** Android 11+ 能查到上一次进程退出的原因：被自己杀、崩溃、ANR… */
    private fun exitReason(): String {
        if (Build.VERSION.SDK_INT < 30) return "插件进程退出"
        val am = app.getSystemService(ActivityManager::class.java)
        val info = runCatching { am.getHistoricalProcessExitReasons(app.packageName, 0, 5) }.getOrNull()
            ?.firstOrNull { it.processName.endsWith(":spider") } ?: return "插件进程退出"
        val reason = when (info.reason) {
            ApplicationExitInfo.REASON_SIGNALED -> "被结束（signal ${info.status}，多半是插件自己 killProcess）"
            ApplicationExitInfo.REASON_CRASH -> "崩溃"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生崩溃"
            ApplicationExitInfo.REASON_ANR -> "无响应"
            ApplicationExitInfo.REASON_EXIT_SELF -> "自行退出"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "内存不足被回收"
            else -> "退出（${info.reason}）"
        }
        return "插件进程$reason"
    }
}
