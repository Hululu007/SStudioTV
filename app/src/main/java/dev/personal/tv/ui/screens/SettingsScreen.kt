package dev.personal.tv.ui.screens

import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import dev.personal.tv.audio.AudioFx
import dev.personal.tv.data.Prefs
import dev.personal.tv.data.SearchIndex
import dev.personal.tv.media.MediaCache
import dev.personal.tv.source.Lines
import dev.personal.tv.source.PanLogin
import dev.personal.tv.source.SiteCfg
import dev.personal.tv.source.SiteKind
import dev.personal.tv.source.Sources
import androidx.compose.ui.draw.shadow
import dev.personal.tv.ui.LocalNav
import dev.personal.tv.ui.components.BadgeTone
import dev.personal.tv.ui.components.Chip
import dev.personal.tv.ui.components.Focusable
import dev.personal.tv.ui.components.GlassTone
import dev.personal.tv.ui.components.Hint
import dev.personal.tv.ui.components.StatusBadge
import dev.personal.tv.ui.components.T
import dev.personal.tv.ui.components.Toggle
import dev.personal.tv.ui.components.focusBubbleSurface
import dev.personal.tv.ui.components.glassSurface
import dev.personal.tv.ui.components.remembered
import dev.personal.tv.ui.theme.Dimens
import dev.personal.tv.ui.theme.Palette
import dev.personal.tv.ui.theme.TvScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * 设置：片源、播放、线路偏好（每个站点 默认 / 优先 / 不用）。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SettingsScreen() {
    val nav = LocalNav.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val mem = nav.mem("settings")
    val first = remember { FocusRequester() }
    val linkQrReq = remember { FocusRequester() }
    // 记住左栏最后离开的行，右栏按 ← 回来精准落回原位而非漂移到垂直最近的其它项
    val leftReqs = remember { HashMap<String, FocusRequester>() }
    var leftLastKey by remember { mutableStateOf("sources") }
    fun leftMod(key: String, extra: Modifier = Modifier, isDefault: Boolean = false): Modifier {
        val req = leftReqs.getOrPut(key) { FocusRequester() }
        return extra
            .focusRequester(req)
            .onFocusChanged { if (it.hasFocus) leftLastKey = key }
            .remembered(mem, key, isDefault = isDefault)
    }
    var sites by remember { mutableStateOf<List<SiteCfg>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val crashFile = remember(ctx) { File(ctx.filesDir, "last-crash.txt") }
    var crashText by remember { mutableStateOf(runCatching { crashFile.takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() } }.getOrNull()) }
    var showCrash by remember { mutableStateOf(false) }
    var showLink by remember { mutableStateOf(false) }
    var linkCloseTick by remember { mutableIntStateOf(0) }
    var cacheStats by remember { mutableStateOf<MediaCache.CacheStats?>(null) }
    var clearingCache by remember { mutableStateOf(false) }
    var clearArmedAt by remember { mutableStateOf(0L) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        cacheStats = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { MediaCache.cacheStats(ctx) }
    }
    LaunchedEffect(linkCloseTick) {
        if (linkCloseTick == 0) return@LaunchedEffect
        withFrameNanos { }; delay(60); runCatching { linkQrReq.requestFocus() }
    }
    LaunchedEffect(Sources.url, Prefs.searchAll) {
        if (Sources.empty) { sites = null; err = "还没有片源，先到「片源」里加一个"; return@LaunchedEffect }
        try {
            sites = Sources.searchConfig().sites
            err = null
        } catch (e: Throwable) { err = "片源配置加载失败：${e.message?.take(60)}" }
    }

    Box(Modifier.fillMaxSize()) {
    Row(
        Modifier.fillMaxSize().padding(start = Dimens.SafeH, end = Dimens.SafeH, top = 36.dp, bottom = Dimens.SafeV),
        horizontalArrangement = Arrangement.spacedBy(36.dp),
    ) {
        // ---------------- 左：常规 ----------------
        // 字放大以后一屏放不下：可以滚，焦点移过去自动滚到；底部加柔和渐变消腰斩感并留出滚动底边距
        Box(Modifier.width(330.dp).fillMaxHeight()) {
        Column(
            Modifier.fillMaxSize()
                .focusProperties { enter = { leftReqs[leftLastKey] ?: first } }
                .focusGroup()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            T("设置", 22.sp, weight = FontWeight.Bold, modifier = Modifier.padding(bottom = 14.dp, start = 12.dp))
            Section("片源")
            Row(
                if (Sources.empty) "片源 · 还没有" else "片源 · ${Sources.name}",
                sites?.let { s -> "${s.count { it.kind.supported && it.searchable && it.notVideo == null }} 个影视站能搜 · 添加、切换、删除" } ?: err ?: "加载中…",
                leftMod("sources", Modifier.focusRequester(first), isDefault = true),
                onClick = { nav.openSources() },
            ) { fg -> T("›", 16.sp, fg) }
            if (!Sources.empty) Row(
                "网盘登录",
                dev.personal.tv.source.PluginNotes.loginHint() ?: PanLogin.loggedIn().takeIf { it.isNotEmpty() }?.let { "已登录 ${it.joinToString("、")}" } ?: "夸克、UC、百度、115… 每家分开扫码登录",
                leftMod("pans"),
                onClick = { nav.openPans() },
            ) { fg -> T("›", 16.sp, fg) }
            if (Sources.list.size > 1) Row(
                "跨片源补搜",
                "当前片源没有、集数落后、画质差时，去其它片源的采集站补搜" + (sites?.count { dev.personal.tv.source.CrossSources.isCross(it) }?.takeIf { it > 0 }?.let { " · $it 个站" } ?: ""),
                leftMod("searchAll"), onClick = { Prefs.searchAll = !Prefs.searchAll },
            ) { fg -> Toggle(Prefs.searchAll, onLight = fg == Palette.Bg) }
            Section("手机联动")
            Row(
                "局域网联动服务",
                when {
                    !Prefs.tvLinkEnabled -> "已关闭 · 开启后手机可投屏、同步想看与进度、遥控播放"
                    dev.personal.tv.link.TvLinkServer.running ->
                        "配对码 ${dev.personal.tv.link.TvLinkServer.formattedPairCode()} · ${dev.personal.tv.link.TvLinkServer.address ?: "等待局域网"}"
                    dev.personal.tv.link.TvLinkServer.startError != null ->
                        "启动失败 · ${dev.personal.tv.link.TvLinkServer.startError}"
                    else -> "正在启动局域网服务…"
                },
                leftMod("tvlink"),
                onClick = {
                    val next = !Prefs.tvLinkEnabled
                    Prefs.tvLinkEnabled = next
                    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        if (next) dev.personal.tv.link.TvLinkServer.start(ctx.applicationContext)
                        else dev.personal.tv.link.TvLinkServer.stop()
                    }
                },
            ) { fg -> Toggle(Prefs.tvLinkEnabled, onLight = fg == Palette.Bg) }
            if (Prefs.tvLinkEnabled) Row(
                "扫码配对 / 连接信息",
                dev.personal.tv.link.TvLinkServer.startError ?: dev.personal.tv.link.TvLinkServer.lastEvent ?: "查看配对二维码和 6 位配对码，仅同一局域网可用",
                leftMod("tvlink_qr", Modifier.focusRequester(linkQrReq)),
                onClick = {
                    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        if (!dev.personal.tv.link.TvLinkServer.running) dev.personal.tv.link.TvLinkServer.start(ctx.applicationContext)
                        else dev.personal.tv.link.TvLinkServer.refreshAddress()
                    }
                    showLink = true
                },
            ) { fg -> T("›", 16.sp, fg) }
            Section("播放")
            Row("自动换线路", "解析不出、播放出错或卡住 20 秒，自动换下一条", leftMod("auto"), onClick = { Prefs.autoLine = !Prefs.autoLine }) { fg ->
                Toggle(Prefs.autoLine, onLight = fg == Palette.Bg)
            }
            Row("夜间音量", "压缩响度差：爆炸声不炸，对白不小", leftMod("night"), onClick = { AudioFx.night = !AudioFx.night }) { fg ->
                Toggle(AudioFx.night, onLight = fg == Palette.Bg)
            }
            Row("预缓存", "播起来以后，后台把这集后面的部分和下一集存好，网慢也不卡；用流量时不存", leftMod("precache"), onClick = { Prefs.precache = !Prefs.precache }) { fg ->
                Toggle(Prefs.precache, onLight = fg == Palette.Bg)
            }
            Row("去广告规则", "默认开启：自动过滤片源 M3U8 切片广告与网页嗅探广告", leftMod("adFilter"), onClick = { Prefs.adFilter = !Prefs.adFilter }) { fg ->
                Toggle(Prefs.adFilter, onLight = fg == Palette.Bg)
            }
            Row("直播换台方向反转", "开启后：上键切下一台，下键切上一台", leftMod("liveInvert"), onClick = { Prefs.liveInvertZap = !Prefs.liveInvertZap }) { fg ->
                Toggle(Prefs.liveInvertZap, onLight = fg == Palette.Bg)
            }
            Section("显示")
            ScaleRow("文字大小", "整个界面的字", Prefs.textScale, Prefs.TEXT_RANGE, Prefs.textDefault, leftMod("text")) { Prefs.textScale = it }
            ScaleRow("海报大小", "首页、找片、搜索、站点的海报", Prefs.posterScale, Prefs.POSTER_RANGE, Prefs.posterDefault, leftMod("poster")) { Prefs.posterScale = it }
            Section("存储与片库")
            val cs = cacheStats
            val clearArmed = clearArmedAt > 0L && System.currentTimeMillis() - clearArmedAt < 4_000L
            Row(
                when {
                    clearingCache -> "清理缓存 · 正在清理…"
                    cs != null -> "清理缓存 · ${MediaCache.formatBytes(cs.totalBytes)}"
                    else -> "清理缓存 · 统计中…"
                },
                when {
                    clearArmed -> "再按一次 OK 确认清理（保留片源、网盘登录、想看和观看进度）"
                    cs != null -> "视频 ${MediaCache.formatBytes(cs.mediaBytes)} · 海报 ${MediaCache.formatBytes(cs.posterBytes)} · 豆瓣/插件 ${MediaCache.formatBytes(cs.doubanBytes + cs.pluginBytes)}"
                    else -> "释放播放缓冲、海报与豆瓣临时缓存，不删片源和记录"
                },
                leftMod("cache"),
                onClick = {
                    if (clearingCache) return@Row
                    val now = System.currentTimeMillis()
                    if (clearArmedAt > 0L && now - clearArmedAt < 4_000L) {
                        clearArmedAt = 0L
                        clearingCache = true
                        scope.launch {
                            val after = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { MediaCache.clearCache(ctx) }
                            cacheStats = after
                            clearingCache = false
                            nav.toast("缓存已清理，当前占用 ${MediaCache.formatBytes(after.totalBytes)}")
                        }
                    } else {
                        clearArmedAt = now
                        nav.toast("再按一次 OK 确认清理缓存（不删片源和记录）")
                    }
                },
            ) { fg ->
                T(if (clearArmed) "确认" else "清理", 10.sp, fg.copy(alpha = 0.8f), FontWeight.SemiBold)
            }
            Row(
                if (SearchIndex.size > 0) "搜索索引 · ${SearchIndex.size} 部" else "搜索索引 · 按需加载",
                SearchIndex.progress?.let { "正在建索引 $it 组，建完前也能搜" } ?: "打开搜索时自动载入本地片名索引，省内存不拖慢开机",
                leftMod("index"), onClick = {},
            ) { }
            Section("版本")
            Row(
                "检查更新", dev.personal.tv.source.Updater.status,
                leftMod("update"), onClick = { dev.personal.tv.source.Updater.act(ctx) },
            ) { fg -> T("›", 16.sp, fg) }
            dev.personal.tv.source.Updater.qr?.let {
                QrImage(it, Modifier.padding(start = 12.dp, top = 6.dp).size(140.dp))
            }
            if (crashText != null) Row(
                "上次闪退日志",
                crashText!!.lineSequence().firstOrNull().orEmpty().take(48) + " · 按 OK 查看",
                leftMod("crash"),
                onClick = { showCrash = true },
            ) { fg -> T("›", 16.sp, fg) }
            // 最后一行聚焦时下面留点空，第二行字不贴着屏幕边
            androidx.compose.foundation.layout.Spacer(Modifier.height(28.dp))
        }
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(26.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Palette.Bg))),
        )
        }

        // ---------------- 右：线路偏好 ----------------
        Column(Modifier.weight(1f).fillMaxHeight()) {
            T("线路偏好", 15.sp, weight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp, start = 12.dp))
            T(
                "OK 键切换：默认 → 优先 → 不用。播放时先试「优先」的站点（按序号），「不用」的站点不搜也不播。",
                10.sp, Palette.T3, lines = 2, modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 10.dp),
            )
            val list = sites
            when {
                list == null -> T(err ?: "正在加载「${Sources.name}」…", 11.sp, Palette.T3, modifier = Modifier.padding(start = 12.dp))
                else -> {
                    // 能用的在前；同类里保持配置里的顺序
                    val ordered = list.sortedBy { if (!(it.kind.supported && it.searchable)) 2 else if (it.notVideo != null) 1 else 0 }
                    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
                        itemsIndexed(ordered, key = { i, s -> "$i:${s.key}" }) { _, s -> SiteRow(s, Modifier.remembered(mem, "site:${s.key}")) }
                    }
                    Row(Modifier.padding(top = 8.dp, start = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Hint("OK", "切换优先级", 9.5.sp)
                        Hint("菜单", "把优先站往前挪", 9.5.sp)
                        T("优先 ${Prefs.preferred.size} · 不用 ${Prefs.blocked.size}", 9.5.sp, Palette.T3)
                    }
                }
            }
        }
    }
    if (showCrash && crashText != null) {
        CrashLogOverlay(
            text = crashText!!,
            onClear = {
                runCatching { crashFile.delete() }
                crashText = null
                showCrash = false
                nav.toast("已清除闪退日志")
            },
            onClose = { showCrash = false },
        )
    }
    if (showLink) {
        TvLinkOverlay(
            onRotateCode = {
                scope.launch(kotlinx.coroutines.Dispatchers.IO) { dev.personal.tv.link.TvLinkServer.rotatePairCode() }
                nav.toast("已更换 6 位配对码")
            },
            onReset = {
                scope.launch(kotlinx.coroutines.Dispatchers.IO) { dev.personal.tv.link.TvLinkServer.resetPairing() }
                nav.toast("已重置授权，旧手机需重新配对")
            },
            onRetry = {
                scope.launch(kotlinx.coroutines.Dispatchers.IO) { dev.personal.tv.link.TvLinkServer.start(ctx.applicationContext) }
            },
            onClose = { showLink = false; linkCloseTick++ },
        )
    }
    }
    LaunchedEffect(Unit) { if (mem.lastKey == null) { delay(80); runCatching { first.requestFocus() } } }
}

@Composable
private fun TvLinkOverlay(onRotateCode: () -> Unit, onReset: () -> Unit, onRetry: () -> Unit, onClose: () -> Unit) {
    val closeReq = remember { FocusRequester() }
    val running = dev.personal.tv.link.TvLinkServer.running
    val startErr = dev.personal.tv.link.TvLinkServer.startError
    val qr = dev.personal.tv.link.TvLinkServer.qrUri
    val addr = dev.personal.tv.link.TvLinkServer.address
    val code = dev.personal.tv.link.TvLinkServer.formattedPairCode()
    val name = dev.personal.tv.link.TvLinkServer.deviceName
    val last = dev.personal.tv.link.TvLinkServer.lastEvent
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        TvScale {
            LaunchedEffect(Unit) { delay(60); runCatching { closeReq.requestFocus() } }
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.82f))
                    .padding(horizontal = Dimens.SafeH, vertical = Dimens.SafeV),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    Modifier
                        .width(640.dp)
                        .shadow(28.dp, RoundedCornerShape(18.dp), ambientColor = Color.Black.copy(alpha = 0.6f), spotColor = Color.Black.copy(alpha = 0.7f))
                        .glassSurface(18.dp, GlassTone.PANEL)
                        .padding(26.dp),
                    horizontalArrangement = Arrangement.spacedBy(26.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(188.dp).background(if (qr != null) Color.White else Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp)).padding(10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (qr != null) QrImage(qr, Modifier.fillMaxSize())
                        else T(
                            when {
                                startErr != null && !running -> "服务启动失败"
                                !running -> "正在启动服务…"
                                else -> "未检测到局域网 IP"
                            },
                            11.sp,
                            if (startErr != null && !running) Palette.Bad else Palette.T3,
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        T("连接手机 · 局域网联动", 17.sp, weight = FontWeight.Bold)
                        T("同一 Wi‑Fi 下，在手机端 SStudioTV 打开「连电视」自动发现本机后输入下方配对码（或粘贴地址）。无需账号，不经过云端。", 10.sp, Palette.T2, lines = 3, lineHeight = 15.sp)
                        Row(
                            Modifier.padding(top = 4.dp).glassSurface(10.dp, GlassTone.RAIL).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            T("配对码", 10.sp, Palette.T3)
                            Text(code.ifBlank { "------" }, color = Palette.Star, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
                        }
                        T("设备：$name", 10.sp, Palette.T2)
                        if (startErr != null && !running) {
                            T("状态：$startErr", 10.sp, Palette.Bad, lines = 2)
                        } else {
                            T("地址：${addr ?: if (running) "未联网（请确认电视已连 Wi‑Fi）" else "正在启动局域网服务…"}", 10.sp, Palette.T3)
                        }
                        if (last != null) T("最近：$last", 9.5.sp, Palette.Douban)
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (startErr != null && !running) {
                                Chip("重试启动", false, onRetry, size = 10.5.sp, height = 28.dp, idleBg = Palette.Ghost)
                            }
                            Chip("换配对码", false, onRotateCode, size = 10.5.sp, height = 28.dp, idleBg = Palette.Ghost)
                            Chip("重置授权", false, onReset, size = 10.5.sp, height = 28.dp, idleBg = Palette.Ghost)
                            Chip("关闭", true, onClose, Modifier.focusRequester(closeReq), size = 10.5.sp, height = 28.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CrashLogOverlay(text: String, onClear: () -> Unit, onClose: () -> Unit) {
    val closeReq = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    BackHandler { onClose() }
    LaunchedEffect(Unit) { delay(50); runCatching { closeReq.requestFocus() } }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.82f))
            .padding(horizontal = Dimens.SafeH, vertical = Dimens.SafeV)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionDown -> { scope.launch { scroll.animateScrollTo((scroll.value + 160).coerceAtMost(scroll.maxValue)) }; true }
                    Key.DirectionUp -> { scope.launch { scroll.animateScrollTo((scroll.value - 160).coerceAtLeast(0)) }; true }
                    else -> false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.fillMaxSize().glassSurface(16.dp, GlassTone.PANEL).padding(20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    T("上次闪退日志（本机脱敏）", 15.sp, weight = FontWeight.Bold)
                    T("↑ ↓ 翻页 · 拍给开发者或清除", 9.5.sp, Palette.T3, modifier = Modifier.padding(top = 2.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("清除记录", false, onClear, size = 10.5.sp, height = 26.dp, idleBg = Palette.Ghost)
                    Chip("关闭", true, onClose, Modifier.focusRequester(closeReq), size = 10.5.sp, height = 26.dp)
                }
            }
            Box(
                Modifier.padding(top = 12.dp).weight(1f).fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                    .verticalScroll(scroll).padding(12.dp),
            ) {
                Text(text, color = Palette.T2, fontSize = 9.5.sp, lineHeight = 14.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun SiteRow(s: SiteCfg, modifier: Modifier) {
    val nav = LocalNav.current
    val usable = s.kind.supported && s.searchable
    val pref = Prefs.pref(s.key)
    val rank = Prefs.rank(s.key)
    Row(
        dev.personal.tv.source.SourceSearch.siteLabel(s.name),
        when {
            !s.kind.supported -> "${s.kind.label} · 暂不支持"
            !s.searchable -> "仅支持浏览，播放选源时不搜索"
            s.notVideo != null && Prefs.rank(s.key) == null -> "${s.notVideo} · 默认不参与搜片，设成优先后启用"
            s.kind == SiteKind.JAR -> "插件源"
            else -> s.kind.label
        },
        modifier,
        dim = !usable,
        onClick = {
            if (!usable) { nav.toast("这个站点用不上，不用设置"); return@Row }
            val p = Prefs.cycle(s.key)
            // 不用 / 恢复会改变要搜的站点，已经搜过的线路作废
            if (p == Prefs.SitePref.BLOCK || p == Prefs.SitePref.DEFAULT) Lines.clear()
        },
        onMenu = { if (rank != null && rank > 0) Prefs.moveUp(s.key) },
    ) { fg ->
        if (usable) {
            val onLight = fg == Palette.Bg
            when (pref) {
                Prefs.SitePref.PREFER -> StatusBadge("优先 ${rank!! + 1}", BadgeTone.POSITIVE, onLight = onLight, fontSize = 9.5.sp, horizontalPadding = 7.dp, verticalPadding = 2.dp)
                Prefs.SitePref.BLOCK -> StatusBadge("不用", BadgeTone.DANGER, onLight = onLight, fontSize = 9.5.sp, horizontalPadding = 7.dp, verticalPadding = 2.dp)
                Prefs.SitePref.DEFAULT -> T("默认", 9.5.sp, fg.copy(alpha = 0.55f), FontWeight.Medium, Modifier.padding(horizontal = 4.dp))
            }
        }
    }
}

@Composable
private fun Section(text: String) {
    T(text, 10.sp, Palette.T3, FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp, top = 14.dp, bottom = 4.dp))
}

/**
 * 无极调节的一行：← → 每次 5%，按住连续调；OK 恢复默认。右边一根条显示在范围里的位置。
 * 调的时候整个界面跟着变，所见即所得。
 */
@Composable
private fun ScaleRow(
    title: String, sub: String, v: Float, range: ClosedFloatingPointRange<Float>, def: Float, modifier: Modifier, set: (Float) -> Unit,
) {
    val keys = Modifier.onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (e.key) {
            Key.DirectionLeft -> if (v <= range.start + 0.001f) false else { set(v - 0.05f); true }
            Key.DirectionRight -> if (v >= range.endInclusive - 0.001f) false else { set(v + 0.05f); true }
            else -> false
        }
    }
    Row("$title · ${Prefs.pct(v)}", if (v == def) "$sub · ← → 调整" else "← → 调整 · OK 恢复 ${Prefs.pct(def)}", modifier.then(keys), onClick = { set(def) }) { fg ->
        val f = ((v - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
        androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
            T("‹", 14.sp, fg.copy(alpha = 0.7f))
            Box(Modifier.padding(horizontal = 6.dp).width(64.dp).height(4.dp).background(fg.copy(alpha = 0.25f), RoundedCornerShape(2.dp))) {
                Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(fg, RoundedCornerShape(2.dp)))
            }
            T("›", 14.sp, fg.copy(alpha = 0.7f))
        }
    }
}

@Composable
private fun Row(
    title: String, sub: String, modifier: Modifier, dim: Boolean = false,
    onClick: () -> Unit, onMenu: (() -> Unit)? = null, trailing: @Composable (Color) -> Unit,
) {
    Focusable(onClick, modifier.fillMaxWidth().padding(vertical = 1.dp), corner = 10.dp, scale = 1.02f, ring = false, onMenu = onMenu) { f ->
        val fg = if (f) Palette.Bg else Palette.T1
        androidx.compose.foundation.layout.Row(
            Modifier.fillMaxWidth().heightIn(min = 46.dp).then(if (f) Modifier.focusBubbleSurface(10.dp) else Modifier).padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                T(title, 12.5.sp, if (dim && !f) Palette.T3 else fg, FontWeight.SemiBold)
                T(sub, 9.sp, if (f) Palette.Bg.copy(alpha = 0.6f) else Palette.T3, lines = 2)
            }
            Box(contentAlignment = Alignment.CenterEnd) { trailing(fg) }
        }
    }
}
