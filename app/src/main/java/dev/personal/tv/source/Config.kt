package dev.personal.tv.source

import android.util.Base64
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import java.io.StringReader
import java.net.URI
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** 站点类型。type 3 再按 api 细分：csp_ 开头走 jar，.js 结尾走 drpy（还没接）；type 4 走标准远程 HTTP Spider */
enum class SiteKind(val label: String, val supported: Boolean) {
    CMS_XML("CMS·XML", true),
    CMS("CMS", true),
    JAR("JAR", true),
    REMOTE("T4远程", true),
    JS("JS", false),
    OTHER("?", false),
}

data class SiteCfg(
    val key: String,
    val name: String,
    val type: Int,
    val api: String,
    /** 原样传给插件的 ext：字符串原样、对象/数组转成 JSON 文本 */
    val ext: String,
    /** 站点自带的 jar（少见），为空用全局 spider */
    val jar: String?,
    val searchable: Boolean,
    val quickSearch: Boolean,
    val timeout: Int,
    val header: Map<String, String>,
) {
    val kind: SiteKind = when {
        type == 0 -> SiteKind.CMS_XML
        type == 1 -> SiteKind.CMS
        type == 4 && (api.startsWith("http://") || api.startsWith("https://")) -> SiteKind.REMOTE
        type == 3 && api.startsWith("csp_") -> SiteKind.JAR
        type == 3 && api.endsWith(".js") -> SiteKind.JS
        else -> SiteKind.OTHER
    }

    /**
     * 不是影视站的原因（直播、音乐、听书、体育、儿歌、配置页…），是影视站返回 null。
     * 大配置里这种站点能占一半：拿片名去搜只会白等、搜出不相干的东西，线路搜索不搜它们。
     * 网盘搜索站（盘搜 / csp_So*）属于真实影视搜源渠道，不再屏蔽。
     * 只看名字和插件类名，猜错了可以在「设置 → 站点」里把它设成「优先」强制搜。
     */
    val notVideo: String? = run {
        val n = name.replace(Regex("[^\\p{L}\\p{N}]"), "")
        val a = api.removePrefix("csp_")
        NOT_VIDEO.firstOrNull { (_, words, apis) -> words.any { it in n } || apis.any { a.startsWith(it) } }?.first
    }

    /** 是否为网盘聚合搜索站（盘搜 / 易搜 / csp_So*），搜线路时允许保留更多匹配结果 */
    val isPanSearch: Boolean = run {
        val n = name.replace(Regex("[^\\p{L}\\p{N}]"), "")
        val a = api.removePrefix("csp_")
        PAN_SEARCH_WORDS.any { it in n } || PAN_SEARCH_APIS.any { a.startsWith(it, ignoreCase = true) }
    }

    private companion object {
        /** 类别 → 名字里的词、插件类名开头 */
        val NOT_VIDEO = listOf(
            Triple("直播", listOf("直播", "电台"), listOf("Live")),
            Triple("音乐", listOf("音乐", "舞曲", "KTV", "歌曲", "儿歌", "戏曲"), listOf("Music", "Children")),
            Triple("听书", listOf("听书", "有声", "小说", "漫画"), listOf("Book")),
            Triple("体育", listOf("体育", "球赛"), listOf("Sport")),
            Triple("课程", listOf("课堂", "教育", "教学", "学习"), emptyList()),
            Triple("工具", listOf("配置", "设置", "推送", "我的网盘", "本地"), listOf("Push", "PanConfig", "FishConfig", "MyPan", "Config", "Local")),
        )
        val PAN_SEARCH_WORDS = listOf("盘搜", "网盘搜", "云盘搜", "全盘", "易搜", "爱盘", "盘库", "盘迷")
        val PAN_SEARCH_APIS = listOf("So", "YiSo", "PanSou", "PanSearch", "UpYun")
    }
}

/** 解析接口。type 0 网页（加载后嗅探），1 JSON（直接返回地址），2/3 是聚合占位（url 不是 http），flags 为空表示不限来源 */
data class ParseCfg(val name: String, val type: Int, val url: String, val header: Map<String, String>, val flags: List<String>) {
    fun accepts(flag: String) = url.startsWith("http") && (flags.isEmpty() || flag in flags)
}

/** TVBox 去广告规则：匹配域名（为空表示全局）+ M3U8 时长或正则列表 */
data class AdRule(val name: String, val hosts: List<String>, val regex: List<String>)

data class TvConfig(
    val url: String,
    val spider: String?,
    val spiderMd5: String?,
    val sites: List<SiteCfg>,
    val parses: List<ParseCfg>,
    val flags: List<String>,
    val ads: List<String>,
    val lives: List<LiveCfg> = emptyList(),
    val rules: List<AdRule> = emptyList(),
)

/** 直播源：url 指向 txt（「分组,#genre#」+「频道,地址」）或 m3u */
data class LiveCfg(val name: String, val url: String, val ua: String?, val header: Map<String, String>)

object ConfigLoader {

    /** 包里自带的配置文件（asset://名字），只有自己测的包里有；App 启动时设上 */
    var assets: android.content.res.AssetManager? = null
    /** 包里自带配置的本地副本（files/configs/）：升级成不带预置的包以后，已经加过的片源还能用 */
    var dir: java.io.File? = null

    fun assetCopy(name: String) = dir?.let { java.io.File(it, "configs/" + name.replace('/', '_')) }

    /** 把包里的 [name] 存一份到本地（内容变了才写） */
    fun keepAsset(name: String) = runCatching {
        val t = (assets ?: return@runCatching).open(name).bufferedReader().use { it.readText() }
        val f = assetCopy(name) ?: return@runCatching
        if (!f.exists() || f.readText() != t) { f.parentFile?.mkdirs(); f.writeText(t) }
    }

    fun load(url: String): TvConfig {
        val raw = if (url.startsWith("asset://")) {
            val name = url.removePrefix("asset://")
            runCatching { (assets ?: error("asset 不可用")).open(name).bufferedReader().use { it.readText() } }.getOrElse {
                assetCopy(name)?.takeIf { it.exists() }?.readText() ?: error("这个片源只在测试包里有：$name")
            }
        } else Net.get(url, timeoutSec = 30)
        val text = decode(raw)
        return parse(url, text)
    }

    // ---------------------------------------------------------------- 解码

    /**
     * 常见的三种外壳：
     * 1. 明文 JSON（可能带 // 注释）
     * 2. 十六进制，以 "2423"（即 "$#"）开头：AES/CBC，key 在 $#…#$ 之间，iv 是末尾 13 位
     * 3. 图片后面藏 base64：找到 xxxxxxxx** 之后的部分
     */
    fun decode(raw: String): String {
        val s = raw.trim().removePrefix("\uFEFF")
        if (s.startsWith("{") || s.startsWith("[")) return s
        if (s.startsWith("2423")) return decode(aesCbc(s))
        val m = Regex("[A-Za-z0-9]{8}\\*\\*").find(s)
        if (m != null) {
            val b64 = s.substring(m.range.last + 1)
            return decode(String(Base64.decode(b64, Base64.DEFAULT)))
        }
        // 纯 base64
        return runCatching { String(Base64.decode(s, Base64.DEFAULT)) }.getOrNull()
            ?.takeIf { it.trimStart().startsWith("{") } ?: s
    }

    private fun aesCbc(hex: String): String {
        val txt = String(hex2bytes(hex), Charsets.ISO_8859_1).lowercase()
        val kStart = txt.indexOf("$#")
        val kEnd = txt.indexOf("#$", kStart + 2)
        val dStart = hex.indexOf("2324")
        require(kStart >= 0 && kEnd > kStart + 2 && txt.length >= 13 && dStart >= 0 && hex.length >= dStart + 4 + 26) {
            "invalid encrypted config"
        }
        val key = pad(txt.substring(kStart + 2, kEnd))
        val iv = pad(txt.substring(txt.length - 13))
        val data = hex.substring(dStart + 4, hex.length - 26)
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.toByteArray(), "AES"), IvParameterSpec(iv.toByteArray()))
        return String(c.doFinal(hex2bytes(data)), Charsets.UTF_8)
    }

    private fun pad(s: String) = (s + "0".repeat(16)).take(16)

    private fun hex2bytes(h: String) = ByteArray(h.length / 2) { i -> h.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    // ---------------------------------------------------------------- 解析

    fun parse(url: String, text: String): TvConfig {
        val reader = JsonReader(StringReader(text)).apply { isLenient = true }
        val o = JsonParser.parseReader(reader).asJsonObject
        val (spider, md5) = splitMd5(o.str("spider"))
        val usedKeys = HashSet<String>()
        return TvConfig(
            url = url,
            spider = spider?.let { resolve(url, it) },
            spiderMd5 = md5,
            sites = o.arr("sites").mapNotNull { it.obj() }.mapIndexed { idx, s ->
                val ext = s.get("ext")
                val baseKey = (s.str("key") ?: s.str("name")).orEmpty().ifBlank { "site_$idx" }
                var uniqKey = baseKey
                var seq = 2
                while (!usedKeys.add(uniqKey)) uniqKey = "$baseKey#${seq++}"
                SiteCfg(
                    key = uniqKey,
                    name = s.str("name").orEmpty(),
                    type = s.int("type", 0),
                    api = s.str("api").orEmpty(),
                    ext = when {
                        ext == null || ext.isJsonNull -> ""
                        ext.isJsonPrimitive -> ext.asString.let { if (it.startsWith("./") || it.startsWith("../")) resolve(url, it) else it }
                        else -> ext.toString()
                    },
                    jar = splitMd5(s.str("jar")).first?.let { resolve(url, it) },
                    searchable = s.int("searchable", 1) != 0,
                    quickSearch = s.int("quickSearch", 1) != 0,
                    timeout = s.int("timeout", 15),
                    header = s.map("header"),
                )
            },
            parses = o.arr("parses").mapNotNull { it.obj() }.map {
                val ext = it.get("ext")?.obj()
                ParseCfg(
                    name = it.str("name").orEmpty(),
                    type = it.int("type", 0),
                    url = it.str("url").orEmpty(),
                    header = ext?.map("header").orEmpty().ifEmpty { it.map("header") },
                    flags = ext?.arr("flag").orEmpty().mapNotNull { f -> runCatching { f.asString }.getOrNull() },
                )
            },
            flags = o.arr("flags").mapNotNull { runCatching { it.asString }.getOrNull() },
            ads = o.arr("ads").mapNotNull { runCatching { it.asString }.getOrNull() },
            lives = lives(url, o),
            rules = adRules(o),
        )
    }

    private val DURATION_RULE = Regex("^\\d+(?:\\.\\d+)?$")
    private val M3U8_AD_REGEX = Regex("#EXT|EXTINF|DISCONTINUITY|\\.ts|adjump|advert|guanggao", RegexOption.IGNORE_CASE)
    private val NON_AD_RULE_NAME = Regex("嗅探|点击|點擊|proxy", RegexOption.IGNORE_CASE)
    private val AD_RULE_NAME = Regex("广告|廣告|\\bad\\b", RegexOption.IGNORE_CASE)

    /** 仅提取配置 `rules` 中的 M3U8 去广告规则（排除嗅探/点击/代理规则，防止误把嗅探关键词拿去切 M3U8） */
    private fun adRules(o: JsonObject): List<AdRule> = o.arr("rules").mapNotNull { it.obj() }.mapNotNull { r ->
        val name = r.str("name").orEmpty()
        if (NON_AD_RULE_NAME.containsMatchIn(name)) return@mapNotNull null
        val hosts = r.arr("hosts").mapNotNull { runCatching { it.asString }.getOrNull()?.trim()?.takeIf(String::isNotEmpty) }
        val isAdNamed = AD_RULE_NAME.containsMatchIn(name)
        val regex = r.arr("regex").mapNotNull { runCatching { it.asString }.getOrNull()?.trim()?.takeIf(String::isNotEmpty) }
            .filter { p -> DURATION_RULE.matches(p) || M3U8_AD_REGEX.containsMatchIn(p) || isAdNamed }
        if (regex.isEmpty()) null else AdRule(name, hosts, regex)
    }

    /**
     * 两种写法：
     * 新：[{name, url, ua, header}]
     * 旧：[{group: "redirect", channels: [{name, urls: ["proxy://do=live&type=txt&ext=<base64 地址>"]}]}]
     */
    private fun lives(base: String, o: JsonObject): List<LiveCfg> = o.arr("lives").mapNotNull { it.obj() }.flatMap { l ->
        val url = l.str("url")
        if (url != null) {
            listOf(LiveCfg(l.str("name") ?: "直播", resolve(base, url), l.str("ua"), l.map("header")))
        } else {
            l.arr("channels").mapNotNull { it.obj() }.mapNotNull { c ->
                val u = c.arr("urls").firstOrNull()?.let { runCatching { it.asString }.getOrNull() } ?: return@mapNotNull null
                val real = if (u.startsWith("proxy://")) {
                    val ext = Regex("[?&]ext=([^&]+)").find(u.replaceFirst("proxy://", "proxy://x?"))?.groupValues?.get(1) ?: return@mapNotNull null
                    runCatching { String(Base64.decode(ext, Base64.DEFAULT or Base64.URL_SAFE)) }.getOrNull()
                        ?.takeIf { it.startsWith("http") } ?: ext.takeIf { it.startsWith("http") } ?: return@mapNotNull null
                } else u
                LiveCfg(c.str("name") ?: "直播", resolve(base, real), null, emptyMap())
            }
        }
    }.filter { it.url.startsWith("http") }

    /** 单层多线路 {"urls": [{name, url}]}：一个地址里列了好几个配置 */
    fun depots(text: String): List<Pair<String, String>> = runCatching {
        val o = JsonParser.parseReader(JsonReader(StringReader(text)).apply { isLenient = true }).asJsonObject
        o.arr("urls").mapNotNull { it.obj() }.mapNotNull { u -> u.str("url")?.trim()?.takeIf { it.isNotEmpty() }?.let { (u.str("name")?.trim()?.ifEmpty { null } ?: it) to it } }
    }.getOrDefault(emptyList())

    /** 两级多仓 {"storeHouse": [{sourceName, sourceUrl}]}：每个子仓指向一个多线路或单配置地址 */
    fun storeHouse(text: String): List<Pair<String, String>> = runCatching {
        val o = JsonParser.parseReader(JsonReader(StringReader(text)).apply { isLenient = true }).asJsonObject
        o.arr("storeHouse").mapNotNull { it.obj() }.mapNotNull { s ->
            val u = (s.str("sourceUrl") ?: s.str("url"))?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val n = (s.str("sourceName") ?: s.str("name"))?.trim()?.ifEmpty { null } ?: u
            n to u
        }
    }.getOrDefault(emptyList())

    /**
     * 展开单层多线路（urls）或两级多仓（storeHouse → urls / 单配置）：
     * - 用 [visited] 防止多仓循环引用；
     * - 单个子仓拉取失败或为空时跳过，不拖垮其余有效子仓；
     * - 返回 (显示名, 已解析绝对地址) 列表；若非多仓/多线路返回空列表。
     */
    fun expandDepots(
        rootUrl: String,
        text: String,
        fetch: (String) -> String = { Net.get(it, timeoutSec = 25) },
    ): List<Pair<String, String>> {
        val direct = depots(text)
        if (direct.isNotEmpty()) {
            return direct.map { (n, u) -> n to resolve(rootUrl, u) }.distinctBy { it.second }
        }
        val houses = storeHouse(text)
        if (houses.isEmpty()) return emptyList()
        val visited = HashSet<String>().apply { add(rootUrl) }
        val seenUrls = HashSet<String>()
        val out = ArrayList<Pair<String, String>>()
        for ((houseName, rawSubUrl) in houses) {
            val subUrl = resolve(rootUrl, rawSubUrl)
            if (!subUrl.startsWith("http://") && !subUrl.startsWith("https://")) continue
            if (!visited.add(subUrl)) continue
            val subText = runCatching { decode(fetch(subUrl)) }.getOrNull() ?: continue
            val subDepots = depots(subText)
            if (subDepots.isNotEmpty()) {
                for ((n, rawLineUrl) in subDepots) {
                    val lineUrl = resolve(subUrl, rawLineUrl)
                    if (seenUrls.add(lineUrl)) out += "$houseName · $n" to lineUrl
                }
            } else {
                // 子仓本身可能直接是一份单仓 TvConfig（含 sites / lives）
                val validSingle = runCatching { parse(subUrl, subText) }.getOrNull()
                    ?.let { it.sites.isNotEmpty() || it.lives.isNotEmpty() } == true
                if (validSingle && seenUrls.add(subUrl)) out += houseName to subUrl
            }
        }
        return out
    }

    /** "./jar/spider.jar;md5;abc" → ("./jar/spider.jar", "abc") */
    private fun splitMd5(s: String?): Pair<String?, String?> {
        if (s.isNullOrBlank()) return null to null
        val parts = s.split(";md5;")
        return parts[0].trim() to parts.getOrNull(1)?.trim()
    }

    /** 相对路径按配置地址解析；img+ 之类的前缀先剥掉 */
    fun resolve(base: String, path: String): String {
        val p = path.removePrefix("img+")
        if (p.startsWith("http://") || p.startsWith("https://")) return p
        return runCatching { URI(base.substringBefore('?')).resolve(p).toString() }.getOrDefault(p)
    }
}

// ---------------------------------------------------------------- Gson 小工具

internal fun JsonElement.obj(): JsonObject? = if (isJsonObject) asJsonObject else null
internal fun JsonObject.str(k: String): String? = get(k)?.takeIf { it.isJsonPrimitive }?.asString
internal fun JsonObject.int(k: String, def: Int): Int = runCatching { get(k)?.asInt }.getOrNull() ?: def
internal fun JsonObject.arr(k: String): List<JsonElement> = get(k)?.takeIf { it.isJsonArray }?.asJsonArray?.toList() ?: emptyList()
internal fun JsonObject.map(k: String): Map<String, String> {
    val e = get(k) ?: return emptyMap()
    val o = when {
        e.isJsonObject -> e.asJsonObject
        e.isJsonPrimitive -> runCatching { JsonParser.parseString(e.asString).asJsonObject }.getOrNull() ?: return emptyMap()
        else -> return emptyMap()
    }
    return o.entrySet().associate { (kk, v) -> kk to (if (v.isJsonPrimitive) v.asString else v.toString()) }
}
