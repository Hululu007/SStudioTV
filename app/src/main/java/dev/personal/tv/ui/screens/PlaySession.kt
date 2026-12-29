package dev.personal.tv.ui.screens

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import dev.personal.tv.media.AspectMode
import dev.personal.tv.media.DecodeMode
import dev.personal.tv.media.ExternalPlayer
import dev.personal.tv.media.MediaStats
import dev.personal.tv.media.SkipLogic
import dev.personal.tv.media.SubtitleOffset
import dev.personal.tv.media.TrackChoice
import dev.personal.tv.media.TrackHelper
import dev.personal.tv.source.SubtitleTrack
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.common.C
import androidx.media3.common.PriorityTaskManager
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.exoplayer.dash.offline.DashDownloader
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.hls.offline.HlsDownloader
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.ProgressiveDownloader
import dev.personal.tv.media.Downloads
import dev.personal.tv.media.MediaCache
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoDecoderException
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import dev.personal.tv.audio.AudioFx
import dev.personal.tv.data.Prefs
import dev.personal.tv.data.Progress
import dev.personal.tv.data.ResumeRef
import dev.personal.tv.data.Store
import dev.personal.tv.data.Title
import dev.personal.tv.source.ColdResume
import dev.personal.tv.source.Episode
import dev.personal.tv.source.Eps
import dev.personal.tv.source.LineSet
import dev.personal.tv.source.Lines
import dev.personal.tv.source.Net
import dev.personal.tv.source.Parser
import dev.personal.tv.source.PlayInfo
import dev.personal.tv.source.PlayLine
import dev.personal.tv.source.Sites
import dev.personal.tv.source.Sources
import dev.personal.tv.source.TvConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request

/**
 * 一次播放：选线路 → 站点给地址 → 需要的话网页解析/嗅探 → Media3 播放。
 * 线路按「上次能播的 → 直链 → 普通网页 → VIP 网页」试；解析失败、播放出错、卡住 20 秒，自动换下一条（可关）。
 */
@OptIn(UnstableApi::class)
class PlaySession(
    private val ctx: Context, val t: Title, startEp: Int, startName: String?, private val scope: CoroutineScope,
    /** 界面（线路面板、路由）指定的线路：先放这一条、按它的分集放 [startEp] / [startName]，排在下载和上次的线路前面；播不了再按平常的顺序换 */
    selected: PlayLine? = null,
    /** 登录后回到播放页：接着从这个位置放（毫秒），-1 = 照常按观看记录 */
    private val resumeAtMs: Long = -1,
) {
    private val TAG = "Play"
    // 耳机、蓝牙音箱断开时暂停，不突然从电视喇叭外放
    // 和后台下载共用优先级：播放器加载时后台下载先让路
    // 只对本次播放地址跳过一个已实际报错的解码器；切集、换地址后恢复系统原顺序。
    @Volatile private var failedDecoder: String? = null
    private val selector = MediaCodecSelector { mime, secure, tunnel ->
        val all = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunnel)
        val skip = failedDecoder
        val filtered = if (skip == null) all else all.filterNot { it.name == skip }.ifEmpty { all }
        if (DecodeMode.of(Prefs.decodeMode) == DecodeMode.SOFTWARE && mime.startsWith("video/")) {
            val (sw, hw) = filtered.partition { it.softwareOnly || TrackHelper.isSoftwareDecoderName(it.name) }
            if (sw.isNotEmpty()) sw + hw else filtered
        } else {
            filtered
        }
    }
    private val initialPref = Store.playPrefOf(t.id)

    /** 字幕时间轴偏移（毫秒，正=延迟，负=提前），按剧记忆，同剧切集自动延续 */
    @Volatile private var subOffsetRawMs: Long = initialPref.subOffsetMs
    var subtitleOffsetMs by mutableLongStateOf(initialPref.subOffsetMs)
        private set

    /** 本片画面比例（按剧记忆，未单独设过则沿用全局默认 Prefs.aspectMode） */
    var aspectMode by mutableStateOf(AspectMode.of(initialPref.aspectMode ?: Prefs.aspectMode))
        private set

    /** 全屏独立 SubtitleView 消费的实时字幕条目（脱离 PlayerView 画框，可落入宽银幕黑边） */
    var cues by mutableStateOf<List<Cue>>(emptyList())
        private set

    /** 播放控制栏顶部实时媒体信息（分辨率 / 编码 / HDR / 音轨 / 软硬解） */
    var mediaStats by mutableStateOf<MediaStats?>(null)
        private set
    private var activeVideoDecoderName: String? = null
    private var activeVideoIsSoftware: Boolean? = null

    /** 当前正在运行的 ExoPlayer（切换解码策略或音频源码直通时会先释放旧实例再原地重建） */
    var player by mutableStateOf(buildExoPlayer())
        private set

    private fun buildExoPlayer(): ExoPlayer = ExoPlayer.Builder(
        ctx,
        AudioFx.renderers(ctx, selector, subtitleOffsetMs = { subOffsetRawMs }, audioPassthrough = AudioFx.passthrough),
    )
        .setLoadControl(MediaCache.loadControl())
        .setSeekParameters(MediaCache.seekParameters)
        .setAudioAttributes(MediaCache.audioAttributes, true)
        .setHandleAudioBecomingNoisy(true)
        .build().apply {
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setPreferredTextLanguages(*TrackHelper.PREFERRED_TEXT_LANGS)
                .build()
            attachPlayerListeners(this)
        }

    /** 当前媒体检测到的字幕轨与音轨列表（由 onTracksChanged 实时刷新） */
    var subtitleTracks by mutableStateOf<List<TrackChoice>>(emptyList())
        private set
    var subtitleDisabled by mutableStateOf(false)
        private set
    var audioTracks by mutableStateOf<List<TrackChoice>>(emptyList())
        private set
    private var currentExternalSubLabels: Set<String> = emptySet()
    /** 用户在线搜索或手机推送的动态外挂字幕（随当前集生效） */
    private val userAddedSubs = ArrayList<SubtitleTrack>()
    private var pendingSelectSubLabel: String? = null
    /** 最近一次起播的流信息 / 本地下载项，用于动态挂载外挂字幕与软硬解/直通热重建 */
    private var lastPlayInfo: PlayInfo? = null
    private var lastLocalPair: Pair<Downloads.Meta, Download>? = null

    /** 最近一次解析出的播放地址与请求头（供外部播放器逃生舱使用） */
    var currentPlayUrl by mutableStateOf<String?>(null)
        private set
    private var currentPlayHeaders: Map<String, String> = emptyMap()

    /** 片头/片尾防循环保护：本集已触发或用户手动拖回片头/片尾区后，本集不再反复强跳 */
    private var introHandled = false
    private var outroHandled = false
    /**
     * 这部片的线路。线路搜索是懒的：冷启动续播命中、或者界面指定了线路能播的时候不搜（见 [discover]）；
     * 沿用详情页已经搜过的（有就拿来用，不新开搜索）。没发现之前是个只放已知线路的空集。
     * 断网时一条没搜到，重试时换成重新搜的（已知的线路、失败记录带过去，见 [discover]）。
     */
    var set: LineSet by mutableStateOf(Lines.get(t.id) ?: LineSet(t.id, t.name))
        private set
    /** 线路搜索开过没有（开过 = [set] 是 [Lines] 里登记的那个，界面可以放心显示「找到 N 条」） */
    var discovered by mutableStateOf(false)
        private set

    /** 第几集：当前线路里的序号，从 1 开始 */
    var ep by mutableIntStateOf(startEp)
        private set
    /** 这一集在线路里的名字。换线路时按名字找同一集（综艺的上下期、加更，序号各站不一样） */
    var epName by mutableStateOf(startName)
        private set
    var line by mutableStateOf<PlayLine?>(null)
        private set
    /** 画面中间的提示（找线路、解析、缓冲），null = 正常播放 */
    var status by mutableStateOf<String?>("正在找线路…")
        private set
    /** 彻底播不了 */
    var fail by mutableStateOf<String?>(null)
        private set
    /** 用户想让它播（缓冲时也算在播），按钮和暂停图标看这个 */
    var playing by mutableStateOf(false)
        private set
    var posMs by mutableLongStateOf(0L)
        private set
    var durMs by mutableLongStateOf(0L)
        private set
    var speed by mutableFloatStateOf(initialPref.speed ?: 1f)
        private set
    /** 换线时给界面的提示 */
    var notice by mutableStateOf<String?>(null)
    /** 现在在哪一步：找线路、解析、首次缓冲、在播。加载时给界面算「已等几秒」「几秒后换线」 */
    enum class Phase { FIND, RESOLVE, BUFFER, PLAY }
    var phase by mutableStateOf(Phase.FIND)
        private set
    /** 这一步开始的时间 */
    private var phaseAt by mutableLongStateOf(System.currentTimeMillis())
    /** 每 0.5 秒走一下，让界面上的秒数、速度跟着刷新 */
    var now by mutableLongStateOf(System.currentTimeMillis())
        private set
    /** 下载速度（字节 / 秒），平滑过的 */
    var rate by mutableLongStateOf(0L)
        private set
    private val bytes = java.util.concurrent.atomic.AtomicLong()
    /** 数播放器从网上拿了多少字节，算下载速度 */
    private val meter = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, n: Int) { if (isNetwork) bytes.addAndGet(n.toLong()) }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    }
    /** 这次是用户在线路面板里点的那一条：播不了就停，不自动换 */
    private var manual = false
    /** 手动换线失败前的原状态快照：避免选到坏线路后把原有已播线路和集数信息冲坏 */
    private data class SwitchSnapshot(val line: PlayLine?, val ep: Int, val epName: String?, val pinned: Boolean)
    private var switchPrev: SwitchSnapshot? = null
    /** 最近一次手动换线失败的线路（按「重试」时优先重测它） */
    private var lastManualTarget: PlayLine? = null
    private fun enter(p: Phase) { phase = p; phaseAt = System.currentTimeMillis() }

    /** 播放器状态（Player.STATE_*） */
    var state by mutableIntStateOf(Player.STATE_IDLE)
        private set
    /** 连着自动放了好几集、很久没人按遥控器：停下来问一句「还在看吗」 */
    var askContinue by mutableStateOf(false)
        private set
    /** 真正自然播完（STATE_ENDED）且没有下一集可连播：用于结束态引导移出继续观看或重播（播放进行中永不为 true） */
    var endedFinal by mutableStateOf(false)
        private set
    /** 用户在结束态主动选择「移出继续观看并返回」后，释放播放器时禁止 save() 覆盖复活记录 */
    private var skipSaveOnRelease = false

    /** 真的在出画面（含缓冲）：保持亮屏只看这个。播完、出错、停下来问的时候让电视自己进屏保 */
    val awake get() = playing && (state == Player.STATE_READY || state == Player.STATE_BUFFERING) && fail == null && !askContinue && !endedFinal

    private var cfg: TvConfig? = null
    private var job: Job? = null
    private var tickJob: Job? = null
    private var rendered = false
    private var ready: CompletableDeferred<Boolean>? = null
    private var startupVideoError = false
    /** 最近一次播到一半触发同线路自愈的时间（45 秒内最多自愈一次，避免死循环） */
    private var lastSameLineRetryAt = 0L
    private val tried = HashSet<String>()
    private var bufferingSince = 0L
    /** 当前线路是用户手动选的 */
    private var pinned = false
    /** 暂停的时间（0 = 没暂停）；暂停太久再播，播放地址可能过期了，重新解析 */
    private var pausedAt = 0L
    /** 退到后台时停掉播放器（放掉解码器），记下位置，回来按 OK 从这里重新解析 */
    private var resumeMs = -1L
    /**
     * 看到哪儿了：开始一次播放时是打算从哪儿放，出画面以后跟着播放器走。
     * 还在找线路、解析时播放器里是空的（位置是 0），换线、重试、自动换线都按这个，进度不丢。
     */
    private var wantMs by mutableLongStateOf(0L)
    /** 连着自动放了几集、最后一次按遥控器的时间 */
    private var autoPlays = 0
    private var lastTouch = System.currentTimeMillis()

    /** 预缓存进度（「本集 40%」「下一集 12%」「下一集已缓存好」），没在预缓存 = null */
    var prefetchText by mutableStateOf<String?>(null)
        private set
    private var prefetchJob: Job? = null
    /** 这一集已经顺利播了多久：播够 15 秒再开始预缓存，别跟起播抢网速 */
    private var playedMs = 0L
    /** 预缓存时解析好的下一集地址：真放下一集时直接用（同一个地址才能用上缓存） */
    private class Pre(val lineKey: String, val epUrl: String, val info: PlayInfo, val at: Long)
    private var pre: Pre? = null
    /** 当前在播的地址的请求头（预缓存要带上） */
    private var curHeaders: Map<String, String> = emptyMap()
    /** 本地下载好的集，做成一条「线路」；没有下载 = null */
    private var local: PlayLine? = null
    /** 界面指定的线路（还没起播成功、也没失败过）：本地下载排在它后面。播成功、或者失败过就清掉 */
    private var sel: PlayLine? = selected
    /** 冷启动续播：上次成功的站点 + 详情 id，只在第一次起播用一次（见 [ColdResume]） */
    private var cold: ResumeRef? = null
    /** 当前这条线路是用哪份片源配置找到的（存冷启动线索按它、不按现在的全局片源；换了片源以后存出去的线索才不会对不上）；本地 = null */
    private var lineCfgUrl: String? = null
    /** 自己放进线路集的线路（不是搜出来的）：搬线路集时跟着走 */
    private val adopted = HashSet<String>()
    private val localDl = HashMap<String, Pair<Downloads.Meta, Download>>()

    /** 已经释放（退出播放页后，防止局域网联动继续读取或操控已释放的 ExoPlayer） */
    @Volatile var released: Boolean = false
        private set

    /** 当前线路的集数（没线路时按豆瓣） */
    val episodeCount get() = line?.episodes?.size ?: maxOf(t.airedEps, 1)

    private fun attachPlayerListeners(p: ExoPlayer) {
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                if (p !== player) return
                activeVideoDecoderName = decoderName
                activeVideoIsSoftware = TrackHelper.isSoftwareDecoderName(decoderName)
                refreshMediaStats(p)
            }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: androidx.media3.common.Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
            ) {
                if (p !== player) return
                refreshMediaStats(p)
            }

            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: androidx.media3.common.Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
            ) {
                if (p !== player) return
                refreshMediaStats(p)
            }
        })
        p.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (p !== player) return
                rendered = true
                refreshMediaStats(p)
            }
            override fun onCues(cueGroup: CueGroup) {
                if (p !== player) return
                cues = cueGroup.cues
            }
            override fun onTracksChanged(tracks: Tracks) {
                if (p !== player) return
                refreshTracks(tracks)
                refreshMediaStats(p)
                val wantLabel = pendingSelectSubLabel
                if (wantLabel != null) {
                    val hit = subtitleTracks.lastOrNull { it.label == wantLabel }
                    if (hit != null) {
                        pendingSelectSubLabel = null
                        selectSubtitle(hit)
                    }
                }
            }
            override fun onPlaybackStateChanged(s: Int) {
                if (p !== player) return
                state = s
                when (s) {
                    Player.STATE_READY -> { ready?.complete(true); bufferingSince = 0; if (status == "缓冲中…") status = null }
                    Player.STATE_BUFFERING -> { if (bufferingSince == 0L && p.playWhenReady) bufferingSince = System.currentTimeMillis() }
                    Player.STATE_ENDED -> onEnded()
                }
            }
            override fun onPlayWhenReadyChanged(pw: Boolean, reason: Int) {
                if (p !== player) return
                playing = pw
                pausedAt = if (pw) 0 else System.currentTimeMillis()
                // 暂停时不算卡住；接着播还在缓冲的，从现在重新计时
                bufferingSince = if (pw && p.playbackState == Player.STATE_BUFFERING) System.currentTimeMillis() else 0
            }
            override fun onPlayerError(e: PlaybackException) {
                if (p !== player) return
                Log.w(TAG, "error ${line?.key}", e)
                // Media3 自带的 fallback 只处理初始化失败。解码第一批帧时失败也可以同源换解码器。
                val decoder = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<MediaCodecVideoDecoderException>()
                    .firstOrNull()?.codecInfo
                if (decoder != null && failedDecoder == null && (e as? ExoPlaybackException)?.rendererFormat?.drmInitData == null &&
                    runCatching { MediaCodecSelector.DEFAULT.getDecoderInfos(decoder.mimeType, decoder.secure, decoder.tunneling)
                        .any { it.name != decoder.name } }.getOrDefault(false)) {
                    failedDecoder = decoder.name
                    Log.i(TAG, "同源重试：跳过解码器 ${decoder.name}")
                    p.prepare()
                    return
                }
                val r = ready
                if (r != null && r.isActive) {
                    startupVideoError = e is ExoPlaybackException && e.rendererFormat?.sampleMimeType?.startsWith("video/") == true &&
                        e.errorCode in setOf(PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
                    r.complete(false)
                    return
                }
                // 断网不是线路的错：别把好线路一条条记成失败，等网络好了按 OK 重试
                if (!Lines.online(ctx)) { p.stop(); status = null; fail = "网络断了。网络好了按 OK 重试"; return }
                // 播到一半遇到瞬断或 30 分钟签名过期（403/410）：先在原线路自愈一次，避免直接丢掉好线路切到差源
                val curLine = line
                val nowMs = System.currentTimeMillis()
                if (phase == Phase.PLAY && rendered && curLine != null && curLine.siteKey != LOCAL &&
                    nowMs - lastSameLineRetryAt >= SAME_LINE_RETRY_COOLDOWN_MS
                ) {
                    val httpCode = generateSequence<Throwable>(e) { it.cause }
                        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                        .firstOrNull()?.responseCode
                    when (classifyRecovery(e.errorCode, httpCode)) {
                        RecoveryAction.RE_RESOLVE -> {
                            lastSameLineRetryAt = nowMs
                            val pos = here()
                            Log.i(TAG, "同线路刷新过期链接 ${curLine.key} (http=$httpCode) @ ${pos / 1000}s")
                            notice = "链接过期，正在刷新当前线路…"
                            tried.remove(curLine.key)
                            start(ep, pos, curLine.key, first = curLine)
                            return
                        }
                        RecoveryAction.RETRY_IN_PLACE -> {
                            lastSameLineRetryAt = nowMs
                            val pos = here()
                            Log.i(TAG, "同线路瞬断重试 ${curLine.key} (${e.errorCodeName}) @ ${pos / 1000}s")
                            p.seekTo(pos)
                            p.prepare()
                            p.playWhenReady = !hidden
                            return
                        }
                        RecoveryAction.FAILOVER -> {}
                    }
                }
                failover("播放出错（${e.errorCodeName}）")
            }
        })
    }

    init {
        current = java.lang.ref.WeakReference(this)
        val prev = Store.progress[t.id]
        // 进度只对「同一集」有效：不是同一集（换了集、换了线路里的位置）一律从头，不拿别的集的位置
        val same = ColdResume.sameEpisode(prev, startEp, startName, t.name)
        if (same && startName == null) epName = prev!!.epName
        val startMs = resumeAtMs.takeIf { it >= 0 } ?: ColdResume.startMs(prev, startEp, startName, t.name)
        if (selected != null) {
            // 界面指定了线路：先用它。放进线路集里（线路面板看得到、换线时算一条），本地下载和冷启动记录都排在后面
            adopt(selected)
            pinned = true
            start(startEp, startMs, selected.key, first = selected)
        } else {
            if (prev?.resume != null) {
                if (same) cold = prev.resume
                else if (startName != null && prev.nextName == startName) {
                    // 首页/详情直接进下一集时复用上次站点详情入口，仍会在新目录里精确匹配这一集。
                    cold = prev.resume.copy(epName = startName, epIdx = startEp)
                }
            }
            // 继续观看：上次在哪条线路看的就先用哪条（排在优先站点前面），那条播不了才换
            pinned = prev?.line != null
            start(startEp, startMs, prev?.line)
        }
        tickJob = scope.launch {
            var tick = 0
            while (true) {
                delay(500)
                val b = bytes.getAndSet(0) * 2
                rate = if (rate == 0L) b else (rate + b) / 2
                now = System.currentTimeMillis()
                // 停掉（退到后台）以后时长读不到了，留着停之前的
                if (player.playbackState != Player.STATE_IDLE) {
                    posMs = player.currentPosition
                    durMs = player.duration.coerceAtLeast(0)
                    if (phase == Phase.PLAY) {
                        wantMs = posMs
                        checkAutoSkip()
                    }
                }
                // 播放中途卡住太久也算这条线路不行
                if (status == null && !hidden && player.playWhenReady && bufferingSince > 0 && player.playbackState == Player.STATE_BUFFERING &&
                    System.currentTimeMillis() - bufferingSince > STALL_S * 1000L
                ) { bufferingSince = 0; failover("卡住超过 20 秒") }
                if (++tick % 20 == 0 && player.isPlaying) save()
                if (player.isPlaying) playedMs += 500
                // 播放器缺缓冲（在找线路、起播、缓冲不到 15 秒）时，预缓存和下载先停，网速全给播放
                val ahead = player.bufferedPosition - player.currentPosition
                val starving = fail == null && !hidden && when (phase) {
                    Phase.FIND -> false
                    Phase.RESOLVE, Phase.BUFFER -> true
                    Phase.PLAY -> player.playWhenReady && player.playbackState != Player.STATE_ENDED &&
                        ahead < (if (hungry) 25_000 else 15_000)
                }
                if (starving != hungry) { hungry = starving; MediaCache.playerHungry(this@PlaySession, starving) }
                if (prefetchJob == null && phase == Phase.PLAY && playedMs >= 15_000 && Prefs.precache && !hidden &&
                    line?.siteKey != LOCAL && !MediaCache.metered()
                ) prefetchJob = scope.launch { prefetch() }
            }
        }
    }

    /** 从头开始（换集、手动换线、自动换线都走这里）。[first]：先试这一条，不行再按平常的顺序换 */
    private fun start(ep: Int, startMs: Long, prefer: String?, only: PlayLine? = null, first: PlayLine? = null) {
        job?.cancel()
        stopPrefetch()
        // 同步结束旧的起播等待，避免快速切集/换线时旧回调竞态污染新会话
        ready?.complete(false)
        ready = null
        // 先停掉旧流，避免找线路期间旧视频继续播、触发 onEnded/onPlayerError 或回写旧进度覆盖新剧集
        if (player.playbackState != Player.STATE_IDLE) {
            player.stop()
            player.clearMediaItems()
        }
        bufferingSince = 0
        this.ep = ep
        wantMs = startMs
        posMs = startMs
        durMs = 0L
        Log.i(TAG, "start 第 $ep 集 · 从 ${startMs / 1000}s · 先试 ${only?.key ?: first?.key ?: prefer}${if (pinned) "（固定）" else ""}")
        enter(Phase.FIND)
        manual = only != null
        fail = null
        loginLine = null
        askContinue = false
        endedFinal = false
        skipSaveOnRelease = false
        resumeMs = -1
        introHandled = startMs > 10_000L // 续播进来的不强跳片头
        outroHandled = false
        subtitleTracks = emptyList()
        audioTracks = emptyList()
        cues = emptyList()
        mediaStats = null
        activeVideoDecoderName = null
        activeVideoIsSoftware = null
        currentExternalSubLabels = emptySet()
        userAddedSubs.clear()
        pendingSelectSubLabel = null
        lastPlayInfo = null
        lastLocalPair = null
        job = scope.launch { run(startMs, prefer, only, first) }
    }

    /**
     * 换集。[name] 不为 null：当前线路里的第 [n] 个、名字是 [name]（按名字选的）；
     * 为 null：第 [n] 集（按豆瓣集数选的，到线路里按名字里的数字找）。
     */
    fun playEpisode(n: Int, name: String?) {
        if (fail == null && (if (name != null) name == epName && n == ep else n == epNumber)) return
        save()
        switchPrev = null
        lastManualTarget = null
        tried.clear()
        cold = null; sel = null
        epName = name
        start(n, 0, line?.key)
    }

    fun playNext() {
        val n = nextName ?: return
        val i = line?.episodes?.indexOfFirst { it.name == n } ?: -1
        playEpisode(if (i >= 0) i + 1 else ep + 1, n)
    }

    fun playPrev(): Boolean {
        val eps = line?.episodes
        if (!eps.isNullOrEmpty()) {
            val cur = (ep - 1).takeIf { it in eps.indices && (epName == null || eps[it].name == epName) }
                ?: epName?.let { n -> eps.indexOfFirst { it.name == n } }?.takeIf { it >= 0 }
                ?: (ep - 1)
            val prevIdx = cur - 1
            if (prevIdx >= 0) {
                playEpisode(prevIdx + 1, eps[prevIdx].name)
                return true
            }
            return false
        } else if (ep > 1) {
            playEpisode(ep - 1, null)
            return true
        }
        return false
    }

    /** 当前线路的分集按序号显示（电视剧）；false = 按名字（综艺）；还没线路 = null */
    val numericLine: Boolean? get() = line?.let { Eps.numeric(it.episodes, t.name, t.isVariety) }

    /** 名字里的集数（按序号的线路）；按名字的线路没有 */
    private val nameNumber: Int? get() = epName?.takeIf { numericLine != false }?.let { Eps.number(it, t.name) }

    /** 这一集是第几集（名字里的数字）；名字不是序号的就是线路里的位置 */
    val epNumber: Int get() = nameNumber ?: ep

    /** 「第 3 集」或者「11.01 上」 */
    fun epText(name: String? = epName, idx: Int = epNumber) = Eps.text(name, idx, t.name, numericLine)

    private var nextNameCacheKey: String? = null
    private var nextNameCacheVal: String? = null

    /**
     * 下一集的名字，没有就是 null。按序号的线路找「第 n+1 集」，按名字的是后面第一个正片（都跳过花絮、预告）。
     * 当前线路没有（这个站缺这一集、还没更新）就到别的线路里找，播的时候自动换过去。
     * 按当前线路、集名与线路集状态缓存，避免播放页每 500ms 重组时反复在主线程全量排序扫描。
     */
    val nextName: String? get() {
        val n = epName ?: return null
        val l = line ?: return null
        val cacheKey = "${l.key}|$n|${set.lines.size}|${set.failed.size}|${l.episodes.size}"
        if (cacheKey == nextNameCacheKey) return nextNameCacheVal
        val computed = computeNextName(l, n)
        nextNameCacheKey = cacheKey
        nextNameCacheVal = computed
        return computed
    }

    private fun computeNextName(l: PlayLine, n: String): String? {
        Eps.nextIndex(l.episodes, n, t.name, numericLine ?: true).takeIf { it >= 0 }?.let { return l.episodes[it].name }
        for (o in Lines.ordered(set, l.key, emptyList())) {
            if (o.key == l.key) continue
            val i = Eps.nextIndex(o.episodes, n, t.name, Eps.numeric(o.episodes, t.name, t.isVariety))
            if (i >= 0) return o.episodes[i].name
        }
        return null
    }

    /** 「下一集 · 第 4 集」「下一集 · 03.17 上」 */
    fun nextText(n: String) = Eps.text(n, Eps.number(n, t.name) ?: (epNumber + 1), t.name, numericLine)

    /**
     * 这一集在某条线路里是第几个（1 开始），找不到 = null。
     * 有名字先按名字找；名字是序号的按数字找（线路里夹着「陪看」「彩蛋」时位置会错开）；
     * 按日期 / 期数分的线路找不到同名的就是没有，不按位置凑。
     */
    private fun indexIn(l: PlayLine): Int? = ColdResume.indexIn(l.episodes, ep, epName, line?.episodes?.size ?: 1, t)

    /**
     * 开始找线路（没开过才开；[force] = 重新搜）。线路面板打开、续播和指定线路都没放成的时候调用。
     * 换新的线路集时，已经在用的线路（冷启动取到的、界面指定的、正在播的）和它们的失败记录搬过去，
     * 不然搜索结果里没有它们，当前线路、「线路」面板和指定线路的优先都会丢。
     */
    fun discover(force: Boolean = false) {
        if (discovered && !force) return
        discovered = true
        val old = set
        val fresh = Lines.find(ctx, t, force)
        if (fresh !== old) {
            val keep = HashSet<String>()
            (listOfNotNull(line, sel) + old.lines.filter { it.key in adopted }).forEach { l ->
                if (l.siteKey != LOCAL) { Lines.adopt(fresh, l); keep += l.key }
            }
            old.failed.forEach { (k, v) -> if (k in keep && !fresh.failed.containsKey(k)) fresh.failed[k] = v }
            set = fresh
        }
    }
    private fun adopt(l: PlayLine) { adopted += l.key; Lines.adopt(set, l) }

    fun switchLine(l: PlayLine) {
        if (l.key == line?.key && fail == null) return
        // 仅在当前没有未恢复的快照时记录原状态，连续尝试多条坏源仍保留最初可用的线路/集数
        if (switchPrev == null) {
            switchPrev = SwitchSnapshot(line, ep, epName, pinned)
        }
        lastManualTarget = l
        tried.clear()
        cold = null; sel = null
        set.failed.remove(l.key)
        pinned = true
        start(ep, here(), l.key, only = l)
    }

    private fun restoreSwitchSnapshot() {
        val snap = switchPrev ?: return
        line = snap.line
        ep = snap.ep
        epName = snap.epName
        pinned = snap.pinned
    }

    /** 现在看到哪儿：出画面了就是播放器的位置，还在找线路、解析（播放器里是空的）就是这次打算从哪儿放 */
    fun here(): Long =
        if (phase == Phase.PLAY && player.playbackState != Player.STATE_IDLE) player.currentPosition.coerceAtLeast(0) else wantMs

    /** App 在后台（主页键、屏保）：正在找线路、解析的，加载好了也先别播 */
    private var hidden = false
    /** 播放器缺缓冲，后台下载在让路 */
    private var hungry = false

    /**
     * 退到后台：已经在播的停掉播放器（不在后台出声，也把硬件解码器让给别的 App），记下位置；
     * 还在找线路、解析的，加载好了也先别播。
     */
    fun onHidden() {
        hidden = true
        save()
        if (status == null && fail == null && line != null && ready == null && durMs > 0) {
            resumeMs = player.currentPosition
            player.pause()
            player.stop()
        } else player.pause()
    }
    /** 回来了：停在暂停，按 OK 接着播 */
    fun onShown() { hidden = false }

    /** 按了遥控器：连播计数清零 */
    fun touch() { autoPlays = 0; lastTouch = System.currentTimeMillis() }

    /** 「还在看吗」按了 OK */
    fun keepWatching() { askContinue = false; touch(); playNext() }

    fun togglePlay() {
        if (player.playWhenReady) { player.pause(); return }
        val l = line
        // 退到后台停掉了、或者暂停超过 15 分钟（地址可能过期）：在这条线路、这个位置重新解析，不行再换线
        if (l != null && fail == null && status == null &&
            (player.playbackState == Player.STATE_IDLE || pausedAt > 0 && System.currentTimeMillis() - pausedAt > 15 * 60_000)
        ) {
            val pos = if (resumeMs >= 0) resumeMs else here()
            tried.clear()
            start(ep, pos, l.key, first = l)
            return
        }
        player.play()
    }

    /** 这次播放不了是插件明确说要登录网盘（PluginError 里带登录字样）的那条线路；其它失败、断网都是 null */
    private var loginLine: PlayLine? = null
    /** 彻底播不了、且是上面那种明确的要登录：界面才给「去登录」的入口（用户自己按，不自动弹扫码） */
    val loginRequired: Boolean
        get() = fail != null && loginLine?.let { dev.personal.tv.source.PluginPortal.wantsLogin(set.failed[it.key]) } == true
    /** 去登录前拿当前的线路，回来按同一集、同一线路、同一位置再来一次 */
    fun loginTarget(): PlayLine? = loginLine

    /** 播放不了的时候按 OK：从头再找一遍（断网恢复后、或者线路刚好在抽风） */
    fun retry() {
        if (fail == null) return
        val manualTarget = lastManualTarget.takeIf { manual }
        if (manualTarget != null) {
            set.failed.remove(manualTarget.key)
            tried.clear()
            start(ep, here(), manualTarget.key, only = manualTarget)
            return
        }
        if (!discovered || set.done && set.lines.isEmpty()) discover(force = discovered)
        set.failed.clear()
        tried.clear()
        start(ep, here(), line?.key)
    }
    fun seekBy(sec: Int) { seekTo(player.currentPosition + sec * 1000L) }
    fun seekTo(ms: Long) {
        endedFinal = false
        val clamped = ms.coerceIn(0L, durMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
        val sk = Store.skipOf(t.id)
        if (SkipLogic.inIntroZone(clamped, sk.introSec)) introHandled = true
        if (SkipLogic.inOutroZone(clamped, durMs, sk.outroSec)) outroHandled = true
        player.seekTo(clamped)
        posMs = player.currentPosition
        if (phase == Phase.PLAY) wantMs = posMs
    }

    // ---------------- 字幕 / 音轨 / 画面比例 / 解码直通 / 片头片尾 / 外部播放器 ----------------

    private fun refreshMediaStats(p: ExoPlayer = player) {
        mediaStats = TrackHelper.extractMediaStats(
            videoFormat = p.videoFormat,
            audioFormat = p.audioFormat,
            decoderName = activeVideoDecoderName,
            softwareDecode = activeVideoIsSoftware,
        )
    }

    private fun refreshTracks(tracks: Tracks) {
        subtitleTracks = TrackHelper.extractSubtitleTracks(tracks, currentExternalSubLabels)
        subtitleDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        audioTracks = TrackHelper.extractAudioTracks(tracks)
    }

    fun selectSubtitle(choice: TrackChoice?) {
        val builder = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        if (choice == null) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            subtitleDisabled = true
            cues = emptyList()
        } else {
            val group = player.currentTracks.groups.getOrNull(choice.groupIndex)?.mediaTrackGroup
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            if (group != null) builder.addOverride(TrackSelectionOverride(group, listOf(choice.trackIndex)))
            subtitleDisabled = false
        }
        player.trackSelectionParameters = builder.build()
        refreshTracks(player.currentTracks)
    }

    fun selectAudio(choice: TrackChoice) {
        val group = player.currentTracks.groups.getOrNull(choice.groupIndex)?.mediaTrackGroup ?: return
        val params = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .addOverride(TrackSelectionOverride(group, listOf(choice.trackIndex)))
            .build()
        player.trackSelectionParameters = params
        refreshTracks(player.currentTracks)
    }

    fun updateAspectMode(mode: AspectMode) {
        aspectMode = mode
        Store.setPlayPref(t.id, aspectMode = mode.ordinal)
    }

    fun cycleAspectMode(): AspectMode {
        val next = AspectMode.of((aspectMode.ordinal + 1) % AspectMode.entries.size)
        updateAspectMode(next)
        return next
    }

    fun saveAspectAsDefault() {
        Prefs.aspectMode = aspectMode.ordinal
        Store.setPlayPref(t.id, clearAspect = true)
    }

    /** 动态挂载在线搜索或手机推送的外挂字幕，无缝保留当前进度并自动选中该字幕轨 */
    fun addExternalSubtitle(track: SubtitleTrack): Boolean {
        if (released) return false
        val info = lastPlayInfo
        val localPair = lastLocalPair
        if (info == null && localPair == null) return false
        userAddedSubs.removeAll { it.url == track.url }
        userAddedSubs += track
        pendingSelectSubLabel = track.name
        val curPos = here()
        val shouldPlay = player.playWhenReady && !hidden
        if (info != null) {
            val (ds, item) = buildRemoteMediaItem(info)
            player.setMediaSource(DefaultMediaSourceFactory(ds).createMediaSource(item), curPos)
        } else if (localPair != null) {
            val (m, d) = localPair
            val ds = MediaCache.factory(m.headers, MediaCache.downloads, meter)
            val baseItem = d.request.toMediaItem()
            val subConfigs = buildSubtitleConfigurations(userAddedSubs)
            currentExternalSubLabels = userAddedSubs.map { it.name }.toSet()
            val item = baseItem.buildUpon().setSubtitleConfigurations(subConfigs).build()
            player.setMediaSource(DefaultMediaSourceFactory(ds).createMediaSource(item), curPos)
        }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()
        subtitleDisabled = false
        player.setPlaybackSpeed(speed)
        player.prepare()
        player.playWhenReady = shouldPlay
        return true
    }

    /**
     * 切换软/硬解或音频源码直通后，先彻底释放旧 ExoPlayer（严格保证同一时间只有一个硬解码器），
     * 再按新配置重建 ExoPlayer 并从当前播放位置原地恢复。
     */
    fun recreatePlayerForSettings() {
        if (released) return
        val curPos = here()
        val shouldPlay = player.playWhenReady && !hidden
        val info = lastPlayInfo
        val localPair = lastLocalPair
        val old = player
        old.stop()
        old.release()
        failedDecoder = null
        activeVideoDecoderName = null
        activeVideoIsSoftware = null
        cues = emptyList()
        mediaStats = null
        val fresh = buildExoPlayer()
        player = fresh
        if (info != null) {
            val (ds, item) = buildRemoteMediaItem(info)
            fresh.setMediaSource(DefaultMediaSourceFactory(ds).createMediaSource(item), curPos)
            fresh.setPlaybackSpeed(speed)
            fresh.prepare()
            fresh.playWhenReady = shouldPlay
        } else if (localPair != null) {
            val (m, d) = localPair
            val ds = MediaCache.factory(m.headers, MediaCache.downloads, meter)
            val item = if (userAddedSubs.isEmpty()) d.request.toMediaItem()
            else d.request.toMediaItem().buildUpon().setSubtitleConfigurations(buildSubtitleConfigurations(userAddedSubs)).build()
            fresh.setMediaSource(DefaultMediaSourceFactory(ds).createMediaSource(item), curPos)
            fresh.setPlaybackSpeed(speed)
            fresh.prepare()
            fresh.playWhenReady = shouldPlay
        }
    }

    fun shiftSubtitleOffset(deltaMs: Long) {
        setSubtitleOffset(SubtitleOffset.clamp(subtitleOffsetMs + deltaMs))
    }

    fun setSubtitleOffset(ms: Long) {
        val clamped = SubtitleOffset.clamp(ms)
        if (clamped == subtitleOffsetMs && clamped == subOffsetRawMs) return
        val movedBackward = clamped > subtitleOffsetMs // 延迟增大需要 TextRenderer 刷新已消费队列
        subOffsetRawMs = clamped
        subtitleOffsetMs = clamped
        Store.setPlayPref(t.id, subOffsetMs = clamped)
        if (movedBackward && phase == Phase.PLAY && player.playbackState == Player.STATE_READY && durMs > 0) {
            player.seekTo(player.currentPosition)
        }
    }

    private fun checkAutoSkip() {
        if (!t.isEpisodic || !player.isPlaying || askContinue || endedFinal || fail != null) return
        val sk = Store.skipOf(t.id)
        if (SkipLogic.shouldSkipIntro(posMs, durMs, sk.introSec, introHandled)) {
            introHandled = true
            val target = sk.introSec * 1000L
            player.seekTo(target)
            posMs = target
            wantMs = target
            notice = "已跳过片头（${SkipLogic.formatSec(sk.introSec)}）"
            return
        }
        val next = nextName
        if (SkipLogic.shouldSkipOutro(posMs, durMs, sk.outroSec, next != null, outroHandled)) {
            outroHandled = true
            notice = "已跳过片尾，自动播放${nextText(next!!)}"
            playNext()
        }
    }

    fun setSkipIntro(sec: Int) {
        val clamped = sec.coerceIn(0, 600)
        Store.setSkip(t.id, introSec = clamped)
        // 用户刚手动设置当前位置为片头时，本集已经播到这里，不再立刻回跳
        if (clamped > 0 && posMs >= clamped * 1000L - 2_000L) introHandled = true
    }

    fun setSkipOutro(sec: Int) {
        val clamped = sec.coerceIn(0, 600)
        Store.setSkip(t.id, outroSec = clamped)
        if (clamped > 0 && durMs > 0 && posMs >= durMs - clamped * 1000L) outroHandled = true
    }

    fun openExternal(context: Context): Boolean {
        val u = currentPlayUrl ?: return false
        player.pause()
        val label = if (t.isEpisodic) "${t.name} ${epText()}" else t.name
        return ExternalPlayer.open(context, label, u, currentPlayHeaders)
    }

    /** 结束态选择重播本集/本片：仍在当前媒体时直接归零秒重播，否则重新起播当前集 */
    fun replayCurrent() {
        endedFinal = false
        skipSaveOnRelease = false
        touch()
        val l = line
        if (l != null && player.playbackState != Player.STATE_IDLE && fail == null) {
            player.seekTo(0L)
            posMs = 0L
            wantMs = 0L
            player.play()
        } else {
            tried.clear()
            start(ep, 0L, l?.key, first = l)
        }
    }

    /** 结束态选择移出继续观看：清理首页记录并禁止 release() 时 save() 回写复活 */
    fun removeContinueAndSuppressSave() {
        endedFinal = false
        skipSaveOnRelease = true
        Store.hideFromContinue(t.id)
    }
    fun setPlayWhenReady(play: Boolean) {
        if (play != player.playWhenReady) togglePlay()
    }
    fun setRate(r: Float) {
        val clamped = r.coerceIn(0.5f, 3f)
        speed = clamped
        player.setPlaybackSpeed(clamped)
        Store.setPlayPref(t.id, speed = clamped)
    }

    fun save() {
        if (skipSaveOnRelease) return
        // 还没出画面（在找线路、解析、换的线路播不了）：线路不记（别把播不了的那条记成上次看的），
        // 同一集的记录只更新看到哪儿，换线没成功就退出来也不丢进度
        if (phase != Phase.PLAY) {
            val p = Store.progress[t.id] ?: return
            val same = if (epName != null && p.epName != null) Eps.same(epName!!, p.epName, t.name) else p.ep == (nameNumber ?: ep)
            if (same && p.durationSec > 0 && wantMs > 0) Store.progress[t.id] = p.copy(positionSec = (wantMs / 1000).toInt(), lastWatched = System.currentTimeMillis())
            return
        }
        // READY 可能只有音频或旧进度；视频没有真正出帧时不覆盖上一集。
        if (!rendered || line == null || player.duration <= 0) return
        durMs = player.duration
        posMs = if (resumeMs >= 0 && player.playbackState == Player.STATE_IDLE) resumeMs else player.currentPosition
        val num = nameNumber
        // 冷启动线索：只在真的出画面的在线线路上更新。本地播放、没有详情 id 的线路沿用旧的（同一集才沿用）
        val old = Store.progress[t.id]
        val en = epName
        val l = line
        val ref = (if (l != null && en != null) ColdResume.refFor(lineCfgUrl, l, en, ep, LOCAL) else null)
            ?: old?.resume?.takeIf { en != null && Eps.same(en, it.epName, t.name) }
        Store.progress[t.id] = Progress(
            t.id, num ?: ep, (posMs / 1000).toInt(), (durMs / 1000).toInt(), System.currentTimeMillis(), line?.key, pinned, epName,
            named = num == null && epName != null, nextName = nextName, resume = ref,
        )
    }

    fun release() {
        released = true
        if (current?.get() === this) current = null
        save()
        hungry = false
        MediaCache.playerHungry(this, false)
        tickJob?.cancel()
        tickJob = null
        job?.cancel()
        stopPrefetch()
        player.release()
    }

    private fun onEnded() {
        save()
        val next = nextName
        if (!t.isEpisodic || next == null) {
            endedFinal = true
            return
        }
        // 连着自动放了 3 集、或者 2 个半小时没按过遥控器（人睡着了、电视关了盒子没关）：停下来问一句
        if (autoPlays >= 3 || System.currentTimeMillis() - lastTouch > 150 * 60_000) { askContinue = true; return }
        autoPlays++
        notice = "自动播放" + nextText(next).let { if (it.startsWith("第")) it else " $it" }
        playNext()
    }

    private fun cleanSite(name: String): String = dev.personal.tv.source.SourceSearch.siteLabel(name)

    private fun failover(why: String) {
        val l = line ?: return
        val sn = cleanSite(l.siteName)
        set.failed[l.key] = why
        tried += l.key
        pinned = false
        if (!Prefs.autoLine) {
            player.stop()
            fail = "$sn · ${l.flag} $why"
            return
        }
        notice = "$sn $why，自动换下一条"
        start(ep, here(), null)
    }

    private suspend fun run(startMs: Long, prefer: String?, only: PlayLine?, first: PlayLine?) {
        // 下载好的集先放本地的：不用联网、不用找线路（飞机上）
        loadLocal()
        // 界面指定了线路时它先放，下载好的排后面（指定的播不了才用）
        val skipLocal = only == null && sel?.let { it.siteKey != LOCAL && it.key !in tried } == true
        val lc = local?.takeIf { only == null || only.key == it.key }?.takeIf { !skipLocal && it.key !in tried && indexIn(it) != null }
        if (lc != null) {
            tried += lc.key
            val i = indexIn(lc)!!
            ep = i
            epName = lc.episodes[i - 1].name
            if (tryLine(null, lc, lc.episodes[i - 1], startMs)) return
            set.failed.remove(lc.key)
        }
        val c = cfg ?: try {
            Sources.searchConfig().also { cfg = it }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            fail = "片源配置加载失败：${e.message?.take(60)}"
            return
        }
        // 冷启动：直接去上次成功的站点取这一集，不等全部站点搜完（搜索在后台照常跑，线路面板要用）
        val cr = cold
        cold = null
        if (cr != null && only == null && first == null) {
            val l = fastLine(c, cr)
            if (l != null && l.key !in tried) {
                val i = indexIn(l)
                if (i != null) {
                    adopt(l)
                    tried += l.key
                    ep = i
                    epName = l.episodes[i - 1].name
                    if (tryLine(c, l, l.episodes[i - 1], startMs)) return
                    if (!Lines.online(ctx)) {
                        set.failed.remove(l.key)
                        player.stop()
                        status = null
                        fail = "网络断了。网络好了按 OK 重试"
                        return
                    }
                }
            }
            status = "正在找线路…"
        }
        val t0 = System.currentTimeMillis()
        while (true) {
            // 指定的线路（first）还没试过时先放它，不搜；其余情况（冷启动没命中、指定的播不了、普通起播）才开搜
            if (only == null && (first == null || first.key in tried || indexIn(first) == null)) discover()
            // 线路是陆续搜到的：先等一会儿上次能播的那条（20 秒，那个站排在最前面搜）、优先站点（15 秒，单站超时就是 15 秒）和直链（6 秒），
            // 别抓到第一条需要解析的就播
            // 继续观看的那条线路已经搜到、能放这一集：直接用，不再等优先站点和直链
            val havePrev = pinned && prefer != null &&
                set.lines.any { it.key == prefer && it.key !in tried && it.key !in set.failed && indexIn(it) != null }
            if (only == null && first == null && !set.done && !havePrev) {
                val age = System.currentTimeMillis() - t0
                // 上次那个站已经搜完了（这次没搜到）、换了片源没有这个站、被屏蔽了：不用等
                val prevSite = prefer?.substringBefore('|')
                val waitPrev = prefer != null && set.lines.none { it.key == prefer } && age < 20_000 &&
                    prevSite !in set.doneSites && prevSite !in Prefs.blocked && c.sites.any { it.key == prevSite }
                val waitPreferred = Prefs.preferred.isNotEmpty() && age < 15_000 &&
                    set.lines.none { Prefs.rank(it.siteKey) != null && it.key !in tried } &&
                    Prefs.preferred.any { k -> k !in set.doneSites && c.sites.any { it.key == k } }
                val waitDirect = set.lines.none { it.direct && it.key !in tried } && age < 6_000
                if (waitPrev || waitPreferred || waitDirect) {
                    status = "正在找线路… 已搜 ${set.searched}/${set.total} 个站点"
                    delay(300)
                    continue
                }
            }
            val cand = only?.takeIf { it.key !in tried }
                ?: if (only != null) null
                else first?.takeIf { it.key !in tried && indexIn(it) != null }
                    ?: Lines.ordered(set, prefer, c.flags, pinned).firstOrNull { it.key !in tried && indexIn(it) != null }
            if (cand == null) {
                if (set.done || only != null) {
                    player.stop()
                    status = null
                    fail = when {
                        set.lines.isEmpty() && !Lines.online(ctx) -> "网络断了。网络好了按 OK 重试"
                        set.lines.isEmpty() -> set.error ?: "「${Sources.name}」的 ${set.total} 个站点里都没找到《${t.name}》"
                        set.lines.none { indexIn(it) != null } -> "所有线路都还没有「${epText()}」"
                        set.failed.values.any { dev.personal.tv.source.PluginPortal.wantsLogin(it) } ->
                            "${tried.size} 条线路都播不了；网盘线路要先在「设置 → 网盘登录」扫码登录"
                        else -> "${tried.size} 条线路都试过了，都播不了"
                    }
                    return
                }
                status = if (set.total > 0) "正在找线路… 已搜 ${set.searched}/${set.total} 个站点" else "正在找线路…"
                delay(400)
                continue
            }
            tried += cand.key
            val i = indexIn(cand) ?: run {
                // 手动选的线路里没有这一集（别的线路按名字认出来的综艺分期）
                player.stop()
                status = null
                if (only != null) restoreSwitchSnapshot()
                fail = "${cleanSite(cand.siteName)} · ${cand.flag} 里没有「${epText()}」"
                Log.i(TAG, "✗ ${cand.key} 里没有「$epName」")
                return
            }
            ep = i
            // 按名字 / 集数认出来的才改成这条线路里的名字；按位置凑的（线路里的名字认不出数字）只拿来播，不改这一集是谁
            val found = cand.episodes[i - 1].name
            // 但别把「10.22 第1期」换成按集编号的线路里的「第01集」：日期、期号丢了，后面按日期起名的线路就都认不出这一集了
            if (epName.let { it == null || !(Eps.named(it, t.name) && !Eps.named(found, t.name)) &&
                    (Eps.same(found, it, t.name) || Eps.number(found, t.name)?.let { n -> n == Eps.number(it, t.name) } == true) }) epName = found
            if (tryLine(c, cand, cand.episodes[i - 1], startMs)) {
                switchPrev = null
                lastManualTarget = null
                return
            }
            // 断网了不是线路的错：不记失败，也别一条条换下去
            if (!Lines.online(ctx)) {
                set.failed.remove(cand.key)
                if (only != null) restoreSwitchSnapshot()
                player.stop()
                status = null
                fail = "网络断了。网络好了按 OK 重试"
                return
            }
            if (!Prefs.autoLine && only == null && tried.size >= 1) {
                fail = "${cleanSite(cand.siteName)} · ${cand.flag} 播不了（${set.failed[cand.key]}）。按右键换一条线路"
                status = null
                return
            }
            if (only != null) {
                restoreSwitchSnapshot()
                fail = "${cleanSite(cand.siteName)} · ${cand.flag} 播不了（${set.failed[cand.key]}）"
                status = null
                return
            }
        }
    }

    /**
     * 冷启动：去上次成功的站点取详情，找到记录的那个来源。记录对不上（换了片源、站点没了、被屏蔽）、
     * 站点 [COLD_S] 秒没回、详情里没有这个来源，都返回 null，照旧等搜索。
     */
    private suspend fun fastLine(c: TvConfig, r: ResumeRef): PlayLine? {
        if (!ColdResume.usable(r, c.url, c.sites.map { it.key }, Prefs.blocked, epName, ep, t.name)) return null
        val s = c.sites.firstOrNull { it.key == r.siteKey } ?: return null
        status = "正在打开上次播放源 · ${cleanSite(r.siteName)}"
        return try {
            val vod = Lines.yieldTo {
                supervisorScope {
                    val detail = async(Dispatchers.IO) { Sites.get(ctx, c, s).detail(r.vodId) }
                    try { withTimeoutOrNull(COLD_S * 1000L) { detail.await() } } finally { detail.cancel() }
                }
            }
            ColdResume.buildLine(r, vod, t.name).also { Log.i(TAG, "冷启动 ${r.siteKey}|${r.flag}：${if (it != null) "取到 ${it.episodes.size} 集" else "没取到，走完整搜索"}") }
        } catch (x: kotlinx.coroutines.CancellationException) {
            throw x
        } catch (x: Throwable) {
            Log.w(TAG, "冷启动取详情失败 ${r.siteKey}", x)
            null
        }
    }

    private suspend fun tryLine(c: TvConfig?, l: PlayLine, e: Episode, startMs: Long): Boolean {
        line = l
        if (l.siteKey == LOCAL) return tryLocal(l, e, startMs)
        c ?: return false
        status = "正在准备播放 · ${cleanSite(l.siteName)} · ${l.flag}"
        enter(Phase.RESOLVE)
        player.stop()
        val t0 = System.currentTimeMillis()
        var why = "解析不出视频地址"
        // 预缓存时已经解析好、下了一部分的：直接用同一个地址
        val reuse = pre?.takeIf { it.lineKey == l.key && it.epUrl == e.url && System.currentTimeMillis() - it.at < 3 * 3600_000L }
        pre = null
        val info = if (reuse != null) reuse.info else try {
            resolveWithLoginAbort(c, l, e)
        } catch (x: kotlinx.coroutines.CancellationException) {
            // 换线、换集时旧的这一轮被取消：不是线路的错，别记失败、别接着往下试（实测一串线路 0～1ms「解析失败」）
            throw x
        } catch (x: Throwable) {
            Log.w(TAG, "resolve ${l.key}", x)
            val root = generateSequence(x) { it.cause }.last()
            // 插件进程里抛的 PluginError 过 binder 后只剩文字
            (x as? dev.personal.tv.source.PluginError ?: root as? dev.personal.tv.source.PluginError)?.message?.let {
                val needLogin = dev.personal.tv.source.PluginPortal.wantsLogin(it)
                why = it.take(48) + if (needLogin) "（在「设置 → 网盘登录」登录）" else ""
                if (needLogin) {
                    loginLine = l
                    Lines.panOf(l.flag)?.let { pan -> dev.personal.tv.source.PanLogin.markLocked(pan) }
                }
            }
            null
        }
        if (info == null) {
            set.failed[l.key] = why
            Log.i(TAG, "✗ ${l.key} 解析失败 ${System.currentTimeMillis() - t0}ms")
            return false
        }
        var selected = info
        var ok = false
        var lastBadFmt = false
        val urls = (listOf(info.url) + info.alternatives).distinct().take(4)
        for ((idx, url) in urls.withIndex()) {
            selected = if (idx == 0) info else info.copy(url = url, alternatives = emptyList())
            status = if (idx == 0) "缓冲中…" else "正在尝试同线路备用地址（${idx + 1}/${urls.size}）…"
            enter(Phase.BUFFER)
            val fmt = selected.format ?: withContext(Dispatchers.IO) { formatOf(selected) }
            selected.format = fmt
            if (fmt == "html" || fmt == "bad") {
                lastBadFmt = true
                Log.i(TAG, "✗ ${l.key} 地址 #${idx + 1} 返回非视频内容 ($fmt)，跳过")
                continue
            }
            lastBadFmt = false
            ok = prepareStream(selected, startMs)
            if (ok) break
            player.stop()
        }
        if (!ok && !startupVideoError && reuse != null) {
            // 预缓存时拿到的地址过期了：重新解析一次
            player.stop()
            return tryLine(c, l, e, startMs)
        }
        if (!ok) {
            val reason = when {
                startupVideoError -> "设备无法解码此视频"
                lastBadFmt -> "返回了无效页面或失效链接"
                else -> "视频加载超时或链接失效"
            }
            if (!set.failed.containsKey(l.key)) set.failed[l.key] = reason
            Log.i(TAG, "✗ ${l.key} $reason")
            player.stop()
            return false
        }
        status = null
        enter(Phase.PLAY)
        sel = null
        lineCfgUrl = c.url
        set.failed.remove(l.key)
        // 网盘线路真出画面后永久记住该网盘已登录，下次打开直接置顶（玩偶夸克不再被误判未登录）
        Lines.panOf(l.flag)?.let { pan -> dev.personal.tv.source.PanLogin.markUnlocked(pan) }
        Log.i(TAG, "✓ ${l.key} 第 $ep 集「$epName」 ${System.currentTimeMillis() - t0}ms ${android.net.Uri.parse(selected.url).host.orEmpty()}")
        save()
        return true
    }

    /**
     * 解析线路地址：若插件在解析期间发出了阻塞型「需扫码登录」提示（如玩偶未登 UC 会在 :spider 里干等扫码 25 秒），
     * 给 1.2s 宽限期仍未返回则立即中止并抛出 PluginError，让播放器 1.5s 内秒切到已登录的夸克线路，不再白等 25–50 秒。
     */
    private suspend fun resolveWithLoginAbort(c: TvConfig, l: PlayLine, e: Episode): PlayInfo? =
        withTimeoutOrNull(RESOLVE_S * 1000L) {
            Lines.yieldTo {
                val pan = Lines.panOf(l.flag)
                if (pan == null) {
                    resolve(c, l, e)
                } else {
                    val seqBefore = dev.personal.tv.source.PluginNotes.blockingLoginSeq.get()
                    // 必须跑在独立的 bgIoScope 上：插件的 Binder 调用不可中断，放进 supervisorScope 会死等子协程结束（25s）
                    val work = dev.personal.tv.source.bgIoScope.async { resolve(c, l, e) }
                    try {
                        var abortedMsg: String? = null
                        while (work.isActive) {
                            if (withTimeoutOrNull(250) { work.join() } != null) break
                            if (dev.personal.tv.source.PluginNotes.blockingLoginSeq.get() > seqBefore) {
                                // 宽限 1.2s：如果插件紧接着给出了地址就照常播，否则就是卡在扫码弹窗里了
                                if (withTimeoutOrNull(1_200) { work.join() } != null) break
                                abortedMsg = dev.personal.tv.source.PluginNotes.lastBlockingLogin?.text ?: "请先登录${pan}网盘"
                                break
                            }
                        }
                        if (abortedMsg != null) throw dev.personal.tv.source.PluginError(abortedMsg)
                        work.await()
                    } finally {
                        work.cancel()
                    }
                }
            }
        }

    private fun buildSubtitleConfigurations(subs: List<SubtitleTrack>): List<MediaItem.SubtitleConfiguration> =
        subs.mapIndexed { idx, sub ->
            MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(sub.url))
                .setId("ext-sub:$idx")
                .setMimeType(sub.mimeType())
                .setLabel(sub.name)
                .apply {
                    if (sub.lang.isNotBlank()) setLanguage(sub.lang)
                }
                .build()
        }

    private fun buildRemoteMediaItem(info: PlayInfo): Pair<DataSource.Factory, MediaItem> {
        val baseDs = if (isLocalProxy(info.url)) {
            MediaCache.upstream(info.headers, meter)
        } else {
            MediaCache.factory(info.headers, MediaCache.play, meter)
        }
        val ds = dev.personal.tv.media.AdFilterDataSourceFactory(baseDs) { cfg?.rules.orEmpty() }
        val allSubs = info.subs + userAddedSubs
        val subConfigs = buildSubtitleConfigurations(allSubs)
        currentExternalSubLabels = allSubs.map { it.name }.toSet()
        val item = MediaItem.Builder().setUri(info.url).apply {
            when (info.format) {
                "dash" -> setMimeType(MimeTypes.APPLICATION_MPD)
                "hls" -> setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            if (subConfigs.isNotEmpty()) setSubtitleConfigurations(subConfigs)
        }.build()
        return ds to item
    }

    private suspend fun prepareStream(info: PlayInfo, startMs: Long): Boolean {
        val fmt = info.format ?: withContext(Dispatchers.IO) { formatOf(info) }
        info.format = fmt
        curHeaders = info.headers
        currentPlayUrl = info.url
        currentPlayHeaders = info.headers
        lastPlayInfo = info
        lastLocalPair = null
        // 127.0.0.1 本地代理流（玩偶夸克原画 4K 多线程代理等）直接走内存缓冲直连，不落 SimpleCache 避免闪存写满/拖动异常
        val (ds, item) = buildRemoteMediaItem(info)
        val r = CompletableDeferred<Boolean>()
        startupVideoError = false
        ready = r
        bufferingSince = 0
        failedDecoder = null
        rendered = false
        player.setMediaSource(DefaultMediaSourceFactory(ds).createMediaSource(item), startMs)
        player.setPlaybackSpeed(speed)
        player.prepare()
        player.playWhenReady = !hidden
        return try { withTimeoutOrNull(READY_S * 1000L) { r.await() } ?: false }
        finally { if (ready === r) ready = null }
    }

    /** 查这部片下载好的集，做成一条本地线路 */
    private suspend fun loadLocal() {
        val list = runCatching { Downloads.completed(t.id) }.getOrDefault(emptyList())
        localDl.clear()
        if (list.isEmpty()) { local = null; return }
        // 不同线路下的同一集只留一个
        val eps = ArrayList<Episode>()
        for ((m, d) in list.sortedBy { Eps.number(it.first.epName, t.name) ?: it.first.epIdx }) {
            if (eps.any { Eps.same(it.name, m.epName, t.name) }) continue
            eps += Episode(m.epName, d.request.id)
            localDl[d.request.id] = m to d
        }
        local = PlayLine(LOCAL, "已下载", "本地", t.name, "", eps)
    }

    private suspend fun tryLocal(l: PlayLine, e: Episode, startMs: Long): Boolean {
        val (m, d) = localDl[e.url] ?: return false
        status = "缓冲中…"
        enter(Phase.BUFFER)
        player.stop()
        curHeaders = m.headers
        lastPlayInfo = null
        lastLocalPair = m to d
        val ds = MediaCache.factory(m.headers, MediaCache.downloads, meter)
        val r = CompletableDeferred<Boolean>()
        ready = r
        bufferingSince = 0
        failedDecoder = null
        rendered = false
        player.setMediaSource(DefaultMediaSourceFactory(ds).createMediaSource(d.request.toMediaItem()), startMs)
        player.setPlaybackSpeed(speed)
        player.prepare()
        player.playWhenReady = !hidden
        val ok = try { withTimeoutOrNull(READY_S * 1000L) { r.await() } ?: false }
        finally { if (ready === r) ready = null }
        if (!ok) {
            Log.i(TAG, "✗ 本地 ${m.epName}")
            set.failed[l.key] = "本地文件放不了"
            player.stop()
            return false
        }
        status = null
        enter(Phase.PLAY)
        sel = null
        lineCfgUrl = null
        Log.i(TAG, "✓ 本地 ${m.epName}")
        save()
        return true
    }

    private fun stopPrefetch() {
        prefetchJob?.cancel()
        prefetchJob = null
        playedMs = 0
        prefetchText = null
    }

    /**
     * 预缓存：先把这一集当前位置往后的分片（HLS）存进缓存，再解析下一集、整集下到缓存里。
     * 都走后台优先级：播放器在加载时停下来等。换集、换线、退出时取消；已经存下的留在缓存里。
     */
    private suspend fun prefetch() {
        // PriorityTaskManager 只放行「登记过的最高优先级」：自己不登记的话一直等下去
        MediaCache.priority.add(C.PRIORITY_DOWNLOAD)
        try {
            prefetchBody()
        } catch (x: kotlinx.coroutines.CancellationException) {
            throw x
        } catch (x: Throwable) {
            Log.w(TAG, "prefetch 异常，已停", x)
            prefetchText = null
        } finally {
            MediaCache.priority.remove(C.PRIORITY_DOWNLOAD)
        }
    }

    private suspend fun prefetchBody() {
        val l = line ?: return
        val c = cfg ?: return
        val f = MediaCache.factory(curHeaders, MediaCache.play, background = true)
        // 1. 这一集后面的部分
        val m = player.currentManifest as? HlsManifest
        val pl = m?.mediaPlaylist
        if (pl != null && pl.hasEndTag) {
            val posUs = player.currentPosition * 1000
            val segs = pl.segments.filter { it.relativeStartTimeUs + it.durationUs > posUs }
            Log.i(TAG, "prefetch: 本集还剩 ${segs.size} 个分片")
            var bad = 0
            for ((k, sg) in segs.withIndex()) {
                prefetchText = "本集 ${k * 100 / segs.size.coerceAtLeast(1)}%"
                val spec = DataSpec.Builder().setUri(UriUtil.resolveToUri(pl.baseUri, sg.url))
                    .setPosition(sg.byteRangeOffset).setLength(sg.byteRangeLength).build()
                val t0 = System.currentTimeMillis()
                val okSeg = cacheOne(f, spec)
                if (k % 50 == 0 || !okSeg) Log.d(TAG, "prefetch: 分片 $k/${segs.size} ${if (okSeg) "ok" else "失败"} ${System.currentTimeMillis() - t0}ms")
                bad = if (okSeg) 0 else bad + 1
                if (bad >= 3) { Log.i(TAG, "prefetch: 本集分片连着失败，停"); break }
            }
        }
        // 2. 下一集（同一条线路里有的才下）
        // 网盘线路（夸克/UC/115/百度）按账号严格限并发连接，后台下整集 4K 会与当前播放抢带宽并触发限速，直接跳过
        if (Lines.panOf(l.flag) != null) { prefetchText = null; return }
        val n = nextName ?: run { prefetchText = null; return }
        val i = Eps.indexOf(l.episodes, n, t.name).takeIf { it >= 0 } ?: run { prefetchText = null; return }
        val e = l.episodes[i]
        prefetchText = "正在解析下一集"
        // 预缓存禁止拉起 WebView 嗅探，避免播放硬解期间在低内存电视盒子上抢显存/OOM
        val info = runCatching { withTimeoutOrNull(RESOLVE_S * 1000L) { resolveInfo(ctx, c, l.siteKey, l.flag, e.url, allowWebSniff = false) } }.getOrNull()
        if (info == null) { prefetchText = null; return }
        val fmt = info.format ?: withContext(Dispatchers.IO) { formatOf(info) }
        if (fmt == "html" || fmt == "bad") { prefetchText = null; return }
        info.format = fmt
        pre = Pre(l.key, e.url, info, System.currentTimeMillis())
        // 低配老盒子只预解析下一集地址（切集免解析秒开），不在解码期间并发整集写闪存避免 I/O 卡顿
        if (dev.personal.tv.data.DeviceTier.lowEnd) {
            prefetchText = "下一集已就绪"
            return
        }
        val nf = MediaCache.factory(info.headers, MediaCache.play, background = true)
        val item = MediaItem.Builder().setUri(info.url).apply {
            when (fmt) {
                "hls" -> setMimeType(MimeTypes.APPLICATION_M3U8)
                "dash" -> setMimeType(MimeTypes.APPLICATION_MPD)
            }
        }.build()
        val d: Downloader = when (fmt) {
            "hls" -> HlsDownloader(item, nf)
            "dash" -> DashDownloader(item, nf)
            else -> ProgressiveDownloader(item, nf)
        }
        prefetchText = "下一集 0%"
        val job = kotlin.coroutines.coroutineContext[Job]
        val h = job?.invokeOnCompletion { d.cancel() }
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        var lastPct = -1
        try {
            runInterruptible(Dispatchers.IO) {
                d.download { _, _, pct ->
                    val p = pct.toInt()
                    if (p >= 0 && p != lastPct) {
                        lastPct = p
                        mainHandler.post { if (prefetchJob?.isActive == true) prefetchText = "下一集 $p%" }
                    }
                }
            }
            prefetchText = "下一集已缓存好"
            Log.i(TAG, "prefetch: 下一集「${e.name}」缓存好了")
        } catch (x: kotlinx.coroutines.CancellationException) {
            throw x
        } catch (x: Throwable) {
            Log.w(TAG, "prefetch next", x)
            prefetchText = null
        } finally {
            h?.dispose()
        }
    }

    /**
     * 存一个分片；播放器缺缓冲时先等它。30 秒一个字节都没进来就放弃这一片（别让预缓存卡死在一个分片上）。
     */
    private suspend fun cacheOne(f: androidx.media3.datasource.cache.CacheDataSource.Factory, spec: DataSpec): Boolean = supervisorScope {
        val last = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
        val got = java.util.concurrent.atomic.AtomicLong(0)
        val yielding = java.util.concurrent.atomic.AtomicBoolean(false)
        val work = async(Dispatchers.IO) {
            runInterruptible {
                val ds = f.createDataSourceForDownloading()
                while (true) {
                    val w = CacheWriter(ds, spec, null) { _, done, _ ->
                        if (done != got.get()) { got.set(done); last.set(System.currentTimeMillis()) }
                    }
                    try { w.cache(); break }
                    catch (_: PriorityTaskManager.PriorityTooLowException) {
                        yielding.set(true)
                        Log.d(TAG, "prefetch: 播放器缺缓冲，先等")
                        try { MediaCache.priority.proceed(C.PRIORITY_DOWNLOAD) } finally { yielding.set(false) }
                        last.set(System.currentTimeMillis())
                    }
                }
            }
        }
        while (work.isActive) {
            if (withTimeoutOrNull(1000) { work.join() } != null) break
            if (yielding.get()) last.set(System.currentTimeMillis())
            else if (System.currentTimeMillis() - last.get() > 30_000) {
                Log.d(TAG, "prefetch: 分片 30 秒没进展（已存 ${got.get() / 1024} KB），跳过")
                work.cancel()
            }
        }
        try { work.await(); true }
        catch (x: Throwable) {
            if (x is kotlinx.coroutines.CancellationException && !isActive) throw x
            Log.d(TAG, "prefetch: 分片失败 ${x.javaClass.simpleName} ${x.message?.take(80)}")
            false
        }
    }

    private suspend fun resolve(c: TvConfig, l: PlayLine, e: Episode): PlayInfo? =
        resolveInfo(ctx, c, l.siteKey, l.flag, e.url) { status = "正在解析播放地址 · ${cleanSite(l.siteName)} · ${l.flag}" }

    /**
     * 加载时状态下面那行小字：第几条线路、等了几秒、下载速度、已缓冲多少、几秒后自动换线。
     * 卡了半天不出画面时，看这行能知道是在等插件解析、还是网速太慢。
     */
    fun detail(): String? {
        if (fail != null || status == null) return null
        val waited = ((now - phaseAt) / 1000).toInt()
        val parts = mutableListOf<String>()
        val n = set.lines.size
        when (phase) {
            Phase.FIND -> {
                if (n > 0) parts += "已找到 $n 条线路"
                if (waited >= 3) parts += "已等 $waited 秒"
            }
            Phase.RESOLVE, Phase.BUFFER -> {
                if (n > 1) parts += "第 ${tried.size.coerceIn(1, n)}/$n 条线路"
                if (phase == Phase.BUFFER) {
                    parts += speedText(rate)
                    val ahead = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0) / 1000
                    if (ahead > 0) parts += "已缓冲 $ahead 秒"
                }
                if (waited >= 3) parts += "已等 $waited 秒"
                val limit = if (phase == Phase.RESOLVE) RESOLVE_S else READY_S
                if (waited >= 5 && waited < limit) parts += if (Prefs.autoLine && !manual) "${limit - waited} 秒后换下一条" else "最多再等 ${limit - waited} 秒"
            }
            Phase.PLAY -> return null
        }
        return parts.joinToString(" · ").ifEmpty { null }
    }

    /**
     * 画面出来以后右上角的小字：
     * 暂停时 = 往后缓冲了多少 · 下载速度（还在下的话）· 现在几点；
     * 播放中卡住 = 速度 + 卡了几秒。
     */
    fun cornerText(): String? {
        if (phase != Phase.PLAY || status != null || fail != null) return null
        if (!playing) {
            val ahead = ((player.bufferedPosition - player.currentPosition).coerceAtLeast(0) / 1000).toInt()
            val parts = mutableListOf<String>()
            parts += if (ahead > 0) "已缓冲 ${aheadText(ahead)}" else "还没缓冲"
            if (player.isLoading) parts += speedText(rate)
            prefetchText?.let { parts += "预缓存 $it" }
            parts += synchronized(clock) { clock.format(java.util.Date(now)) }
            return parts.joinToString(" · ")
        }
        if (state != Player.STATE_BUFFERING) return null
        val since = bufferingSince.takeIf { it > 0 } ?: return "缓冲中 · ${speedText(rate)}"
        val s = ((now - since) / 1000).toInt()
        if (s < 1) return null
        return "缓冲中 · ${speedText(rate)} · 已卡 $s 秒" + if (Prefs.autoLine && s >= 5 && s < STALL_S) "，${STALL_S - s} 秒后换线" else ""
    }

    companion object {
        /** 解析最多等几秒、换好地址后等出画面几秒、播放中卡住几秒算这条线路不行 */
        const val RESOLVE_S = 30
        const val READY_S = 18
        const val STALL_S = 20
        /** 冷启动取上次那个站点的详情最多等几秒 */
        const val COLD_S = 8
        /** 同线路自愈冷却（毫秒），避免同一条死线反复原地重试 */
        const val SAME_LINE_RETRY_COOLDOWN_MS = 45_000L

        internal enum class RecoveryAction { RE_RESOLVE, RETRY_IN_PLACE, FAILOVER }

        /** 播到一半出错时的恢复策略：401/403/410 过期签名原地重解析，网络瞬断原地重连，解码等硬错误直接换线 */
        internal fun classifyRecovery(errorCode: Int, httpStatus: Int?): RecoveryAction = when {
            httpStatus in setOf(401, 403, 404, 410) || errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                RecoveryAction.RE_RESOLVE
            errorCode in setOf(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            ) -> RecoveryAction.RETRY_IN_PLACE
            else -> RecoveryAction.FAILOVER
        }

        fun speedText(bps: Long) = when {
            bps <= 0 -> "没收到数据"
            bps < 1024 * 1024 -> "${bps / 1024} KB/s"
            else -> "%.1f MB/s".format(bps / 1048576.0)
        }

        fun aheadText(s: Int) = if (s < 60) "$s 秒" else "${s / 60} 分 %02d 秒".format(s % 60)

        private val clock = java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA)

        /** 正在播放的那个（只给 debug 广播用） */
        var current: java.lang.ref.WeakReference<PlaySession>? = null

        /** 本地下载的「线路」 */
        const val LOCAL = "local"

        /** 站点 / 插件给出这一集的播放地址；要网页解析的走解析（[onParse] 给界面换提示） */
        suspend fun resolveInfo(
            ctx: Context,
            c: TvConfig,
            siteKey: String,
            flag: String,
            url: String,
            allowWebSniff: Boolean = true,
            onParse: () -> Unit = {},
        ): PlayInfo? {
            val s = c.sites.firstOrNull { it.key == siteKey } ?: return null
            val api = withContext(Dispatchers.IO) { Sites.get(ctx, c, s) }
            val p = withContext(Dispatchers.IO) { api.play(flag, url) }
            if (!p.parse && !p.jx) return p
            onParse()
            return Parser.resolve(ctx, c, flag, p, withContext(Dispatchers.IO) { api.videoCheck() }, allowWebSniff = allowWebSniff)?.info
        }

        /** 从响应码、Content-Type 与前段字节判断流格式，拦截 HTML/JSON 报错页与 4xx/5xx */
        internal fun classifyProbe(code: Int, contentType: String, head: String): String? {
            if (code >= 400) return "bad"
            val ct = contentType.lowercase()
            val trimmed = head.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            val lower = trimmed.lowercase()
            return when {
                trimmed.startsWith("#EXTM3U") || "mpegurl" in ct -> "hls"
                "<MPD" in trimmed || "dash+xml" in ct -> "dash"
                "text/html" in ct || lower.startsWith("<!doctype html") || lower.startsWith("<html") -> "html"
                "application/json" in ct || (lower.startsWith("{") && ("\"code\"" in lower || "\"msg\"" in lower || "\"error\"" in lower)) -> "bad"
                else -> null
            }
        }

        /** 是否为本机 :spider 本地代理地址（如玩偶夸克 127.0.0.1:9978/proxy?do=quark...） */
        internal fun isLocalProxy(url: String): Boolean {
            val u = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
            val host = u.host?.lowercase().orEmpty()
            val path = u.path.orEmpty()
            return (host == "127.0.0.1" || host == "localhost") && (path == "/proxy" || path.endsWith("/proxy"))
        }

        private val PAN_DIRECT_HOSTS = listOf(
            "pds.quark.cn", ".quark.cn", "drive.uc.cn", ".uc.cn",
            "aliyundrive.net", "alipan.com", "baidupcs.com", "115.com", "115cdn.net",
        )

        internal fun isPanDirectUrl(url: String): Boolean {
            val host = runCatching { java.net.URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
            return host.isNotEmpty() && PAN_DIRECT_HOSTS.any { host == it.removePrefix(".") || host.endsWith(it) }
        }

        /** 地址没扩展名时探一下响应头和开头几个字节，识别 HLS/DASH 及误返回的 HTML/错误页 */
        fun formatOf(p: PlayInfo): String? {
            val u = p.url.lowercase()
            if (".m3u8" in u || "type=m3u8" in u || "format=hls" in u) return "hls"
            if (".mpd" in u || "type=mpd" in u) return "dash"
            if (Regex("\\.(mp4|mkv|flv|avi|mov|webm|ts|m2ts)(\\?|#|$)").containsMatchIn(u)) return null
            // 本机多线程代理与网盘直链禁止发一次性 2KB Range 试探：避免触发代理二次拉流、夸克 429 限速或 416 误判，直接交给 ExoPlayer 一次嗅探解码
            if (isLocalProxy(p.url) || isPanDirectUrl(p.url)) return null
            return runCatching {
                val req = Request.Builder().url(p.url).header("Range", "bytes=0-2047")
                p.headers.forEach { (k, v) -> req.header(k, v) }
                if (p.headers.keys.none { it.equals("User-Agent", true) }) req.header("User-Agent", "Mozilla/5.0 (Linux; Android 12) Chrome/120")
                Net.sourceClient.newBuilder().callTimeout(6, java.util.concurrent.TimeUnit.SECONDS).build()
                    .newCall(req.build()).execute().use { r ->
                        val ct = r.header("Content-Type").orEmpty()
                        val head = r.body?.byteStream()?.let { s -> ByteArray(2048).let { b -> String(b, 0, s.read(b).coerceAtLeast(0)) } }.orEmpty()
                        classifyProbe(r.code, ct, head)
                    }
            }.getOrNull()
        }
    }
}
