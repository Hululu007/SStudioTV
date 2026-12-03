package dev.personal.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import dev.personal.tv.source.Lab
import dev.personal.tv.source.scan
import dev.personal.tv.source.dump
import dev.personal.tv.spider.SpiderClient
import dev.personal.tv.ui.AppNav
import dev.personal.tv.ui.phone.PhoneApp
import dev.personal.tv.ui.phone.PhoneTheme
import dev.personal.tv.ui.phone.UiMode
import dev.personal.tv.ui.theme.AppTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var labReceiver: BroadcastReceiver? = null
    private var isPhoneMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SpiderClient.init(applicationContext)
        // 电视用遥控器界面（强制横屏、按 960×540 排）；手机、平板用触屏界面（正常密度，浏览时竖屏，播放时横屏）
        val phone = UiMode.phone(this)
        isPhoneMode = phone
        if (!phone) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            if (dev.personal.tv.data.Prefs.tvLinkEnabled) {
                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    dev.personal.tv.link.TvLinkServer.start(applicationContext)
                }
            }
        } else {
            if (dev.personal.tv.link.TvLinkServer.running) {
                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    dev.personal.tv.link.TvLinkServer.stop()
                }
            }
            requestedOrientation = UiMode.browseOrientation(this)
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            )
        }
        setContent {
            if (phone) PhoneTheme { PhoneApp() }
            else AppTheme { AppNav() }
        }
        // 等首帧提交后再异步预热 :spider 插件进程，不与冷启动首屏抢 CPU 和内存（若用户立刻点播，SpiderClient 也会按需自动拉起）
        val appCtx = applicationContext
        window.decorView.post {
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                if (dev.personal.tv.data.DeviceTier.lowEnd) kotlinx.coroutines.delay(800)
                SpiderClient.bind(appCtx)
            }
        }
        // 只在 debug 包里：adb 广播驱动源调试，批量试站点
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            labReceiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    // --es open 片名：豆瓣搜，打开第一个结果的详情页（--ei pick 选第几个）
                    i.getStringExtra("open")?.let { q ->
                        lifecycleScope.launch {
                            val r = runCatching { dev.personal.tv.data.Catalog.search(q, remote = true) }.getOrDefault(emptyList())
                            android.util.Log.i("Lab", "open「$q」→ ${r.withIndex().joinToString { (k, it) -> "$k ${it.name}(${it.year} ${it.kind} ${it.region})" }}")
                            r.getOrNull(i.getIntExtra("pick", 0))?.let { dev.personal.tv.ui.Navigator.current?.openDetail(it.id) }
                        }
                        return
                    }
                    // --es line 站名或线路 key：正在播放的换到这条线路（测换线进度）
                    i.getStringExtra("line")?.let { q ->
                        val ps = dev.personal.tv.ui.screens.PlaySession.current?.get()
                        ps?.discover()
                        val l = ps?.set?.lines?.firstOrNull { it.key != ps.line?.key && (it.key.contains(q) || it.siteName.contains(q)) }
                        android.util.Log.i("Lab", "line「$q」→ ${l?.key} · 现在 ${ps?.here()?.div(1000)}s")
                        if (l != null) ps.switchLine(l)
                        return
                    }
                    // --es use 片源名：切换当前片源
                    i.getStringExtra("use")?.let { n -> dev.personal.tv.source.Sources.list.firstOrNull { it.name.contains(n) || it.url.contains(n) }?.let { dev.personal.tv.source.Sources.select(it) }; android.util.Log.i("Lab", "use ${dev.personal.tv.source.Sources.name}"); return }
                    // --es go pans：直接打开网盘登录页
                    i.getStringExtra("addsrc")?.let { u ->
                        lifecycleScope.launch {
                            runCatching { dev.personal.tv.source.Sources.add(i.getStringExtra("name"), u) }
                                .onSuccess { it.firstOrNull()?.let { e -> dev.personal.tv.source.Sources.select(e) }; android.util.Log.i("Lab", "added+use ${it.firstOrNull()?.name}") }
                                .onFailure { android.util.Log.w("Lab", "addsrc", it) }
                        }
                        return
                    }
                    if (i.getStringExtra("go") == "pans") { dev.personal.tv.ui.Navigator.current?.openPans(); return }
                    if (i.getStringExtra("go") == "downloads") { dev.personal.tv.ui.Navigator.current?.openDownloads(); return }
                    val cfg = i.getStringExtra("cfg") ?: dev.personal.tv.source.Sources.url ?: return
                    i.getStringExtra("purl")?.let { u ->
                        lifecycleScope.launch { Lab.parseTest(applicationContext, cfg, i.getStringExtra("flag") ?: "qq", u, i.getBooleanExtra("play", false)) }
                        return
                    }
                    i.getStringExtra("dump")?.let { k ->
                        val act = i.getStringExtra("act"); if (act != null) System.setProperty("dump.action", act) else System.clearProperty("dump.action")
                        lifecycleScope.launch { runCatching { Lab.dump(applicationContext, cfg, k) }.onFailure { android.util.Log.w("Dump", "dump", it) } }
                        return
                    }
                    i.getStringExtra("scan")?.let { w ->
                        lifecycleScope.launch { Lab.scan(applicationContext, cfg, w) }
                        return
                    }
                    val site = i.getStringExtra("site") ?: return
                    val wd = i.getStringExtra("wd") ?: "繁花"
                    lifecycleScope.launch { Lab.auto(applicationContext, cfg, site, wd, i.getBooleanExtra("play", false)) }
                }
            }
            ContextCompat.registerReceiver(this, labReceiver, IntentFilter("dev.personal.tv.LAB"), ContextCompat.RECEIVER_EXPORTED)
        }
    }

    override fun onResume() {
        super.onResume()
        dev.personal.tv.source.Updater.onResume(this)
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            SpiderClient.reclaimPort()
            if (!isPhoneMode && dev.personal.tv.data.Prefs.tvLinkEnabled) {
                if (!dev.personal.tv.link.TvLinkServer.running) dev.personal.tv.link.TvLinkServer.start(applicationContext)
                else dev.personal.tv.link.TvLinkServer.refreshAddress()
            }
        }
        if (isPhoneMode) {
            dev.personal.tv.link.TvLinkClient.autoSyncIfDue()
        }
    }

    override fun onStop() {
        super.onStop()
        // 不用 lifecycleScope：onStop 之后它还在，但进程随时可能被冻结，直接起个线程
        Thread { SpiderClient.releasePort() }.start()
    }

    override fun onDestroy() {
        labReceiver?.let { unregisterReceiver(it) }
        if (isFinishing && !isPhoneMode) {
            Thread { dev.personal.tv.link.TvLinkServer.stop() }.start()
        }
        super.onDestroy()
    }
}
