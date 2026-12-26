package dev.personal.tv.link

import android.content.Context
import android.media.AudioManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.gson.Gson
import dev.personal.tv.data.Catalog
import dev.personal.tv.data.Prefs
import dev.personal.tv.data.Store
import dev.personal.tv.media.OnlineSubtitle
import dev.personal.tv.media.SubtitleSearch
import dev.personal.tv.source.Remote
import dev.personal.tv.source.Sources
import dev.personal.tv.ui.Navigator
import dev.personal.tv.ui.Route
import dev.personal.tv.ui.screens.PlaySession
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.SecureRandom

/**
 * 电视端常驻局域网联动服务：
 * - NanoHTTPD 监听 9981..9991，对外暴露 /api/v1 JSON 接口；
 * - Android NsdManager 广播 _sstudiotv._tcp.，供 Android 手机和未来的 iPhone Bonjour 自动发现；
 * - 所有敏感接口均需配对后获得的 Bearer Token，支持在电视设置里随时换配对码或重置授权。
 */
object TvLinkServer {
    private const val TAG = "TvLinkServer"
    private val gson = Gson()
    private val rng = SecureRandom()
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> Log.w(TAG, "uncaught", e) },
    )

    private data class AuthConfig(
        val deviceId: String,
        val token: String,
        val pairCode: String,
        val deviceName: String,
    )

    private var appCtx: Context? = null
    @Volatile private var auth: AuthConfig? = null
    @Volatile private var isRunningFlag = false
    @Volatile private var boundHost: String? = null
    @Volatile private var boundPort: Int = 0
    @Volatile private var lastStartError: String? = null
    @Volatile private var mdnsRegistered = false
    private var server: HttpServer? = null
    private var nsdManager: NsdManager? = null
    private var nsdListener: NsdManager.RegistrationListener? = null
    private var router: LinkRouter? = null

    var running by mutableStateOf(false)
        private set
    var host by mutableStateOf<String?>(null)
        private set
    var port by mutableIntStateOf(0)
        private set
    var deviceName by mutableStateOf("SStudioTV")
        private set
    var pairCode by mutableStateOf("")
        private set
    var qrUri by mutableStateOf<String?>(null)
        private set
    var lastEvent by mutableStateOf<String?>(null)
        private set
    var startError by mutableStateOf<String?>(null)
        private set

    val address: String? get() = host?.let { h -> if (port > 0) "$h:$port" else null }

    fun formattedPairCode(): String =
        if (pairCode.length == 6) "${pairCode.substring(0, 3)} ${pairCode.substring(3)}" else pairCode

    @Synchronized
    fun start(ctx: Context): Boolean {
        val c = ctx.applicationContext
        appCtx = c
        val cfg = loadOrCreateAuth(c)
        val ip = Remote.lanIp()
        val existing = server
        if (existing != null && existing.wasStarted() && existing.isAlive) {
            lastStartError = null
            if (ip != null && ip != boundHost) {
                boundHost = ip
                updateUiState(true, ip, boundPort, cfg, null)
                // IP 变更后重新注册 mDNS，让手机及时收到新地址
                registerMdns(c, cfg, boundPort)
            } else if (!mdnsRegistered && boundPort > 0) {
                registerMdns(c, cfg, boundPort)
            }
            return true
        }
        if (existing != null) {
            Log.w(TAG, "HttpServer listener not alive, restarting")
            unregisterMdns()
            runCatching { existing.stop() }
            server = null
            isRunningFlag = false
        }
        lastStartError = null
        scope.launch { startError = null }
        val r = LinkRouter(AndroidLinkHost(c), gson)
        router = r
        for (p in LinkProtocol.PORT_RANGE) {
            val s = HttpServer(null, p, r)
            if (runCatching { s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true) }.isSuccess) {
                server = s
                isRunningFlag = true
                boundHost = ip
                boundPort = p
                lastStartError = null
                updateUiState(true, ip ?: "0.0.0.0", p, cfg, null)
                registerMdns(c, cfg, p)
                Log.i(TAG, "listening ${ip ?: "0.0.0.0"}:$p id=${cfg.deviceId}")
                return true
            }
        }
        isRunningFlag = false
        boundHost = null
        boundPort = 0
        val err = "端口 ${LinkProtocol.PORT_RANGE.first}–${LinkProtocol.PORT_RANGE.last} 均被占用，服务启动失败"
        lastStartError = err
        updateUiState(false, null, 0, cfg, err)
        Log.w(TAG, "failed to bind any port in ${LinkProtocol.PORT_RANGE}")
        return false
    }

    @Synchronized
    fun stop() {
        unregisterMdns()
        runCatching { server?.stop() }
        server = null
        router = null
        isRunningFlag = false
        boundHost = null
        boundPort = 0
        lastStartError = null
        val cfg = auth
        scope.launch {
            running = false
            host = null
            port = 0
            qrUri = null
            startError = null
            if (cfg != null) {
                deviceName = cfg.deviceName
                pairCode = cfg.pairCode
            }
        }
    }

    /** 刷新 IP（比如刚连上 Wi-Fi 时），若监听线程已假死则自动重启服务，并补注册 mDNS */
    @Synchronized
    fun refreshAddress() {
        val c = appCtx ?: return
        val existing = server
        if (existing == null || !existing.wasStarted() || !existing.isAlive) {
            start(c)
            return
        }
        val cfg = auth ?: return
        val ip = Remote.lanIp()
        if (isRunningFlag && boundPort > 0) {
            if (ip != null && ip != boundHost) {
                boundHost = ip
                updateUiState(true, ip, boundPort, cfg, null)
                registerMdns(c, cfg, boundPort)
            } else if (!mdnsRegistered) {
                registerMdns(c, cfg, boundPort)
            }
        }
    }

    /** 更换 6 位配对码（不影响已配对设备） */
    @Synchronized
    fun rotatePairCode() {
        val c = appCtx ?: return
        val cur = loadOrCreateAuth(c)
        val next = cur.copy(pairCode = randomDigits(6))
        saveAuth(c, next)
        auth = next
        updateUiState(isRunningFlag, boundHost, boundPort, next, lastStartError)
    }

    /** 重置授权：已配对的所有手机全部失效，并生成新的配对码 */
    @Synchronized
    fun resetPairing() {
        val c = appCtx ?: return
        val cur = loadOrCreateAuth(c)
        val next = cur.copy(token = randomToken(32), pairCode = randomDigits(6))
        saveAuth(c, next)
        auth = next
        updateUiState(isRunningFlag, boundHost, boundPort, next, lastStartError)
    }

    private fun updateUiState(isRunning: Boolean, ip: String?, p: Int, cfg: AuthConfig, err: String? = null) {
        val qr = if (isRunning && !ip.isNullOrBlank() && ip != "0.0.0.0" && p > 0) {
            LinkQr.buildUri(ip, p, cfg.pairCode, cfg.deviceName, cfg.deviceId)
        } else null
        scope.launch {
            running = isRunning
            host = ip?.takeIf { it != "0.0.0.0" }
            port = p
            deviceName = cfg.deviceName
            pairCode = cfg.pairCode
            qrUri = qr
            startError = err
        }
    }

    private fun loadOrCreateAuth(ctx: Context): AuthConfig {
        auth?.let { return it }
        val f = File(ctx.filesDir, "link-auth.json")
        val loaded = runCatching {
            if (f.exists()) gson.fromJson(f.readText(), AuthConfig::class.java) else null
        }.getOrNull()
        @Suppress("SENSELESS_COMPARISON")
        if (loaded != null && loaded.deviceId != null && loaded.token != null && loaded.pairCode != null &&
            loaded.deviceId.length >= 6 && loaded.token.length >= 16 && loaded.pairCode.length == 6
        ) {
            val fixed = if (loaded.deviceName.isNullOrBlank()) loaded.copy(deviceName = defaultDeviceName()) else loaded
            auth = fixed
            return fixed
        }
        val fresh = AuthConfig(
            deviceId = randomToken(8),
            token = randomToken(32),
            pairCode = randomDigits(6),
            deviceName = defaultDeviceName(),
        )
        saveAuth(ctx, fresh)
        auth = fresh
        return fresh
    }

    private fun saveAuth(ctx: Context, cfg: AuthConfig) {
        runCatching {
            val f = File(ctx.filesDir, "link-auth.json")
            val tmp = File(ctx.filesDir, "link-auth.json.tmp")
            java.io.FileOutputStream(tmp).use { out ->
                out.write(gson.toJson(cfg).toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }.onFailure { Log.w(TAG, "saveAuth", it) }
    }

    private fun defaultDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        return if (model.isNotEmpty()) "SStudioTV ($model)" else "SStudioTV"
    }

    private fun randomDigits(n: Int): String = buildString(n) {
        repeat(n) { append(('0'.code + rng.nextInt(10)).toChar()) }
    }

    private fun randomToken(n: Int): String {
        val alphabet = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKMNPQRSTUVWXYZ23456789"
        return buildString(n) { repeat(n) { append(alphabet[rng.nextInt(alphabet.length)]) } }
    }

    private fun registerMdns(ctx: Context, cfg: AuthConfig, listenPort: Int) {
        unregisterMdns()
        runCatching {
            val mgr = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            val info = NsdServiceInfo().apply {
                serviceName = "SStudioTV-${cfg.deviceId.take(4)}"
                serviceType = LinkProtocol.MDNS_SERVICE_TYPE
                port = listenPort
                setAttribute("id", cfg.deviceId)
                setAttribute("name", cfg.deviceName.take(48))
                setAttribute("ver", appVersion(ctx))
                setAttribute("proto", LinkProtocol.PROTOCOL_VERSION.toString())
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                    mdnsRegistered = true
                    Log.i(TAG, "mDNS registered: ${serviceInfo.serviceName} :$listenPort")
                }
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    mdnsRegistered = false
                    Log.w(TAG, "mDNS registration failed: $errorCode")
                }
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                    mdnsRegistered = false
                    Log.i(TAG, "mDNS unregistered")
                }
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "mDNS unregistration failed: $errorCode")
                }
            }
            nsdManager = mgr
            nsdListener = listener
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            mdnsRegistered = false
            Log.w(TAG, "registerMdns", it)
        }
    }

    private fun unregisterMdns() {
        mdnsRegistered = false
        val mgr = nsdManager
        val listener = nsdListener
        nsdManager = null
        nsdListener = null
        if (mgr != null && listener != null) {
            runCatching { mgr.unregisterService(listener) }
        }
    }

    private fun appVersion(ctx: Context): String = runCatching {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty()
    }.getOrDefault("")

    private fun <T> onMain(timeoutMs: Long = 10_000L, block: suspend () -> T): T = runBlocking {
        withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main.immediate) { block() }
        } ?: error("电视界面响应超时")
    }

    private class AndroidLinkHost(private val ctx: Context) : LinkHost {
        override fun deviceInfo(): DeviceInfo {
            val cfg = loadOrCreateAuth(ctx)
            return DeviceInfo(
                protocolVersion = LinkProtocol.PROTOCOL_VERSION,
                deviceId = cfg.deviceId,
                name = cfg.deviceName,
                version = appVersion(ctx),
                mode = "tv",
            )
        }

        override fun currentPairCode(): String = loadOrCreateAuth(ctx).pairCode
        override fun currentAuthToken(): String = loadOrCreateAuth(ctx).token

        override fun onPaired(clientName: String) {
            val who = clientName.ifBlank { "手机" }
            scope.launch {
                lastEvent = "已与 $who 配对"
                Navigator.current?.toast("已与 $who 配对成功")
            }
        }

        private fun activePlaySession(nav: Navigator?): PlaySession? =
            if (nav?.stack?.lastOrNull() is Route.Player) PlaySession.current?.get()?.takeIf { !it.released } else null

        override fun status(): TvStatus = onMain(5_000L) {
            val nav = Navigator.current
            val route = when (nav?.stack?.lastOrNull()) {
                is Route.Player -> "player"
                is Route.Detail -> "detail"
                is Route.Search -> "search"
                is Route.LivePlay -> "live"
                Route.Main, null -> "main"
                else -> "other"
            }
            val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val vol = audio?.let { am ->
                val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val muted = am.isStreamMute(AudioManager.STREAM_MUSIC) || cur == 0
                VolumeState(cur, max, muted)
            }
            val ps = activePlaySession(nav)
            val pb = ps?.let { s ->
                val curLine = s.line
                val ordered = dev.personal.tv.source.Lines.ordered(s.set, curLine?.key, emptyList())
                val lines = ordered.take(40).map { l ->
                    LineSummary(
                        key = l.key,
                        siteName = l.siteName,
                        flag = l.flag,
                        direct = l.direct,
                        epCount = l.episodes.size,
                        failed = l.key in s.set.failed,
                    )
                }
                val eps = curLine?.episodes?.take(200)?.mapIndexed { i, e -> EpSummary(i + 1, e.name) }
                    ?: (1..s.episodeCount.coerceAtMost(200)).map { EpSummary(it, "第 $it 集") }
                val activeEp = if (curLine != null && s.ep in 1..curLine.episodes.size) s.ep else s.epNumber
                PlaybackState(
                    titleId = s.t.id,
                    titleName = s.t.name,
                    poster = s.t.poster,
                    ep = activeEp,
                    epName = s.epName,
                    epText = s.epText(),
                    episodeCount = s.episodeCount,
                    posMs = s.here(),
                    durMs = s.durMs,
                    playing = s.playing,
                    speed = s.speed,
                    phase = s.phase.name,
                    status = s.status,
                    fail = s.fail,
                    lineKey = curLine?.key,
                    lineName = curLine?.let { "${it.siteName} · ${it.flag}" },
                    nextName = s.nextName,
                    lines = lines,
                    episodes = eps,
                )
            }
            TvStatus(route = route, volume = vol, playback = pb)
        }

        override fun cast(req: CastRequest): ApiResult = onMain(10_000L) {
            val nav = Navigator.current ?: return@onMain ApiResult(false, error = "电视界面还没就绪")
            val incoming = req.title?.takeIf { it.isValid() }
            @Suppress("SENSELESS_COMPARISON")
            val id = req.titleId.orEmpty().ifBlank { incoming?.id.orEmpty() }
            if (id.isBlank()) return@onMain ApiResult(false, error = "缺少片目 id")
            if (incoming != null) Catalog.put(listOf(incoming))
            val title = Catalog.get(id) ?: incoming
                ?: return@onMain ApiResult(false, error = "电视片库里找不到这部片，请随请求带上完整片目信息")
            if (req.action == "detail") {
                nav.openDetail(title.id)
                nav.toast("手机打开《${title.name}》")
                lastEvent = "打开《${title.name}》"
            } else {
                val ep = req.ep.coerceAtLeast(1)
                nav.castPlay(title.id, ep, req.epName, req.posMs)
                val posHint = if (req.posMs > 5_000L) " · 从 ${formatTime(req.posMs)}" else ""
                val epHint = if (title.isEpisodic) " 第 $ep 集" else ""
                nav.toast("手机投屏：《${title.name}》$epHint$posHint")
                lastEvent = "投屏播放《${title.name}》"
            }
            ApiResult(true, message = "已发送到电视")
        }

        override fun control(req: ControlRequest): ApiResult = onMain(15_000L) {
            val nav = Navigator.current
            val ps = activePlaySession(nav)
            val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            when (req.cmd) {
                "toggle_play" -> {
                    if (ps == null) return@onMain ApiResult(false, error = "电视当前没有在播放")
                    ps.touch(); ps.togglePlay()
                    ApiResult(true, if (ps.playing) "已继续播放" else "已暂停")
                }
                "play" -> {
                    if (ps == null) return@onMain ApiResult(false, error = "电视当前没有在播放")
                    ps.touch(); ps.setPlayWhenReady(true)
                    ApiResult(true, "已播放")
                }
                "pause" -> {
                    if (ps == null) return@onMain ApiResult(false, error = "电视当前没有在播放")
                    ps.touch(); ps.setPlayWhenReady(false)
                    ApiResult(true, "已暂停")
                }
                "seek_to" -> {
                    if (ps == null) return@onMain ApiResult(false, error = "电视当前没有在播放")
                    val ms = req.posMs ?: return@onMain ApiResult(false, error = "missing_posMs")
                    ps.touch(); ps.seekTo(ms)
                    ApiResult(true, "已跳转到 ${formatTime(ms)}")
                }
                "seek_by" -> {
                    if (ps == null) return@onMain ApiResult(false, error = "电视当前没有在播放")
                    val sec = req.deltaSec ?: 15
                    ps.touch(); ps.seekBy(sec)
                    ApiResult(true, if (sec >= 0) "快进 ${sec}s" else "快退 ${-sec}s")
                }
                "next_ep" -> {
                    if (ps == null) return@onMain ApiResult(false, error = "电视当前没有在播放")
                    if (ps.nextName == null) return@onMain ApiResult(false, error = "没有下一集了")
                    ps.touch(); ps.playNext()
                    ApiResult(true, "已切到下一集")
                }
                "prev_ep" -> {
                    if (ps == null) return@onMain ApiResult(false, error = "电视当前没有在播放")
                    ps.touch()
                    if (!ps.playPrev()) return@onMain ApiResult(false, error = "已经是第一集了")
                    ApiResult(true, "已切到上一集")
                }
                "select_ep" -> {
                    if (ps == null) return@onMain ApiResult(false, error = "电视当前没有在播放")
                    val ep = req.ep ?: return@onMain ApiResult(false, error = "missing_ep")
                    ps.touch(); ps.playEpisode(ep.coerceAtLeast(1), req.epName)
                    ApiResult(true, "已切换分集")
                }
                "discover_lines" -> {
                    if (ps == null) return@onMain ApiResult(false, error = "电视当前没有在播放")
                    ps.discover()
                    ApiResult(true, "正在搜索更多线路")
                }
                "switch_line" -> {
                    if (ps == null) return@onMain ApiResult(false, error = "电视当前没有在播放")
                    val key = req.lineKey ?: return@onMain ApiResult(false, error = "missing_lineKey")
                    ps.discover()
                    val target = ps.set.lines.firstOrNull { it.key == key }
                        ?: return@onMain ApiResult(false, error = "找不到该线路")
                    ps.touch(); ps.switchLine(target)
                    ApiResult(true, "已切换到 ${target.siteName} · ${target.flag}")
                }
                "retry" -> {
                    if (ps == null) return@onMain ApiResult(false, error = "电视当前没有在播放")
                    ps.touch(); ps.retry()
                    ApiResult(true, "已重试播放")
                }
                "set_speed" -> {
                    if (ps == null) return@onMain ApiResult(false, error = "电视当前没有在播放")
                    val raw = req.speed?.takeIf { it.isFinite() } ?: 1f
                    val sp = raw.coerceIn(0.5f, 3f)
                    ps.touch(); ps.setRate(sp)
                    ApiResult(true, "倍速 ${sp}x")
                }
                "sub_bottom" -> {
                    val pct = req.bottomPct ?: return@onMain ApiResult(false, error = "missing_bottomPct")
                    Prefs.subBottomPct = pct
                    ApiResult(true, "字幕底边距 ${Prefs.subBottomPct}%")
                }
                "vol_up" -> {
                    audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    ApiResult(true, "音量已调大")
                }
                "vol_down" -> {
                    audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    ApiResult(true, "音量已调小")
                }
                "vol_mute" -> {
                    if (Build.VERSION.SDK_INT >= 23) {
                        audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                    }
                    ApiResult(true, "已切换静音")
                }
                "vol_set" -> {
                    val v = req.volume ?: return@onMain ApiResult(false, error = "missing_volume")
                    val max = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15
                    audio?.setStreamVolume(AudioManager.STREAM_MUSIC, v.coerceIn(0, max), AudioManager.FLAG_SHOW_UI)
                    ApiResult(true, "音量已调整")
                }
                "back" -> {
                    if (nav == null) return@onMain ApiResult(false, error = "电视界面还没就绪")
                    nav.back()
                    ApiResult(true, "已返回")
                }
                "home" -> {
                    if (nav == null) return@onMain ApiResult(false, error = "电视界面还没就绪")
                    nav.goHome()
                    ApiResult(true, "已回到首页")
                }
                "search" -> {
                    if (nav == null) return@onMain ApiResult(false, error = "电视界面还没就绪")
                    val q = req.query?.trim().orEmpty()
                    if (q.isEmpty()) {
                        nav.openSearch()
                        return@onMain ApiResult(true, "已打开电视搜索页")
                    }
                    val hits = runCatching { Catalog.search(q, remote = true) }.getOrDefault(emptyList())
                    val first = hits.firstOrNull()
                    if (first != null) {
                        nav.openDetail(first.id)
                        nav.toast("手机搜索：《${first.name}》")
                        lastEvent = "搜索并打开《${first.name}》"
                        ApiResult(true, "已在电视打开《${first.name}》")
                    } else {
                        nav.openSearch()
                        nav.toast("豆瓣没找到「$q」，请在搜索页查片源")
                        ApiResult(false, error = "没搜到「$q」")
                    }
                }
                else -> ApiResult(false, error = "未知指令：${req.cmd}")
            }
        }

        override fun sync(payload: SyncPayload): SyncPayload = onMain(15_000L) {
            val res = Store.applySync(payload)
            if (res.progressUpdated > 0 || res.wishAddedOrChanged > 0) {
                Navigator.current?.toast("已与手机同步（进度 ${res.progressUpdated} · 想看 ${res.wishAddedOrChanged}）")
                lastEvent = "已与手机同步记录"
            }
            Store.exportSyncPayload()
        }

        override fun listSources(): SourcesResponse = onMain(5_000L) {
            SourcesResponse(currentUrl = Sources.url, list = Sources.list.toList())
        }

        override fun addSource(req: AddSourceRequest): SourcesResponse {
            val added = runBlocking {
                val job = scope.async { Sources.add(req.name, req.url) }
                try {
                    withTimeoutOrNull(40_000L) { job.await() } ?: error("超时：电视 40 秒内没下载到这个配置")
                } finally {
                    if (job.isActive) job.cancel()
                }
            }
            return onMain(5_000L) {
                if (req.select) added.firstOrNull()?.let { Sources.select(it) }
                Navigator.current?.toast("手机已添加 ${added.size} 个片源")
                lastEvent = "手机添源：${added.firstOrNull()?.name.orEmpty()}"
                SourcesResponse(currentUrl = Sources.url, list = Sources.list.toList(), added = added)
            }
        }

        override fun selectSource(url: String): SourcesResponse = onMain(5_000L) {
            val target = Sources.list.firstOrNull { it.url == url }
                ?: throw IllegalArgumentException("电视上没有这个片源")
            Sources.select(target)
            Navigator.current?.toast("手机切换片源：${target.name}")
            lastEvent = "切源：${target.name}"
            SourcesResponse(currentUrl = Sources.url, list = Sources.list.toList())
        }

        override fun removeSource(url: String): SourcesResponse = onMain(5_000L) {
            val target = Sources.list.firstOrNull { it.url == url }
                ?: throw IllegalArgumentException("电视上没有这个片源")
            Sources.remove(target)
            Navigator.current?.toast("手机删除片源：${target.name}")
            SourcesResponse(currentUrl = Sources.url, list = Sources.list.toList())
        }

        override fun pushSubtitle(req: PushSubtitleRequest): ApiResult {
            val ps = onMain(5_000L) { activePlaySession(Navigator.current) }
                ?: return ApiResult(false, error = "电视当前没有在播放视频")
            @Suppress("SENSELESS_COMPARISON")
            val name = req.name.orEmpty().trim().ifBlank { "手机推送字幕.srt" }
            @Suppress("SENSELESS_COMPARISON")
            val fmt = req.format.orEmpty().trim()
            val track = runCatching {
                val url = req.url?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                if (!req.content.isNullOrBlank()) {
                    SubtitleSearch.saveLocalBytes(ctx, name, req.content.toByteArray(Charsets.UTF_8), fmt)
                } else if (url != null) {
                    runBlocking {
                        withTimeoutOrNull(20_000L) {
                            SubtitleSearch.downloadToLocal(ctx, OnlineSubtitle(url, name, url, fmt.ifBlank { SubtitleSearch.guessExt(url) }))
                        } ?: error("电视下载字幕超时")
                    }
                } else {
                    error("缺少字幕内容或链接")
                }
            }.getOrElse { e ->
                return ApiResult(false, error = e.message ?: "字幕解析失败")
            }
            return onMain(10_000L) {
                if (ps.released) return@onMain ApiResult(false, error = "电视已退出播放")
                val ok = ps.addExternalSubtitle(track)
                if (ok) {
                    Navigator.current?.toast("已加载手机推送的字幕：${track.name}")
                    lastEvent = "推送字幕：${track.name}"
                    ApiResult(true, "电视已加载字幕：${track.name}")
                } else {
                    ApiResult(false, error = "当前播放地址尚未就绪，稍后再试")
                }
            }
        }
    }

    internal class HttpServer(hostname: String?, port: Int, private val router: LinkRouter) : NanoHTTPD(hostname, port) {
        override fun serve(session: IHTTPSession): Response {
            val path = session.uri.substringBefore('?').trimEnd('/').ifEmpty { "/" }
            val body = if (session.method == Method.POST || session.method == Method.PUT) {
                val maxBytes = when (path) {
                    "/api/v1/sync" -> MAX_SYNC_BODY
                    "/api/v1/subtitle" -> MAX_SUBTITLE_BODY
                    else -> MAX_JSON_BODY
                }
                val read = readBodyUtf8(session, maxBytes)
                if (read == null) {
                    return newFixedLengthResponse(
                        mapStatus(413),
                        "application/json; charset=utf-8",
                        """{"ok":false,"error":"payload_too_large"}""",
                    ).apply {
                        // 未读取超长请求体，必须关闭当前连接避免残留字节污染同一 keep-alive 连接的下一个请求
                        setKeepAlive(false)
                        addHeader("Connection", "close")
                    }
                }
                read
            } else ""
            val fullUri = session.queryParameterString?.takeIf { it.isNotEmpty() }
                ?.let { "${session.uri}?$it" } ?: session.uri
            val reply = router.handle(
                method = session.method.name,
                rawUri = fullUri,
                headers = session.headers,
                body = body,
                clientIp = session.remoteIpAddress.orEmpty(),
            )
            return newFixedLengthResponse(mapStatus(reply.status), reply.contentType, reply.body)
        }

        /**
         * 直接按 UTF-8 读取受限请求体，避开 NanoHTTPD.parseBody 两个坑：
         * 1. Content-Type: application/json 未显式带 charset=utf-8 时按 US-ASCII 破坏中文；
         * 2. 未鉴权大请求体无限写临时文件并全量载入内存导致电视盒子 OOM。
         * 超出 [maxBytes] 时返回 null（由上层回 413）。
         */
        private fun readBodyUtf8(session: IHTTPSession, maxBytes: Int): String? {
            val lenHeader = session.headers["content-length"]?.trim()
            val len = lenHeader?.toLongOrNull() ?: 0L
            if (len < 0L || len > maxBytes.toLong()) return null
            if (len == 0L) return ""
            val expected = len.toInt()
            val inp = session.inputStream ?: return ""
            val out = java.io.ByteArrayOutputStream(minOf(expected, 16 * 1024))
            val buf = ByteArray(8192)
            var remaining = expected
            while (remaining > 0) {
                val n = inp.read(buf, 0, minOf(buf.size, remaining))
                if (n <= 0) break
                out.write(buf, 0, n)
                remaining -= n
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        }

        private fun mapStatus(code: Int): Response.IStatus = when (code) {
            200 -> Response.Status.OK
            204 -> Response.Status.NO_CONTENT
            400 -> Response.Status.BAD_REQUEST
            401 -> Response.Status.UNAUTHORIZED
            403 -> Response.Status.FORBIDDEN
            404 -> Response.Status.NOT_FOUND
            413 -> object : Response.IStatus {
                override fun getDescription() = "413 Payload Too Large"
                override fun getRequestStatus() = 413
            }
            429 -> object : Response.IStatus {
                override fun getDescription() = "429 Too Many Requests"
                override fun getRequestStatus() = 429
            }
            else -> Response.Status.INTERNAL_ERROR
        }

        companion object {
            private const val MAX_JSON_BODY = 64 * 1024
            private const val MAX_SYNC_BODY = 2 * 1024 * 1024
            private const val MAX_SUBTITLE_BODY = 4 * 1024 * 1024
        }
    }

    private fun formatTime(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0)
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }
}
