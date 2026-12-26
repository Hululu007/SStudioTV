package dev.personal.tv.source

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import okio.ByteString.Companion.encodeUtf8
import java.io.StringReader

/** CMS 接口和插件返回的是同一种 JSON：{"class":[...], "filters":{...}, "list":[{vod_id, vod_name, ...}]} */
data class VodClass(val id: String, val name: String)

/** 单个筛选选项：name = 界面显示名（如「大陆」「2025」「按评分」），value = 传给站点的实际值（空串常代表「全部」） */
data class VodFilterOption(val name: String, val value: String)

/** 一个筛选维度（如「地区」「类型」「年份」「语言」「排序」） */
data class VodFilter(
    val key: String,
    val name: String,
    val values: List<VodFilterOption>,
    /** 站点可选声明的初始值（init）；为空时默认按第一项 */
    val init: String? = null,
) {
    /** 当前维度的默认选中下标（命中 init 用 init，否则第 0 项） */
    val defaultIndex: Int
        get() = init?.let { iv -> values.indexOfFirst { it.value == iv }.takeIf { it >= 0 } } ?: 0
}

data class Episode(val name: String, val url: String)

/** 一个播放来源（flag），比如 lzm3u8、bfzym3u8 */
data class PlayFlag(val name: String, val episodes: List<Episode>)

data class Vod(
    val id: String,
    val name: String,
    val pic: String,
    val remarks: String,
    val year: String,
    val area: String,
    val typeName: String,
    val director: String,
    val actor: String,
    val content: String,
    val flags: List<PlayFlag>,
    /** 影视仓的 vod_tag：「folder」是文件夹（B站个人中心、媒体库、网盘分享的目录），点开是下一层列表，不是详情 */
    val tag: String = "",
    /** 海报宽高比（宽 / 高），插件用 style 指定；null = 默认竖版 */
    val ratio: Float? = null,
    /** 影视仓的 action：点了不进详情，而是调插件的 action(…)（网盘登录、清 Cookie、推送授权这类设置项），插件常常自己弹对话框 */
    val action: String = "",
) {
    val folder get() = tag == "folder"
}

/** [ratio]：整页海报的宽高比（插件给的 style），null = 默认竖版 2:3；[filters]：各分类 type_id 对应的筛选维度表 */
data class VodPage(
    val classes: List<VodClass>,
    val list: List<Vod>,
    val ratio: Float? = null,
    val filters: Map<String, List<VodFilter>> = emptyMap(),
)

/** 外挂字幕条目：TVBox playerContent 返回的 subs 数组元素 */
data class SubtitleTrack(
    val url: String,
    val name: String,
    val lang: String = "",
    val format: String = "",
) {
    /** 推断 Media3 所需 MIME 类型（优先显式 format，否则按扩展名推断） */
    fun mimeType(): String {
        val f = format.trim().lowercase()
        if (f.contains('/')) return f
        val u = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            f in setOf("srt", "subrip") || u.endsWith(".srt") -> "application/x-subrip"
            f in setOf("ass", "ssa") || u.endsWith(".ass") || u.endsWith(".ssa") -> "text/x-ssa"
            f in setOf("vtt", "webvtt") || u.endsWith(".vtt") -> "text/vtt"
            f in setOf("ttml", "xml", "dfxp") || u.endsWith(".ttml") || u.endsWith(".xml") -> "application/ttml+xml"
            else -> "application/x-subrip"
        }
    }
}

/** 播放解析结果。parse = true 表示 url 还是网页，需要再嗅探/解析；subs 为片源附带的外挂字幕列表 */
data class PlayInfo(
    val url: String,
    val headers: Map<String, String>,
    val parse: Boolean,
    val jx: Boolean,
    val alternatives: List<String> = emptyList(),
    val subs: List<SubtitleTrack> = emptyList(),
) {
    /** 探测出来的格式（hls / dash / mp4 / html…），地址没有扩展名时播放器靠它选解码方式 */
    var format: String? = null
}

/** 插件自己说的失败原因（要登录网盘、触发验证、资源失效…），原样给人看 */
class PluginError(msg: String) : Exception(msg)

object VodJson {

    fun page(text: String): VodPage {
        val o = root(text) ?: return VodPage(emptyList(), emptyList())
        val classes = o.arr("class").mapNotNull { it.obj() }.map {
            VodClass(it.str("type_id").orEmpty(), it.str("type_name").orEmpty())
        }
        return VodPage(classes, o.arr("list").mapNotNull { it.obj() }.map(::vod), style(o), parseFilters(o))
    }

    /**
     * 解析 TVBox 标准 filters 结构：{"<type_id>": [{"key":"area","name":"地区","value":[{"n":"全部","v":""}, ...]}]}。
     * 兼容常见片源差异：
     * - filters 为转义 JSON 字符串；
     * - filters 为顶层数组（部分站点在 categoryContent 直接返回数组而非按 tid 分组的对象）→ 归入通配键 "*"；
     * - 分类 class 列表项内联 filters / filter 数组 → 自动挂载到对应 type_id；
     * - 某分类下为单个对象而非数组；
     * - 选项字段用 n/v、name/value 或 title/value，v 为数字或缺失；
     * - 过滤空选项与无意义的单空项维度，并按 v 去重保序。
     */
    internal fun parseFilters(o: JsonObject): Map<String, List<VodFilter>> {
        val out = LinkedHashMap<String, List<VodFilter>>()
        // 1. 先检查 class 数组里各分类是否内联自带 filters / filter
        for (clsElem in o.arr("class")) {
            val co = clsElem.obj() ?: continue
            val tid = co.str("type_id")?.trim().orEmpty()
            if (tid.isEmpty()) continue
            val inlineRaw = co.get("filters") ?: co.get("filter") ?: continue
            val parsed = parseFilterGroupList(inlineRaw)
            if (parsed.isNotEmpty()) out[tid] = parsed
        }
        // 2. 再解析顶层 filters 字段（对象 / 数组 / 转义 JSON 字符串）
        val raw = o.get("filters") ?: o.get("filter") ?: return out
        val resolved: JsonElement = when {
            raw.isJsonObject || raw.isJsonArray -> raw
            raw.isJsonPrimitive && raw.asJsonPrimitive.isString -> {
                val s = raw.asString.trim()
                runCatching { JsonParser.parseReader(JsonReader(StringReader(s)).apply { isLenient = true }) }.getOrNull()
                    ?: return out
            }
            else -> return out
        }
        when {
            resolved.isJsonArray -> {
                val parsed = parseFilterGroupList(resolved)
                if (parsed.isNotEmpty()) out["*"] = parsed
            }
            resolved.isJsonObject -> {
                for ((rawTid, elem) in resolved.asJsonObject.entrySet()) {
                    val tid = rawTid.trim()
                    if (tid.isEmpty()) continue
                    val parsed = parseFilterGroupList(elem)
                    if (parsed.isNotEmpty()) out[tid] = parsed
                }
            }
        }
        return out
    }

    private fun parseFilterGroupList(elem: JsonElement): List<VodFilter> {
        val actual = if (elem.isJsonPrimitive && elem.asJsonPrimitive.isString) {
            runCatching { JsonParser.parseReader(JsonReader(StringReader(elem.asString)).apply { isLenient = true }) }.getOrNull()
                ?: return emptyList()
        } else elem
        val groupElems: List<JsonElement> = when {
            actual.isJsonArray -> actual.asJsonArray.toList()
            actual.isJsonObject -> listOf(actual)
            else -> emptyList()
        }
        return groupElems.mapNotNull { parseFilterGroup(it.obj()) }
    }

    private fun parseFilterGroup(fo: JsonObject?): VodFilter? {
        fo ?: return null
        val key = (fo.str("key") ?: fo.str("k"))?.trim().orEmpty()
        if (key.isEmpty()) return null
        val name = (fo.str("name") ?: fo.str("n") ?: key).trim().ifEmpty { key }
        val init = fo.str("init")?.takeIf { it.isNotEmpty() }
        val arr = (fo.get("value") ?: fo.get("values") ?: fo.get("options"))
            ?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
        val seenVals = HashSet<String>()
        val opts = ArrayList<VodFilterOption>()
        for (item in arr) {
            val vo = item.obj() ?: continue
            val optName = (vo.str("n") ?: vo.str("name") ?: vo.str("title"))?.trim().orEmpty()
            if (optName.isEmpty()) continue
            val optVal = vo.str("v") ?: vo.str("value") ?: ""
            if (seenVals.add(optVal)) opts += VodFilterOption(optName, optVal)
        }
        if (opts.size < 2 && !(opts.size == 1 && opts[0].value.isNotEmpty())) return null
        return VodFilter(key = key, name = name, values = opts, init = init)
    }

    /** 将筛选 map 编码为规范 JSON（按键排序、忽略空值），用于 :spider 进程 IPC 透传与 CMS ext 编码 */
    internal fun encodeExtend(extend: Map<String, String>): String {
        val obj = JsonObject()
        extend.entries
            .filter { (k, v) -> k.isNotBlank() && v.isNotEmpty() }
            .sortedBy { it.key }
            .forEach { (k, v) -> obj.addProperty(k, v) }
        return obj.toString()
    }

    /** 将 IPC 传入的筛选 JSON 还原为 CatVod Spider 所需的 HashMap<String, String> */
    internal fun decodeExtend(raw: String?): HashMap<String, String> {
        val out = HashMap<String, String>()
        if (raw.isNullOrBlank()) return out
        val obj = root(raw) ?: return out
        for ((k, v) in obj.entrySet()) {
            if (k.isNotBlank() && v.isJsonPrimitive) {
                val sv = v.asString
                if (sv.isNotEmpty()) out[k] = sv
            }
        }
        return out
    }

    /**
     * 构造 CMS JSON / XML 分类请求的 query 参数：
     * - 无筛选时与原协议完全一致（ac, t, pg）；
     * - 有筛选时透传各筛选键（area/year/class/lang/by 等，不覆盖 ac/pg；若筛选键为 t 且非空则允许细分分类），
     *   并附加标准 TVBox Base64 JSON 形式的 ext 参数（若筛选中未自带 ext）。
     */
    internal fun cmsFilterParams(
        tid: String,
        page: Int,
        extend: Map<String, String>,
        ac: String = "detail",
    ): List<Pair<String, String>> {
        val params = LinkedHashMap<String, String>()
        params["ac"] = ac
        params["t"] = tid
        params["pg"] = "$page"
        val clean = extend.entries
            .filter { (k, v) -> k.isNotBlank() && v.isNotEmpty() && k != "ac" && k != "pg" }
            .sortedBy { it.key }
            .associate { it.key to it.value }
        if (clean.isNotEmpty()) {
            for ((k, v) in clean) {
                params[k] = v
            }
            if (!clean.containsKey("ext")) {
                params["ext"] = encodeExtend(clean).encodeUtf8().base64()
            }
        }
        return params.entries.map { it.key to it.value }
    }

    /**
     * 影视仓的 style：{"type":"rect","ratio":1.33} 横版、{"type":"oval"} 圆形、{"type":"list"} 列表。ratio 是宽 / 高。
     * 插件的「海报样式」设置（横版海报）就是靠它。
     */
    private fun style(o: JsonObject): Float? {
        val s = o.get("style")?.obj() ?: return null
        return when (s.str("type")) {
            "rect" -> runCatching { s.get("ratio")?.asFloat }.getOrNull()?.takeIf { it in 0.3f..3f } ?: 0.75f
            "oval" -> 1f
            "list" -> 1.6f
            else -> null
        }
    }

    /** 规范化插件/解析返回的 URL：补全 `//` 协议头，过滤明显无效空白 */
    internal fun normalizeUrl(raw: String): String {
        val u = raw.trim()
        return if (u.startsWith("//")) "https:$u" else u
    }

    /**
     * 插件 playerContent 的结果。没给地址时：parse = 1 且原 id 本身是网页地址，交给解析；
     * 否则是插件在报错（{"msg": "还没有配置夸克 Cookie…", "url": ""}），把 msg 抛出去给界面显示——
     * 以前拿集的 id（base64、「a|||b」之类）当地址去播，只会得到一句看不懂的「播放失败」。
     */
    fun play(text: String, fallbackUrl: String): PlayInfo {
        val o = root(text) ?: return PlayInfo(normalizeUrl(fallbackUrl), emptyMap(), parse = true, jx = false)
        val u = o.get("url")
        // 多清晰度时 url 可能是 ["1080P", "http://…", "720P", "http://…"] 或 "1080P$http://…#720P$http://…"
        val variants = when {
            u?.isJsonArray == true -> u.asJsonArray.toList().let { a ->
                (if (a.size == 1) a else a.filterIndexed { i, _ -> i % 2 == 1 })
                    .mapNotNull { it.takeIf { v -> v.isJsonPrimitive && v.asJsonPrimitive.isString }?.asString }
                    .map(::normalizeUrl)
                    .filter { it.isNotBlank() }.distinct()
            }
            u?.isJsonPrimitive == true && !u.asString.trim().startsWith("http") && "\$http" in u.asString -> {
                u.asString.split('#').mapNotNull { seg ->
                    val k = seg.indexOf('$')
                    if (k >= 0) normalizeUrl(seg.substring(k + 1)) else null
                }.filter { it.startsWith("http") }.distinct()
            }
            else -> emptyList()
        }
        val url = when {
            variants.isNotEmpty() -> variants.first()
            u == null || u.isJsonNull -> ""
            u.isJsonPrimitive -> normalizeUrl(u.asString)
            else -> ""
        }
        val parse = o.int("parse", 0) == 1
        val normalizedFallback = normalizeUrl(fallbackUrl)
        if (url.isEmpty() && !(parse && normalizedFallback.startsWith("http"))) {
            val msg = (o.str("msg") ?: o.str("message") ?: o.str("error"))?.trim()?.takeIf { it.isNotEmpty() }
            throw PluginError(msg ?: "插件没给播放地址")
        }
        val headers = LinkedHashMap<String, String>()
        (o.map("header").ifEmpty { o.map("headers") }).forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) headers[k.trim()] = v.trim()
        }
        (o.str("user-agent") ?: o.str("User-Agent"))?.trim()?.takeIf { it.isNotEmpty() }?.let {
            if (headers.keys.none { k -> k.equals("User-Agent", true) }) headers["User-Agent"] = it
        }
        (o.str("referer") ?: o.str("Referer"))?.trim()?.takeIf { it.isNotEmpty() }?.let {
            if (headers.keys.none { k -> k.equals("Referer", true) }) headers["Referer"] = it
        }
        return PlayInfo(
            url = url.ifBlank { normalizedFallback },
            headers = headers,
            parse = parse,
            jx = o.int("jx", 0) == 1,
            alternatives = variants.drop(1),
            subs = parseSubs(o),
        )
    }

    /**
     * 解析 TVBox playerContent 返回的外挂字幕数组 subs / subtitles / sub。
     * 兼容字段变体：url/src、name/label/title、lang/language、format/mime/type；按 URL 去重保序。
     */
    internal fun parseSubs(o: JsonObject): List<SubtitleTrack> {
        val raw = o.get("subs") ?: o.get("subtitles") ?: o.get("sub") ?: return emptyList()
        val elems: List<JsonElement> = when {
            raw.isJsonArray -> raw.asJsonArray.toList()
            raw.isJsonObject -> listOf(raw)
            else -> emptyList()
        }
        val seen = HashSet<String>()
        val out = ArrayList<SubtitleTrack>()
        for ((i, el) in elems.withIndex()) {
            val so = el.obj() ?: continue
            val rawUrl = (so.str("url") ?: so.str("src")).orEmpty().trim()
            if (rawUrl.isEmpty()) continue
            val normUrl = normalizeUrl(rawUrl)
            if (!normUrl.startsWith("http://") && !normUrl.startsWith("https://")) continue
            if (!seen.add(normUrl)) continue
            val name = (so.str("name") ?: so.str("label") ?: so.str("title"))?.trim().orEmpty()
                .ifEmpty { "外挂字幕 ${i + 1}" }
            val lang = (so.str("lang") ?: so.str("language"))?.trim().orEmpty()
            val fmt = (so.str("format") ?: so.str("mime") ?: so.str("type"))?.trim().orEmpty()
            out += SubtitleTrack(url = normUrl, name = name, lang = lang, format = fmt)
        }
        return out
    }

    /** 构造 TVBox type=4 远程 HTTP Spider 分类请求的 query 参数（含 Base64 JSON 筛选 ext） */
    internal fun t4CategoryParams(
        tid: String,
        page: Int,
        extend: Map<String, String>,
        siteExt: String = "",
    ): List<Pair<String, String>> {
        val params = LinkedHashMap<String, String>()
        params["ac"] = "detail"
        params["t"] = tid
        params["pg"] = "$page"
        params["filter"] = "true"
        val clean = extend.entries
            .filter { (k, v) -> k.isNotBlank() && v.isNotEmpty() }
            .sortedBy { it.key }
            .associate { it.key to it.value }
        if (clean.isNotEmpty()) {
            params["ext"] = encodeExtend(clean).encodeUtf8().base64()
        } else if (siteExt.isNotBlank()) {
            params["extend"] = siteExt
        }
        return params.entries.map { it.key to it.value }
    }

    private fun root(text: String): JsonObject? = runCatching {
        JsonParser.parseReader(JsonReader(StringReader(text)).apply { isLenient = true }).asJsonObject
    }.getOrNull()

    private fun vod(o: JsonObject): Vod {
        val froms = o.str("vod_play_from").orEmpty().split("$$$")
        val urls = o.str("vod_play_url").orEmpty().split("$$$")
        val flags = froms.zip(urls).mapNotNull { (from, list) ->
            val eps = list.split("#").mapIndexedNotNull { i, s ->
                if (s.isBlank()) return@mapIndexedNotNull null
                val idx = s.indexOf('$')
                if (idx < 0) Episode("第 ${i + 1} 集", s) else Episode(s.substring(0, idx), s.substring(idx + 1))
            }
            if (from.isBlank() || eps.isEmpty()) null else PlayFlag(from, eps)
        }
        return Vod(
            id = o.str("vod_id").orEmpty(),
            name = o.str("vod_name").orEmpty(),
            pic = o.str("vod_pic").orEmpty(),
            remarks = o.str("vod_remarks").orEmpty(),
            year = o.str("vod_year").orEmpty(),
            area = o.str("vod_area").orEmpty(),
            typeName = o.str("type_name").orEmpty(),
            director = o.str("vod_director").orEmpty(),
            actor = o.str("vod_actor").orEmpty(),
            content = o.str("vod_content").orEmpty().replace(Regex("<[^>]+>"), "").trim(),
            flags = flags,
            tag = o.str("vod_tag").orEmpty(),
            ratio = style(o),
            action = o.str("action").orEmpty(),
        )
    }
}
