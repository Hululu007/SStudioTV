package dev.personal.tv.data

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

internal val appScope = CoroutineScope(
    SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> Log.w("AppScope", "uncaught", e) },
)
internal val gson = Gson()

private val fileLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

/**
 * 存一份 JSON 到 filesDir：先写临时文件、刷到盘上（fsync）再改名。
 * 电视棒靠电视 USB 供电，一关电视就断电；不刷盘的话改名可能先落盘、内容还没写进去。
 * 按文件路径加锁，避免并发保存同时写同一个 .tmp 导致文件损坏。
 */
internal fun saveJson(f: File, v: Any) {
    val lock = fileLocks[f.absolutePath] ?: Any().let { fileLocks.putIfAbsent(f.absolutePath, it) ?: it }
    synchronized(lock) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        java.io.FileOutputStream(tmp).use { out ->
            out.write(gson.toJson(v).toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }
}

/**
 * 片库：豆瓣条目的本地缓存 + 各种列表。界面直接读这里的 state，接口回来后自动刷新。
 * 缓存存在 filesDir/catalog.json，冷启动先显示上次的，再后台刷新。
 */
object Catalog {
    private const val TAG = "Catalog"
    private val titles = mutableStateMapOf<String, Title>()
    private val hotTv = mutableStateListOf<String>()
    private val hotMovie = mutableStateListOf<String>()
    private val heats = mutableStateMapOf<String, Heat>()
    private val recs = mutableStateMapOf<String, List<String>>()
    private var hotAt = 0L
    private val inflight: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
    /** 仅在数据实际改动时递增，供防抖落盘监听，避免每次快照全表扫描 titles.values */
    private var dirtyVersion by androidx.compose.runtime.mutableIntStateOf(0)
    private fun markDirty() { dirtyVersion++ }

    /** 最近一次拉豆瓣失败的原因，首页没数据时显示 */
    var error by mutableStateOf<String?>(null)
        private set
    var loading by mutableStateOf(false)
        private set

    private lateinit var file: File

    private class Saved(val titles: List<Title>?, val hotTv: List<String>?, val hotMovie: List<String>?, val hotAt: Long)

    @OptIn(FlowPreview::class)
    fun init(ctx: Context) {
        file = File(ctx.filesDir, "catalog.json")
        appScope.launch {
            val loaded = runCatching {
                if (file.exists()) gson.fromJson(file.readText(), Saved::class.java) else null
            }.onFailure { Log.w(TAG, "load", it) }.getOrNull()
            if (loaded != null) {
                withContext(Dispatchers.Main) {
                    @Suppress("SENSELESS_COMPARISON")
                    loaded.titles?.filter { it != null && it.isValid() }?.forEach { t ->
                        val cur = titles[t.id]
                        if (cur == null) titles[t.id] = t
                    }
                    if (hotTv.isEmpty()) loaded.hotTv?.filterNotNull()?.let { hotTv.addAll(it) }
                    if (hotMovie.isEmpty()) loaded.hotMovie?.filterNotNull()?.let { hotMovie.addAll(it) }
                    if (hotAt == 0L) hotAt = loaded.hotAt
                }
            }
            // 加载完成后再挂落盘监听，防止启动瞬间误写空表；且仅看 O(1) 版本号不扫全表
            appScope.launch {
                snapshotFlow { dirtyVersion }
                    .drop(1).debounce(2500).collect { save() }
            }
            if (System.currentTimeMillis() - hotAt > HOT_STALE_MS || hotTv.isEmpty() || hotMovie.isEmpty()) {
                refreshHot()
                // 电视刚开机 Wi-Fi 尚未就绪时首刷可能失败：若首页仍空，8 秒后静默补拉一次
                if (hotTv.isEmpty() && hotMovie.isEmpty()) {
                    kotlinx.coroutines.delay(8_000L)
                    if (hotTv.isEmpty() && hotMovie.isEmpty()) refreshHot()
                }
            }
            // 给首屏渲染和用户第一时间点播让路，再做连载更新与预取
            kotlinx.coroutines.delay(if (DeviceTier.lowEnd) 8000L else 5000L)
            refreshAllAiring()
            prefetch()
        }
    }

    /**
     * 后台预取：温和限速（单并发 + 间隔），仅预热剧集/电影首屏与前几部热门详情，
     * 避免新家庭网络一启动就突发数十个豆瓣请求触发 403/429 拖垮前台最新片单拉取。
     */
    private suspend fun prefetch() {
        val low = DeviceTier.lowEnd
        val cats = listOf("tv" to "电视剧", "movie" to "电影")
        for ((type, tag) in cats) {
            if (Douban.isBackgroundCoolingDown()) return
            runCatching { browse(type, listOf(tag), "U", 0, if (low) 30 else 60, 0f, background = true) }
            kotlinx.coroutines.delay(450L)
        }
        for (t in hot().take(if (low) 4 else 8)) {
            if (Douban.isBackgroundCoolingDown()) return
            if (titles[t.id]?.full == true) continue
            runCatching { ensureFull(t.id, background = true) }
            kotlinx.coroutines.delay(400L)
        }
        Log.i(TAG, "prefetch done (lowEnd=$low)")
    }

    private fun save() = runCatching {
        // 只留和自己有关的和最近的，免得越存越大
        val keep = (Store.progress.keys + Store.wish + hotTv + hotMovie).toSet()
        val list = titles.values.sortedByDescending { it.id in keep }.take(4000)
        saveJson(file, Saved(list, hotTv.toList(), hotMovie.toList(), hotAt))
    }.onFailure { Log.w(TAG, "save", it) }

    fun get(id: String): Title? = titles[id]

    /** 片源里搜到的（豆瓣没有）：放进片库好打开详情；同 id 已有的照样换成新的（海报、简介可能更全） */
    fun putSource(list: List<Title>) {
        if (list.isEmpty()) return
        list.forEach { titles[it.id] = it }
        markDirty()
    }

    /** 合并：列表接口的残缺数据不覆盖已经补全的详情，只更新评分和海报 */
    fun put(list: List<Title>) {
        if (list.isEmpty()) return
        for (t in list) {
            val old = titles[t.id]
            titles[t.id] = when {
                old == null -> t
                old.full && !t.full -> old.copy(score = t.score ?: old.score, ratingCount = maxOf(t.ratingCount, old.ratingCount), poster = old.poster ?: t.poster)
                    .withEpsFrom(t)
                else -> t.copy(poster = t.poster ?: old.poster)
            }
        }
        markDirty()
    }

    /** 线路找到的集数比豆瓣写的多（豆瓣还没更新），按线路的算 */
    fun bumpAired(id: String, eps: Int) {
        val t = titles[id] ?: return
        if (!t.isEpisodic || eps <= t.airedEps) return
        titles[id] = t.copy(airedEps = eps, totalEps = maxOf(t.totalEps, eps), schedule = t.schedule.takeIf { eps < t.totalEps })
        markDirty()
    }

    // ---------------------------------------------------------------- 最近热门

    /** 剧集和电影穿插：两部剧一部电影 */
    fun hot(): List<Title> {
        val tv = hotTv.mapNotNull { titles[it] }.filter { it.id !in Store.hidden }
        val mv = hotMovie.mapNotNull { titles[it] }.filter { it.id !in Store.hidden }
        val out = ArrayList<Title>()
        var i = 0; var j = 0
        while (i < tv.size || j < mv.size) {
            repeat(2) { if (i < tv.size) out += tv[i++] }
            if (j < mv.size) out += mv[j++]
        }
        return out.distinctBy { it.id }
    }

    private const val HOT_STALE_MS = 30 * 60_000L
    private val hotLock = Mutex()

    /** 前台恢复时检查：距上次刷新超过 30 分钟、或上次失败/列表为空时静默刷新最新热门 */
    suspend fun refreshHotIfStale(maxAgeMs: Long = HOT_STALE_MS) {
        if (System.currentTimeMillis() - hotAt > maxAgeMs || hotTv.isEmpty() || hotMovie.isEmpty() || error != null) {
            refreshHot(force = false)
        }
    }

    /**
     * 刷新首页「最近热门」：剧集和电影并行独立拉取，单边失败不丢弃另一边的新数据；
     * 空回包绝不清空现有片单；[force] = true 跳过本地磁盘缓存强制拉最新。
     */
    suspend fun refreshHot(force: Boolean = false): Boolean = hotLock.withLock {
        withContext(Dispatchers.IO) {
            withContext(Dispatchers.Main) { loading = true }
            try {
                val (tvRes, mvRes) = coroutineScope {
                    val tvJob = async { runCatching { Douban.recentHot("tv", 30, force = force) } }
                    val mvJob = async { runCatching { Douban.recentHot("movie", 20, force = force) } }
                    tvJob.await() to mvJob.await()
                }
                val tv = tvRes.getOrNull().orEmpty()
                val mv = mvRes.getOrNull().orEmpty()
                val anyUpdated = tv.isNotEmpty() || mv.isNotEmpty()
                withContext(Dispatchers.Main) {
                    if (anyUpdated) {
                        put(tv + mv)
                        if (tv.isNotEmpty()) {
                            hotTv.clear()
                            hotTv.addAll(tv.map { it.id }.distinct())
                        }
                        if (mv.isNotEmpty()) {
                            hotMovie.clear()
                            hotMovie.addAll(mv.map { it.id }.distinct())
                        }
                        hotAt = System.currentTimeMillis()
                        error = null
                        markDirty()
                    } else {
                        val err = tvRes.exceptionOrNull() ?: mvRes.exceptionOrNull()
                        Log.w(TAG, "hot", err)
                        error = "豆瓣连不上：${err?.message ?: "返回为空"}"
                    }
                }
                if (tvRes.isFailure) Log.w(TAG, "hot tv failed", tvRes.exceptionOrNull())
                if (mvRes.isFailure) Log.w(TAG, "hot movie failed", mvRes.exceptionOrNull())
                anyUpdated
            } catch (e: Throwable) {
                Log.w(TAG, "hot", e)
                withContext(Dispatchers.Main) { error = "豆瓣连不上：${e.message}" }
                false
            } finally {
                withContext(Dispatchers.Main) { loading = false }
            }
        }
    }

    // ---------------------------------------------------------------- 详情

    // 按片目 id 分锁：同一部片去重，但不同片目可并发拉详情，用户点进详情页不会被后台预取卡住
    private val detailLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    /** 补全详情（导演、简介、集数），已补全的直接返回；连载中的顺手在后台重拉一次集数 */
    suspend fun ensureFull(id: String, background: Boolean = false): Title? {
        titles[id]?.takeIf { it.full }?.let { if (!background && it.airing) appScope.launch { refreshAiring(id) }; return it }
        val t = titles[id] ?: return null
        val lock = detailLocks[id] ?: Mutex().let { detailLocks.putIfAbsent(id, it) ?: it }
        return lock.withLock {
            titles[id]?.takeIf { it.full }?.let { return@withLock it }
            runCatching { withContext(Dispatchers.IO) { Douban.detail(id, t.dtype, background = background) } }
                .onFailure { Log.w(TAG, "detail $id", it) }
                .getOrNull()?.let { d ->
                    val merged = d.copy(poster = d.poster ?: t.poster)
                    withContext(Dispatchers.Main) { titles[id] = merged; markDirty() }
                    merged
                } ?: t
        }
    }

    /** 本次启动已经重拉过集数的，不重复拉 */
    private val airingChecked: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

    /**
     * 连载中的剧重拉详情看出到第几集、完结没有。补全过的条目存在 catalog.json 里不会再拉，
     * 不重拉的话完结了首页还一直写「更新中」。详情缓存 6 小时内直接用。
     */
    private suspend fun refreshAiring(id: String) {
        if (Douban.isBackgroundCoolingDown()) return
        val old = titles[id]?.takeIf { it.full && it.airing } ?: return
        if (!airingChecked.add(id)) return
        val d = runCatching { withContext(Dispatchers.IO) { Douban.detail(id, old.dtype, maxAge = 6 * 3600_000L, background = true) } }
            .onFailure { Log.w(TAG, "airing $id", it); airingChecked.remove(id) }
            .getOrNull() ?: return
        withContext(Dispatchers.Main) {
            val cur = titles[id] ?: old
            titles[id] = d.copy(poster = d.poster ?: cur.poster).withEpsFrom(cur)
            markDirty()
        }
    }

    /** 启动时把在看的、想看的、首页热门里还在连载的都重拉一遍集数（低速串行避免触发限流） */
    private suspend fun refreshAllAiring() {
        val ids = (Store.progress.keys + Store.wish + hotTv).distinct().filter { titles[it]?.airing == true }
        for (id in ids) {
            if (Douban.isBackgroundCoolingDown()) break
            refreshAiring(id)
            kotlinx.coroutines.delay(350L)
        }
        Log.i(TAG, "airing refreshed ${ids.size}")
        // 只改了集数，条目数没变，存盘的监听不会触发，这里自己存
        if (ids.isNotEmpty()) save()
    }

    fun heat(id: String): Heat? = heats[id]

    suspend fun loadHeat(t: Title) {
        if (t.fromSource) return
        if (heats.containsKey(t.id) || !inflight.add("heat:${t.id}")) return
        try {
            runCatching { withContext(Dispatchers.IO) { Douban.rating(t) } }.getOrNull()?.let {
                withContext(Dispatchers.Main) { heats[t.id] = it }
            }
        } finally { inflight.remove("heat:${t.id}") }
    }

    // ---------------------------------------------------------------- 找类似

    suspend fun loadSimilar(t: Title) {
        if (t.fromSource) return
        if (recs.containsKey(t.id) || !inflight.add("rec:${t.id}")) return
        try {
            val list = runCatching { withContext(Dispatchers.IO) { Douban.recommendations(t) } }.getOrNull() ?: return
            withContext(Dispatchers.Main) {
                put(list)
                recs[t.id] = list.map { it.id }.distinct()
            }
        } finally { inflight.remove("rec:${t.id}") }
    }

    /** 喜欢这部的也喜欢 来自豆瓣；同导演 / 同主演 / 同标签 在本地已知的片里找 */
    fun similar(t: Title, source: SimilarSource): List<Title> {
        val others = titles.values.filter { it.id != t.id && it.id !in Store.hidden }
        val list = when (source) {
            SimilarSource.ALSO_LIKED -> recs[t.id].orEmpty().mapNotNull { titles[it] }.filter { it.id !in Store.hidden }
            SimilarSource.DIRECTOR -> {
                val ds = t.director.split(" / ").filter { it.isNotBlank() }
                others.filter { o -> ds.any { it in o.director } }
            }
            SimilarSource.CAST -> others.filter { o -> o.cast.any { it in t.cast } }
            SimilarSource.TAG -> others.filter { o -> o.genres.isNotEmpty() && o.genres.firstOrNull() == t.genres.firstOrNull() && o.kind == t.kind }
                .sortedByDescending { it.score ?: 0f }
        }
        return list.take(12)
    }

    // ---------------------------------------------------------------- 搜索

    /**
     * 首字母只能在本地认识的片里找（豆瓣接口不认拼音）：热门、找片翻过的、看过的、想看的，
     * 大头在 [SearchIndex]，见 [search]。
     */
    /**
     * 搜索：本地认识的片（看过、想看、热门、找片翻过的）+ 片库索引（一万多部，见 [SearchIndex]）。
     * [remote] = true 时（输入法打的中文 / 英文）再加豆瓣联想，覆盖全部豆瓣。
     */
    suspend fun search(q: String, remote: Boolean): List<Title> {
        val key = q.uppercase().replace(" ", "")
        SearchIndex.ensureLoaded()
        val idx = withContext(Dispatchers.Default) { SearchIndex.search(q) }
        val sug = if (remote) remoteSearch(q) else emptyList()
        // 改表在主线程；匹配、排序（要算拼音首字母）放后台，几千部也不卡遥控器
        val all = withContext(Dispatchers.Main) {
            put(sug)
            // 索引里的条目只在本地还没有时放进来，不覆盖已有的完整数据
            idx.forEach { e -> if (titles[e.id] == null) titles[e.id] = e.toTitle() }
            titles.values.toList()
        }
        val hidden = Store.hidden.toSet()
        val mine = Store.progress.keys.toSet() + Store.wish.toSet()
        return withContext(Dispatchers.Default) {
            val byId = all.associateBy { it.id }
            val idxIds = idx.map { it.id }.toSet()
            val out = LinkedHashMap<String, Title>()
            // 联想排最前（豆瓣自己排的相关度），然后是完全匹配，再按评价人数
            sug.forEach { byId[it.id]?.let { t -> out[t.id] = t } }
            all.asSequence()
                .filter { it.id !in hidden && (it.id in idxIds || matches(it, q, key)) }
                .sortedWith(
                    compareByDescending<Title> { it.initials == key || it.name == q }
                        .thenByDescending { it.id in mine }
                        .thenByDescending { it.ratingCount },
                )
                .forEach { if (!out.containsKey(it.id)) out[it.id] = it }
            out.values.filter { it.id !in hidden }.take(60)
        }
    }

    /**
     * 输入法搜索：豆瓣联想 + 全站搜索 + 英文换个单复数再搜，一起拉，合起来按人数排。
     * 联想带英文原名，搜索带类型和评分，同一部两边都有就拼起来。
     */
    private suspend fun remoteSearch(q: String): List<Title> = coroutineScope {
        val jobs = listOf(async(Dispatchers.IO) { runCatching { Douban.suggest(q) }.getOrNull().orEmpty() }) +
            (listOf(q) + SearchQuery.variants(q)).map { v -> async(Dispatchers.IO) { runCatching { Douban.search(v) }.getOrNull().orEmpty() } }
        val byId = LinkedHashMap<String, Title>()
        jobs.awaitAll().flatten().forEach { t ->
            val o = byId[t.id]
            byId[t.id] = if (o == null) t else t.copy(origName = t.origName.ifEmpty { o.origName }, poster = t.poster ?: o.poster)
        }
        SearchQuery.rank(byId.values.toList(), q)
    }

    private fun matches(t: Title, q: String, key: String) =
        key.isNotEmpty() && (t.initials.startsWith(key) || t.name.contains(q, true) || (key.length >= 2 && t.initials.contains(key)))

    suspend fun suggest(q: String): List<Title> {
        val list = runCatching { withContext(Dispatchers.IO) { Douban.suggest(q) } }.getOrNull().orEmpty()
        withContext(Dispatchers.Main) { put(list) }
        return list.mapNotNull { titles[it.id] }
    }


    // ---------------------------------------------------------------- 找片

    suspend fun browse(
        type: String,
        tags: List<String>,
        sort: String,
        start: Int,
        count: Int,
        minScore: Float,
        force: Boolean = false,
        background: Boolean = false,
    ): List<Title> {
        val list = withContext(Dispatchers.IO) {
            Douban.recommend(type, tags, sort, start, count, minScore, force = force, background = background)
        }
        withContext(Dispatchers.Main) { put(list) }
        return list.map { titles[it.id] ?: it }
    }
}

/**
 * 本地状态：观看进度、本地想看、不感兴趣。只存在本机（filesDir/store.json），不关联任何账号。
 */
object Store {
    val progress = mutableStateMapOf<String, Progress>()
    val wish: SnapshotStateList<String> = mutableStateListOf()
    val hidden: SnapshotStateList<String> = mutableStateListOf()
    val wishOps = mutableStateMapOf<String, dev.personal.tv.link.SyncOp>()
    val hiddenOps = mutableStateMapOf<String, dev.personal.tv.link.SyncOp>()
    /** 单剧片头/片尾跳过配置（titleId -> SkipSpec），随 store.json 持久化 */
    val skips = mutableStateMapOf<String, SkipSpec>()
    /** 单剧播放偏好（画面比例 / 倍速 / 字幕偏移），随 store.json 持久化 */
    val playPrefs = mutableStateMapOf<String, TitlePlayPref>()

    private lateinit var file: File
    private class Saved(
        val progress: List<Progress>?,
        val wish: List<String>?,
        val hidden: List<String>?,
        val wishOps: Map<String, dev.personal.tv.link.SyncOp>? = null,
        val hiddenOps: Map<String, dev.personal.tv.link.SyncOp>? = null,
        val skips: Map<String, SkipSpec>? = null,
        val playPrefs: Map<String, TitlePlayPref>? = null,
    )

    @OptIn(FlowPreview::class)
    fun init(ctx: Context) {
        file = File(ctx.filesDir, "store.json")
        appScope.launch {
            val loaded = runCatching {
                if (file.exists()) gson.fromJson(file.readText(), Saved::class.java) else null
            }.onFailure {
                // 读不出来（写坏了）：先把坏文件留一份，别让下一次保存用空表盖掉，以后还能手动救
                Log.w("Store", "load", it)
                runCatching { file.renameTo(File(file.parentFile, "store.json.bad-${System.currentTimeMillis()}")) }
            }.getOrNull()
            if (loaded != null) {
                withContext(Dispatchers.Main) {
                    @Suppress("SENSELESS_COMPARISON")
                    loaded.progress?.filter { it != null && it.titleId != null }?.forEach {
                        if (!progress.containsKey(it.titleId)) progress[it.titleId] = it
                    }
                    loaded.wish?.filterNotNull()?.forEach { if (it !in wish) wish.add(it) }
                    loaded.hidden?.filterNotNull()?.forEach { if (it !in hidden) hidden.add(it) }
                    @Suppress("SENSELESS_COMPARISON")
                    loaded.wishOps?.forEach { (k, v) -> if (k != null && v != null && !wishOps.containsKey(k)) wishOps[k] = v }
                    @Suppress("SENSELESS_COMPARISON")
                    loaded.hiddenOps?.forEach { (k, v) -> if (k != null && v != null && !hiddenOps.containsKey(k)) hiddenOps[k] = v }
                    @Suppress("SENSELESS_COMPARISON")
                    loaded.skips?.forEach { (k, v) ->
                        if (k != null && v != null && (v.introSec > 0 || v.outroSec > 0) && !skips.containsKey(k)) skips[k] = v
                    }
                    @Suppress("SENSELESS_COMPARISON")
                    loaded.playPrefs?.forEach { (k, v) ->
                        if (k != null && v != null && !v.isDefault && !playPrefs.containsKey(k)) playPrefs[k] = v
                    }
                    // 兼容老版本 store.json：已有条目给一个基准时间戳 1，不覆盖后续真实操作
                    wish.forEach { id -> if (!wishOps.containsKey(id)) wishOps[id] = dev.personal.tv.link.SyncOp(true, 1L) }
                    hidden.forEach { id -> if (!hiddenOps.containsKey(id)) hiddenOps[id] = dev.personal.tv.link.SyncOp(true, 1L) }
                }
            }
            snapshotFlow {
                Saved(progress.values.toList(), wish.toList(), hidden.toList(), wishOps.toMap(), hiddenOps.toMap(), skips.toMap(), playPrefs.toMap())
            }.drop(1).debounce(800).collect { saved ->
                runCatching { saveJson(file, saved) }.onFailure { Log.w("Store", "save", it) }
            }
        }
    }

    fun hideFromContinue(id: String) {
        progress[id]?.let {
            progress[id] = it.copy(hiddenFromContinue = true, lastWatched = maxOf(it.lastWatched + 1L, System.currentTimeMillis()))
        }
    }

    fun skipOf(id: String): SkipSpec = skips[id] ?: SkipSpec()

    fun setSkip(id: String, introSec: Int? = null, outroSec: Int? = null) {
        val cur = skipOf(id)
        val next = SkipSpec(
            introSec = (introSec ?: cur.introSec).coerceIn(0, 600),
            outroSec = (outroSec ?: cur.outroSec).coerceIn(0, 600),
        )
        if (next.introSec == 0 && next.outroSec == 0) skips.remove(id) else skips[id] = next
    }

    fun playPrefOf(id: String): TitlePlayPref = playPrefs[id] ?: TitlePlayPref()

    fun setPlayPref(
        id: String,
        aspectMode: Int? = null,
        clearAspect: Boolean = false,
        speed: Float? = null,
        clearSpeed: Boolean = false,
        subOffsetMs: Long? = null,
    ) {
        val cur = playPrefOf(id)
        val nextAspect = when {
            clearAspect -> null
            aspectMode != null -> aspectMode.coerceIn(0, 4)
            else -> cur.aspectMode
        }
        val nextSpeed = when {
            clearSpeed -> null
            speed != null -> speed.takeIf { it.isFinite() }?.coerceIn(0.5f, 3f)?.takeUnless { it == 1f }
            else -> cur.speed
        }
        val nextOffset = (subOffsetMs ?: cur.subOffsetMs).coerceIn(-30_000L, 30_000L)
        val next = TitlePlayPref(aspectMode = nextAspect, speed = nextSpeed, subOffsetMs = nextOffset)
        if (next.isDefault) playPrefs.remove(id) else playPrefs[id] = next
    }

    fun continueWatching(): List<Pair<Title, Progress>> =
        progress.values.filterNot { it.hiddenFromContinue }.sortedByDescending { it.lastWatched }
            .mapNotNull { p -> Catalog.get(p.titleId)?.let { it to p } }

    /** 看完了最新一集，但又出了新集：返回新出的集数 */
    fun newEpisodes(t: Title, p: Progress): Int {
        if (!t.isEpisodic || !p.finishedEp || t.airedEps <= p.ep) return 0
        // 综艺按名字分期（上下期、加更），序号和豆瓣的集数对不上，不算；0.7.1 之前的综艺记录说不清是什么，也不算
        if (p.isNamed(t.name) || t.isVariety && p.named == null && p.epName == null) return 0
        return t.airedEps - p.ep
    }

    fun toggleWish(id: String) {
        val now = System.currentTimeMillis()
        if (id in wish) {
            wish.remove(id)
            wishOps[id] = dev.personal.tv.link.SyncOp(present = false, at = now)
        } else {
            wish.add(0, id)
            wishOps[id] = dev.personal.tv.link.SyncOp(present = true, at = now)
        }
    }

    fun hide(id: String) {
        val now = System.currentTimeMillis()
        if (id !in hidden) hidden.add(id)
        hiddenOps[id] = dev.personal.tv.link.SyncOp(present = true, at = now)
        if (wish.remove(id)) wishOps[id] = dev.personal.tv.link.SyncOp(present = false, at = now)
    }

    /** 导出用于局域网双向同步的数据快照（仅含本机记录及相关片目元数据，不含本机片源线路） */
    fun exportSyncPayload(maxTitles: Int = 200): dev.personal.tv.link.SyncPayload {
        val progList = progress.values.sortedByDescending { it.lastWatched }
        val wishList = wish.toList()
        val ids = LinkedHashSet<String>()
        // 为「想看」预留至少一半配额，避免观看记录超过 maxTitles 后想看片目元数据被挤掉
        val wishReserve = minOf(wishList.size, maxTitles / 2)
        val progBudget = (maxTitles - wishReserve).coerceAtLeast(0)
        progList.take(progBudget).forEach { ids += it.titleId }
        wishList.forEach { if (ids.size < maxTitles) ids += it }
        progList.drop(progBudget).forEach { if (ids.size < maxTitles) ids += it.titleId }
        val titles = ids.mapNotNull { Catalog.get(it) }
        return dev.personal.tv.link.SyncPayload(
            progress = progList.map { dev.personal.tv.link.LinkSync.sanitizeForWire(it) },
            wish = wishList,
            wishOps = wishOps.toMap(),
            hidden = hidden.toList(),
            hiddenOps = hiddenOps.toMap(),
            titles = titles,
        )
    }

    /** 将局域网同步合并结果写回本机 Store 与 Catalog（需在主线程调用） */
    fun applySync(remote: dev.personal.tv.link.SyncPayload): dev.personal.tv.link.LinkSync.MergeResult {
        @Suppress("SENSELESS_COMPARISON")
        val remoteProgIds = remote.progress?.mapNotNull { it?.titleId }.orEmpty()
        @Suppress("SENSELESS_COMPARISON")
        val remoteWishIds = remote.wish?.filterNotNull().orEmpty()
        val knownIds = (progress.keys + wish + remoteProgIds + remoteWishIds).toSet()
        val localTitles = HashMap<String, Title>()
        knownIds.forEach { id -> Catalog.get(id)?.let { localTitles[id] = it } }
        val snapshot = dev.personal.tv.link.LinkSync.StoreSnapshot(
            progress = progress.toMap(),
            wish = wish.toList(),
            wishOps = wishOps.toMap(),
            hidden = hidden.toList(),
            hiddenOps = hiddenOps.toMap(),
            titles = localTitles,
        )
        val merged = dev.personal.tv.link.LinkSync.merge(snapshot, remote)
        if (merged.titlesToUpsert.isNotEmpty()) Catalog.put(merged.titlesToUpsert)
        merged.progress.forEach { (id, p) ->
            if (progress[id] != p) progress[id] = p
        }
        if (wish.toList() != merged.wish) {
            wish.clear()
            wish.addAll(merged.wish)
        }
        merged.wishOps.forEach { (id, op) ->
            if (wishOps[id] != op) wishOps[id] = op
        }
        if (hidden.toList() != merged.hidden) {
            hidden.clear()
            hidden.addAll(merged.hidden)
        }
        merged.hiddenOps.forEach { (id, op) ->
            if (hiddenOps[id] != op) hiddenOps[id] = op
        }
        return merged
    }
}
