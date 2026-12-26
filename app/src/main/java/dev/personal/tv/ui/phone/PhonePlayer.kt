package dev.personal.tv.ui.phone

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import dev.personal.tv.data.Catalog
import dev.personal.tv.data.Prefs
import dev.personal.tv.data.Store
import dev.personal.tv.media.AspectMode
import dev.personal.tv.media.DecodeMode
import dev.personal.tv.media.OnlineSubtitle
import dev.personal.tv.media.PlaybackSpeeds
import dev.personal.tv.media.SkipLogic
import dev.personal.tv.media.SubtitleOffset
import dev.personal.tv.media.SubtitleSearch
import dev.personal.tv.media.SubtitleStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.personal.tv.source.Eps
import dev.personal.tv.source.Lines
import dev.personal.tv.source.PlayLine
import dev.personal.tv.source.Sources
import dev.personal.tv.ui.LocalNav
import dev.personal.tv.ui.Route
import dev.personal.tv.ui.components.Backdrop
import dev.personal.tv.ui.components.GlassTone
import dev.personal.tv.ui.components.OnAppHidden
import dev.personal.tv.ui.components.fmtTime
import dev.personal.tv.ui.components.glassDrawer
import dev.personal.tv.ui.components.glassSurface
import dev.personal.tv.ui.screens.PlaySession
import dev.personal.tv.ui.screens.PlayerPrefs
import dev.personal.tv.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlin.math.abs

private enum class Panel { EPISODES, LINES, SUBTITLES, SPEED }

/**
 * 播放页（手机）：横屏全屏。线路、解析、换线和电视共用 [PlaySession]。
 * 手势：单击显示 / 收起控制栏；双击左边退 10 秒、右边进 10 秒、中间暂停；
 * 左右滑拖进度；左半边上下滑调亮度，右半边调音量。右上角锁住以后只认单击（显示解锁按钮）。
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhonePlayer(r: Route.Player) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val t = Catalog.get(r.id) ?: run {
        Box(Modifier.fillMaxSize().background(PC.Bg), contentAlignment = Alignment.Center) {
            Empty("找不到这部片", "片库中暂无这条记录，可能已被清理或片源已切换。", button = "返回", onButton = nav::back)
        }
        return
    }
    val scope = rememberCoroutineScope()
    val ps = remember { PlaySession(ctx, t, r.ep, r.epName, scope, selected = r.selected, resumeAtMs = r.resumeAtMs) }
    DisposableEffect(Unit) { onDispose { ps.release() } }
    val activity = currentActivity()
    FullScreenLandscape(activity)

    var controls by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf(if (r.openLines) Panel.LINES else null) }
    var locked by remember { mutableStateOf(false) }
    var poke by remember { mutableLongStateOf(0L) }
    /** 手势正在调的东西：拖进度、亮度、音量（显示在屏幕中间） */
    var gesture by remember { mutableStateOf<String?>(null) }
    /** 是否为双击触发的短暂提示（自动消失） */
    var gestureAutoHide by remember { mutableStateOf(false) }
    /** 拖进度条时先不跳，松手再跳 */
    var dragPos by remember { mutableStateOf<Float?>(null) }
    /** 长按画面临时 2× 倍速状态 */
    var boosting by remember { mutableStateOf(false) }

    OnAppHidden(onHide = { ps.onHidden() }, onShow = { ps.onShown(); controls = true })
    LaunchedEffect(ps.notice) { ps.notice?.let { nav.toast(it); ps.notice = null } }
    LaunchedEffect(gesture, gestureAutoHide) {
        if (gesture != null && gestureAutoHide) {
            delay(900)
            gesture = null
            gestureAutoHide = false
        }
    }
    LaunchedEffect(controls, poke, panel, ps.playing, dragPos) {
        if (controls && panel == null && ps.playing && dragPos == null) { delay(4500); controls = false }
    }
    BackHandler(enabled = panel != null) { panel = null }
    BackHandler(enabled = panel == null && locked) { controls = true; poke = System.nanoTime() }

    val pos = ((dragPos?.toLong() ?: ps.posMs) / 1000).toInt()
    val dur = (ps.durMs / 1000).toInt()
    fun touch() { ps.touch(); poke = System.nanoTime() }

    val aspect = ps.aspectMode
    val subSizePct = Prefs.subSizePct
    val subStyle = Prefs.subStyle
    val subBottomPct = Prefs.subBottomPct
    val subEmbedded = Prefs.subEmbeddedStyle
    val curPlayer = ps.player
    val curCues = ps.cues

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AndroidView(
                factory = {
                    PlayerView(it).apply {
                        useController = false
                        resizeMode = aspect.resizeMode()
                        layoutParams = ViewGroup.LayoutParams(-1, -1)
                        player = curPlayer
                        setKeepContentOnPlayerReset(false)
                        SubtitleStyle.hideEmbeddedSubtitle(this)
                    }
                },
                update = {
                    it.keepScreenOn = ps.awake
                    if (it.player !== curPlayer) it.player = curPlayer
                    if (it.resizeMode != aspect.resizeMode()) it.resizeMode = aspect.resizeMode()
                    SubtitleStyle.hideEmbeddedSubtitle(it)
                },
                onRelease = { it.player = null },
                modifier = aspect.containerModifier(),
            )
            AndroidView(
                factory = {
                    SubtitleView(it).apply {
                        layoutParams = ViewGroup.LayoutParams(-1, -1)
                        SubtitleStyle.apply(this, subSizePct, subStyle, subBottomPct, subEmbedded)
                        setCues(curCues)
                    }
                },
                update = { sv ->
                    SubtitleStyle.apply(sv, subSizePct, subStyle, subBottomPct, subEmbedded)
                    sv.setCues(curCues)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (ps.status != null && ps.posMs == 0L || ps.fail != null) {
            Backdrop(t, Modifier.fillMaxSize().graphicsLayer { alpha = 0.3f }, silhouette = false, alignment = Alignment.Center)
        }

        // ---------------- 手势层（含长按临时 2× 倍速） ----------------
        GestureLayer(
            ps, locked, activity,
            onTap = { touch(); controls = !controls; if (panel != null) panel = null },
            onGesture = { txt, autoHide -> gesture = txt; gestureAutoHide = autoHide; touch() },
            onBoost = { boosting = it; touch() },
        )
        if (boosting) {
            Tx(
                "▶▶ 2× 倍速播放中", 13.sp, Color.White, FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.displayCutout)
                    .padding(top = 14.dp).glassSurface(12.dp, GlassTone.PANEL).padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }

        // ---------------- 中间的提示 ----------------
        ps.status?.let { st ->
            if (ps.fail == null) Column(
                Modifier.align(Alignment.Center).glassSurface(16.dp, GlassTone.PANEL).padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Tx(st, 15.sp, Palette.T1, FontWeight.SemiBold)
                ps.detail()?.let { Tx(it, 12.5.sp, Palette.T2, modifier = Modifier.padding(top = 6.dp)) }
                if (ps.set.lines.isNotEmpty() || !ps.discovered) Tx("点「线路」可以手动选", 11.5.sp, Palette.T3, modifier = Modifier.padding(top = 4.dp))
            }
        }
        // 画面出来以后右上角小字：暂停时缓冲进度和时间，卡住时速度
        ps.cornerText()?.let {
            Tx(it, 12.sp, Palette.T1, modifier = Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.displayCutout).padding(top = 12.dp, end = 16.dp)
                .glassSurface(10.dp, GlassTone.PANEL).padding(horizontal = 12.dp, vertical = 6.dp))
        }
        ps.fail?.let {
            Dialog(Modifier.align(Alignment.Center), "播放不了", it) {
                BigButton(height = 38.dp, primary = true, onClick = { ps.retry() }) { fg -> Tx("重试", 14.sp, fg, FontWeight.SemiBold) }
                if (ps.loginRequired) {
                    BigButton(height = 38.dp, onClick = { nav.openPansFromPlayer(ps.ep, ps.epName, ps.loginTarget(), ps.here()) }) { fg -> Tx("登录网盘", 14.sp, fg, FontWeight.SemiBold) }
                }
                BigButton(height = 38.dp, onClick = { panel = Panel.LINES }) { fg -> Tx("换线路", 14.sp, fg, FontWeight.SemiBold) }
                if (ps.currentPlayUrl != null) {
                    BigButton(height = 38.dp, onClick = {
                        if (!ps.openExternal(ctx)) nav.toast("未检测到可用的外部播放器")
                    }) { fg -> Tx("外部播", 14.sp, fg, FontWeight.SemiBold) }
                }
                BigButton(height = 38.dp, onClick = { nav.back() }) { fg -> Tx("退出", 14.sp, fg, FontWeight.SemiBold) }
            }
        }
        if (ps.askContinue && ps.fail == null) {
            Dialog(Modifier.align(Alignment.Center), "还在看吗？", "已经连着自动放了好几集，先停在这里。") {
                BigButton(height = 38.dp, primary = true, onClick = { ps.keepWatching() }) { fg -> Tx("放下一集", 14.sp, fg, FontWeight.SemiBold) }
                BigButton(height = 38.dp, onClick = { nav.back() }) { fg -> Tx("退出", 14.sp, fg, FontWeight.SemiBold) }
            }
        }
        if (ps.endedFinal && ps.fail == null && !ps.askContinue) {
            val head = when {
                !t.isEpisodic -> "本片已播完"
                t.airing -> "已播完最新一集"
                else -> "已播完最后一集"
            }
            val body = when {
                !t.isEpisodic -> "没有下一集了，是否移出「继续观看」？"
                t.airing -> "已追到最新更新，可移出或保留等待更新。"
                else -> "没有下一集了，是否移出「继续观看」？"
            }
            Dialog(Modifier.align(Alignment.Center), head, body) {
                BigButton(
                    height = 38.dp,
                    primary = true,
                    onClick = {
                        ps.removeContinueAndSuppressSave()
                        nav.toast("已移出继续观看")
                        nav.back()
                    },
                ) { fg -> Tx("移出并返回", 13.5.sp, fg, FontWeight.SemiBold) }
                BigButton(height = 38.dp, onClick = { ps.replayCurrent() }) { fg ->
                    Tx(if (t.isEpisodic) "重播本集" else "重播本片", 13.5.sp, fg, FontWeight.SemiBold)
                }
                BigButton(height = 38.dp, onClick = { nav.back() }) { fg -> Tx("保留", 13.5.sp, fg, FontWeight.SemiBold) }
            }
        }
        gesture?.let {
            Tx(it, 17.sp, Color.White, FontWeight.Bold, modifier = Modifier.align(Alignment.Center).glassSurface(12.dp, GlassTone.PANEL).padding(horizontal = 18.dp, vertical = 10.dp))
        }

        // ---------------- 控制栏 ----------------
        AnimatedVisibility(controls && panel == null, enter = fadeIn(tween(160)), exit = fadeOut(tween(260))) {
            if (locked) {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
                    RoundIcon(Modifier.align(Alignment.CenterStart).padding(start = 20.dp), lit = true, onClick = { locked = false; touch() }) {
                        Icon(Icons.Filled.Lock, "解锁", Modifier.size(20.dp), tint = PC.Bg)
                    }
                }
            } else Box(
                Modifier.fillMaxSize().drawBehind {
                    drawRect(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.6f), 0.25f to Color.Transparent, 0.6f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f)))
                }.windowInsetsPadding(WindowInsets.displayCutout),
            ) {
                // 顶栏（投屏复用顶层 scope，避免控制栏 4.5s 自动收起时把进行中的投屏请求取消）
                Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).clip(CircleShape).clickable { nav.back() }, contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White)
                    }
                    Column(Modifier.weight(1f).padding(start = 4.dp)) {
                        Tx(t.name + if (t.isEpisodic) "  " + ps.epText() else "", 16.sp, Color.White, FontWeight.Bold)
                        Tx(ps.line?.let { "${it.siteName} · ${it.flag}" } ?: "还没有线路", 11.5.sp, Palette.T2)
                        val statsText = ps.mediaStats?.summary(ps.rate).orEmpty()
                        if (statsText.isNotEmpty()) Tx(statsText, 10.sp, Palette.T3)
                    }
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.14f))
                            .clickable {
                                touch()
                                ps.save()
                                castTitleToTv(scope, nav, t, ps.epNumber, ps.epName, ps.here()) {
                                    ps.setPlayWhenReady(false)
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Tx("投电视", 12.5.sp, Color.White, FontWeight.SemiBold)
                    }
                }
                RoundIcon(Modifier.align(Alignment.CenterStart).padding(start = 20.dp), onClick = { locked = true; panel = null; touch() }) {
                    Icon(Icons.Filled.Lock, "锁定", Modifier.size(20.dp), tint = Color.White)
                }
                // 中间：播放 / 暂停
                if (ps.status == null && ps.fail == null) {
                    Box(
                        Modifier.align(Alignment.Center).size(64.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.4f))
                            .clickable { ps.togglePlay(); touch() },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (ps.playing) PauseBars(26.dp) else Icon(Icons.Filled.PlayArrow, "播放", Modifier.size(38.dp), tint = Color.White)
                    }
                }
                // 底栏：进度 + 按钮
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 6.dp)) {
                    val sliderColors = SliderDefaults.colors(
                        thumbColor = Color.White, activeTrackColor = Color.White,
                        inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                        disabledThumbColor = Color.White.copy(alpha = 0.3f), disabledInactiveTrackColor = Color.White.copy(alpha = 0.15f),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Tx(fmtTime(pos), 12.sp, Color.White, modifier = Modifier.width(56.dp))
                        Slider(
                            value = if (dur > 0) pos.toFloat() / dur else 0f,
                            onValueChange = { v -> if (dur > 0) { dragPos = v * ps.durMs; touch() } },
                            onValueChangeFinished = {
                                dragPos?.let { d -> ps.seekTo(d.toLong()) }
                                dragPos = null
                            },
                            enabled = dur > 0,
                            modifier = Modifier.weight(1f).height(32.dp),
                            colors = sliderColors,
                            thumb = { Box(Modifier.size(14.dp).background(if (dur > 0) Color.White else Color.White.copy(alpha = 0.3f), CircleShape)) },
                            track = { st ->
                                SliderDefaults.Track(
                                    st, Modifier.height(3.dp), colors = sliderColors, enabled = dur > 0,
                                    drawStopIndicator = null, thumbTrackGapSize = 0.dp,
                                )
                            },
                        )
                        Tx(if (dur > 0) fmtTime(dur) else "--:--", 12.sp, Color.White, modifier = Modifier.padding(start = 10.dp))
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(44.dp).clip(CircleShape).clickable { ps.togglePlay(); touch() }, contentAlignment = Alignment.Center) {
                            if (ps.playing) PauseBars(18.dp) else Icon(Icons.Filled.PlayArrow, "播放", Modifier.size(28.dp), tint = Color.White)
                        }
                        if (t.isEpisodic && ps.nextName != null) CtlText("下一集") { ps.playNext(); touch() }
                        Spacer(Modifier.weight(1f))
                        CtlText("字幕") { panel = Panel.SUBTITLES }
                        CtlText(if (ps.speed == 1f) "设置" else "${fmtSpeed(ps.speed)}x") { panel = Panel.SPEED }
                        if (t.isEpisodic && ps.episodeCount > 1) CtlText("选集") { panel = Panel.EPISODES }
                        CtlText(if (ps.discovered) "线路 ${ps.set.lines.size}" else "线路") { ps.discover(); panel = Panel.LINES }
                    }
                }
            }
        }

        // ---------------- 右侧面板 ----------------
        AnimatedVisibility(
            panel != null, Modifier.align(Alignment.CenterEnd),
            enter = slideInHorizontally(tween(220)) { it } + fadeIn(tween(180)),
            exit = slideOutHorizontally(tween(200)) { it } + fadeOut(tween(180)),
        ) {
            Column(
                Modifier.width(340.dp).fillMaxHeight().glassDrawer()
                    .windowInsetsPadding(WindowInsets.displayCutout).padding(top = 18.dp),
            ) {
                when (panel) {
                    Panel.EPISODES -> EpisodePanel(ps) { i, name -> ps.playEpisode(i, name); panel = null }
                    Panel.LINES -> {
                        val at = (ps.here() / 1000).toInt()
                        LinePanel(ps, at) { l ->
                            panel = null
                            ps.switchLine(l)
                            nav.toast("切换到 ${l.siteName} · ${l.flag}" + if (at > 0) "，从 ${fmtTime(at)} 继续" else "")
                        }
                    }
                    Panel.SUBTITLES -> SubtitlePanel(ps)
                    Panel.SPEED -> SpeedPanel(ps)
                    null -> {}
                }
            }
        }
    }
}

/** 进来横屏全屏，走的时候恢复竖屏、状态栏和亮度 */
@Composable
internal fun FullScreenLandscape(activity: Activity?) {
    DisposableEffect(activity) {
        val a = activity ?: return@DisposableEffect onDispose { }
        a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val ctl = WindowCompat.getInsetsController(a.window, a.window.decorView)
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            ctl.show(WindowInsetsCompat.Type.systemBars())
            a.window.attributes = a.window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            a.requestedOrientation = UiMode.browseOrientation(a)
        }
    }
}

/** 单击、双击、长按 2× 倍速、左右拖进度、上下调亮度音量 */
@Composable
private fun GestureLayer(
    ps: PlaySession,
    locked: Boolean,
    activity: Activity?,
    onTap: () -> Unit,
    onGesture: (String?, Boolean) -> Unit,
    onBoost: (Boolean) -> Unit,
) {
    val ctx = LocalContext.current
    val audio = remember { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    var boosted by remember { mutableStateOf(false) }
    var savedSpeed by remember { mutableFloatStateOf(1f) }
    Box(
        Modifier.fillMaxSize()
            .pointerInput(locked) {
                detectTapGestures(
                    onTap = { onTap() },
                    onPress = {
                        try {
                            tryAwaitRelease()
                        } finally {
                            if (boosted) {
                                boosted = false
                                ps.setRate(savedSpeed)
                                onBoost(false)
                            }
                        }
                    },
                    onLongPress = if (locked) null else { _ ->
                        if (ps.phase == PlaySession.Phase.PLAY && ps.playing) {
                            savedSpeed = ps.speed
                            boosted = true
                            ps.setRate(2f)
                            onBoost(true)
                        }
                    },
                    onDoubleTap = if (locked) null else { o ->
                        val w = size.width
                        val canSeek = ps.phase == PlaySession.Phase.PLAY && ps.durMs > 0
                        when {
                            o.x < w / 3f && canSeek -> { ps.seekBy(-10); onGesture("后退 10 秒", true) }
                            o.x > w * 2 / 3f && canSeek -> { ps.seekBy(10); onGesture("前进 10 秒", true) }
                            o.x in (w / 3f)..(w * 2 / 3f) -> ps.togglePlay()
                        }
                    },
                )
            }
            .pointerInput(locked) {
                if (locked) return@pointerInput
                var mode = 0 // 0 还没定、1 进度、2 亮度、3 音量
                var startX = 0f
                var dx = 0f
                var dy = 0f
                var startMs = 0L
                var target = 0L
                var bright = 0.5f
                var vol = 0f
                val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                detectDragGestures(
                    onDragStart = { o ->
                        mode = 0; dx = 0f; dy = 0f; startX = o.x
                        startMs = ps.player.currentPosition.coerceAtLeast(0)
                        target = startMs
                        bright = activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0 }
                            ?: runCatching { android.provider.Settings.System.getInt(ctx.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f)
                        vol = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                    },
                    onDragEnd = {
                        if (mode == 1 && ps.phase == PlaySession.Phase.PLAY && ps.durMs > 0) ps.seekTo(target)
                        onGesture(null, false)
                    },
                    onDragCancel = { onGesture(null, false) },
                ) { change, d ->
                    change.consume()
                    dx += d.x; dy += d.y
                    if (mode == 0) {
                        if (abs(dx) < 24f && abs(dy) < 24f) return@detectDragGestures
                        mode = if (abs(dx) > abs(dy)) 1 else if (startX < size.width / 2f) 2 else 3
                    }
                    when (mode) {
                        1 -> {
                            val dur = ps.durMs
                            if (ps.phase != PlaySession.Phase.PLAY || dur <= 0) return@detectDragGestures
                            // 整屏宽 = 3 分钟（短片按片长算）
                            val span = minOf(dur, 180_000L)
                            target = (startMs + (dx / size.width * span).toLong()).coerceIn(0, dur)
                            val diff = (target - startMs) / 1000
                            onGesture("${if (diff >= 0) "+" else "-"}${fmtTime(abs(diff).toInt())}   ${fmtTime((target / 1000).toInt())} / ${fmtTime((dur / 1000).toInt())}", false)
                        }
                        2 -> {
                            val b = (bright - dy / size.height).coerceIn(0.02f, 1f)
                            activity?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = b } }
                            onGesture("亮度 ${(b * 100).toInt()}%", false)
                        }
                        3 -> {
                            val v = (vol - dy / size.height * maxVol * 1.2f).coerceIn(0f, maxVol.toFloat())
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, v.toInt(), 0)
                            onGesture("音量 ${(v / maxVol * 100).toInt()}%", false)
                        }
                    }
                }
            },
    )
}

@Composable
private fun Dialog(modifier: Modifier, title: String, text: String, buttons: @Composable () -> Unit) {
    Column(modifier.width(380.dp).glassSurface(16.dp, GlassTone.PANEL).padding(20.dp)) {
        Tx(title, 17.sp, if (title == "播放不了") Palette.Bad else Palette.T1, FontWeight.Bold)
        Tx(text, 13.sp, Palette.T2, lines = 4, lineHeight = 19.sp, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
    }
}

@Composable
private fun RoundIcon(modifier: Modifier, lit: Boolean = false, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier.size(44.dp).clip(CircleShape).background(if (lit) Color.White else Color.Black.copy(alpha = 0.4f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun CtlText(text: String, onClick: () -> Unit) =
    Tx(text, 14.sp, Color.White, FontWeight.SemiBold, Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 14.dp))

@Composable
private fun PauseBars(h: Dp) {
    Row(horizontalArrangement = Arrangement.spacedBy(h * 0.28f)) {
        repeat(2) { Box(Modifier.size(h * 0.28f, h).background(Color.White, RoundedCornerShape(2.dp))) }
    }
}

private fun fmtSpeed(s: Float) = if (s % 1f == 0f) "${s.toInt()}" else "$s".trimEnd('0')

@Composable
private fun PanelTitle(title: String, sub: String) {
    Tx(title, 17.sp, weight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp))
    Tx(sub, 11.5.sp, Palette.T3, lines = 2, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 10.dp))
}

/** 选集：当前线路里的分集 */
@Composable
private fun EpisodePanel(ps: PlaySession, pick: (Int, String) -> Unit) {
    val l = ps.line
    if (l == null) { PanelTitle("选集", "还没有线路"); return }
    val numeric = ps.numericLine != false
    PanelTitle("选集", "${l.episodes.size} ${if (numeric) "集" else "个"} · ${l.siteName}")
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = (ps.ep - 1 - if (numeric) 10 else 4).coerceAtLeast(0))
    LazyVerticalGrid(
        GridCells.Fixed(if (numeric) 5 else 2), state = grid,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(l.episodes) { i, e ->
            val cur = i + 1 == ps.ep
            Box(
                Modifier.fillMaxWidth().height(42.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (cur) Palette.T1 else Color.White.copy(alpha = 0.08f))
                    .clickable { pick(i + 1, e.name) }.padding(horizontal = 8.dp),
                contentAlignment = if (numeric) Alignment.Center else Alignment.CenterStart,
            ) {
                Tx(
                    if (numeric) (Eps.number(e.name, ps.t.name)?.toString() ?: Eps.label(e.name, ps.t.name)) else Eps.fullLabel(e.name, ps.t.name),
                    13.sp, if (cur) PC.Bg else Palette.T1, FontWeight.Medium, lines = 2, lineHeight = 15.sp,
                )
            }
        }
    }
}

/** 线路：按自动选的顺序排，红点是试过不行的 */
@Composable
private fun LinePanel(ps: PlaySession, pos: Int, pick: (PlayLine) -> Unit) {
    LaunchedEffect(Unit) { ps.discover() }
    val set = ps.set
    val cur = ps.line
    val lines = Lines.ordered(set, cur?.key, emptyList())
    PanelTitle("线路", (if (lines.isEmpty() && !set.done) "正在找线路…" else "找到 ${lines.size} 条") + (if (!set.done) " · 还在搜 ${set.searched}/${set.total}" else " · ${set.total} 个站点") + " · 片源「${Sources.name}」")
    Row(
        Modifier.fillMaxWidth().clickable { Prefs.autoLine = !Prefs.autoLine }.padding(horizontal = 20.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Tx("自动换线路", 14.sp)
            Tx("解析不出、出错或卡住 20 秒换下一条", 11.sp, Palette.T3)
        }
        PhoneSwitch(Prefs.autoLine) { Prefs.autoLine = it }
    }
    LazyColumn(Modifier.fillMaxWidth().padding(top = 6.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        items(lines, key = { it.key }) { l ->
            val isCur = l.key == cur?.key
            val bad = set.failed[l.key]
            Row(
                Modifier.fillMaxWidth().clickable { pick(l) }.background(if (isCur) Color.White.copy(alpha = 0.08f) else Color.Transparent)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(7.dp).background(when { bad != null -> Palette.Bad; l.direct -> Palette.Douban; else -> Palette.Star }, CircleShape))
                Column(Modifier.weight(1f).padding(start = 10.dp).graphicsLayer { alpha = if (bad != null && !isCur) 0.55f else 1f }) {
                    Tx("${l.siteName} · ${l.flag}", 14.sp, if (isCur) Palette.Douban else Palette.T1, if (isCur) FontWeight.SemiBold else FontWeight.Normal)
                    Tx(
                        bad ?: ("${l.episodes.size} ${if (Eps.numeric(l.episodes, ps.t.name, ps.t.isVariety)) "集" else "个"} · ${if (l.direct) "直链" else "需解析"}" + if (l.remarks.isNotBlank()) " · ${l.remarks.take(14)}" else ""),
                        11.5.sp, Palette.T3,
                    )
                }
                if (isCur) Tx("当前", 11.sp, Palette.Douban)
                else if (Prefs.rank(l.siteKey) != null) Tx("优先", 11.sp, Palette.Star)
            }
        }
    }
}

/** 字幕面板：轨道切换 + 在线搜字幕 + 选本机字幕 + 连续样式定位 + 时间轴偏移 */
@Composable
private fun SubtitlePanel(ps: PlaySession) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var onlineSubs by remember { mutableStateOf<List<OnlineSubtitle>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var loadingId by remember { mutableStateOf<String?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val (displayName, bytes) = withContext(Dispatchers.IO) {
                    val name = queryDocumentName(ctx, uri) ?: "local.srt"
                    val data = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("无法读取该文件")
                    name to data
                }
                SubtitleSearch.saveLocalBytes(ctx, displayName, bytes)
            }.fold(
                { tr ->
                    val ok = ps.addExternalSubtitle(tr)
                    nav.toast(if (ok) "已加载本地字幕：${tr.name}" else "当前视频尚未就绪")
                },
                { e -> nav.toast("加载失败：${e.message?.take(56)}") },
            )
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        PanelTitle("字幕", if (ps.subtitleTracks.isEmpty()) "当前片源未检测到字幕轨" else "${ps.subtitleTracks.size} 条字幕轨")
        if (ps.subtitleTracks.isNotEmpty()) {
            val offSelected = ps.subtitleDisabled || ps.subtitleTracks.none { it.selected }
            PhoneTrackRow("关闭字幕", "隐藏所有字幕", offSelected) { ps.selectSubtitle(null) }
            ps.subtitleTracks.forEach { tr ->
                val isOn = !ps.subtitleDisabled && tr.selected
                PhoneTrackRow(tr.label, tr.detail, isOn) { ps.selectSubtitle(tr) }
            }
        }
        Tx("外挂字幕", 13.sp, Palette.T3, FontWeight.SemiBold, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PhoneActionChip(if (searching) "搜索中…" else "在线搜字幕", Modifier.weight(1f)) {
                if (searching) return@PhoneActionChip
                searching = true
                scope.launch {
                    onlineSubs = runCatching {
                        SubtitleSearch.search(ps.t.name, ps.epNumber, ps.t.isEpisodic, ps.durMs)
                    }.getOrDefault(emptyList())
                    searching = false
                }
            }
            PhoneActionChip("选本机文件", Modifier.weight(1f)) {
                filePicker.launch(arrayOf("*/*"))
            }
        }
        onlineSubs?.let { hits ->
            if (hits.isEmpty() && !searching) {
                Tx("未搜到匹配的在线字幕", 11.5.sp, Palette.T3, modifier = Modifier.padding(start = 20.dp, top = 6.dp))
            } else {
                hits.take(8).forEach { item ->
                    val busy = loadingId == item.id
                    PhoneTrackRow(
                        item.name.take(36),
                        if (busy) "正在下载转码…" else item.detail(ps.durMs),
                        false,
                    ) {
                        if (loadingId != null) return@PhoneTrackRow
                        loadingId = item.id
                        scope.launch {
                            runCatching { SubtitleSearch.downloadToLocal(ctx, item) }.fold(
                                { tr ->
                                    val ok = ps.addExternalSubtitle(tr)
                                    nav.toast(if (ok) "已加载字幕：${tr.name}" else "当前视频尚未就绪")
                                },
                                { e -> nav.toast("加载失败：${e.message?.take(48)}") },
                            )
                            loadingId = null
                        }
                    }
                }
            }
        }
        Tx("位置（${SubtitleStyle.formatBottom(Prefs.subBottomPct)}）", 13.sp, Palette.T3, FontWeight.SemiBold, modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 6.dp))
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PhoneActionChip("下移 −1%", Modifier.weight(1f)) { Prefs.subBottomPct = SubtitleStyle.clampBottomPct(Prefs.subBottomPct - SubtitleStyle.BOTTOM_STEP) }
            PhoneActionChip("贴黑边", Modifier.weight(1f)) { Prefs.subBottomPct = SubtitleStyle.DEFAULT_BOTTOM_PCT }
            PhoneActionChip("上移 +1%", Modifier.weight(1f)) { Prefs.subBottomPct = SubtitleStyle.clampBottomPct(Prefs.subBottomPct + SubtitleStyle.BOTTOM_STEP) }
        }
        Tx("字号（${SubtitleStyle.formatSize(Prefs.subSizePct)}）", 13.sp, Palette.T3, FontWeight.SemiBold, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PhoneActionChip("缩小", Modifier.weight(1f)) { Prefs.subSizePct = SubtitleStyle.clampSizePct(Prefs.subSizePct - SubtitleStyle.SIZE_STEP) }
            PhoneActionChip("标准", Modifier.weight(1f)) { Prefs.subSizePct = SubtitleStyle.DEFAULT_SIZE_PCT }
            PhoneActionChip("放大", Modifier.weight(1f)) { Prefs.subSizePct = SubtitleStyle.clampSizePct(Prefs.subSizePct + SubtitleStyle.SIZE_STEP) }
        }
        Tx("外观", 13.sp, Palette.T3, FontWeight.SemiBold, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
        PhoneChoiceRow(SubtitleStyle.STYLES, Prefs.subStyle) { Prefs.subStyle = it }
        SoundRow("保留字幕原样式（ASS）", "保留双语颜色与特效排版", Prefs.subEmbeddedStyle) { Prefs.subEmbeddedStyle = it }
        Tx("时间轴同步（本剧记住 · ${SubtitleOffset.format(ps.subtitleOffsetMs)}）", 13.sp, Palette.T3, FontWeight.SemiBold, modifier = Modifier.padding(start = 20.dp, top = 10.dp, bottom = 6.dp))
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PhoneActionChip("-0.5s", Modifier.weight(1f)) { ps.shiftSubtitleOffset(-SubtitleOffset.STEP_MS) }
            PhoneActionChip("归零", Modifier.weight(1f)) { ps.setSubtitleOffset(0L); nav.toast("字幕偏移已归零") }
            PhoneActionChip("+0.5s", Modifier.weight(1f)) { ps.shiftSubtitleOffset(SubtitleOffset.STEP_MS) }
        }
    }
}

private fun queryDocumentName(ctx: android.content.Context, uri: android.net.Uri): String? {
    runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/')
}

/** 播放设置面板：倍速（按剧记忆）/ 单剧画面比例 / 软硬解 / 音轨 / 声音与直通 / 片头片尾微调 / 外部播放器 */
@Composable
private fun SpeedPanel(ps: PlaySession) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val skip = Store.skipOf(ps.t.id)
    val curSec = (ps.here() / 1000L).toInt()
    val durSec = (ps.durMs / 1000L).toInt()
    val remSec = (durSec - curSec).coerceAtLeast(0)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        PanelTitle("倍速（本片记住）", "当前 ${PlaybackSpeeds.format(ps.speed)} · 长按画面可临时 2×")
        PlaybackSpeeds.ALL.chunked(5).forEachIndexed { rowIdx, row ->
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = if (rowIdx == 0) 0.dp else 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { s ->
                    val on = abs(s - ps.speed) < 0.01f
                    Box(
                        Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(8.dp)).background(if (on) Palette.T1 else Color.White.copy(alpha = 0.08f))
                            .clickable { ps.setRate(s) },
                        contentAlignment = Alignment.Center,
                    ) { Tx(PlaybackSpeeds.format(s), 12.sp, if (on) PC.Bg else Palette.T1, FontWeight.SemiBold) }
                }
            }
        }
        Tx("画面比例（本片记住）", 15.sp, weight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 8.dp))
        PhoneChoiceRow(AspectMode.entries.map { it.label }, ps.aspectMode.ordinal) { ps.updateAspectMode(AspectMode.of(it)) }
        if (ps.aspectMode.ordinal != Prefs.aspectMode) {
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp)) {
                PhoneActionChip("将「${ps.aspectMode.label}」设为新片默认", Modifier.fillMaxWidth()) {
                    ps.saveAspectAsDefault(); nav.toast("已设为默认画面比例")
                }
            }
        }
        Tx("视频解码", 15.sp, weight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 8.dp))
        PhoneChoiceRow(DecodeMode.entries.map { it.label }, Prefs.decodeMode) {
            if (it != Prefs.decodeMode) {
                Prefs.decodeMode = it
                ps.recreatePlayerForSettings()
                nav.toast("已切换为${DecodeMode.of(it).label}")
            }
        }
        if (ps.audioTracks.size > 1) {
            Tx("音轨", 15.sp, weight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 4.dp))
            ps.audioTracks.forEach { tr ->
                PhoneTrackRow(tr.label, tr.detail, tr.selected) { ps.selectAudio(tr) }
            }
        }
        if (ps.t.isEpisodic) {
            Tx("跳过片头 · ${SkipLogic.formatSec(skip.introSec)}", 15.sp, weight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 8.dp))
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PhoneActionChip("−5s", Modifier.weight(1f)) { ps.setSkipIntro(SkipLogic.adjust(skip.introSec, -SkipLogic.STEP_SEC)) }
                PhoneActionChip("关闭", Modifier.weight(1f)) { ps.setSkipIntro(0) }
                PhoneActionChip("+5s", Modifier.weight(1f)) { ps.setSkipIntro(SkipLogic.adjust(skip.introSec, SkipLogic.STEP_SEC)) }
            }
            if (curSec in 5..SkipLogic.MAX_SEC) {
                Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp)) {
                    PhoneActionChip("将当前位置（${fmtTime(curSec)}）设为片头", Modifier.fillMaxWidth()) {
                        ps.setSkipIntro(curSec); nav.toast("已将 ${fmtTime(curSec)} 设为本剧片头")
                    }
                }
            }
            Tx("跳过片尾 · ${SkipLogic.formatSec(skip.outroSec)}", 15.sp, weight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 8.dp))
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PhoneActionChip("−5s", Modifier.weight(1f)) { ps.setSkipOutro(SkipLogic.adjust(skip.outroSec, -SkipLogic.STEP_SEC)) }
                PhoneActionChip("关闭", Modifier.weight(1f)) { ps.setSkipOutro(0) }
                PhoneActionChip("+5s", Modifier.weight(1f)) { ps.setSkipOutro(SkipLogic.adjust(skip.outroSec, SkipLogic.STEP_SEC)) }
            }
            if (durSec > 0 && remSec in 5..SkipLogic.MAX_SEC) {
                Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp)) {
                    PhoneActionChip("将当前剩余（${fmtTime(remSec)}）设为片尾", Modifier.fillMaxWidth()) {
                        ps.setSkipOutro(remSec); nav.toast("已将剩余 ${fmtTime(remSec)} 设为本剧片尾")
                    }
                }
            }
        }
        Tx("声音", 15.sp, weight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 4.dp))
        SoundRow("夜间音量", "压缩响度差：爆炸声不炸，对白不小", PlayerPrefs.nightVolume) { PlayerPrefs.nightVolume = it }
        SoundRow("线路间音量统一", "换线路、换集时音量保持一致", PlayerPrefs.levelLines) { PlayerPrefs.levelLines = it }
        SoundRow("对白增强", "人声频段略微提亮", PlayerPrefs.dialogBoost) { PlayerPrefs.dialogBoost = it }
        SoundRow("音频源码直通（跳过 DSP）", "外接回音壁/功放时开启，原地重载播放", PlayerPrefs.audioPassthrough) {
            PlayerPrefs.audioPassthrough = it
            ps.recreatePlayerForSettings()
        }
        if (ps.currentPlayUrl != null) {
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
                PhoneActionChip("用外部播放器打开（MX / VLC / Kodi）", Modifier.fillMaxWidth()) {
                    if (!ps.openExternal(ctx)) nav.toast("未检测到可用的外部播放器")
                }
            }
        }
    }
}

@Composable
private fun PhoneTrackRow(title: String, sub: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .background(if (selected) Color.White.copy(alpha = 0.08f) else Color.Transparent)
            .padding(horizontal = 20.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Tx(title, 13.5.sp, if (selected) Palette.Douban else Palette.T1, if (selected) FontWeight.SemiBold else FontWeight.Normal)
            if (sub.isNotEmpty()) Tx(sub, 11.sp, Palette.T3)
        }
        if (selected) Tx("当前", 11.sp, Palette.Douban, FontWeight.SemiBold)
    }
}

@Composable
private fun PhoneChoiceRow(options: List<String>, selected: Int, onPick: (Int) -> Unit) {
    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (on) Palette.T1 else Color.White.copy(alpha = 0.08f))
                    .clickable { onPick(i) },
                contentAlignment = Alignment.Center,
            ) { Tx(label, 11.5.sp, if (on) PC.Bg else Palette.T1, FontWeight.Medium) }
        }
    }
}

@Composable
private fun PhoneActionChip(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(34.dp).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.10f))
            .clickable(onClick = onClick).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Tx(text, 12.sp, Palette.T1, FontWeight.Medium) }
}

@Composable
private fun SoundRow(title: String, sub: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { set(!on) }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Tx(title, 14.sp)
            Tx(sub, 11.sp, Palette.T3)
        }
        PhoneSwitch(on, set)
    }
}

@Composable
fun PhoneSwitch(on: Boolean, set: (Boolean) -> Unit) = Switch(
    on, set,
    colors = SwitchDefaults.colors(
        checkedThumbColor = Color.White, checkedTrackColor = Palette.Douban,
        uncheckedThumbColor = Palette.T2, uncheckedTrackColor = Color.White.copy(alpha = 0.12f), uncheckedBorderColor = Color.Transparent,
    ),
)
