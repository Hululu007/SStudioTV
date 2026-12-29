package dev.personal.tv.data

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.personal.tv.source.Net
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit

/**
 * 豆瓣移动版接口（m.douban.com/rexxar）+ 网页端 JSON 兜底（movie.douban.com/j），不用登录。
 * 全部是阻塞调用，放 IO 线程。
 * 要手机 UA + Referer + bid Cookie，否则在部分家庭网络/NAT 出口易 403；
 * 海报图床 doubanio 不带 Referer 返回 418（见 App 里 Coil 的拦截器）。
 */
object Douban {
    const val UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"
    const val REFERER = "https://m.douban.com/"
    private const val REXXAR_REFERER = "https://m.douban.com/movie/"
    private const val MOVIE_REFERER = "https://movie.douban.com/"
    private const val API = "https://m.douban.com/rexxar/api/v2"
    private const val MOVIE_API = "https://movie.douban.com/j"

    /** 家庭宽带/电视盒子常见 IPv6 路由黑洞或解析慢：优先尝试 IPv4，仍保留 IPv6 兜底 */
    private val ipv4FirstDns = object : Dns {
        override fun lookup(hostname: String) =
            Dns.SYSTEM.lookup(hostname).sortedBy { if (it is Inet4Address) 0 else 1 }
    }

    /** 豆瓣独立网络池：独立 Dispatcher 与连接池，不被 Coil 海报下载、慢配置或 GitHub 更新检查挤占连接 */
    private val client = Net.client.newBuilder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 6
        })
        .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
        .dns(ipv4FirstDns)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** 进程级随机 11 位 bid Cookie（豆瓣标准浏览器标识，降低共享住宅 IP 无 Cookie 触发 403/418 的概率） */
    private val sessionBid: String = run {
        val chars = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
        val r = ThreadLocalRandom.current()
        buildString(11) { repeat(11) { append(chars[r.nextInt(chars.length)]) } }
    }

    private const val MIN = 60_000L
    private const val HOUR = 60 * MIN
    private const val DAY = 24 * HOUR

    /** 接口结果的磁盘缓存：filesDir/douban/<sha1>，文件修改时间就是拉取时间 */
    private var dir: File? = null
    private val refreshing: MutableSet<String> = java.util.Collections.newSetFromMap(ConcurrentHashMap())
    private val bg = Executors.newFixedThreadPool(2) { r -> Thread(r, "douban-bg").apply { isDaemon = true } }

    /** 分域名限流退避（m.douban.com 被限不影响 movie.douban.com 兜底） */
    private val hostBlockedUntil = ConcurrentHashMap<String, Long>()
    private val hostStrikes = ConcurrentHashMap<String, Int>()
    /** 后台预取/建索引遇 403/429 后主动暂停 3 分钟，避免把前台正常拉取拖进封禁 */
    @Volatile private var bgBlockedUntil = 0L

    fun isBackgroundCoolingDown(): Boolean = System.currentTimeMillis() < bgBlockedUntil

    fun init(ctx: Context) {
        dir = File(ctx.filesDir, "douban").apply { mkdirs() }
        // 清掉一个月没用过的
        bg.execute { dir?.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 30 * DAY }?.forEach { it.delete() } }
    }

    /**
     * 拉接口。缓存没过 [ttl] 且合法时直接用；过期了且 [stale] = true：先返回旧的，后台再刷新；
     * [stale] = false（首页热门、前台找片）：过期优先拉新数据，仅在网络失败时退回旧缓存；
     * [force] = true：跳过缓存与软冷却，强制拉最新。
     */
    private fun get(
        url: String,
        q: Map<String, String> = emptyMap(),
        ttl: Long = 0,
        stale: Boolean = false,
        force: Boolean = false,
        background: Boolean = false,
        requireNonEmptyList: Boolean = false,
    ): JsonElement {
        val b = url.toHttpUrl().newBuilder()
        q.forEach { (k, v) -> b.addQueryParameter(k, v) }
        val full = b.build()
        val f = dir?.let { File(it, sha1(full.toString())) }
        val cached = if (f != null && ttl > 0 && f.exists()) {
            readValidCache(f, requireNonEmptyList)
        } else null
        if (!force && cached != null && f != null) {
            val age = System.currentTimeMillis() - f.lastModified()
            if (age < ttl) return cached
            if (stale) {
                if (!isBackgroundCoolingDown() && refreshing.add(f.name)) {
                    bg.execute {
                        runCatching { fetch(full.toString(), f, force = false, background = true, requireNonEmptyList = requireNonEmptyList) }
                        refreshing.remove(f.name)
                    }
                }
                return cached
            }
            return runCatching { fetch(full.toString(), f, force = false, background = background, requireNonEmptyList = requireNonEmptyList) }
                .getOrElse { cached }
        }
        return fetch(full.toString(), if (ttl > 0) f else null, force = force, background = background, requireNonEmptyList = requireNonEmptyList)
    }

    private fun readValidCache(f: File, requireNonEmptyList: Boolean): JsonElement? =
        runCatching { JsonParser.parseString(f.readText()) }.getOrNull()
            ?.takeIf { isCacheableResponse(it, requireNonEmptyList) }

    private fun readStaleCache(url: String, q: Map<String, String>, requireNonEmptyList: Boolean): JsonElement? {
        val f = dir?.let {
            val b = url.toHttpUrl().newBuilder()
            q.forEach { (k, v) -> b.addQueryParameter(k, v) }
            File(it, sha1(b.build().toString()))
        } ?: return null
        return if (f.exists()) readValidCache(f, requireNonEmptyList) else null
    }

    private fun fetch(
        url: String,
        f: File?,
        force: Boolean = false,
        background: Boolean = false,
        requireNonEmptyList: Boolean = false,
    ): JsonElement {
        val now = System.currentTimeMillis()
        if (background && now < bgBlockedUntil) error("豆瓣后台预取冷却中")
        val httpUrl = url.toHttpUrl()
        val host = httpUrl.host
        val blockedUntil = hostBlockedUntil[host] ?: 0L
        if (!force && now < blockedUntil) error("豆瓣请求太多，歇一会儿")

        val isRexxar = host == "m.douban.com"
        val reqBuilder = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", UA)
            .header("Referer", if (isRexxar) REXXAR_REFERER else MOVIE_REFERER)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .header("Cookie", "bid=$sessionBid")
        if (isRexxar) reqBuilder.header("Origin", "https://m.douban.com")
        val req = reqBuilder.build()

        val maxAttempts = if (background) 1 else 2
        var lastErr: Throwable? = null
        for (attempt in 1..maxAttempts) {
            try {
                client.newCall(req).execute().use { r ->
                    val body = r.body?.string().orEmpty()
                    if (r.code == 403 || r.code == 429) {
                        val strikes = synchronized(hostStrikes) {
                            val next = (hostStrikes[host] ?: 0) + 1
                            hostStrikes[host] = next
                            next
                        }
                        val cooldownMs = when (strikes) {
                            1 -> 45_000L
                            2 -> 90_000L
                            else -> 120_000L
                        }
                        val t = System.currentTimeMillis()
                        hostBlockedUntil[host] = t + cooldownMs
                        bgBlockedUntil = t + 3 * MIN
                        error("豆瓣 HTTP ${r.code}")
                    }
                    if (r.code == 408 || r.code >= 500) {
                        throw IOException("豆瓣 HTTP ${r.code}")
                    }
                    if (!r.isSuccessful) error("豆瓣 HTTP ${r.code}")
                    val json = JsonParser.parseString(body)
                    if (!isCacheableResponse(json, requireNonEmptyList = false)) {
                        val msg = json.obj()?.let { it.str("localized_message") ?: it.str("msg") } ?: "返回异常"
                        if (json.obj()?.int("code") == 112) {
                            val t = System.currentTimeMillis()
                            hostBlockedUntil[host] = t + 60_000L
                            bgBlockedUntil = t + 3 * MIN
                        }
                        error("豆瓣接口异常：$msg")
                    }
                    hostStrikes.remove(host)
                    if (f != null && isCacheableResponse(json, requireNonEmptyList)) runCatching {
                        val tmp = File(f.parentFile, f.name + ".tmp")
                        tmp.writeText(body)
                        if (!tmp.renameTo(f)) {
                            f.delete()
                            tmp.renameTo(f)
                        }
                    }
                    return json
                }
            } catch (e: IOException) {
                lastErr = e
                if (attempt < maxAttempts) {
                    runCatching { Thread.sleep(350L + ThreadLocalRandom.current().nextLong(250L)) }
                }
            }
        }
        throw lastErr ?: IOException("豆瓣网络请求失败")
    }

    /**
     * 校验接口返回是否适合作为有效数据/写入磁盘缓存，防止豆瓣返回 200 错误体或空列表污染缓存、锁死旧结果。
     */
    internal fun isCacheableResponse(json: JsonElement, requireNonEmptyList: Boolean): Boolean {
        if (json.isJsonArray) return !requireNonEmptyList || json.asJsonArray.size() > 0
        val o = json.obj() ?: return false
        val hasPayloadKey = o.has("items") || o.has("subjects") || o.has("data") ||
            o.has("title") || o.has("wish_count") || o.has("photos")
        if (!hasPayloadKey && (o.has("code") || o.has("msg") || o.has("localized_message"))) return false
        if (requireNonEmptyList) {
            val list = listOf("items", "subjects", "data").firstNotNullOfOrNull { k ->
                o.get(k)?.takeIf { it.isJsonArray }?.asJsonArray
            }
            return list != null && list.size() > 0
        }
        return true
    }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /**
     * 一张横版剧照（首页大背景、继续观看卡片用）。海报是竖的，裁成横图会切掉脸和片名。
     * 剧照按热度排，前 40 张里取第一张够宽、够大的；电视剧的剧照有不少是竖的截图，实测热门的前 40 张里都有横的。
     * 没有横的返回 null。不走磁盘缓存：结果（一个地址）由 [Stills] 存。
     */
    fun still(id: String, dtype: String): String? {
        val photos = get("$API/$dtype/$id/photos", mapOf("start" to "0", "count" to "40"), background = true).obj()?.arr("photos").orEmpty()
            .mapNotNull { it.obj()?.obj("image")?.obj("large") }
        fun pick(minW: Int) = photos.firstOrNull { l ->
            val w = l.int("width") ?: 0
            val h = l.int("height") ?: 0
            w >= minW && h > 0 && w > h * 1.3f && w < h * 2.6f
        }
        return (pick(1000) ?: pick(560))?.str("url")
    }

    /**
     * 最近热门：type = tv / movie。
     * 主接口走 m.douban.com/rexxar；主接口被限流、超时或返回空列表时自动降级到 movie.douban.com/j/search_subjects；
     * 若双通道均失败且非强制刷新，退回磁盘中最近一份有效缓存，不把首页刷空。
     */
    fun recentHot(type: String, limit: Int = 30, force: Boolean = false): List<Title> {
        val primaryUrl = "$API/subject/recent_hot/$type"
        val primaryQ = mapOf("start" to "0", "limit" to "$limit")
        val primaryRes = runCatching {
            val el = get(primaryUrl, primaryQ, ttl = 10 * MIN, stale = false, force = force, requireNonEmptyList = true)
            el.obj()?.arr("items").orEmpty().mapNotNull { item(it.obj(), type) }
        }
        primaryRes.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }

        val fbUrl = "$MOVIE_API/search_subjects"
        val fbQ = mapOf("type" to type, "tag" to "热门", "page_limit" to "$limit", "page_start" to "0")
        val fbRes = runCatching {
            val el = get(fbUrl, fbQ, ttl = 10 * MIN, stale = false, force = force, requireNonEmptyList = true)
            parseSearchSubjects(el, type)
        }
        fbRes.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }

        if (!force) {
            readStaleCache(primaryUrl, primaryQ, requireNonEmptyList = true)
                ?.obj()?.arr("items").orEmpty().mapNotNull { item(it.obj(), type) }
                .takeIf { it.isNotEmpty() }?.let { return it }
            readStaleCache(fbUrl, fbQ, requireNonEmptyList = true)
                ?.let { parseSearchSubjects(it, type) }
                ?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        throw primaryRes.exceptionOrNull() ?: fbRes.exceptionOrNull() ?: IOException("豆瓣热门返回空数据")
    }

    /**
     * 选片：tags 是逗号分隔的筛选（「悬疑,华语,2020年代」），sort：U 近期热度 / T 综合 / S 高分 / R 首播时间。
     * - 热门/新上线（U/R）缓存缩短为 30 分钟，高分/综合（S/T）2 小时；过期优先拉最新，失败再退回旧缓存；
     * - 主接口失败时前台请求自动降级到 movie.douban.com/j/new_search_subjects。
     */
    fun recommend(
        type: String,
        tags: List<String>,
        sort: String,
        start: Int,
        count: Int,
        minScore: Float = 0f,
        cache: Boolean = true,
        force: Boolean = false,
        background: Boolean = false,
    ): List<Title> {
        val q = mutableMapOf("start" to "$start", "count" to "$count", "sort" to sort, "tags" to tags.joinToString(","))
        if (minScore > 0f) q["score_range"] = "$minScore,10"
        val ttl = when {
            !cache -> 0L
            sort == "U" || sort == "R" -> 30 * MIN
            else -> 2 * HOUR
        }
        val primaryUrl = "$API/$type/recommend"
        val requireNonEmpty = start == 0
        val primaryRes = runCatching {
            val el = get(primaryUrl, q, ttl, stale = false, force = force, background = background, requireNonEmptyList = requireNonEmpty)
            parseRecommendItems(el, type)
        }
        primaryRes.getOrNull()?.let { list ->
            if (list.isNotEmpty() || start > 0 || background) return list
        }
        if (!background) {
            val fbUrl = "$MOVIE_API/new_search_subjects"
            val fbQ = buildFallbackRecommendQuery(type, tags, sort, start, count, minScore)
            val fbRes = runCatching {
                val el = get(fbUrl, fbQ, ttl, stale = false, force = force, background = false, requireNonEmptyList = requireNonEmpty)
                parseNewSearchSubjects(el, type)
            }
            fbRes.getOrNull()?.takeIf { it.isNotEmpty() || start > 0 }?.let { return it }

            if (!force && cache) {
                readStaleCache(primaryUrl, q, requireNonEmptyList = requireNonEmpty)
                    ?.let { parseRecommendItems(it, type) }
                    ?.takeIf { it.isNotEmpty() }?.let { return it }
                readStaleCache(fbUrl, fbQ, requireNonEmptyList = requireNonEmpty)
                    ?.let { parseNewSearchSubjects(it, type) }
                    ?.takeIf { it.isNotEmpty() }?.let { return it }
            }
            if (primaryRes.isSuccess) return primaryRes.getOrDefault(emptyList())
            throw primaryRes.exceptionOrNull() ?: fbRes.exceptionOrNull() ?: IOException("豆瓣选片请求失败")
        }
        return primaryRes.getOrThrow()
    }

    internal fun parseRecommendItems(el: JsonElement, type: String): List<Title> =
        el.obj()?.arr("items").orEmpty()
            .mapNotNull { it.obj() }
            .filter { it.str("type") == null || it.str("type") == "tv" || it.str("type") == "movie" }
            .mapNotNull { item(it, type) }

    /** 解析备用接口 movie.douban.com/j/search_subjects */
    internal fun parseSearchSubjects(el: JsonElement, type: String): List<Title> =
        el.obj()?.arr("subjects").orEmpty().mapNotNull { e ->
            val o = e.obj() ?: return@mapNotNull null
            val id = o.str("id") ?: return@mapNotNull null
            val name = o.str("title") ?: return@mapNotNull null
            val score = o.str("rate")?.toFloatOrNull()?.takeIf { it > 0f }
            val info = o.str("episodes_info").orEmpty()
            val aired = Regex("更新至\\s*(\\d+)").find(info)?.groupValues?.get(1)?.toIntOrNull()
            val all = Regex("(\\d+)集全").find(info)?.groupValues?.get(1)?.toIntOrNull()
            Title(
                id = id,
                name = name,
                year = 0,
                region = "",
                kind = if (type == "movie") Kind.MOVIE else Kind.SERIES,
                genres = emptyList(),
                score = score,
                poster = o.str("cover")?.replace("/s_ratio_poster/", "/m_ratio_poster/"),
                dtype = type,
                totalEps = all ?: aired ?: 1,
                airedEps = aired ?: all ?: 1,
                schedule = if (aired != null) "更新中" else null,
            )
        }

    /** 将 rexxar/recommend 的 tags 转换为 movie.douban.com/j/new_search_subjects 参数 */
    internal fun buildFallbackRecommendQuery(
        type: String,
        tags: List<String>,
        sort: String,
        start: Int,
        count: Int,
        minScore: Float,
    ): Map<String, String> {
        val outTags = ArrayList<String>()
        var genre: String? = null
        var country: String? = null
        var yearRange: String? = null
        for (raw in tags) {
            val t = raw.trim()
            if (t.isEmpty()) continue
            when {
                t in KIND_TAGS -> outTags += t
                t in COUNTRY_TAGS -> country = t
                t == "华语" || t == "欧美" -> outTags += t
                yearRangeOf(t) != null -> yearRange = yearRangeOf(t)
                t in GENRES -> genre = t
                else -> outTags += t
            }
        }
        if (outTags.isEmpty()) outTags += if (type == "movie") "电影" else "电视剧"
        val q = LinkedHashMap<String, String>()
        q["sort"] = sort
        q["range"] = "${if (minScore > 0f) minScore.toString() else "0"},10"
        q["tags"] = outTags.distinct().joinToString(",")
        q["start"] = "$start"
        q["limit"] = "$count"
        if (genre != null && genre !in outTags) q["genres"] = genre
        if (country != null) q["countries"] = country
        if (yearRange != null) q["year_range"] = yearRange
        return q
    }

    internal fun yearRangeOf(tag: String): String? {
        if (Regex("^\\d{4}$").matches(tag)) return "$tag,$tag"
        return when (tag) {
            "2020年代" -> "2020,2029"
            "2010年代" -> "2010,2019"
            "2000年代" -> "2000,2009"
            "90年代" -> "1990,1999"
            "80年代" -> "1980,1989"
            "70年代" -> "1970,1979"
            else -> null
        }
    }

    /** 解析备用接口 movie.douban.com/j/new_search_subjects */
    internal fun parseNewSearchSubjects(el: JsonElement, type: String): List<Title> =
        el.obj()?.arr("data").orEmpty().mapNotNull { e ->
            val o = e.obj() ?: return@mapNotNull null
            val id = o.str("id") ?: return@mapNotNull null
            val name = o.str("title") ?: return@mapNotNull null
            val score = o.str("rate")?.toFloatOrNull()?.takeIf { it > 0f }
            val directors = o.arr("directors").mapNotNull { it.s() }.take(2).joinToString(" / ")
            val casts = o.arr("casts").mapNotNull { it.s() }.take(4)
            Title(
                id = id,
                name = name,
                year = 0,
                region = "",
                kind = if (type == "movie") Kind.MOVIE else Kind.SERIES,
                genres = emptyList(),
                score = score,
                poster = o.str("cover")?.replace("/s_ratio_poster/", "/m_ratio_poster/"),
                dtype = type,
                director = directors,
                cast = casts,
            )
        }

    /** 喜欢这部的也喜欢 */
    fun recommendations(t: Title, background: Boolean = false): List<Title> =
        (get("$API/${t.dtype}/${t.id}/recommendations", ttl = 7 * DAY, stale = true, background = background) as? JsonArray).orEmpty().mapNotNull { item(it.obj(), t.dtype) }

    /** 中文片名联想（不认拼音首字母）。type 一律是 movie，有 episode 的是剧集 */
    fun suggest(q: String): List<Title> =
        (get("https://movie.douban.com/j/subject_suggest", mapOf("q" to q), ttl = DAY) as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e.obj() ?: return@mapNotNull null
            if (o.str("type") != "movie") return@mapNotNull null
            val id = o.str("id") ?: return@mapNotNull null
            val tv = !o.str("episode").isNullOrBlank()
            Title(
                id = id, name = o.str("title").orEmpty(), year = o.str("year")?.take(4)?.toIntOrNull() ?: 0,
                region = "", kind = if (tv) Kind.SERIES else Kind.MOVIE, genres = emptyList(), score = null,
                poster = o.str("img")?.replace("/s_ratio_poster/", "/m_ratio_poster/"),
                dtype = if (tv) "tv" else "movie", origName = o.str("sub_title").orEmpty(),
            )
        }

    private val KIND_TAGS = setOf("电影", "电视剧", "综艺", "动画", "纪录片")
    private val COUNTRY_TAGS = setOf("中国大陆", "中国香港", "中国台湾", "美国", "英国", "日本", "韩国", "泰国", "法国", "德国", "西班牙", "印度")
    private val GENRES = setOf(
        "剧情", "喜剧", "动作", "爱情", "科幻", "动画", "悬疑", "惊悚", "恐怖", "犯罪", "同性", "音乐", "歌舞", "传记", "历史", "战争",
        "西部", "奇幻", "冒险", "灾难", "武侠", "情色", "纪录片", "短片", "家庭", "儿童", "古装", "运动", "黑色电影", "真人秀", "脱口秀", "戏曲",
    )
    private val PIC = Regex("/public/(p\\d+\\.\\w+)")

    /**
     * 全站搜索：中文、英文原名都认，比联想全（联想只给三五条，英文常常搜不到）。
     * card_subtitle 是「地区 / 类型 / 导演 / 主演」，没类型的条目第二段是演员，按类型表过滤。
     */
    fun search(q: String): List<Title> =
        get("$API/search/movie", mapOf("q" to q, "count" to "20"), ttl = DAY).obj()?.arr("items").orEmpty().mapNotNull { e ->
            val o = e.obj() ?: return@mapNotNull null
            val type = o.str("target_type")?.takeIf { it == "movie" || it == "tv" } ?: return@mapNotNull null
            val t = o.obj("target") ?: return@mapNotNull null
            val id = t.str("id") ?: return@mapNotNull null
            val name = t.str("title")?.trim()?.replace(Regex("\\s+"), " ") ?: return@mapNotNull null
            val parts = t.str("card_subtitle").orEmpty().split(" / ").map { it.trim() }
            val genres = parts.getOrNull(1)?.split(" ")?.filter { it in GENRES }.orEmpty()
            val rest = if (genres.isEmpty()) parts.drop(1) else parts.drop(2)
            val rating = t.obj("rating")
            val count = rating?.int("count") ?: 0
            Title(
                id = id, name = name, year = t.str("year")?.take(4)?.toIntOrNull() ?: 0,
                region = parts.getOrNull(0)?.split(" ")?.take(2)?.joinToString(" ").orEmpty(),
                kind = kindOf(type, genres, null), genres = genres,
                score = rating?.float("value")?.takeIf { it > 0f && count > 0 },
                // 搜索给的是带签名的缩略图地址，换成和联想一样的海报地址
                poster = t.str("cover_url")?.let { PIC.find(it) }?.let { "https://img3.doubanio.com/view/photo/m_ratio_poster/public/${it.groupValues[1]}" },
                dtype = type, ratingCount = count,
                director = rest.getOrNull(0).orEmpty().split(" ").filter { it.isNotBlank() }.take(2).joinToString(" / "),
                cast = rest.getOrNull(1).orEmpty().split(" ").filter { it.isNotBlank() }.take(4),
            )
        }

    /** 详情。/movie/{id} 对剧集会 302 到 /tv/{id}，所以类型猜错也没关系 */
    /** [maxAge]：缓存最多用多久。连载中的剧传短的，过期就当场重拉（拉不到还用旧的） */
    fun detail(id: String, dtype: String, maxAge: Long = 3 * DAY, background: Boolean = false): Title {
        val o = get("$API/$dtype/$id", ttl = maxAge, stale = maxAge >= DAY, background = background).obj() ?: error("豆瓣详情格式异常")
        val type = o.str("type") ?: dtype
        val genres = o.arr("genres").mapNotNull { it.s() }
        val rating = o.obj("rating")
        val count = rating?.int("count") ?: 0
        val score = rating?.float("value")?.takeIf { it > 0f && count > 0 }
        val total = o.int("episodes_count") ?: 0
        val info = o.str("episodes_info").orEmpty()
        val aired = Regex("更新至\\s*(\\d+)").find(info)?.groupValues?.get(1)?.toIntOrNull()
        val intro = o.str("intro").orEmpty().trim()
        val kind = kindOf(type, genres, o.bool("is_show"))
        return Title(
            id = id,
            name = o.str("title").orEmpty(),
            year = o.str("year")?.take(4)?.toIntOrNull() ?: 0,
            region = o.arr("countries").mapNotNull { it.s() }.take(2).joinToString(" "),
            kind = kind,
            genres = genres,
            score = score,
            oneLiner = intro.substringBefore('\n').take(60),
            poster = o.obj("pic")?.str("large") ?: o.obj("pic")?.str("normal"),
            dtype = type,
            origName = o.str("original_title").orEmpty().takeIf { it != o.str("title") }.orEmpty(),
            ratingCount = count,
            desc = intro.replace(Regex("\\s*\\n\\s*"), " "),
            director = o.arr("directors").mapNotNull { it.obj()?.str("name") }.take(2).joinToString(" / "),
            cast = o.arr("actors").mapNotNull { it.obj()?.str("name") }.take(4),
            totalEps = if (type == "tv") total.coerceAtLeast(aired ?: 0) else 1,
            airedEps = if (type == "tv") (aired ?: total) else 1,
            schedule = if (aired != null && total > aired) "更新中" else null,
            minutes = o.arr("durations").firstNotNullOfOrNull { it.s()?.let { d -> Regex("(\\d+)").find(d)?.value?.toIntOrNull() } } ?: 0,
            full = true,
        )
    }

    /** 想看 / 在看 / 看过人数、星级分布、「好于 x% 某类片」 */
    fun rating(t: Title, background: Boolean = false): Heat {
        val o = get("$API/${t.dtype}/${t.id}/rating", ttl = DAY, stale = true, background = background).obj() ?: error("豆瓣评分格式异常")
        val stats = o.arr("stats").mapNotNull { runCatching { it.asFloat }.getOrNull()?.takeIf { f -> f.isFinite() } }
        val rank = o.arr("type_ranks").mapNotNull { it.obj() }.maxByOrNull { it.float("rank") ?: 0f }
        val better = rank?.let { r ->
            val pct = ((r.float("rank") ?: 0f) * 100).toInt()
            if (pct > 0) "$pct% ${r.str("type").orEmpty()}" else null
        }
        return Heat(o.int("wish_count") ?: 0, o.int("doing_count") ?: 0, o.int("done_count") ?: 0, stats, better)
    }

    /** 列表条目：card_subtitle 是「2026 / 中国大陆 / 剧情 悬疑 / 导演 / 主演」 */
    private fun item(o: JsonObject?, type: String): Title? {
        o ?: return null
        val id = o.str("id") ?: return null
        val name = o.str("title") ?: return null
        val parts = o.str("card_subtitle").orEmpty().split(" / ").map { it.trim() }
        val year = o.str("year")?.take(4)?.toIntOrNull() ?: parts.getOrNull(0)?.take(4)?.toIntOrNull() ?: 0
        val genres = parts.getOrNull(2)?.split(" ")?.filter { it.isNotBlank() }.orEmpty()
        val t = o.str("type") ?: type
        val rating = o.obj("rating")
        val count = rating?.int("count") ?: 0
        val info = o.str("episodes_info").orEmpty()
        val aired = Regex("更新至\\s*(\\d+)").find(info)?.groupValues?.get(1)?.toIntOrNull()
        val all = Regex("(\\d+)集全").find(info)?.groupValues?.get(1)?.toIntOrNull()
        return Title(
            id = id, name = name, year = year,
            region = parts.getOrNull(1)?.split(" ")?.take(2)?.joinToString(" ").orEmpty(),
            kind = kindOf(t, genres, null),
            genres = genres,
            score = rating?.float("value")?.takeIf { it > 0f && count > 0 },
            poster = o.obj("pic")?.let { it.str("large") ?: it.str("normal") },
            dtype = t,
            ratingCount = count,
            director = parts.getOrNull(3).orEmpty().split(" ").take(2).joinToString(" / "),
            cast = parts.getOrNull(4).orEmpty().split(" ").filter { it.isNotBlank() }.take(4),
            totalEps = all ?: aired ?: 1,
            airedEps = aired ?: all ?: 1,
            schedule = if (aired != null) "更新中" else null,
        )
    }

    private fun kindOf(type: String, genres: List<String>, isShow: Boolean?): Kind = when {
        "动画" in genres -> Kind.ANIME
        "纪录片" in genres -> Kind.DOC
        type == "movie" -> Kind.MOVIE
        isShow == true || "真人秀" in genres || "脱口秀" in genres -> Kind.VARIETY
        else -> Kind.SERIES
    }

    // ---------------------------------------------------------------- json 小工具

    private fun JsonElement?.obj(): JsonObject? = if (this != null && isJsonObject) asJsonObject else null
    private fun JsonElement?.s(): String? = if (this != null && isJsonPrimitive) asString else null
    private fun JsonObject.obj(k: String): JsonObject? = get(k).obj()
    private fun JsonObject.str(k: String): String? = get(k).s()?.takeIf { it.isNotEmpty() }
    private fun JsonObject.int(k: String): Int? = runCatching { get(k)?.takeIf { it.isJsonPrimitive }?.asInt }.getOrNull()
    private fun JsonObject.float(k: String): Float? = runCatching { get(k)?.takeIf { it.isJsonPrimitive }?.asFloat }.getOrNull()
    private fun JsonObject.bool(k: String): Boolean? = runCatching { get(k)?.takeIf { it.isJsonPrimitive }?.asBoolean }.getOrNull()
    private fun JsonObject.arr(k: String): List<JsonElement> = get(k)?.takeIf { it.isJsonArray }?.asJsonArray?.toList().orEmpty()
    private fun JsonArray?.orEmpty(): List<JsonElement> = this?.toList() ?: emptyList()
}
