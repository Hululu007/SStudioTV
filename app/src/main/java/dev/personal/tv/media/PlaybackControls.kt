package dev.personal.tv.media

import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import java.util.Locale

/** 画面比例模式（点播 + 直播、TV + 手机共用） */
enum class AspectMode(val label: String) {
    FIT("自适应"),
    ZOOM("填充"),
    FILL("拉伸"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3");

    @OptIn(UnstableApi::class)
    fun resizeMode(): Int = when (this) {
        FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        FILL, RATIO_16_9, RATIO_4_3 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    }

    fun containerModifier(): Modifier = when (this) {
        RATIO_16_9 -> Modifier.aspectRatio(16f / 9f)
        RATIO_4_3 -> Modifier.aspectRatio(4f / 3f)
        else -> Modifier.fillMaxSize()
    }

    companion object {
        fun of(index: Int): AspectMode = entries.getOrElse(index) { FIT }
    }
}

/** 视频解码策略 */
enum class DecodeMode(val label: String) {
    AUTO("硬解优先"),
    SOFTWARE("优先软解");

    companion object {
        fun of(index: Int): DecodeMode = entries.getOrElse(index) { AUTO }
    }
}

/** TV 与手机共用的完整倍速梯度（0.5× ~ 3.0×） */
object PlaybackSpeeds {
    val ALL = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)

    fun indexOf(speed: Float): Int =
        ALL.indices.minByOrNull { kotlin.math.abs(ALL[it] - speed) } ?: 2

    fun step(speed: Float, delta: Int): Float {
        val idx = (indexOf(speed) + delta).coerceIn(0, ALL.lastIndex)
        return ALL[idx]
    }

    fun format(speed: Float): String =
        "${String.format(Locale.US, "%.2f", speed).trimEnd('0').trimEnd('.')}×"
}

/**
 * 全屏独立字幕样式与定位工具：
 * - 字号连续步进（30..100 对应视口高度 3.0%..10.0%，默认 54）；
 * - 底边距连续步进（0..35 对应整屏高度 0%..35%，默认 2% 刚好落在 2.35:1 电影底部黑边里）；
 * - 支持「跟随字幕原样式」（保留 ASS 特效与双语颜色）或「统一描边/半透黑底/黄字描边」。
 */
object SubtitleStyle {
    const val MIN_SIZE_PCT = 30
    const val MAX_SIZE_PCT = 100
    const val DEFAULT_SIZE_PCT = 54
    const val SIZE_STEP = 2

    const val MIN_BOTTOM_PCT = 0
    const val MAX_BOTTOM_PCT = 35
    const val DEFAULT_BOTTOM_PCT = 2
    const val BOTTOM_STEP = 1

    val STYLES = listOf("无底描边", "半透黑底", "黄字描边")

    fun clampSizePct(v: Int): Int = v.coerceIn(MIN_SIZE_PCT, MAX_SIZE_PCT)
    fun clampBottomPct(v: Int): Int = v.coerceIn(MIN_BOTTOM_PCT, MAX_BOTTOM_PCT)
    fun sizeFraction(sizePct: Int): Float = clampSizePct(sizePct) / 1000f
    fun bottomFraction(bottomPct: Int): Float = clampBottomPct(bottomPct) / 100f

    fun formatSize(sizePct: Int): String = "${clampSizePct(sizePct)}"
    fun formatBottom(bottomPct: Int): String {
        val p = clampBottomPct(bottomPct)
        return if (p <= 3) "${p}%（黑边）" else "${p}%"
    }

    @OptIn(UnstableApi::class)
    fun apply(
        view: SubtitleView?,
        sizePct: Int,
        styleIdx: Int,
        bottomPct: Int,
        embeddedStyle: Boolean = false,
    ) {
        view ?: return
        val frac = sizeFraction(sizePct)
        val bottom = bottomFraction(bottomPct)
        val caption = when (styleIdx) {
            1 -> CaptionStyleCompat(
                AndroidColor.WHITE,
                0xA8000000.toInt(),
                AndroidColor.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_NONE,
                AndroidColor.TRANSPARENT,
                null,
            )
            2 -> CaptionStyleCompat(
                0xFFFFE066.toInt(),
                AndroidColor.TRANSPARENT,
                AndroidColor.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                0xEB000000.toInt(),
                null,
            )
            else -> CaptionStyleCompat(
                AndroidColor.WHITE,
                AndroidColor.TRANSPARENT,
                AndroidColor.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                0xE6000000.toInt(),
                null,
            )
        }
        view.setApplyEmbeddedStyles(embeddedStyle)
        view.setApplyEmbeddedFontSizes(embeddedStyle)
        view.setFractionalTextSize(frac)
        view.setBottomPaddingFraction(bottom)
        view.setStyle(caption)
    }

    @OptIn(UnstableApi::class)
    fun hideEmbeddedSubtitle(playerView: PlayerView) {
        playerView.subtitleView?.let { sv ->
            sv.setCues(emptyList())
            sv.visibility = android.view.View.GONE
        }
    }
}

/** 播放控制栏顶部的实时媒体信息快照（分辨率 / 编码 / HDR / 音轨 / 软硬解 / 实时网速） */
data class MediaStats(
    val width: Int = 0,
    val height: Int = 0,
    val videoCodec: String = "",
    val hdr: String = "",
    val fps: Float = 0f,
    val audioCodec: String = "",
    val audioChannels: String = "",
    val decoderName: String = "",
    val softwareDecode: Boolean? = null,
) {
    fun summary(rateBytesPerSec: Long = 0L): String {
        val parts = ArrayList<String>(6)
        if (width > 0 && height > 0) parts += "${width}×${height}"
        if (videoCodec.isNotEmpty()) parts += videoCodec
        if (hdr.isNotEmpty()) parts += hdr
        if (fps >= 23.5f) {
            val rounded = kotlin.math.round(fps * 10f) / 10f
            val fpsText = if (rounded % 1f == 0f) "${rounded.toInt()}fps" else "${rounded}fps"
            parts += fpsText
        }
        val audio = listOf(audioCodec, audioChannels).filter { it.isNotEmpty() }.joinToString(" ")
        if (audio.isNotEmpty()) parts += audio
        softwareDecode?.let { parts += if (it) "软解" else "硬解" }
        if (rateBytesPerSec > 0L) parts += "${MediaCache.formatBytes(rateBytesPerSec)}/s"
        return parts.joinToString(" · ")
    }
}

/** 字幕时间轴偏移工具与 Media3 Renderer 包装（正数 = 字幕延迟出现，负数 = 字幕提前出现） */
object SubtitleOffset {
    const val STEP_MS = 500L
    const val MIN_MS = -30_000L
    const val MAX_MS = 30_000L

    fun clamp(ms: Long): Long = ms.coerceIn(MIN_MS, MAX_MS)

    /** 将视频时钟 positionUs 映射为字幕渲染时钟：延迟(+offset) 对应更早的字幕时间，提前(-offset) 对应更晚的字幕时间 */
    fun shiftPositionUs(positionUs: Long, offsetMs: Long): Long {
        if (offsetMs == 0L) return positionUs
        return (positionUs - offsetMs * 1000L).coerceAtLeast(0L)
    }

    fun format(offsetMs: Long): String {
        if (offsetMs == 0L) return "0.0s"
        val sec = offsetMs / 1000.0
        val sign = if (offsetMs > 0) "+" else ""
        return String.format(Locale.US, "%s%.1fs", sign, sec)
    }
}

@OptIn(UnstableApi::class)
internal class OffsetTextRenderer(
    private val delegate: TextRenderer,
    private val offsetMs: () -> Long,
) : Renderer by delegate {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        delegate.render(SubtitleOffset.shiftPositionUs(positionUs, offsetMs()), elapsedRealtimeUs)
    }

    override fun resetPosition(positionUs: Long) {
        delegate.resetPosition(SubtitleOffset.shiftPositionUs(positionUs, offsetMs()))
    }
}

/** 可切换的字幕 / 音轨条目 */
data class TrackChoice(
    val id: String,
    val label: String,
    val detail: String,
    val groupIndex: Int,
    val trackIndex: Int,
    val selected: Boolean,
    val external: Boolean = false,
)

/** 轨道命名与默认语言偏好工具 */
object TrackHelper {
    val PREFERRED_TEXT_LANGS = arrayOf("zh-CN", "zh-Hans", "zh", "chi", "zho", "chs", "sc", "zh-TW", "zh-Hant", "cht")

    fun languageLabel(raw: String?): String {
        val code = raw?.trim()?.lowercase(Locale.US).orEmpty()
        if (code.isEmpty() || code == "und") return ""
        return when {
            code in setOf("zh-cn", "zh-hans", "zh-sg", "chs", "sc") -> "简体中文"
            code in setOf("zh-tw", "zh-hant", "zh-hk", "cht", "tc") -> "繁体中文"
            code == "yue" -> "粤语"
            code.startsWith("zh") || code == "chi" || code == "zho" -> "中文"
            code.startsWith("en") || code == "eng" -> "英语"
            code.startsWith("ja") || code == "jpn" -> "日语"
            code.startsWith("ko") || code == "kor" -> "韩语"
            code.startsWith("fr") || code == "fra" || code == "fre" -> "法语"
            code.startsWith("de") || code == "deu" || code == "ger" -> "德语"
            code.startsWith("es") || code == "spa" -> "西班牙语"
            code.startsWith("ru") || code == "rus" -> "俄语"
            code.startsWith("th") || code == "tha" -> "泰语"
            else -> raw!!.trim().uppercase(Locale.US)
        }
    }

    fun audioCodecLabel(mime: String?): String = when (mime?.lowercase(Locale.US)) {
        "audio/eac3-joc" -> "EAC3 Atmos"
        "audio/eac3" -> "EAC3"
        "audio/ac3" -> "AC3"
        "audio/vnd.dts.hd" -> "DTS-HD"
        "audio/vnd.dts", "audio/vnd.dts.uhd" -> "DTS"
        "audio/true-hd" -> "TrueHD"
        "audio/mp4a-latm" -> "AAC"
        "audio/mpeg" -> "MP3"
        "audio/flac" -> "FLAC"
        "audio/opus" -> "Opus"
        "audio/vorbis" -> "Vorbis"
        "audio/raw" -> "PCM"
        else -> mime?.substringAfter('/')?.uppercase(Locale.US).orEmpty()
    }

    fun channelLabel(ch: Int): String = when (ch) {
        1 -> "1.0"
        2 -> "2.0"
        6 -> "5.1"
        8 -> "7.1"
        else -> if (ch > 0) "${ch}声道" else ""
    }

    fun videoCodecLabel(mime: String?): String = when (mime?.lowercase(Locale.US)) {
        "video/hevc" -> "HEVC"
        "video/avc" -> "H.264"
        "video/av01" -> "AV1"
        "video/x-vnd.on2.vp9" -> "VP9"
        "video/dolby-vision" -> "Dolby Vision"
        "video/mpeg2" -> "MPEG2"
        else -> mime?.substringAfter('/')?.uppercase(Locale.US).orEmpty()
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun hdrLabel(mime: String?, colorInfo: ColorInfo?): String {
        if (mime.equals("video/dolby-vision", ignoreCase = true)) return "DV"
        val ct = colorInfo?.colorTransfer ?: return ""
        return when (ct) {
            C.COLOR_TRANSFER_ST2084 -> "HDR10"
            C.COLOR_TRANSFER_HLG -> "HLG"
            else -> ""
        }
    }

    /** 根据 MediaCodec 解码器名判断是否软解 */
    fun isSoftwareDecoderName(name: String?): Boolean {
        val n = name?.lowercase(Locale.US).orEmpty()
        return n.startsWith("c2.android.") || n.startsWith("omx.google.") || n.contains(".sw.") || n.contains("ffmpeg")
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun extractMediaStats(
        videoFormat: Format?,
        audioFormat: Format?,
        decoderName: String? = null,
        softwareDecode: Boolean? = null,
    ): MediaStats? {
        if (videoFormat == null && audioFormat == null) return null
        val sw = softwareDecode ?: decoderName?.takeIf { it.isNotBlank() }?.let(::isSoftwareDecoderName)
        return MediaStats(
            width = videoFormat?.width?.takeIf { it > 0 } ?: 0,
            height = videoFormat?.height?.takeIf { it > 0 } ?: 0,
            videoCodec = videoCodecLabel(videoFormat?.sampleMimeType),
            hdr = hdrLabel(videoFormat?.sampleMimeType, videoFormat?.colorInfo),
            fps = videoFormat?.frameRate?.takeIf { it > 0f } ?: 0f,
            audioCodec = audioCodecLabel(audioFormat?.sampleMimeType),
            audioChannels = channelLabel(audioFormat?.channelCount ?: 0),
            decoderName = decoderName.orEmpty(),
            softwareDecode = sw,
        )
    }

    fun subtitleFormatLabel(mime: String?): String = when (mime?.lowercase(Locale.US)) {
        "application/x-subrip" -> "SRT"
        "text/x-ssa" -> "ASS"
        "text/vtt" -> "VTT"
        "application/ttml+xml" -> "TTML"
        "application/pgs" -> "PGS"
        "application/dvbsubs" -> "DVB"
        else -> ""
    }

    @OptIn(UnstableApi::class)
    fun extractSubtitleTracks(tracks: Tracks, externalLabels: Set<String> = emptySet()): List<TrackChoice> {
        val out = ArrayList<TrackChoice>()
        var idx = 0
        for ((gi, g) in tracks.groups.withIndex()) {
            if (g.type != C.TRACK_TYPE_TEXT) continue
            for (ti in 0 until g.length) {
                if (!g.isTrackSupported(ti)) continue
                idx++
                val f: Format = g.getTrackFormat(ti)
                val lang = languageLabel(f.language)
                val rawLabel = f.label?.trim().orEmpty()
                val isExt = rawLabel.isNotEmpty() && rawLabel in externalLabels || f.id?.startsWith("ext-sub:") == true
                val title = when {
                    rawLabel.isNotEmpty() -> rawLabel
                    lang.isNotEmpty() -> lang
                    else -> "字幕轨 $idx"
                }
                val fmt = subtitleFormatLabel(f.sampleMimeType)
                val detail = listOfNotNull(
                    if (isExt) "外挂" else "内嵌",
                    lang.takeIf { it.isNotEmpty() && it != title },
                    fmt.takeIf { it.isNotEmpty() },
                ).joinToString(" · ")
                out += TrackChoice(
                    id = "sub:$gi:$ti",
                    label = title,
                    detail = detail,
                    groupIndex = gi,
                    trackIndex = ti,
                    selected = g.isTrackSelected(ti),
                    external = isExt,
                )
            }
        }
        return out
    }

    @OptIn(UnstableApi::class)
    fun extractAudioTracks(tracks: Tracks): List<TrackChoice> {
        val out = ArrayList<TrackChoice>()
        var idx = 0
        for ((gi, g) in tracks.groups.withIndex()) {
            if (g.type != C.TRACK_TYPE_AUDIO) continue
            for (ti in 0 until g.length) {
                if (!g.isTrackSupported(ti)) continue
                idx++
                val f: Format = g.getTrackFormat(ti)
                val lang = languageLabel(f.language)
                val rawLabel = f.label?.trim().orEmpty()
                val codec = audioCodecLabel(f.sampleMimeType)
                val ch = channelLabel(f.channelCount)
                val title = when {
                    rawLabel.isNotEmpty() -> rawLabel
                    lang.isNotEmpty() -> lang
                    else -> "音轨 $idx"
                }
                val detail = listOfNotNull(
                    lang.takeIf { it.isNotEmpty() && it != title },
                    codec.takeIf { it.isNotEmpty() },
                    ch.takeIf { it.isNotEmpty() },
                ).joinToString(" · ")
                out += TrackChoice(
                    id = "aud:$gi:$ti",
                    label = title,
                    detail = detail.ifEmpty { "默认音轨" },
                    groupIndex = gi,
                    trackIndex = ti,
                    selected = g.isTrackSelected(ti),
                )
            }
        }
        return out
    }
}

/** 片头 / 片尾自动跳过判定与防鬼畜循环保护（纯 Kotlin，独立单测） */
object SkipLogic {
    const val STEP_SEC = 5
    const val MAX_SEC = 600
    val INTRO_PRESETS = listOf(0, 60, 90, 120)
    val OUTRO_PRESETS = listOf(0, 90, 120, 150)

    fun adjust(sec: Int, delta: Int): Int = (sec + delta).coerceIn(0, MAX_SEC)

    /** 只有当总片长明显长于片头时长（至少多 30s）、当前还在片头区且本集未处理过时才自动跳过 */
    fun shouldSkipIntro(posMs: Long, durMs: Long, introSec: Int, handled: Boolean): Boolean {
        if (handled || introSec <= 0 || durMs <= 0L) return false
        val introMs = introSec * 1000L
        if (durMs <= introMs + 30_000L) return false
        return posMs in 0L until (introMs - 1_500L)
    }

    /** 只有当有下一集、总片长足够长（至少比片尾多 60s）、已进入片尾区且本集未处理过时才自动切下一集 */
    fun shouldSkipOutro(posMs: Long, durMs: Long, outroSec: Int, hasNext: Boolean, handled: Boolean): Boolean {
        if (handled || !hasNext || outroSec <= 0 || durMs <= 0L) return false
        val outroMs = outroSec * 1000L
        if (durMs <= outroMs + 60_000L) return false
        return posMs >= durMs - outroMs && posMs < durMs - 1_000L
    }

    /** 用户手动把进度拖回片头区内：抑制本集再次自动跳片头 */
    fun inIntroZone(targetMs: Long, introSec: Int): Boolean =
        introSec > 0 && targetMs < introSec * 1000L

    /** 用户手动把进度拖进片尾区内：抑制本集再次自动跳下一集 */
    fun inOutroZone(targetMs: Long, durMs: Long, outroSec: Int): Boolean =
        outroSec > 0 && durMs > outroSec * 1000L && targetMs >= durMs - outroSec * 1000L

    fun formatSec(sec: Int): String = when {
        sec <= 0 -> "关"
        sec % 60 == 0 -> "${sec / 60}分"
        sec < 60 -> "${sec}秒"
        else -> "${sec / 60}分${sec % 60}秒"
    }
}

/** 调用本机外部播放器（MX Player / VLC / Kodi / Nova 等）作为兜底逃生舱 */
object ExternalPlayer {
    fun open(ctx: Context, title: String, url: String, headers: Map<String, String>): Boolean {
        if (url.isBlank()) return false
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(url), "video/*")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("title", title)
            if (headers.isNotEmpty()) {
                val flat = ArrayList<String>(headers.size * 2)
                headers.forEach { (k, v) -> flat += k; flat += v }
                putExtra("headers", flat.toTypedArray())
                headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value?.let { putExtra("User-Agent", it) }
                headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value?.let { putExtra("Referer", it) }
            }
        }
        val pm = ctx.packageManager
        val resolved = runCatching { pm.queryIntentActivities(intent, 0) }.getOrNull().orEmpty()
            .filter { it.activityInfo?.packageName != ctx.packageName }
        if (resolved.isEmpty()) return false
        return runCatching {
            val launch = if (resolved.size > 1) {
                Intent.createChooser(intent, "选择外部播放器").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } else intent
            ctx.startActivity(launch)
            true
        }.getOrDefault(false)
    }
}
