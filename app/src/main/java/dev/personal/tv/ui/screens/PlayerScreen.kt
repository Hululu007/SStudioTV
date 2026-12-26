package dev.personal.tv.ui.screens

import androidx.compose.foundation.layout.heightIn
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import dev.personal.tv.data.Catalog
import dev.personal.tv.data.Prefs
import dev.personal.tv.data.Progress
import dev.personal.tv.data.Store
import dev.personal.tv.data.Title
import dev.personal.tv.media.AspectMode
import dev.personal.tv.media.DecodeMode
import dev.personal.tv.media.OnlineSubtitle
import dev.personal.tv.media.PlaybackSpeeds
import dev.personal.tv.media.SkipLogic
import dev.personal.tv.media.SubtitleOffset
import dev.personal.tv.media.SubtitleSearch
import dev.personal.tv.media.SubtitleStyle
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.launch
import dev.personal.tv.ui.LocalNav
import dev.personal.tv.ui.Route
import dev.personal.tv.ui.components.BadgeTone
import dev.personal.tv.ui.components.Chip
import dev.personal.tv.ui.components.FloatingBubble
import dev.personal.tv.ui.components.Focusable
import dev.personal.tv.ui.components.GlassTone
import dev.personal.tv.ui.components.Hint
import dev.personal.tv.ui.components.KeyCap
import dev.personal.tv.ui.components.PillButton
import dev.personal.tv.ui.components.StatusBadge
import dev.personal.tv.ui.components.T
import dev.personal.tv.ui.components.Toggle
import dev.personal.tv.ui.components.Backdrop
import dev.personal.tv.ui.components.OnAppHidden
import dev.personal.tv.ui.components.dpadClick
import dev.personal.tv.ui.components.focusBubbleSurface
import dev.personal.tv.ui.components.glassDrawer
import dev.personal.tv.ui.components.glassSurface
import dev.personal.tv.source.Eps
import dev.personal.tv.source.Lines
import dev.personal.tv.source.PlayLine
import dev.personal.tv.source.Sources
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.runtime.rememberCoroutineScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import dev.personal.tv.ui.components.fmtTime
import dev.personal.tv.ui.theme.Dimens
import dev.personal.tv.ui.theme.Palette
import kotlinx.coroutines.delay

/** 播放设置，全局记住 */
object PlayerPrefs {
    // 声音处理是真的（audio/AudioFx），会记住
    var nightVolume: Boolean get() = dev.personal.tv.audio.AudioFx.night; set(v) { dev.personal.tv.audio.AudioFx.night = v }
    var levelLines: Boolean get() = dev.personal.tv.audio.AudioFx.level; set(v) { dev.personal.tv.audio.AudioFx.level = v }
    var dialogBoost: Boolean get() = dev.personal.tv.audio.AudioFx.dialog; set(v) { dev.personal.tv.audio.AudioFx.dialog = v }
    var audioPassthrough: Boolean get() = dev.personal.tv.audio.AudioFx.passthrough; set(v) { dev.personal.tv.audio.AudioFx.passthrough = v }
    var autoLine: Boolean get() = dev.personal.tv.data.Prefs.autoLine; set(v) { dev.personal.tv.data.Prefs.autoLine = v }
}

private enum class QuickBar { NONE, SUBTITLE, SPEED, SKIP }

/**
 * 播放页：Media3 真播放，线路来自多源合并（[Lines]）。
 * - 无控制栏时：OK 暂停 / 继续（同时露出控制栏，暂停时不自动收起；还在加载时只露控制栏），上下 呼出控制栏，菜单键直接打开线路面板，
 *   左 后退、右 快进（点一下 ±10 秒；按住预览目标位置、松手才跳一次；直播不能跳）；还没出画面（解析中、播放失败）时右键或菜单键打开线路面板。
 * - 播放中控制栏 5 秒无操作自动收起；返回键逐层收起（暂停时按返回可收起控制栏看清画面），最后退出播放。
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(r: Route.Player) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val t = Catalog.get(r.id) ?: run { MissingTitleFallback(nav::back); return }
    val scope = rememberCoroutineScope()
    val ps = remember { PlaySession(ctx, t, r.ep, r.epName, scope, selected = r.selected, resumeAtMs = r.resumeAtMs) }
    DisposableEffect(Unit) { onDispose { ps.release() } }

    var controls by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf(r.openLines) }
    var sheetInitialTab by remember { mutableIntStateOf(0) }
    var sheetAutoSubSearch by remember { mutableStateOf(false) }
    var strip by remember { mutableStateOf(false) }
    var quickBar by remember { mutableStateOf(QuickBar.NONE) }
    var lastInput by remember { mutableLongStateOf(0L) }
    var focusBar by remember { mutableStateOf(false) }
    var barFocused by remember { mutableStateOf(false) }
    // 线路面板里上次停的那一行（关了再开还回到那儿；没有就是当前线路）
    var sheetFocus by remember { mutableStateOf<String?>(null) }
    // 快进快退手势：单击连按 350ms 累加防抖一次提交；按住预览目标位置，松手才提交一次
    val gesture = remember { SeekGesture() }
    var preview by remember { mutableStateOf<Long?>(null) }
    var previewDeltaMs by remember { mutableLongStateOf(0L) }
    var holding by remember { mutableStateOf(false) }
    var tapTick by remember { mutableIntStateOf(0) }
    fun syncPreview() {
        preview = gesture.shownTargetMs
        previewDeltaMs = gesture.shownDeltaMs
    }
    fun cancelSeek() {
        gesture.cancel()
        preview = null
        previewDeltaMs = 0L
        holding = false
    }
    val idle = !controls && !sheet && !strip && quickBar == QuickBar.NONE && ps.fail == null && !ps.endedFinal
    // 续播时 posMs 一开始就是上次的位置、playing 是 playWhenReady，都不能说明有画面；线路真起播了才算
    val hasPicture = ps.phase == PlaySession.Phase.PLAY
    val pos = (ps.posMs / 1000).toInt()
    val dur = (ps.durMs / 1000).toInt()
    val shownPos = preview?.let { (it / 1000).toInt() } ?: pos
    val seekOk = hasPicture && ps.fail == null && !ps.askContinue && !ps.endedFinal && !sheet && !strip && quickBar == QuickBar.NONE
    var mediaDown by remember { mutableStateOf<Key?>(null) }

    val catcher = remember { FocusRequester() }
    val playReq = remember { FocusRequester() }
    val epBtnReq = remember { FocusRequester() }
    val barReq = remember { FocusRequester() }
    val epReq = remember { FocusRequester() }
    var wasStrip by remember { mutableStateOf(false) }

    // 按主页键、进屏保：暂停（不然在后台接着出声）；回来时停在暂停、把控制条亮出来
    OnAppHidden(onHide = { cancelSeek(); ps.onHidden() }, onShow = { ps.onShown(); controls = true })
    LaunchedEffect(ps.notice) { ps.notice?.let { nav.toast(it); ps.notice = null } }
    LaunchedEffect(controls, lastInput, sheet, strip, quickBar, ps.playing, holding, tapTick) {
        if (controls && !sheet && !strip && quickBar == QuickBar.NONE && ps.playing && !holding && !gesture.tapActive) { delay(5000); controls = false }
    }
    // 短按连点累加防抖：停手 350ms 后一次性提交 seek，避免每按一下都触发解码缓冲
    LaunchedEffect(tapTick) {
        if (tapTick == 0 || !gesture.tapActive) return@LaunchedEffect
        delay(SeekGesture.TAP_DEBOUNCE_MS)
        if (!gesture.active && gesture.tapActive) {
            val target = gesture.commitTap()
            syncPreview()
            if (target != null && seekOk) ps.seekTo(target)
        }
    }
    // 手势进行中画面没了、弹了面板、出错等：丢弃预览，不提交
    LaunchedEffect(seekOk) { if (!seekOk) cancelSeek() }
    // 松手事件丢了（焦点被抢走等）：不再收到按键就丢弃
    LaunchedEffect(holding) {
        while (holding) { delay(200); if (gesture.stale(System.nanoTime() / 1_000_000)) cancelSeek() }
    }
    LaunchedEffect(idle) { if (idle) { withFrameNanos { }; runCatching { catcher.requestFocus() } } }
    LaunchedEffect(controls, strip) {
        if (controls && !strip) {
            withFrameNanos { }
            val targetReq = when {
                focusBar -> barReq
                wasStrip -> epBtnReq
                else -> playReq
            }
            if (runCatching { targetReq.requestFocus() }.isFailure && targetReq !== playReq) {
                runCatching { playReq.requestFocus() }
            }
            focusBar = false
        }
        wasStrip = strip
    }
    LaunchedEffect(strip) { if (strip) { withFrameNanos { }; runCatching { epReq.requestFocus() } } }

    var lastExitBackAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(ps.endedFinal) {
        if (ps.endedFinal) {
            cancelSeek()
            controls = false
            strip = false
            quickBar = QuickBar.NONE
        }
    }
    // 仅拦截实际展开的浮层或手势；出错态（ps.fail != null）与播完态直接放行单按退出，绝不锁死返回键
    BackHandler(enabled = gesture.anyActive || sheet || quickBar != QuickBar.NONE || strip || controls) {
        when {
            gesture.anyActive -> cancelSeek()
            sheet -> sheet = false
            quickBar != QuickBar.NONE -> quickBar = QuickBar.NONE
            strip -> strip = false
            else -> controls = false
        }
    }
    // 全屏正常出画面播放中防手滑误退（2 秒内再按一次返回退出）；加载/缓冲/出错/播完态维持单按立刻退出
    BackHandler(enabled = hasPicture && idle) {
        val now = System.currentTimeMillis()
        if (now - lastExitBackAt < 2_000L) {
            nav.back()
        } else {
            lastExitBackAt = now
            nav.toast("再按一次返回退出播放")
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent {
            lastInput = System.nanoTime()
            ps.touch()
            // 遥控器上单独的播放、暂停、快进、快退、下一集键（语音「暂停」也是发这几个键）
            val up = it.type == KeyEventType.KeyUp
            val down = it.type == KeyEventType.KeyDown
            val seekDir = when (it.key) {
                Key.DirectionRight, Key.MediaFastForward -> 1
                Key.DirectionLeft, Key.MediaRewind -> -1
                else -> 0
            }
            val dirKey = it.key == Key.DirectionLeft || it.key == Key.DirectionRight
            // 方向键：空闲、或焦点在进度条上时才是快进快退（焦点在按钮上时左右是挪焦点）；手势进行中不管焦点在哪
            val seekKey = seekDir != 0 && seekOk && (!dirKey || idle || barFocused || gesture.anyActive)
            if (seekKey) {
                val now = System.nanoTime() / 1_000_000
                val live = ps.player.isCurrentMediaItemLive
                val seekable = !live && (ps.durMs <= 0 || ps.player.isCurrentMediaItemSeekable)
                if (down) {
                    val wasActive = gesture.anyActive
                    if (gesture.down(it.key, seekDir, now, ps.player.currentPosition, ps.durMs, seekable)) {
                        syncPreview()
                        holding = true
                        if (!wasActive) { if (dirKey && idle) focusBar = true; controls = true }
                    }
                } else if (up && gesture.active) {
                    val wasPreviewing = gesture.previewing
                    val dir = gesture.dir
                    val committed = gesture.up(it.key, ps.player.currentPosition)
                    if (committed != null) {
                        if (wasPreviewing) {
                            val d = ((committed - ps.player.currentPosition) / 1000.0).roundToInt()
                            if (d != 0) ps.seekBy(d)
                        } else {
                            // 短按进入 350ms 累加防抖窗口，停手后单次 seek
                            if (gesture.accumulateTap(dir, now, ps.player.currentPosition, ps.durMs, seekable)) {
                                tapTick++
                            }
                        }
                    }
                    // 别的键的松开不结束手势：还在按着原来的键，预览和超时检查都要保留
                    if (!gesture.active) holding = false
                    syncPreview()
                }
                true
            } else when (it.key) {
                Key.Menu -> {
                    if (down && it.nativeKeyEvent.repeatCount == 0) {
                        if (sheet) {
                            sheet = false
                        } else {
                            cancelSeek()
                            controls = false
                            strip = false
                            quickBar = QuickBar.NONE
                            sheetInitialTab = 0
                            sheetAutoSubSearch = false
                            ps.discover()
                            sheet = true
                        }
                    }
                    true
                }
                Key.MediaPlayPause -> {
                    if (down && it.nativeKeyEvent.repeatCount == 0) mediaDown = Key.MediaPlayPause
                    else if (up && mediaDown == Key.MediaPlayPause) {
                        mediaDown = null
                        if (ps.fail == null && !ps.askContinue && !ps.endedFinal) {
                            cancelSeek()
                            val wasPlaying = ps.playing
                            ps.togglePlay()
                            if (wasPlaying && !sheet && !strip) controls = true
                        }
                    }
                    true
                }
                Key.MediaPlay -> {
                    if (down && it.nativeKeyEvent.repeatCount == 0) mediaDown = Key.MediaPlay
                    else if (up && mediaDown == Key.MediaPlay) {
                        mediaDown = null
                        if (ps.fail == null && !ps.askContinue && !ps.endedFinal && !ps.playing) {
                            cancelSeek()
                            ps.togglePlay()
                        }
                    }
                    true
                }
                Key.MediaPause -> {
                    if (down && it.nativeKeyEvent.repeatCount == 0) mediaDown = Key.MediaPause
                    else if (up && mediaDown == Key.MediaPause) {
                        mediaDown = null
                        if (ps.fail == null && !ps.askContinue && !ps.endedFinal && ps.playing) {
                            cancelSeek()
                            ps.togglePlay()
                            if (!sheet && !strip) controls = true
                        }
                    }
                    true
                }
                Key.MediaFastForward, Key.MediaRewind -> true
                Key.MediaNext -> {
                    if (down && it.nativeKeyEvent.repeatCount == 0) mediaDown = Key.MediaNext
                    else if (up && mediaDown == Key.MediaNext) {
                        mediaDown = null
                        if (ps.fail == null && !ps.askContinue && !ps.endedFinal && t.isEpisodic && ps.nextName != null) {
                            cancelSeek()
                            ps.playNext()
                        }
                    }
                    true
                }
                else -> false
            }
        },
    ) {
        val aspect = ps.aspectMode
        val subSizePct = Prefs.subSizePct
        val subStyle = Prefs.subStyle
        val subBottomPct = Prefs.subBottomPct
        val subEmbedded = Prefs.subEmbeddedStyle
        val curPlayer = ps.player
        val curCues = ps.cues
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AndroidView(
                factory = {
                    PlayerView(it).apply {
                        useController = false
                        resizeMode = aspect.resizeMode()
                        layoutParams = ViewGroup.LayoutParams(-1, -1)
                        player = curPlayer
                        isFocusable = false
                        setKeepContentOnPlayerReset(false)
                        SubtitleStyle.hideEmbeddedSubtitle(this)
                    }
                },
                // 真在播（含缓冲）时不让电视进屏保；暂停、播完、出错、问「还在看吗」时随它
                update = {
                    it.keepScreenOn = ps.awake
                    if (it.player !== curPlayer) it.player = curPlayer
                    if (it.resizeMode != aspect.resizeMode()) it.resizeMode = aspect.resizeMode()
                    SubtitleStyle.hideEmbeddedSubtitle(it)
                },
                onRelease = { it.player = null },
                modifier = aspect.containerModifier(),
            )
            // 独立全屏 SubtitleView：置于外层全屏 Box 中，脱离视频 AspectRatioFrameLayout 裁切，
            // 让 2.35:1 宽银幕电影字幕可以直接贴进底部黑边、不遮画面
            AndroidView(
                factory = {
                    SubtitleView(it).apply {
                        layoutParams = ViewGroup.LayoutParams(-1, -1)
                        isFocusable = false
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
        // 还没出画面时（含续播缓冲）显示柔焦海报背景，避免死黑屏让人以为卡死了
        if (!hasPicture || ps.fail != null) {
            Backdrop(t, Modifier.fillMaxSize().graphicsLayer { alpha = 0.35f }, silhouette = false, alignment = Alignment.Center, soft = true)
        }
        ps.status?.let { st ->
            if (ps.fail == null) Column(
                Modifier.align(Alignment.Center)
                    .glassSurface(16.dp, GlassTone.PANEL)
                    .padding(horizontal = 28.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                T(st, 15.sp, Palette.T1, FontWeight.SemiBold)
                ps.detail()?.let { T(it, 11.sp, Palette.T2, modifier = Modifier.padding(top = 6.dp)) }
                if (ps.set.lines.isNotEmpty() || !ps.discovered) {
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Hint(if (hasPicture) "菜单" else "→", "换其他播放源", 10.sp)
                        Hint("返回", "退出", 10.sp)
                    }
                }
            }
        }
        // 出画面以后右上角小字：暂停时看缓冲了多少、几点了；中途卡住时看是不是还在下数据
        ps.cornerText()?.let {
            FloatingBubble(
                it,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = Dimens.SafeV, end = Dimens.SafeH),
                fontSize = 10.sp,
                horizontalPadding = 13.dp,
                verticalPadding = 6.dp,
            )
        }
        ps.fail?.let { failMsg ->
            val retryReq = remember { FocusRequester() }
            LaunchedEffect(failMsg, sheet) {
                if (!sheet) { withFrameNanos { }; runCatching { retryReq.requestFocus() } }
            }
            Column(
                Modifier.align(Alignment.Center).width(540.dp).glassSurface(16.dp, GlassTone.PANEL).padding(24.dp),
            ) {
                T("当前播放源暂时无法播放", 16.sp, Palette.T1, FontWeight.SemiBold)
                T(failMsg, 11.sp, Palette.T2, lines = 3, lineHeight = 17.sp, modifier = Modifier.padding(top = 6.dp))
                FlowRow(
                    Modifier.padding(top = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PillButton({ ps.retry() }, Modifier.focusRequester(retryReq), height = 34.dp, primary = true) { fg ->
                        T("重试播放", 12.sp, fg, FontWeight.SemiBold)
                    }
                    PillButton({ ps.discover(); sheet = true }, height = 34.dp) { fg ->
                        T("换个播放源", 12.sp, fg, FontWeight.SemiBold)
                    }
                    if (ps.loginRequired) {
                        PillButton({ nav.openPansFromPlayer(ps.ep, ps.epName, ps.loginTarget(), ps.here()) }, height = 34.dp) { fg ->
                            T("去登录网盘", 12.sp, fg, FontWeight.SemiBold)
                        }
                    }
                    if (ps.currentPlayUrl != null) {
                        PillButton({
                            if (!ps.openExternal(ctx)) nav.toast("未检测到可用的外部播放器（如 MX / VLC / Kodi / Nova）")
                        }, height = 34.dp) { fg ->
                            T("外部播放器", 12.sp, fg, FontWeight.SemiBold)
                        }
                    }
                    PillButton({ nav.back() }, height = 34.dp) { fg ->
                        T("返回", 12.sp, fg, FontWeight.SemiBold)
                    }
                }
            }
        }
        if (ps.askContinue && ps.fail == null) {
            Column(
                Modifier.align(Alignment.Center).width(460.dp).glassSurface(16.dp, GlassTone.PANEL).padding(22.dp),
            ) {
                T("还在看吗？", 15.sp, Palette.T1, FontWeight.Bold)
                T("已经连着自动放了好几集，先停在这里。", 11.sp, Palette.T2, modifier = Modifier.padding(top = 6.dp))
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Hint("OK", "放下一集", 10.sp)
                    Hint("返回", "退出", 10.sp)
                }
            }
        }
        if (ps.endedFinal && ps.fail == null && !ps.askContinue && !sheet) {
            val removeReq = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                delay(40)
                runCatching { removeReq.requestFocus() }
            }
            val head = when {
                !t.isEpisodic -> "本片已播完"
                t.airing -> "已播完最新一集"
                else -> "已播完最后一集"
            }
            val body = when {
                !t.isEpisodic -> "没有下一集了，是否将它移出首页「继续观看」？"
                t.airing -> "已追到最新更新，暂无下一集，可移出或保留等待更新。"
                else -> "没有下一集了，是否将《${t.name}》移出首页「继续观看」？"
            }
            Column(
                Modifier.align(Alignment.Center).width(500.dp).glassSurface(18.dp, GlassTone.PANEL).padding(24.dp),
            ) {
                T(head, 16.sp, Palette.T1, FontWeight.Bold)
                T(body, 11.sp, Palette.T2, lines = 3, lineHeight = 17.sp, modifier = Modifier.padding(top = 6.dp))
                FlowRow(
                    Modifier.padding(top = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PillButton(
                        onClick = {
                            ps.removeContinueAndSuppressSave()
                            nav.toast("已移出继续观看")
                            nav.back()
                        },
                        modifier = Modifier.focusRequester(removeReq),
                        height = 34.dp,
                        primary = true,
                    ) { fg -> T("移出继续观看并返回", 12.sp, fg, FontWeight.SemiBold) }
                    PillButton(
                        onClick = { ps.replayCurrent() },
                        height = 34.dp,
                    ) { fg -> T(if (t.isEpisodic) "重播本集" else "重播本片", 12.sp, fg, FontWeight.SemiBold) }
                    PillButton(
                        onClick = { nav.back() },
                        height = 34.dp,
                    ) { fg -> T("保留并返回", 12.sp, fg, FontWeight.SemiBold) }
                }
            }
        }
        if (!ps.playing && ps.status == null && ps.fail == null && !ps.endedFinal && ps.posMs > 0) {
            PauseGlyph(Modifier.align(Alignment.Center), 40.dp)
        }

        // 只在空闲时接收按键的隐形焦点
        var okDown by remember { mutableStateOf(false) }
        LaunchedEffect(idle) { if (!idle) okDown = false }
        // 有画面（在播、或者已经播过一段）：播放全程（含片尾）OK 始终暂停 / 继续，绝不抢占跳下一集；没画面时右键直接去选线路
        Box(
            Modifier.size(1.dp).focusRequester(catcher)
                .focusProperties { canFocus = idle }
                .onKeyEvent { e ->
                    if (!idle) return@onKeyEvent false
                    val down = e.type == KeyEventType.KeyDown
                    when (e.key) {
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                            if (down) {
                                if (e.nativeKeyEvent.repeatCount == 0) okDown = true
                            } else if (okDown) {
                                okDown = false
                                when {
                                    ps.fail != null -> ps.retry()
                                    ps.askContinue -> ps.keepWatching()
                                    // 有画面了：OK 一下就暂停 / 继续，同时露出控制栏（加载态未出画面时不弹空控制栏）
                                    hasPicture -> { ps.togglePlay(); controls = true }
                                    else -> Unit
                                }
                            }
                            true
                        }
                        // 明确是要登录网盘才播不了：下键 = 用户自己决定去登录（不自动弹扫码），回来接着这一集这条线路这个位置
                        Key.DirectionDown -> {
                            if (down && !ps.askContinue) {
                                if (ps.loginRequired) nav.openPansFromPlayer(ps.ep, ps.epName, ps.loginTarget(), ps.here())
                                else if (hasPicture) controls = true
                            }
                            true
                        }
                        Key.DirectionUp -> { if (down && !ps.askContinue && hasPicture) controls = true; true }
                        // 有画面时左右由上面的快进快退手势处理；没画面时右键去线路面板
                        Key.DirectionRight -> {
                            if (down && !(hasPicture && ps.fail == null)) { ps.discover(); sheet = true }
                            true
                        }
                        Key.DirectionLeft -> true
                        else -> false
                    }
                }
                .focusable(),
        )

        AnimatedVisibility(!idle && !sheet && quickBar == QuickBar.NONE && ps.fail == null && !ps.endedFinal, enter = fadeIn(tween(200)), exit = fadeOut(tween(300))) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().drawWithCache {
                    val scrim = Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.55f), 0.22f to Color.Transparent, 0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.8f))
                    onDrawBehind { drawRect(scrim) }
                })
                Column(Modifier.padding(start = Dimens.SafeH, top = Dimens.SafeV)) {
                    T(t.name, 17.sp, weight = FontWeight.Bold)
                    val where = ps.line?.let { "${dev.personal.tv.source.SourceSearch.siteLabel(it.siteName)} · ${it.flag}" } ?: "暂未选定播放源"
                    T((if (t.isEpisodic) ps.epText() + " · " else "") + where, 11.sp, Palette.T2, modifier = Modifier.padding(top = 2.dp))
                    val statsText = ps.mediaStats?.summary(ps.rate).orEmpty()
                    if (statsText.isNotEmpty()) {
                        T(statsText, 9.5.sp, Palette.T3, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                Column(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth()
                        .padding(start = Dimens.SafeH, end = Dimens.SafeH, bottom = Dimens.SafeV),
                ) {
                    if (strip) {
                        EpisodeRow(t, Progress(t.id, ps.epNumber, pos, dur, 0, ps.line?.key, epName = ps.epName, named = ps.numericLine == false), ps.line, epReq, null, Modifier.offset(x = -Dimens.SafeH).padding(bottom = 8.dp)) { e, name ->
                            ps.playEpisode(e, name); strip = false
                        }
                    }
                    if (preview != null) {
                        val deltaSec = (previewDeltaMs / 1000.0).roundToInt()
                        val sign = if (deltaSec >= 0) "+" else "-"
                        val absSec = kotlin.math.abs(deltaSec)
                        val hudText = "$sign${fmtTime(absSec)}  ·  ${fmtTime(shownPos)}"
                        Box(Modifier.fillMaxWidth().padding(bottom = 10.dp), contentAlignment = Alignment.Center) {
                            FloatingBubble(
                                hudText,
                                fontSize = 15.sp,
                                horizontalPadding = 18.dp,
                                verticalPadding = 8.dp,
                                lines = 1,
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(bottom = 7.dp)) {
                        T(fmtTime(shownPos), 11.sp, if (preview != null) Palette.T1 else Palette.T2, if (preview != null) FontWeight.SemiBold else FontWeight.Normal)
                        Spacer(Modifier.weight(1f))
                        T(if (dur > 0) fmtTime(dur) else "--:--", 11.sp, Palette.T2)
                    }
                    SeekBar(
                        shownPos, dur, barReq,
                        downReq = playReq,
                        upReq = epReq.takeIf { strip },
                        onFocus = { barFocused = it },
                        onConfirm = {
                            if (gesture.anyActive && preview != null) {
                                val target = gesture.commitNow()
                                syncPreview()
                                holding = false
                                if (target != null) ps.seekTo(target)
                                if (!ps.playing) ps.togglePlay()
                            } else {
                                ps.togglePlay()
                            }
                        },
                    )
                    ControlButtons(
                        t, ps, playReq, epBtnReq,
                        onEpisodes = { strip = true },
                        onLines = { controls = false; sheetInitialTab = 0; sheetAutoSubSearch = false; ps.discover(); sheet = true },
                        onNext = { ps.playNext() },
                        onSubtitleBar = { controls = false; quickBar = QuickBar.SUBTITLE },
                        onSpeedBar = { controls = false; quickBar = QuickBar.SPEED },
                        onSkipBar = { controls = false; quickBar = QuickBar.SKIP },
                        onMoreSettings = { controls = false; sheetInitialTab = 3; sheetAutoSubSearch = false; sheet = true },
                    )
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Hint("OK", if (ps.playing) "暂停" else "继续", 9.5.sp)
                        Hint("← →", "快退 / 快进", 9.5.sp)
                        Hint("菜单", "全部播放设置", 9.5.sp)
                        Hint("返回", "收起", 9.5.sp)
                    }
                }
            }
        }

        // 底部紧凑透明快调浮条（不挡画面，调字幕位置/字号/倍速/片头片尾所见即所得）
        AnimatedVisibility(
            quickBar != QuickBar.NONE && !sheet && ps.fail == null && !ps.endedFinal,
            Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(160)),
        ) {
            when (quickBar) {
                QuickBar.SUBTITLE -> QuickSubtitleBar(
                    ps = ps,
                    onSearchOnline = {
                        quickBar = QuickBar.NONE
                        sheetInitialTab = 1
                        sheetAutoSubSearch = true
                        sheet = true
                    },
                    onOpenMore = {
                        quickBar = QuickBar.NONE
                        sheetInitialTab = 1
                        sheetAutoSubSearch = false
                        sheet = true
                    },
                    onClose = { quickBar = QuickBar.NONE },
                )
                QuickBar.SPEED -> QuickSpeedBar(
                    ps = ps,
                    onClose = { quickBar = QuickBar.NONE },
                )
                QuickBar.SKIP -> QuickSkipBar(
                    ps = ps,
                    onClose = { quickBar = QuickBar.NONE },
                )
                QuickBar.NONE -> Unit
            }
        }

        AnimatedVisibility(
            sheet, Modifier.align(Alignment.CenterEnd),
            enter = slideInHorizontally(tween(260)) { it } + fadeIn(tween(200)),
            exit = slideOutHorizontally(tween(220)) { it } + fadeOut(tween(200)),
        ) {
            // 还没出画面（在找线路、解析）时播放器的位置是 0，按「看到哪儿」算
            val at = (ps.here() / 1000).toInt()
            LineSheet(
                ps = ps,
                pos = at,
                prior = sheetFocus,
                initialTab = sheetInitialTab,
                autoSearchSubtitle = sheetAutoSubSearch,
                onFocusRow = { sheetFocus = it },
                onClose = { sheet = false; sheetAutoSubSearch = false },
            ) { l ->
                sheet = false; sheetFocus = null; sheetAutoSubSearch = false
                // 点击当前正在正常播放的线路时仅收起面板，不重播也不弹假切换提示
                if (l.key == ps.line?.key && ps.fail == null) return@LineSheet
                ps.switchLine(l)
                nav.toast("已切换到 ${dev.personal.tv.source.SourceSearch.siteLabel(l.siteName)} · ${l.flag}" + if (at > 0) "，从 ${fmtTime(at)} 继续" else "")
            }
        }
    }
}

@Composable
private fun PauseGlyph(modifier: Modifier, size: Dp, color: Color = Color.White) {
    Row(modifier.size(size), horizontalArrangement = Arrangement.spacedBy(size * 0.2f, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(size * 0.22f, size * 0.7f).background(color, RoundedCornerShape(2.dp)))
        Box(Modifier.size(size * 0.22f, size * 0.7f).background(color, RoundedCornerShape(2.dp)))
    }
}

@Composable
private fun SeekBar(
    pos: Int,
    dur: Int,
    req: FocusRequester,
    downReq: FocusRequester,
    upReq: FocusRequester?,
    onFocus: (Boolean) -> Unit,
    onConfirm: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val f = if (dur == 0) 0f else (pos.toFloat() / dur).coerceIn(0f, 1f)
    Box(
        Modifier.fillMaxWidth().height(16.dp).focusRequester(req)
            .focusProperties {
                down = downReq
                if (upReq != null) up = upReq
            }
            .onFocusChanged { focused = it.isFocused; onFocus(it.isFocused) }
            .dpadClick(onClick = onConfirm)
            .focusable(),
        contentAlignment = Alignment.CenterStart,
    ) {
        val h = if (focused) 5.dp else 4.dp
        Box(Modifier.fillMaxWidth().height(h).background(Color.White.copy(alpha = 0.2f), RoundedCornerShape(2.dp)))
        Box(Modifier.fillMaxWidth(f).height(h).background(Color.White, RoundedCornerShape(2.dp)))
        Box(Modifier.fillMaxWidth(f).height(16.dp)) {
            val k = if (focused) 16.dp else 12.dp
            Box(Modifier.align(Alignment.CenterEnd).offset(x = k / 2).size(k).background(Color.White, CircleShape))
        }
    }
}

@Composable
private fun ControlButtons(
    t: Title, ps: PlaySession, playReq: FocusRequester, epBtnReq: FocusRequester,
    onEpisodes: () -> Unit, onLines: () -> Unit, onNext: () -> Unit,
    onSubtitleBar: () -> Unit, onSpeedBar: () -> Unit, onSkipBar: () -> Unit, onMoreSettings: () -> Unit,
) {
    val nav = LocalNav.current
    val skip = Store.skipOf(t.id)
    val activeSub = if (ps.subtitleDisabled) null else ps.subtitleTracks.firstOrNull { it.selected }
    Row(Modifier.fillMaxWidth().padding(top = 11.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Focusable({ ps.togglePlay() }, Modifier.focusRequester(playReq), corner = 9.dp, scale = 1.05f, ring = false) { f ->
            Box(
                Modifier.size(32.dp)
                    .then(if (f) Modifier.focusBubbleSurface(9.dp) else Modifier.background(Color.White.copy(alpha = 0.12f), RoundedCornerShape(9.dp))),
                contentAlignment = Alignment.Center,
            ) {
                if (ps.playing) PauseGlyph(Modifier, 15.dp, if (f) Palette.Bg else Color.White)
                else Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp), tint = if (f) Palette.Bg else Color.White)
            }
        }
        // 下一集紧挨播放键：呼出控制栏只需右移一格即可快速切集
        ps.nextName?.let { n -> if (t.isEpisodic) CtlChip("下一集 · " + ps.nextText(n), emphasized = true) { onNext() } }
        if (t.isEpisodic && ps.episodeCount > 1) CtlChip("选集", modifier = Modifier.focusRequester(epBtnReq)) { onEpisodes() }
        if (!ps.discovered || ps.set.lines.isNotEmpty()) CtlChip(if (ps.discovered) "线路 ${ps.set.lines.size}" else "线路") { onLines() }
        Spacer(Modifier.weight(1f))
        CtlChip(
            text = activeSub?.let { "字幕 · ${it.label.take(6)}" } ?: "字幕",
            lit = activeSub != null,
        ) { onSubtitleBar() }
        CtlChip(
            text = "比例 · ${ps.aspectMode.label}",
            lit = ps.aspectMode != AspectMode.FIT,
        ) {
            val next = ps.cycleAspectMode()
            nav.toast("画面比例：${next.label}（本片记忆）")
        }
        CtlChip("倍速 ${PlaybackSpeeds.format(ps.speed)}", lit = ps.speed != 1f) { onSpeedBar() }
        if (t.isEpisodic) {
            val hasSkip = skip.introSec > 0 || skip.outroSec > 0
            CtlChip(if (hasSkip) "片头尾 · 开" else "片头尾", lit = hasSkip) { onSkipBar() }
        }
        CtlChip("更多") { onMoreSettings() }
    }
}

/** 底部透明单行快调条：字幕位置（↑↓/←→ 实时看着落进黑边）/ 字号 / 偏移 / 切轨 / 在线搜字幕 */
@Composable
private fun QuickSubtitleBar(
    ps: PlaySession,
    onSearchOnline: () -> Unit,
    onOpenMore: () -> Unit,
    onClose: () -> Unit,
) {
    val nav = LocalNav.current
    val firstReq = remember { FocusRequester() }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { firstReq.requestFocus() } }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.SafeH, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier
                .glassSurface(14.dp, GlassTone.PANEL)
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QuickStepChip(
                label = "位置",
                value = SubtitleStyle.formatBottom(Prefs.subBottomPct),
                modifier = Modifier.focusRequester(firstReq),
                onDec = { Prefs.subBottomPct = SubtitleStyle.clampBottomPct(Prefs.subBottomPct - SubtitleStyle.BOTTOM_STEP) },
                onInc = { Prefs.subBottomPct = SubtitleStyle.clampBottomPct(Prefs.subBottomPct + SubtitleStyle.BOTTOM_STEP) },
                onConfirm = {
                    Prefs.subBottomPct = SubtitleStyle.DEFAULT_BOTTOM_PCT
                    nav.toast("字幕位置已复位到黑边（${SubtitleStyle.DEFAULT_BOTTOM_PCT}%）")
                },
            )
            QuickStepChip(
                label = "字号",
                value = SubtitleStyle.formatSize(Prefs.subSizePct),
                onDec = { Prefs.subSizePct = SubtitleStyle.clampSizePct(Prefs.subSizePct - SubtitleStyle.SIZE_STEP) },
                onInc = { Prefs.subSizePct = SubtitleStyle.clampSizePct(Prefs.subSizePct + SubtitleStyle.SIZE_STEP) },
                onConfirm = {
                    Prefs.subSizePct = SubtitleStyle.DEFAULT_SIZE_PCT
                    nav.toast("字幕字号已复位（${SubtitleStyle.DEFAULT_SIZE_PCT}）")
                },
            )
            QuickStepChip(
                label = "偏移",
                value = SubtitleOffset.format(ps.subtitleOffsetMs),
                onDec = { ps.shiftSubtitleOffset(-SubtitleOffset.STEP_MS) },
                onInc = { ps.shiftSubtitleOffset(SubtitleOffset.STEP_MS) },
                onConfirm = { ps.setSubtitleOffset(0L); nav.toast("字幕时间轴已归零") },
            )
            if (ps.subtitleTracks.isNotEmpty()) {
                val curIdx = if (ps.subtitleDisabled) -1 else ps.subtitleTracks.indexOfFirst { it.selected }
                val label = if (curIdx < 0) "轨道 · 关" else "轨道 · ${ps.subtitleTracks[curIdx].label.take(6)}"
                CtlChip(label, lit = curIdx >= 0) {
                    val nextIdx = curIdx + 1
                    if (nextIdx >= ps.subtitleTracks.size) {
                        ps.selectSubtitle(null); nav.toast("已关闭字幕")
                    } else {
                        val tr = ps.subtitleTracks[nextIdx]
                        ps.selectSubtitle(tr); nav.toast("字幕：${tr.label}")
                    }
                }
            }
            CtlChip("搜字幕", emphasized = true) { onSearchOnline() }
            CtlChip("全部设置") { onOpenMore() }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Hint("↑ ↓", "调数值（实时看画面）", 9.sp)
            Hint("← →", "切选项", 9.sp)
            Hint("OK", "复位 / 切换", 9.sp)
            Hint("返回", "完成", 9.sp)
        }
    }
}

/** 底部紧凑倍速条（0.5× ~ 3.0×，按剧记忆） */
@Composable
private fun QuickSpeedBar(ps: PlaySession, onClose: () -> Unit) {
    val nav = LocalNav.current
    val curIdx = PlaybackSpeeds.indexOf(ps.speed)
    val reqs = remember { List(PlaybackSpeeds.ALL.size) { FocusRequester() } }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { reqs[curIdx].requestFocus() } }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Dimens.SafeH, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.glassSurface(14.dp, GlassTone.PANEL).padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            T("倍速", 10.5.sp, Palette.T3, FontWeight.SemiBold, modifier = Modifier.padding(end = 4.dp))
            PlaybackSpeeds.ALL.forEachIndexed { idx, s ->
                val on = kotlin.math.abs(ps.speed - s) < 0.01f
                CtlChip(PlaybackSpeeds.format(s), Modifier.focusRequester(reqs[idx]), lit = on, emphasized = on) {
                    ps.setRate(s)
                    nav.toast("倍速 ${PlaybackSpeeds.format(s)}（本片记忆）")
                    onClose()
                }
            }
        }
    }
}

/** 底部紧凑片头/片尾快调条（一键设当前位置 + ↑↓ ±5s 微调） */
@Composable
private fun QuickSkipBar(ps: PlaySession, onClose: () -> Unit) {
    val nav = LocalNav.current
    val firstReq = remember { FocusRequester() }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { firstReq.requestFocus() } }
    val skip = Store.skipOf(ps.t.id)
    val curSec = (ps.here() / 1000L).toInt()
    val durSec = (ps.durMs / 1000L).toInt()
    val remSec = (durSec - curSec).coerceAtLeast(0)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Dimens.SafeH, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.glassSurface(14.dp, GlassTone.PANEL).padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (curSec in 5..SkipLogic.MAX_SEC) {
                CtlChip("设此处为片头（${fmtTime(curSec)}）", Modifier.focusRequester(firstReq), emphasized = true) {
                    ps.setSkipIntro(curSec); nav.toast("已将 ${fmtTime(curSec)} 设为本剧片头")
                }
            }
            QuickStepChip(
                label = "片头",
                value = SkipLogic.formatSec(skip.introSec),
                modifier = if (curSec !in 5..SkipLogic.MAX_SEC) Modifier.focusRequester(firstReq) else Modifier,
                onDec = { ps.setSkipIntro(SkipLogic.adjust(skip.introSec, -SkipLogic.STEP_SEC)) },
                onInc = { ps.setSkipIntro(SkipLogic.adjust(skip.introSec, SkipLogic.STEP_SEC)) },
                onConfirm = { ps.setSkipIntro(0); nav.toast("已关闭跳过片头") },
            )
            if (durSec > 0 && remSec in 5..SkipLogic.MAX_SEC) {
                CtlChip("设剩余为片尾（${fmtTime(remSec)}）") {
                    ps.setSkipOutro(remSec); nav.toast("已将剩余 ${fmtTime(remSec)} 设为本剧片尾")
                }
            }
            QuickStepChip(
                label = "片尾",
                value = SkipLogic.formatSec(skip.outroSec),
                onDec = { ps.setSkipOutro(SkipLogic.adjust(skip.outroSec, -SkipLogic.STEP_SEC)) },
                onInc = { ps.setSkipOutro(SkipLogic.adjust(skip.outroSec, SkipLogic.STEP_SEC)) },
                onConfirm = { ps.setSkipOutro(0); nav.toast("已关闭跳过片尾") },
            )
            CtlChip("完成") { onClose() }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Hint("↑ ↓", "±5 秒微调", 9.sp)
            Hint("← →", "切选项", 9.sp)
            Hint("OK", "设定 / 清除", 9.sp)
            Hint("返回", "完成", 9.sp)
        }
    }
}

/** 底部快调条里的可微调胶囊：聚焦后按 ↑ 加、↓ 减（方便横向多按钮共存不抢 ←→ 焦点），按 OK 复位 */
@Composable
private fun QuickStepChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onDec: () -> Unit,
    onInc: () -> Unit,
    onConfirm: () -> Unit,
) {
    val keys = modifier.onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (e.key) {
            Key.DirectionUp -> { onInc(); true }
            Key.DirectionDown -> { onDec(); true }
            else -> false
        }
    }
    Focusable(onConfirm, keys, corner = 9.dp, scale = 1.04f, ring = false) { f ->
        Row(
            Modifier
                .heightIn(min = 32.dp)
                .then(if (f) Modifier.focusBubbleSurface(9.dp) else Modifier.background(Color.White.copy(alpha = 0.09f), RoundedCornerShape(9.dp)))
                .padding(horizontal = 11.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val fg = if (f) Palette.Bg else Palette.T1
            T(label, 10.sp, if (f) Palette.Bg.copy(alpha = 0.72f) else Palette.T3, FontWeight.Medium)
            T(value, 11.sp, fg, FontWeight.SemiBold)
            T("↕", 10.sp, fg.copy(alpha = 0.65f))
        }
    }
}

@Composable
private fun CtlChip(text: String, modifier: Modifier = Modifier, lit: Boolean = false, emphasized: Boolean = false, onClick: () -> Unit) {
    Focusable(onClick, modifier, corner = 9.dp, scale = 1.04f, ring = false) { f ->
        val surface = when {
            f -> Modifier.focusBubbleSurface(9.dp)
            emphasized -> Modifier.background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(9.dp))
            else -> Modifier.background(Color.White.copy(alpha = 0.09f), RoundedCornerShape(9.dp))
        }
        Row(
            Modifier.heightIn(min = 32.dp).then(surface).padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (lit) Box(Modifier.size(5.dp).background(if (f) Palette.Bg else Palette.AccentSoft, CircleShape))
            T(
                text, 11.sp,
                when { f -> Palette.Bg; emphasized || lit -> Palette.T1; else -> Palette.T2 },
                if (f || lit || emphasized) FontWeight.SemiBold else FontWeight.Medium,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 播放设置抽屉：线路 / 字幕 / 声音 / 画面，视频不暂停
// ---------------------------------------------------------------------------

private val SHEET_TABS = listOf("线路", "字幕", "声音", "画面")
private val LINE_FILTERS = listOf("全部", "网盘", "直链")

@Composable
private fun LineSheet(
    ps: PlaySession,
    pos: Int,
    prior: String?,
    initialTab: Int = 0,
    autoSearchSubtitle: Boolean = false,
    onFocusRow: (String) -> Unit,
    onClose: () -> Unit,
    onPick: (PlayLine) -> Unit,
) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var tab by remember { mutableIntStateOf(initialTab.coerceIn(0, SHEET_TABS.lastIndex)) }
    var lineFilter by remember { mutableIntStateOf(0) }
    var onlineSubs by remember { mutableStateOf<List<OnlineSubtitle>?>(null) }
    var searchingSubs by remember { mutableStateOf(false) }
    var loadingSubId by remember { mutableStateOf<String?>(null) }
    fun runOnlineSubSearch() {
        if (searchingSubs) return
        searchingSubs = true
        scope.launch {
            onlineSubs = runCatching {
                SubtitleSearch.search(ps.t.name, ps.epNumber, ps.t.isEpisodic, ps.durMs)
            }.getOrDefault(emptyList())
            searchingSubs = false
        }
    }
    LaunchedEffect(autoSearchSubtitle) {
        if (autoSearchSubtitle) {
            tab = 1
            runOnlineSubSearch()
        }
    }
    val first = remember { FocusRequester() }
    val set = ps.set
    val cur = ps.line
    // 复用与 LineBrowser 一致的冻结顺序：已列出的线路不因后台搜源重排跳动，新到达的只追加到末尾
    val frozenKeys = remember { mutableStateListOf<String>().also { ks -> ks += Lines.ordered(set, cur?.key, emptyList()).map { it.key } } }
    LaunchedEffect(set.lines.size, cur?.key) {
        Lines.ordered(set, cur?.key, emptyList()).forEach { if (it.key !in frozenKeys) frozenKeys.add(it.key) }
    }
    val allLines = frozenKeys.mapNotNull { k -> set.lines.firstOrNull { it.key == k } }
    val showFilters = allLines.size > 12
    val panCount = allLines.count { Lines.panOf(it.flag) != null }
    val directCount = allLines.count { it.direct && Lines.panOf(it.flag) == null }
    val lines = when {
        !showFilters || lineFilter == 0 -> allLines
        lineFilter == 1 -> allLines.filter { Lines.panOf(it.flag) != null }
        else -> allLines.filter { it.direct && Lines.panOf(it.flag) == null }
    }
    // 打开时落在上次停的那条线路，没有就是当前线路，再没有才是第一条
    val focusKey = listOf(prior, cur?.key).firstOrNull { k -> k != null && lines.any { it.key == k } } ?: lines.firstOrNull()?.key
    val listState = rememberLazyListState()
    // 打开线路面板就要开始找线路（没开过的话）
    LaunchedEffect(Unit) { ps.discover() }
    LaunchedEffect(Unit) {
        val i = lines.indexOfFirst { it.key == focusKey }
        if (i > 0) runCatching { listState.scrollToItem(i) }
        withFrameNanos { }; runCatching { first.requestFocus() }
    }
    Column(
        Modifier.width(372.dp).fillMaxHeight()
            .glassDrawer()
            .onKeyEvent { e ->
                // 仅在「线路」Tab 且左键无法继续移焦点时收起面板；其余 Tab 保留 ← 用于切 Tab 或步进调节
                if (e.key == Key.DirectionLeft && e.type == KeyEventType.KeyDown) {
                    if (!focus.moveFocus(FocusDirection.Left) && tab == 0) onClose()
                    true
                } else false
            }
            .padding(start = 26.dp, end = 26.dp, top = 30.dp, bottom = 24.dp),
    ) {
        T("播放设置", 19.sp, weight = FontWeight.Bold)
        T(
            cur?.let { "当前：${dev.personal.tv.source.SourceSearch.siteLabel(it.siteName)} · ${it.flag} · 片源「${Sources.name}」" } ?: "片源「${Sources.name}」",
            10.sp, Palette.T3, modifier = Modifier.padding(top = 3.dp),
        )
        Row(Modifier.padding(top = 12.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SHEET_TABS.forEachIndexed { i, s ->
                Chip(s, tab == i, { tab = i }, if (i == 0 && lines.isEmpty()) Modifier.focusRequester(first) else Modifier, size = 10.5.sp, height = 26.dp, onFocus = { tab = i })
            }
        }
        when (tab) {
            0 -> {
                SheetToggle("自动换线路", "解析不出、播放出错或卡住 20 秒，自动换下一条", PlayerPrefs.autoLine) { PlayerPrefs.autoLine = !PlayerPrefs.autoLine }
                if (showFilters) {
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        LINE_FILTERS.forEachIndexed { i, label ->
                            val count = when (i) {
                                1 -> panCount
                                2 -> directCount
                                else -> allLines.size
                            }
                            if (i == 0 || count > 0) {
                                Chip(
                                    "$label $count",
                                    lineFilter == i,
                                    { lineFilter = i },
                                    size = 9.5.sp,
                                    height = 22.dp,
                                    emphasized = true,
                                )
                            }
                        }
                    }
                }
                T(
                    if (allLines.isEmpty() && !set.done) "正在找线路…" else "找到 ${allLines.size} 条线路" + if (!set.done) " · 还在搜 ${set.searched}/${set.total}" else " · ${set.total} 个站点",
                    9.5.sp, Palette.T3, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
                )
                LazyColumn(Modifier.weight(1f), state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(lines, key = { it.key }) { l ->
                        val isCur = l.key == cur?.key
                        val bad = set.failed[l.key]
                        val m = (if (l.key == focusKey) Modifier.focusRequester(first) else Modifier)
                            .onFocusChanged { if (it.hasFocus) onFocusRow(l.key) }
                        val kind = if (l.direct) "直链" else "需解析"
                        SheetRow(
                            "${dev.personal.tv.source.SourceSearch.siteLabel(l.siteName)} · ${l.flag}", bad ?: "${l.episodes.size} ${if (Eps.numeric(l.episodes, ps.t.name, ps.t.isVariety)) "集" else "个"} · $kind" + if (l.remarks.isNotBlank()) " · ${l.remarks.take(14)}" else "",
                            m, dim = bad != null && !isCur,
                            tag = when { isCur -> "当前"; Prefs.rank(l.siteKey) != null -> "优先"; else -> null },
                            onClick = { onPick(l) },
                        ) { fg ->
                            Box(Modifier.size(6.dp).background(when { bad != null -> Palette.Bad; l.direct -> Palette.Douban; else -> Palette.Star }, CircleShape))
                        }
                    }
                }
            }
            1 -> {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SheetSection("字幕轨")
                    if (ps.subtitleTracks.isEmpty()) {
                        T("当前片源未检测到内嵌或外挂字幕", 10.sp, Palette.T3, modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp))
                    } else {
                        val offSelected = ps.subtitleDisabled || ps.subtitleTracks.none { it.selected }
                        SheetRow(
                            "关闭字幕", "隐藏当前视频的所有字幕轨", Modifier,
                            tag = if (offSelected) "当前" else null,
                            onClick = { ps.selectSubtitle(null); nav.toast("已关闭字幕") },
                        ) { fg ->
                            if (offSelected) Icon(Icons.Filled.Check, null, Modifier.size(14.dp), tint = fg)
                        }
                        ps.subtitleTracks.forEach { tr ->
                            val isOn = !ps.subtitleDisabled && tr.selected
                            SheetRow(
                                tr.label, tr.detail, Modifier,
                                tag = if (isOn) "当前" else if (tr.external) "外挂" else null,
                                onClick = { ps.selectSubtitle(tr); nav.toast("字幕：${tr.label}") },
                            ) { fg ->
                                if (isOn) Icon(Icons.Filled.Check, null, Modifier.size(14.dp), tint = fg)
                            }
                        }
                    }
                    SheetSection("在线搜外挂字幕")
                    SheetRow(
                        if (searchingSubs) "正在搜索字幕…" else "搜索「${ps.t.name}」在线字幕",
                        "自动按中文字幕与片长匹配排序，下载后自动转 UTF-8 防乱码",
                        Modifier,
                        onClick = { runOnlineSubSearch() },
                    ) { fg -> T(if (searchingSubs) "…" else "搜", 11.sp, fg, FontWeight.SemiBold) }
                    onlineSubs?.let { hits ->
                        if (hits.isEmpty() && !searchingSubs) {
                            T("未搜到匹配的在线字幕，可用手机「遥控电视 → 推送本地字幕」", 9.5.sp, Palette.T3, modifier = Modifier.padding(horizontal = 13.dp, vertical = 4.dp))
                        } else {
                            hits.take(10).forEach { item ->
                                val busy = loadingSubId == item.id
                                SheetRow(
                                    item.name.take(36),
                                    if (busy) "正在下载并转码挂载…" else item.detail(ps.durMs),
                                    Modifier,
                                    onClick = {
                                        if (loadingSubId != null) return@SheetRow
                                        loadingSubId = item.id
                                        scope.launch {
                                            runCatching { SubtitleSearch.downloadToLocal(ctx, item) }.fold(
                                                { tr ->
                                                    val ok = ps.addExternalSubtitle(tr)
                                                    nav.toast(if (ok) "已加载字幕：${tr.name}" else "当前流未就绪，请稍后再试")
                                                },
                                                { e -> nav.toast("加载失败：${e.message?.take(48)}") },
                                            )
                                            loadingSubId = null
                                        }
                                    },
                                ) { fg -> T(if (busy) "…" else "载入", 10.sp, fg.copy(alpha = 0.8f), FontWeight.SemiBold) }
                            }
                        }
                    }
                    SheetSection("样式与位置（全局记住）")
                    SheetCycleRow(
                        title = "底部位置",
                        sub = "← 贴黑边 · → 抬高（1% 步进）· OK 复位黑边",
                        valueText = SubtitleStyle.formatBottom(Prefs.subBottomPct),
                        onPrev = { Prefs.subBottomPct = SubtitleStyle.clampBottomPct(Prefs.subBottomPct - SubtitleStyle.BOTTOM_STEP) },
                        onNext = { Prefs.subBottomPct = SubtitleStyle.clampBottomPct(Prefs.subBottomPct + SubtitleStyle.BOTTOM_STEP) },
                        onClick = { Prefs.subBottomPct = SubtitleStyle.DEFAULT_BOTTOM_PCT; nav.toast("字幕位置已复位到黑边（2%）") },
                    )
                    SheetCycleRow(
                        title = "字号",
                        sub = "← 缩小 · → 放大 · OK 复位标准",
                        valueText = SubtitleStyle.formatSize(Prefs.subSizePct),
                        onPrev = { Prefs.subSizePct = SubtitleStyle.clampSizePct(Prefs.subSizePct - SubtitleStyle.SIZE_STEP) },
                        onNext = { Prefs.subSizePct = SubtitleStyle.clampSizePct(Prefs.subSizePct + SubtitleStyle.SIZE_STEP) },
                        onClick = { Prefs.subSizePct = SubtitleStyle.DEFAULT_SIZE_PCT; nav.toast("字号已复位（54）") },
                    )
                    SheetCycleRow(
                        title = "外观",
                        sub = "无底描边 / 半透黑底 / 黄字描边",
                        valueText = SubtitleStyle.STYLES.getOrElse(Prefs.subStyle) { SubtitleStyle.STYLES[0] },
                        onPrev = { Prefs.subStyle = (Prefs.subStyle + SubtitleStyle.STYLES.size - 1) % SubtitleStyle.STYLES.size },
                        onNext = { Prefs.subStyle = (Prefs.subStyle + 1) % SubtitleStyle.STYLES.size },
                    )
                    SheetToggle(
                        "保留字幕原样式（ASS）",
                        "开启后保留双语颜色与特效排版；关闭使用统一清晰描边",
                        Prefs.subEmbeddedStyle,
                    ) { Prefs.subEmbeddedStyle = !Prefs.subEmbeddedStyle }
                    SheetSection("时间轴偏移（本剧记住）")
                    SheetCycleRow(
                        title = "字幕同步",
                        sub = "← 提前 0.5s · → 延迟 0.5s · OK 归零",
                        valueText = SubtitleOffset.format(ps.subtitleOffsetMs),
                        onPrev = { ps.shiftSubtitleOffset(-SubtitleOffset.STEP_MS) },
                        onNext = { ps.shiftSubtitleOffset(SubtitleOffset.STEP_MS) },
                        onClick = { ps.setSubtitleOffset(0L); nav.toast("字幕偏移已归零") },
                    )
                }
            }
            2 -> {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (ps.audioTracks.size > 1) {
                        SheetSection("音轨（${ps.audioTracks.size}）")
                        ps.audioTracks.forEach { tr ->
                            SheetRow(
                                tr.label, tr.detail, Modifier,
                                tag = if (tr.selected) "当前" else null,
                                onClick = { ps.selectAudio(tr); nav.toast("音轨：${tr.label} · ${tr.detail}") },
                            ) { fg ->
                                if (tr.selected) Icon(Icons.Filled.Check, null, Modifier.size(14.dp), tint = fg)
                            }
                        }
                    } else if (ps.audioTracks.size == 1) {
                        val tr = ps.audioTracks.first()
                        T(
                            "当前音轨：${tr.label} · ${tr.detail}",
                            10.sp, Palette.T3,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp),
                        )
                    }
                    SheetSection("声音增强")
                    SheetToggle("夜间音量", "压缩响度差：爆炸声不炸，对白不小", PlayerPrefs.nightVolume) { PlayerPrefs.nightVolume = !PlayerPrefs.nightVolume }
                    SheetToggle("线路间音量统一", "换线路、换集时音量保持一致", PlayerPrefs.levelLines) { PlayerPrefs.levelLines = !PlayerPrefs.levelLines }
                    SheetToggle("对白增强", "人声频段略微提亮", PlayerPrefs.dialogBoost) { PlayerPrefs.dialogBoost = !PlayerPrefs.dialogBoost }
                    SheetSection("外接音响 / 功放")
                    SheetToggle(
                        "音频源码直通（跳过 DSP）",
                        "外接回音壁/功放时开启；切换后原地无缝重载播放",
                        PlayerPrefs.audioPassthrough,
                    ) {
                        PlayerPrefs.audioPassthrough = !PlayerPrefs.audioPassthrough
                        ps.recreatePlayerForSettings()
                        nav.toast(if (PlayerPrefs.audioPassthrough) "已开启源码直通（夜间增强由功放接管）" else "已切回内置音频增强")
                    }
                }
            }
            else -> {
                val aspect = ps.aspectMode
                val decodeMode = DecodeMode.of(Prefs.decodeMode)
                val skip = Store.skipOf(ps.t.id)
                val durSec = (ps.durMs / 1000L).toInt()
                val curSec = (ps.here() / 1000L).toInt()
                val remSec = (durSec - curSec).coerceAtLeast(0)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SheetSection("画面比例（本片记住）")
                    SheetCycleRow(
                        title = "本片比例",
                        sub = "← → 或 OK 切换，不影响其它影片",
                        valueText = aspect.label,
                        onPrev = { ps.updateAspectMode(AspectMode.of((aspect.ordinal + AspectMode.entries.size - 1) % AspectMode.entries.size)) },
                        onNext = { ps.updateAspectMode(AspectMode.of((aspect.ordinal + 1) % AspectMode.entries.size)) },
                    )
                    if (aspect.ordinal != Prefs.aspectMode) {
                        SheetRow(
                            "将「${aspect.label}」设为全局默认",
                            "新打开的影片默认沿用该比例",
                            Modifier,
                            onClick = { ps.saveAspectAsDefault(); nav.toast("已将「${aspect.label}」设为默认画面比例") },
                        ) { fg -> T("设为默认", 9.5.sp, fg.copy(alpha = 0.78f), FontWeight.SemiBold) }
                    }
                    SheetSection("解码模式（遇到绿屏/花屏可切软解）")
                    SheetCycleRow(
                        title = "视频解码",
                        sub = "切换后保持当前进度原地重载",
                        valueText = decodeMode.label,
                        onPrev = {
                            Prefs.decodeMode = (Prefs.decodeMode + DecodeMode.entries.size - 1) % DecodeMode.entries.size
                            ps.recreatePlayerForSettings()
                            nav.toast("已切换为${DecodeMode.of(Prefs.decodeMode).label}")
                        },
                        onNext = {
                            Prefs.decodeMode = (Prefs.decodeMode + 1) % DecodeMode.entries.size
                            ps.recreatePlayerForSettings()
                            nav.toast("已切换为${DecodeMode.of(Prefs.decodeMode).label}")
                        },
                    )
                    if (ps.t.isEpisodic) {
                        SheetSection("片头 / 片尾跳过（本剧记忆 · ±5s 微调）")
                        SheetCycleRow(
                            title = "跳过片头",
                            sub = "← 减 5s · → 加 5s · OK 归零关闭",
                            valueText = SkipLogic.formatSec(skip.introSec),
                            onPrev = { ps.setSkipIntro(SkipLogic.adjust(skip.introSec, -SkipLogic.STEP_SEC)) },
                            onNext = { ps.setSkipIntro(SkipLogic.adjust(skip.introSec, SkipLogic.STEP_SEC)) },
                            onClick = { ps.setSkipIntro(0); nav.toast("已关闭跳过片头") },
                        )
                        if (curSec in 5..SkipLogic.MAX_SEC) {
                            SheetRow(
                                "将当前位置设为片头",
                                "当前 ${fmtTime(curSec)} · 后续剧集自动跳到这里",
                                Modifier,
                                onClick = { ps.setSkipIntro(curSec); nav.toast("已将 ${fmtTime(curSec)} 设为本剧片头") },
                            ) { fg -> T("设为片头", 9.5.sp, fg.copy(alpha = 0.78f), FontWeight.SemiBold) }
                        }
                        SheetCycleRow(
                            title = "跳过片尾",
                            sub = "← 减 5s · → 加 5s · OK 归零关闭",
                            valueText = SkipLogic.formatSec(skip.outroSec),
                            onPrev = { ps.setSkipOutro(SkipLogic.adjust(skip.outroSec, -SkipLogic.STEP_SEC)) },
                            onNext = { ps.setSkipOutro(SkipLogic.adjust(skip.outroSec, SkipLogic.STEP_SEC)) },
                            onClick = { ps.setSkipOutro(0); nav.toast("已关闭跳过片尾") },
                        )
                        if (durSec > 0 && remSec in 5..SkipLogic.MAX_SEC) {
                            SheetRow(
                                "将当前剩余设为片尾",
                                "剩余 ${fmtTime(remSec)} · 后续剧集剩这么多自动切集",
                                Modifier,
                                onClick = { ps.setSkipOutro(remSec); nav.toast("已将剩余 ${fmtTime(remSec)} 设为本剧片尾") },
                            ) { fg -> T("设为片尾", 9.5.sp, fg.copy(alpha = 0.78f), FontWeight.SemiBold) }
                        }
                    }
                    SheetSection("外部播放器")
                    SheetRow(
                        "用外部播放器打开",
                        if (ps.currentPlayUrl != null) "调用本机 MX / VLC / Kodi / Nova 播放当前流" else "等待解析出播放地址后可用",
                        Modifier,
                        dim = ps.currentPlayUrl == null,
                        onClick = {
                            if (ps.currentPlayUrl == null) {
                                nav.toast("还没有解析出播放地址")
                            } else if (!ps.openExternal(ctx)) {
                                nav.toast("未检测到可用的外部播放器（如 MX / VLC / Kodi / Nova）")
                            }
                        },
                    ) { fg -> T("›", 15.sp, fg) }
                }
            }
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val okHint = when (tab) {
                0 -> if (pos > 0) "切换，从 ${fmtTime(pos)} 继续" else "切换"
                1 -> "选轨 / 切换 / 归零"
                2 -> "选音轨 / 切换开关"
                else -> "切换 / 设定"
            }
            Hint("OK", okHint, 9.5.sp)
            Hint(if (tab == 0) "◀" else "返回", "收起", 9.5.sp)
        }
    }
}

@Composable
private fun SheetSection(text: String) {
    T(text, 9.5.sp, Palette.T3, FontWeight.SemiBold, modifier = Modifier.padding(start = 13.dp, top = 8.dp, bottom = 3.dp))
}

@Composable
private fun SheetCycleRow(
    title: String,
    sub: String,
    valueText: String,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClick: () -> Unit = onNext,
) {
    val keys = Modifier.onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (e.key) {
            Key.DirectionLeft -> { onPrev(); true }
            Key.DirectionRight -> { onNext(); true }
            else -> false
        }
    }
    SheetRow(title, sub, keys, onClick = onClick) { fg ->
        T("‹", 13.sp, fg.copy(alpha = 0.65f))
        T(valueText, 11.sp, fg, FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 4.dp))
        T("›", 13.sp, fg.copy(alpha = 0.65f))
    }
}

@Composable
private fun SheetRow(
    title: String, sub: String, modifier: Modifier, dim: Boolean = false, tag: String? = null,
    onClick: () -> Unit, trailing: @Composable (Color) -> Unit,
) {
    Focusable(onClick, modifier.fillMaxWidth().padding(vertical = 1.dp), corner = 10.dp, scale = 1.025f, ring = false) { f ->
        val fg = if (f) Palette.Bg else Palette.T1
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).then(if (f) Modifier.focusBubbleSurface(10.dp) else Modifier)
                .padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    T(title, 12.5.sp, if (dim && !f) Palette.T3 else fg, FontWeight.SemiBold)
                    tag?.let {
                        StatusBadge(
                            it,
                            if (it == "当前") BadgeTone.POSITIVE else BadgeTone.ACCENT,
                            onLight = f,
                            fontSize = 8.sp,
                            horizontalPadding = 5.dp,
                            verticalPadding = 1.dp,
                        )
                    }
                }
                T(sub, 9.sp, if (f) Palette.Bg.copy(alpha = 0.6f) else Palette.T3, lines = 2)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) { trailing(fg) }
        }
    }
}

@Composable
private fun SheetToggle(title: String, sub: String, on: Boolean, toggle: () -> Unit) {
    SheetRow(title, sub, Modifier, onClick = toggle) { fg -> Toggle(on, onLight = fg == Palette.Bg) }
}
