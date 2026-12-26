package dev.personal.tv.audio

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import dev.personal.tv.media.OffsetTextRenderer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.reflect.KProperty

/** 声音设置（记住在本机）+ 给播放器用的处理器 */
object AudioFx {
    private var sp: SharedPreferences? = null

    private class Pref(private val key: String, def: Boolean) {
        val state = mutableStateOf(def)
        @Volatile var raw = def
        fun load(p: SharedPreferences) {
            val v = p.getBoolean(key, raw)
            raw = v
            state.value = v
        }
        operator fun getValue(o: Any?, p: KProperty<*>) = state.value
        operator fun setValue(o: Any?, p: KProperty<*>, v: Boolean) {
            raw = v
            state.value = v
            sp?.edit()?.putBoolean(key, v)?.apply()
        }
    }

    private val nightPref = Pref("night", true)
    private val levelPref = Pref("level", true)
    private val dialogPref = Pref("dialog", false)
    private val passthroughPref = Pref("passthrough", false)
    var night by nightPref
    var level by levelPref
    var dialog by dialogPref
    /** 音频源码直通（跳过 PCM 夜间/对白 DSP，交由外接回音壁/功放解码） */
    var passthrough by passthroughPref

    /** 当前拉平增益（dB），播放器上显示 */
    @Volatile var agcDb = 0.0
        internal set

    fun init(ctx: Context) {
        val p = ctx.getSharedPreferences("audio", Context.MODE_PRIVATE)
        sp = p
        listOf(nightPref, levelPref, dialogPref, passthroughPref).forEach { it.load(p) }
    }

    /**
     * ExoPlayer 用这个 RenderersFactory：
     * - 未开启源码直通时，音频经过 [Processor]（夜间压缩/拉平/对白增强）；开启源码直通时跳过 PCM DSP 便于功放/回音壁接管；
     * - 启用 EXTENSION_RENDERER_MODE_ON（硬解优先，设备不支持 AC3/EAC3/DTS/TrueHD/MLP 等编码时自动无感回落 FFmpeg 软解）；
     * - 可选注入 [subtitleOffsetMs] 时间轴偏移渲染器，用于外挂/内嵌字幕提前或延迟微调。
     */
    @OptIn(UnstableApi::class)
    fun renderers(
        ctx: Context,
        selector: MediaCodecSelector = MediaCodecSelector.DEFAULT,
        subtitleOffsetMs: (() -> Long)? = null,
        audioPassthrough: Boolean = passthrough,
    ) = object : DefaultRenderersFactory(ctx) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context)
                .apply {
                    if (!audioPassthrough) setAudioProcessors(arrayOf(Processor()))
                }
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .build()

        override fun buildTextRenderers(
            context: Context,
            output: TextOutput,
            outputLooper: Looper,
            extensionRendererMode: Int,
            out: ArrayList<Renderer>,
        ) {
            val base = TextRenderer(output, outputLooper)
            out.add(if (subtitleOffsetMs != null) OffsetTextRenderer(base, subtitleOffsetMs) else base)
        }
    }
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        .setMediaCodecSelector(selector)
        .setEnableDecoderFallback(true)

    /**
     * Media3 音频处理器：PCM 16 位 / float 进来，过 [LoudnessDsp] 再出去。
     * 一直处于激活状态，开关在播放中途切换立刻生效，不用重建播放器。
     * （AC3 之类直通给功放的音频不经过这里，那种情况由功放自己的夜间模式管）
     */
    @OptIn(UnstableApi::class)
    class Processor : BaseAudioProcessor() {
        private var dsp: LoudnessDsp? = null
        private var buf = FloatArray(0)

        override fun onConfigure(f: AudioFormat): AudioFormat {
            if (f.sampleRate <= 0 || f.channelCount <= 0) throw UnhandledAudioFormatException(f)
            if (f.encoding != C.ENCODING_PCM_16BIT && f.encoding != C.ENCODING_PCM_FLOAT) throw UnhandledAudioFormatException(f)
            return f
        }

        override fun onFlush() {
            val f = inputAudioFormat
            if (f == AudioFormat.NOT_SET || f.sampleRate <= 0 || f.channelCount <= 0) { dsp = null; return }
            val d = dsp
            // 同样的格式（拖进度、换集）保留拉平状态，只清掉瞬时状态
            if (d != null && d.sampleRate == f.sampleRate && d.channels == f.channelCount) d.reset()
            else dsp = LoudnessDsp(f.sampleRate, f.channelCount)
        }

        override fun onReset() { dsp = null }

        override fun queueInput(input: ByteBuffer) {
            val n = input.remaining()
            if (n == 0) return
            val f = inputAudioFormat
            if (f == AudioFormat.NOT_SET || f.sampleRate <= 0 || f.channelCount <= 0) {
                replaceOutputBuffer(n).put(input).flip()
                return
            }
            val nightOn = nightPref.raw
            val levelOn = levelPref.raw
            val dialogOn = dialogPref.raw
            // 三个音效都关着时直接透传，省掉低配电视每帧 PCM→Float→DSP→Short 的 CPU 开销
            if (!nightOn && !levelOn && !dialogOn) {
                agcDb = 0.0
                replaceOutputBuffer(n).put(input).flip()
                return
            }
            val d = dsp ?: LoudnessDsp(f.sampleRate, f.channelCount).also { dsp = it }
            d.night = nightOn; d.level = levelOn; d.dialog = dialogOn
            val out = replaceOutputBuffer(n)
            val inp = input.order(ByteOrder.nativeOrder())
            val float = f.encoding == C.ENCODING_PCM_FLOAT
            val samples = if (float) n / 4 else n / 2
            if (buf.size < samples) buf = FloatArray(samples)
            val p0 = inp.position()
            if (float) for (i in 0 until samples) {
                val v = inp.getFloat(p0 + i * 4)
                buf[i] = if (v.isFinite()) v else 0f
            }
            else for (i in 0 until samples) buf[i] = inp.getShort(p0 + i * 2) / 32768f
            d.process(buf, samples / d.channels)
            agcDb = if (levelPref.raw) d.agcGainDb else 0.0
            if (float) for (i in 0 until samples) out.putFloat(if (buf[i].isFinite()) buf[i] else 0f)
            else for (i in 0 until samples) {
                val s = buf[i]
                val v = if (s.isFinite()) (s * 32767f).roundToInt().coerceIn(-32768, 32767) else 0
                out.putShort(v.toShort())
            }
            inp.position(inp.limit())
            out.flip()
        }
    }
}
