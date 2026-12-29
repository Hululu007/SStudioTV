package dev.personal.tv.media

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import dev.personal.tv.data.Prefs
import dev.personal.tv.source.AdRule
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.net.URI
import kotlin.math.abs

/**
 * 默认开启的 HLS/M3U8 切片去广告与网页嗅探广告域名拦截器：
 * 1. 支持标准 TVBox 配置的 `rules`（时长匹配与正则规则）以及内置常见采集站去广告规则；
 * 2. 对带 `#EXT-X-ENDLIST` 的点播流，安全识别 `#EXT-X-DISCONTINUITY` 夹带的异源短广告块并剔除；
 * 3. 保留 `#EXT-X-KEY` 加密上下文连续性；内置安全护栏（剔除比例超 30% 或清空时原样回退），宁可漏放绝不误伤正片。
 */
object AdFilter {
    private const val TAG = "AdFilter"
    private const val MAX_PLAYLIST_BYTES = 2 * 1024 * 1024

    /** 内置常见采集站 M3U8 去广告规则（与配置自带 rules 合并生效） */
    val DEFAULT_RULES: List<AdRule> = listOf(
        AdRule(
            name = "量子广告",
            hosts = listOf("vip.lz", "hd.lz", ".cdnlz", "lz-cdn"),
            regex = listOf(
                "#EXT-X-DISCONTINUITY\\r?\\n#EXTINF:6\\.433333,[\\s\\S]*?#EXT-X-DISCONTINUITY",
                "18.5333",
                "18.533333",
                "6.433333",
            ),
        ),
        AdRule(
            name = "非凡广告",
            hosts = listOf("vip.ffzy", "hd.ffzy", "super.ffzy", "ffzy"),
            regex = listOf("25.0666", "25.08", "20.52", "25.1", "25.1999", "19.08", "17.76", "15.02"),
        ),
        AdRule(
            name = "暴风广告",
            hosts = listOf("bfzy", "bfbfvip", "bfengbf", "rrcdnbf"),
            regex = listOf("#EXTINF:[^\\n]*\\r?\\n[^#\\n]*adjump[^\\n]*\\.ts[^\\n]*"),
        ),
        AdRule(
            name = "索尼广告",
            hosts = listOf("suonizy", "snzy"),
            regex = listOf("15.1666", "15.2666", "16.3333", "15.266667", "15.166667"),
        ),
        AdRule(
            name = "海外看广告",
            hosts = listOf("haiwaikan"),
            regex = listOf("10.0099", "10.3333", "16.0599", "8.1748", "12.33", "10.85"),
        ),
        AdRule(
            name = "快看广告",
            hosts = listOf("kuaikan", "kkzy"),
            regex = listOf("#EXT-X-DISCONTINUITY\\r?\\n#EXTINF:4\\.766667,[\\s\\S]*?#EXT-X-DISCONTINUITY"),
        ),
    )

    /** 网页嗅探默认拦截的常见广告/统计域名 */
    val DEFAULT_AD_HOSTS: List<String> = listOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "cpro.baidu.com",
        "pos.baidu.com",
        "hm.baidu.com",
        "eclick.baidu.com",
        "union.sogou.com",
        "cnzz.com",
        "umeng.com",
        "51.la",
        "pv.vipwm.cc",
        "mozai.4gtv.tv",
        "static-mozai.4gtv.tv",
    )

    private val NUMERIC_DURATION = Regex("^\\d+(?:\\.\\d+)?$")
    private val EXTINF_DUR = Regex("^#EXTINF:\\s*(\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
    private val AD_SEG_PATH = Regex("(?:adjump|(?:/|^)(?:ads?|guanggao|advert|sponsor|promo)(?:/|_|\\.|\\d))", RegexOption.IGNORE_CASE)

    /** 合并配置里的 ads 与默认广告域名（关闭去广告开关时返回空） */
    fun adHosts(configAds: List<String>, enabled: Boolean = Prefs.adFilter): List<String> {
        if (!enabled) return emptyList()
        if (configAds.isEmpty()) return DEFAULT_AD_HOSTS
        val seen = LinkedHashSet<String>(configAds.size + DEFAULT_AD_HOSTS.size)
        configAds.forEach { it.trim().takeIf(String::isNotEmpty)?.let(seen::add) }
        DEFAULT_AD_HOSTS.forEach(seen::add)
        return seen.toList()
    }

    internal fun hostMatches(urlHost: String, pattern: String): Boolean {
        val p = pattern.trim()
        if (p.isEmpty()) return true
        val h = urlHost.lowercase()
        val pl = p.lowercase()
        if (pl in h) return true
        if (p.any { it in "*?+^$[]()" }) {
            return runCatching { Regex(p, RegexOption.IGNORE_CASE).containsMatchIn(urlHost) }.getOrDefault(false)
        }
        return false
    }

    private data class Seg(
        val metaLines: List<String>,
        val extinf: String,
        val uri: String,
        val durationSec: Double,
        val keyLine: String?,
    )

    private data class Block(
        val leadingTags: List<String>,
        val segs: MutableList<Seg>,
        val hadDiscontinuityBefore: Boolean,
        val hadDiscontinuityAfter: Boolean,
    ) {
        val totalDuration: Double get() = segs.sumOf { it.durationSec }
    }

    /**
     * 清洗点播 M3U8 文本中的插播广告切片；非媒体列表、直播流（无 ENDLIST）或命中安全护栏时原样返回。
     */
    fun cleanM3u8(url: String, content: String, configRules: List<AdRule> = emptyList()): String {
        val trimmed = content.removePrefix("\uFEFF").trimStart()
        if (!trimmed.startsWith("#EXTM3U")) return content
        // Master playlist（多清晰度索引）不做切片过滤
        if ("#EXT-X-STREAM-INF" in trimmed || "#EXTINF:" !in trimmed) return content

        val host = runCatching { URI(url).host.orEmpty() }.getOrDefault("")
        val activeRules = (configRules + DEFAULT_RULES).filter { r ->
            r.regex.isNotEmpty() && (r.hosts.isEmpty() || (host.isNotEmpty() && r.hosts.any { hostMatches(host, it) }))
        }
        val durationTargets = ArrayList<Double>()
        val regexPatterns = ArrayList<Regex>()
        for (rule in activeRules) {
            for (pat in rule.regex) {
                val p = pat.trim()
                if (p.isEmpty()) continue
                if (NUMERIC_DURATION.matches(p)) {
                    p.toDoubleOrNull()?.takeIf { it > 0.5 && it <= 120.0 }?.let(durationTargets::add)
                } else {
                    runCatching { Regex(p, RegexOption.IGNORE_CASE) }.getOrNull()?.let(regexPatterns::add)
                }
            }
        }

        // 第一步：执行规则里的显式正则清洗（先做局部正则，再做结构化分块分析）
        var working = trimmed
        for (rx in regexPatterns) {
            val replaced = runCatching { working.replace(rx, "") }.getOrDefault(working)
            if (replaced.isNotBlank() && "#EXTINF:" in replaced) {
                working = replaced
            }
        }

        val rawLines = working.lines()
        val hasEndList = rawLines.any { it.trim().equals("#EXT-X-ENDLIST", ignoreCase = true) }

        // 解析为头部 + Discontinuity 分块 + 尾部
        val header = ArrayList<String>()
        val footer = ArrayList<String>()
        val blocks = ArrayList<Block>()

        var inBody = false
        var seenEnd = false
        var currentKey: String? = null
        var pendingMeta = ArrayList<String>()
        var pendingExtinf: String? = null
        var pendingDur = 0.0
        var curBlock = Block(ArrayList(), ArrayList(), hadDiscontinuityBefore = false, hadDiscontinuityAfter = false)

        fun flushBlock(nextHasDisc: Boolean) {
            if (curBlock.segs.isNotEmpty()) {
                blocks += curBlock.copy(hadDiscontinuityAfter = nextHasDisc)
            }
            curBlock = Block(ArrayList(), ArrayList(), hadDiscontinuityBefore = nextHasDisc, hadDiscontinuityAfter = false)
        }

        for (raw in rawLines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (seenEnd) {
                footer += line
                continue
            }
            if (line.equals("#EXT-X-ENDLIST", ignoreCase = true)) {
                flushBlock(nextHasDisc = false)
                footer += line
                seenEnd = true
                continue
            }
            if (line.startsWith("#EXT-X-KEY", ignoreCase = true)) {
                currentKey = line
                if (!inBody) {
                    header += line
                } else {
                    pendingMeta += line
                }
                continue
            }
            if (line.equals("#EXT-X-DISCONTINUITY", ignoreCase = true)) {
                inBody = true
                flushBlock(nextHasDisc = true)
                continue
            }
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                inBody = true
                pendingExtinf = line
                pendingDur = EXTINF_DUR.find(line)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                continue
            }
            if (line.startsWith("#")) {
                if (!inBody) header += line else pendingMeta += line
                continue
            }
            // 分片 URI 行
            val ext = pendingExtinf
            if (ext != null) {
                curBlock.segs += Seg(pendingMeta, ext, line, pendingDur, currentKey)
                pendingMeta = ArrayList()
                pendingExtinf = null
                pendingDur = 0.0
            } else if (!inBody) {
                header += line
            }
        }
        if (!seenEnd) flushBlock(nextHasDisc = false)

        val origTotalSegs = blocks.sumOf { it.segs.size }
        if (origTotalSegs == 0) return content
        val origTotalDur = blocks.sumOf { it.totalDuration }

        // 计算主正片分片路径特征（用于启发式识别异源短广告块）
        val domSig = if (hasEndList && origTotalSegs >= 15 && origTotalDur >= 180.0 && blocks.size >= 2) {
            dominantSignature(blocks)
        } else null

        val keptBlocks = ArrayList<Block>(blocks.size)
        var removedSegs = 0

        for (b in blocks) {
            // 先按单条分片路径关键词剔除显式广告片（如 adjump.ts / /ad/1.ts）
            val filteredSegs = b.segs.filterNot { isExplicitAdSegment(it.uri) }
            val explicitDropped = b.segs.size - filteredSegs.size
            if (filteredSegs.isEmpty()) {
                removedSegs += b.segs.size
                continue
            }
            val block = if (explicitDropped > 0) b.copy(segs = filteredSegs.toMutableList()) else b
            val dur = block.totalDuration
            val isDiscBounded = block.hadDiscontinuityBefore || block.hadDiscontinuityAfter

            // 第二步：TVBox 规则时长匹配（整块总时长命中，或块内单切片精确命中且块 <= 45s）
            val hitDurationRule = isDiscBounded && block.segs.size <= 30 && dur <= 90.0 && durationTargets.any { target ->
                abs(dur - target) <= 0.08 ||
                    (dur <= 45.0 && block.segs.any { abs(it.durationSec - target) <= 0.02 })
            }
            if (hitDurationRule) {
                removedSegs += b.segs.size
                continue
            }

            // 第三步：安全启发式（仅 VOD，且被 DISCONTINUITY 切开、短于 65s 且 <= 25 片、且全部切片路径/域名与主正片显著不同）
            val hitHeuristic = domSig != null &&
                isDiscBounded &&
                block.segs.size <= 25 &&
                dur in 2.0..65.0 &&
                dur < origTotalDur * 0.15 &&
                block.segs.all { segSignature(it.uri) != domSig }
            if (hitHeuristic) {
                removedSegs += b.segs.size
                continue
            }

            removedSegs += explicitDropped
            keptBlocks += block
        }

        // 若无删减且正则也未改动，原样返回
        if (removedSegs == 0 && working == trimmed) return content

        val keptSegs = keptBlocks.sumOf { it.segs.size }
        // 安全护栏：绝不允许删光，也不允许删掉超过 30% 的切片（防误伤分段/合集视频）
        if (keptSegs == 0 || removedSegs > origTotalSegs * 0.30) {
            return content
        }

        // 重建干净的 M3U8，维护 #EXT-X-KEY 连续性，消除首尾与连续重复的 DISCONTINUITY
        val sb = StringBuilder(content.length)
        header.forEach { sb.append(it).append('\n') }
        var emittedKey: String? = header.lastOrNull { it.startsWith("#EXT-X-KEY", ignoreCase = true) }
        for ((idx, b) in keptBlocks.withIndex()) {
            if (idx > 0 && (b.hadDiscontinuityBefore || keptBlocks[idx - 1].hadDiscontinuityAfter)) {
                sb.append("#EXT-X-DISCONTINUITY\n")
            }
            for (seg in b.segs) {
                val hasOwnKey = seg.metaLines.any { it.startsWith("#EXT-X-KEY", ignoreCase = true) }
                if (!hasOwnKey && seg.keyLine != null && seg.keyLine != emittedKey) {
                    sb.append(seg.keyLine).append('\n')
                    emittedKey = seg.keyLine
                }
                for (m in seg.metaLines) {
                    if (m.startsWith("#EXT-X-KEY", ignoreCase = true)) {
                        if (m == emittedKey) continue
                        emittedKey = m
                    }
                    sb.append(m).append('\n')
                }
                sb.append(seg.extinf).append('\n')
                sb.append(seg.uri).append('\n')
            }
        }
        footer.forEach { sb.append(it).append('\n') }
        runCatching { Log.i(TAG, "M3U8 去广告：移除 $removedSegs/$origTotalSegs 片 (${host.ifEmpty { "local" }})") }
        return sb.toString()
    }

    private fun isExplicitAdSegment(uri: String): Boolean = AD_SEG_PATH.containsMatchIn(uri)

    /** 提取切片路径特征（域名 + 目录，或无目录时的文件名前缀），用于区分正片流与异源插播广告 */
    internal fun segSignature(uri: String): String {
        val clean = uri.substringBefore('?').substringBefore('#').trim()
        if (clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)) {
            val u = runCatching { URI(clean) }.getOrNull()
            if (u != null) {
                val path = u.path.orEmpty()
                val dir = path.substringBeforeLast('/', "")
                return "abs:${u.host.orEmpty().lowercase()}:$dir"
            }
        }
        val slash = clean.lastIndexOf('/')
        if (slash >= 0) {
            return "rel:${clean.substring(0, slash)}"
        }
        // 纯文件名（如 seg_001.ts vs ad_01.ts）：取数字前的字母前缀，至少 2 个字符，否则归一到 "rel:"
        val prefix = clean.substringBeforeLast('.').takeWhile { !it.isDigit() }
        return if (prefix.length >= 2) "file:${prefix.lowercase()}" else "rel:"
    }

    private fun dominantSignature(blocks: List<Block>): String? {
        val counts = HashMap<String, Int>()
        var total = 0
        for (b in blocks) {
            for (s in b.segs) {
                val sig = segSignature(s.uri)
                counts[sig] = (counts[sig] ?: 0) + 1
                total++
            }
        }
        val best = counts.entries.maxByOrNull { it.value } ?: return null
        return if (best.value * 10 >= total * 7) best.key else null
    }
}

/**
 * 透明包裹 Media3 DataSource.Factory：仅当 [Prefs.adFilter] 开启且请求为 HLS M3U8 列表（<= 2MB）时，
 * 在内存中执行 [AdFilter.cleanM3u8] 再交给 Media3 解析；其它音视频切片/MP4/字幕 100% 零拷贝直通。
 */
@OptIn(UnstableApi::class)
class AdFilterDataSourceFactory(
    private val upstream: DataSource.Factory,
    private val rulesProvider: () -> List<AdRule>,
) : DataSource.Factory {

    override fun createDataSource(): DataSource = AdFilterDataSource(upstream.createDataSource(), rulesProvider)

    private class AdFilterDataSource(
        private val delegate: DataSource,
        private val rulesProvider: () -> List<AdRule>,
    ) : DataSource {

        private var filtered: InputStream? = null
        private var activeUri: Uri? = null

        override fun addTransferListener(transferListener: TransferListener) {
            delegate.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            filtered = null
            activeUri = dataSpec.uri
            val len = delegate.open(dataSpec)
            if (!Prefs.adFilter) return len
            if (!isCandidatePlaylist(dataSpec.uri, delegate.responseHeaders, len)) return len

            val buf = ByteArrayOutputStream()
            val tmp = ByteArray(8192)
            var exceeded = false
            while (true) {
                val n = delegate.read(tmp, 0, tmp.size)
                if (n == C.RESULT_END_OF_INPUT || n < 0) break
                buf.write(tmp, 0, n)
                if (buf.size() > 2 * 1024 * 1024) {
                    exceeded = true
                    break
                }
            }
            val rawBytes = buf.toByteArray()
            if (exceeded) {
                // 超大文件不是常规 M3U8：无缝把已读字节拼回下游流，不丢一字节
                filtered = SequenceInputStream(ByteArrayInputStream(rawBytes), DelegateInputStream(delegate))
                return len
            }
            val text = rawBytes.toString(Charsets.UTF_8)
            val cleaned = if (text.removePrefix("\uFEFF").trimStart().startsWith("#EXTM3U")) {
                AdFilter.cleanM3u8(dataSpec.uri.toString(), text, rulesProvider())
            } else {
                text
            }
            val outBytes = if (cleaned === text) rawBytes else cleaned.toByteArray(Charsets.UTF_8)
            filtered = ByteArrayInputStream(outBytes)
            return outBytes.size.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val stream = filtered ?: return delegate.read(buffer, offset, length)
            val n = stream.read(buffer, offset, length)
            return if (n < 0) C.RESULT_END_OF_INPUT else n
        }

        override fun getUri(): Uri? = delegate.uri ?: activeUri

        override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders

        override fun close() {
            filtered?.let { runCatching { it.close() } }
            filtered = null
            delegate.close()
        }

        private fun isCandidatePlaylist(uri: Uri, headers: Map<String, List<String>>, len: Long): Boolean {
            if (len > 2L * 1024 * 1024) return false
            val path = uri.path.orEmpty().lowercase()
            if (path.endsWith(".m3u8") || path.endsWith(".m3u")) return true
            val ct = headers.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                ?.value?.firstOrNull().orEmpty().lowercase()
            return "mpegurl" in ct
        }

        private class DelegateInputStream(private val ds: DataSource) : InputStream() {
            private val one = ByteArray(1)
            override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = ds.read(b, off, len)
                return if (n == C.RESULT_END_OF_INPUT) -1 else n
            }
        }
    }
}
