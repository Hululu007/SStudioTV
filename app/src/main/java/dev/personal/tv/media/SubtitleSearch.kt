package dev.personal.tv.media

import android.content.Context
import android.net.Uri
import com.google.gson.JsonParser
import dev.personal.tv.source.Net
import dev.personal.tv.source.SubtitleTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.abs

/** 在线字幕搜索结果条目 */
data class OnlineSubtitle(
    val id: String,
    val name: String,
    val url: String,
    val ext: String,
    val languages: List<String> = emptyList(),
    val durationMs: Long = 0L,
    val source: String = "迅雷字幕库",
) {
    fun detail(videoDurMs: Long = 0L): String {
        val parts = ArrayList<String>(4)
        if (languages.isNotEmpty()) parts += languages.joinToString("/")
        if (ext.isNotBlank()) parts += ext.uppercase(Locale.US)
        if (durationMs > 0L) {
            val min = (durationMs / 60_000L).toInt()
            parts += if (videoDurMs > 0L && abs(durationMs - videoDurMs) <= 15_000L) "时长匹配" else "${min}分"
        }
        parts += source
        return parts.joinToString(" · ")
    }
}

/**
 * 在线外挂字幕搜索、下载、ZIP 解压与自动编码转 UTF-8 工具。
 * - 使用公开直连迅雷字幕库（国内直连、免 Key、无验证码），按片名 + 集数智能查询并按语言与片长相近度排序；
 * - 下载或接收手机推送的字幕字节时，自动识别 UTF-8 / UTF-16 / GB18030 并统一落盘为 UTF-8，彻底消除 ExoPlayer 乱码。
 */
object SubtitleSearch {
    private const val XUNLEI_API = "https://api-shoulei-ssl.xunlei.com/oracle/subtitle?name="
    private const val MAX_SUB_BYTES = 4 * 1024 * 1024
    private val SUB_EXTS = setOf("ass", "ssa", "srt", "vtt", "ttml")

    /** 为影片与当前集数构造 1–2 个由精确到宽泛的查询词 */
    fun buildQueries(titleName: String, epNumber: Int? = null, isEpisodic: Boolean = false): List<String> {
        val clean = titleName.trim()
        if (clean.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        if (isEpisodic && epNumber != null && epNumber > 0) {
            val ep2 = String.format(Locale.US, "S01E%02d", epNumber)
            out += "$clean $ep2"
            out += "$clean 第${epNumber}集"
        }
        out += clean
        return out.toList()
    }

    /** 解析迅雷字幕库 JSON 响应 */
    internal fun parseXunleiJson(raw: String): List<OnlineSubtitle> {
        val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return emptyList()
        val arr = root.get("data")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val out = ArrayList<OnlineSubtitle>(arr.size())
        for (el in arr) {
            val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val url = o.get("url")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
            if (!url.startsWith("http://") && !url.startsWith("https://")) continue
            val ext = o.get("ext")?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.lowercase(Locale.US)
                ?.ifBlank { guessExt(url) } ?: guessExt(url)
            if (ext !in SUB_EXTS) continue
            val simple = o.get("simple_name")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
            val fullName = o.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
            val name = fullName.ifBlank { simple }.ifBlank { "外挂字幕.$ext" }
            val langs = o.get("languages")?.takeIf { it.isJsonArray }?.asJsonArray
                ?.mapNotNull { it.takeIf { p -> p.isJsonPrimitive }?.asString?.trim()?.takeIf { s -> s.isNotEmpty() } }
                .orEmpty()
            val dur = o.get("duration")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asLong }.getOrDefault(0L) } ?: 0L
            val id = o.get("gcid")?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.ifBlank { null } ?: url
            out += OnlineSubtitle(id = id, name = name, url = url, ext = ext, languages = langs, durationMs = dur)
        }
        return out
    }

    /** 中文优先 + 与当前片长接近优先 + ASS/SRT 优先，并按 URL 去重 */
    internal fun rankAndDedup(items: List<OnlineSubtitle>, videoDurMs: Long = 0L, limit: Int = 20): List<OnlineSubtitle> {
        val seen = HashSet<String>()
        val unique = items.filter { seen.add(it.url) }
        return unique.sortedByDescending { score(it, videoDurMs) }.take(limit)
    }

    private fun score(item: OnlineSubtitle, videoDurMs: Long): Int {
        var s = 0
        val langStr = (item.languages.joinToString(" ") + " " + item.name).lowercase(Locale.US)
        when {
            "简" in langStr || "chs" in langStr || "双语" in langStr || "zh-cn" in langStr -> s += 50
            "繁" in langStr || "cht" in langStr || "中" in langStr || "zh" in langStr -> s += 35
            "英" in langStr || "eng" in langStr -> s += 10
        }
        when (item.ext) {
            "ass", "ssa" -> s += 8
            "srt" -> s += 6
            "vtt" -> s += 4
        }
        if (videoDurMs > 0L && item.durationMs > 0L) {
            val diffSec = abs(item.durationMs - videoDurMs) / 1000L
            s += when {
                diffSec <= 10 -> 40
                diffSec <= 30 -> 25
                diffSec <= 120 -> 10
                diffSec > 600 -> -20
                else -> 0
            }
        }
        return s
    }

    /** 在线搜索外挂字幕（IO 线程执行） */
    suspend fun search(
        query: String,
        epNumber: Int? = null,
        isEpisodic: Boolean = false,
        videoDurMs: Long = 0L,
    ): List<OnlineSubtitle> = withContext(Dispatchers.IO) {
        val queries = buildQueries(query, epNumber, isEpisodic)
        if (queries.isEmpty()) return@withContext emptyList()
        val all = ArrayList<OnlineSubtitle>()
        for (q in queries) {
            val encoded = URLEncoder.encode(q, "UTF-8")
            val req = Request.Builder()
                .url(XUNLEI_API + encoded)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36")
                .get()
                .build()
            val raw = runCatching {
                Net.sourceClient.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) "" else r.body?.string().orEmpty()
                }
            }.getOrDefault("")
            val parsed = parseXunleiJson(raw)
            all += parsed
            if (all.size >= 12) break
        }
        rankAndDedup(all, videoDurMs)
    }

    /**
     * 解包（若为 ZIP 提取首个字幕文件）并自动识别编码转成标准 UTF-8 文本。
     * 返回 Pair(规范化扩展名, UTF-8 文本)。
     */
    internal fun extractAndDecodeUtf8(rawBytes: ByteArray, nameHint: String = "", extHint: String = ""): Pair<String, String> {
        require(rawBytes.isNotEmpty()) { "字幕内容为空" }
        require(rawBytes.size <= MAX_SUB_BYTES) { "字幕文件超过 4 MB 限制" }
        val isZip = rawBytes.size >= 4 && rawBytes[0] == 0x50.toByte() && rawBytes[1] == 0x4B.toByte()
        if (isZip) {
            val extracted = extractFirstFromZip(rawBytes)
                ?: throw IllegalArgumentException("压缩包内未找到支持的字幕文件（srt/ass/ssa/vtt）")
            return extracted.first to decodeToUtf8(extracted.second)
        }
        val ext = normalizeExt(extHint.ifBlank { guessExt(nameHint) })
        return ext to decodeToUtf8(rawBytes)
    }

    private fun extractFirstFromZip(zipBytes: ByteArray): Pair<String, ByteArray>? {
        val candidates = ArrayList<Pair<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    val ext = guessExt(entry.name)
                    if (ext in SUB_EXTS) {
                        val bytes = zis.readBytes()
                        if (bytes.isNotEmpty() && bytes.size <= MAX_SUB_BYTES) {
                            candidates += ext to bytes
                            if (candidates.size >= 8) break
                        }
                    }
                }
                zis.closeEntry()
            }
        }
        return candidates.maxByOrNull { (ext, _) -> if (ext == "ass" || ext == "ssa") 2 else 1 }
    }

    /** 自动探测 UTF-8 BOM / UTF-16 / 严格 UTF-8 / GB18030，输出干净 UTF-8 字符串 */
    internal fun decodeToUtf8(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        // UTF-8 BOM
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        // UTF-16LE / UTF-16BE BOM
        if (bytes.size >= 2) {
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            }
            if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            }
        }
        // 严格 UTF-8 校验：任何非法字节序列立即回落 GB18030
        val utf8 = try {
            val dec = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            dec.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
        if (utf8 != null) return utf8
        val gb = runCatching { Charset.forName("GB18030") }.getOrElse { Charsets.UTF_8 }
        return String(bytes, gb)
    }

    /** 下载在线字幕到本地 UTF-8 缓存文件，返回可直接喂给 ExoPlayer 的 SubtitleTrack */
    suspend fun downloadToLocal(ctx: Context, item: OnlineSubtitle): SubtitleTrack = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(item.url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36")
            .get()
            .build()
        val raw = Net.sourceClient.newCall(req).execute().use { r ->
            if (!r.isSuccessful) error("下载字幕失败（HTTP ${r.code}）")
            r.body?.bytes() ?: error("字幕内容为空")
        }
        saveLocalBytes(ctx, item.name, raw, item.ext, lang = inferLang(item.languages))
    }

    /** 将字节内容（本地文件 / 手机局域网推送 / URL 下载）标准化为 UTF-8 本地字幕文件 */
    fun saveLocalBytes(
        ctx: Context,
        displayName: String,
        rawBytes: ByteArray,
        extHint: String = "",
        lang: String = "zh",
    ): SubtitleTrack {
        val (ext, utf8Text) = extractAndDecodeUtf8(rawBytes, displayName, extHint)
        val dir = File(ctx.cacheDir, "ext-subs").apply { mkdirs() }
        // 清理过旧缓存（最多留 24 份）
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(24)?.forEach { runCatching { it.delete() } }
        val safeBase = displayName.substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N}_-]+"), "_").take(40).ifBlank { "sub" }
        val outFile = File(dir, "${System.currentTimeMillis()}_${safeBase}.$ext")
        outFile.writeText(utf8Text, Charsets.UTF_8)
        val label = displayName.trim().ifBlank { "外挂字幕.$ext" }
        return SubtitleTrack(
            url = Uri.fromFile(outFile).toString(),
            name = label,
            lang = lang,
            format = ext,
        )
    }

    fun guessExt(pathOrUrl: String): String {
        val clean = pathOrUrl.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        val ext = clean.substringAfterLast('.', "")
        return if (ext in SUB_EXTS) ext else "srt"
    }

    private fun normalizeExt(raw: String): String {
        val c = raw.trim().lowercase(Locale.US).removePrefix(".")
        return if (c in SUB_EXTS) c else "srt"
    }

    private fun inferLang(langs: List<String>): String {
        val joined = langs.joinToString(" ").lowercase(Locale.US)
        return when {
            "繁" in joined || "cht" in joined -> "zh-TW"
            "简" in joined || "中" in joined || "chs" in joined -> "zh-CN"
            "英" in joined || "eng" in joined -> "en"
            else -> "zh"
        }
    }
}
