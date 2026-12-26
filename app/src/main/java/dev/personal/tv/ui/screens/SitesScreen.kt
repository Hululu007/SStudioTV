package dev.personal.tv.ui.screens

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Icon
import dev.personal.tv.data.Catalog
import dev.personal.tv.data.Prefs
import dev.personal.tv.data.Title
import dev.personal.tv.source.SiteCfg
import dev.personal.tv.source.Sites
import dev.personal.tv.source.SourceSearch
import dev.personal.tv.source.Sources
import dev.personal.tv.source.VodClass
import dev.personal.tv.source.VodFilter
import dev.personal.tv.ui.LocalNav
import dev.personal.tv.ui.components.Chip
import dev.personal.tv.ui.components.FocusMemory
import dev.personal.tv.ui.components.Focusable
import dev.personal.tv.ui.components.GlassTone
import dev.personal.tv.ui.components.Hint
import dev.personal.tv.ui.components.PillButton
import dev.personal.tv.ui.components.PosterCell
import dev.personal.tv.ui.components.T
import dev.personal.tv.ui.components.TopAlignScroll
import dev.personal.tv.ui.components.focusBubbleSurface
import dev.personal.tv.ui.components.glassSurface
import dev.personal.tv.ui.components.remembered
import dev.personal.tv.ui.theme.Dimens
import dev.personal.tv.ui.theme.Palette
import dev.personal.tv.ui.theme.TvScale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 首页这一栏的分类 id */
internal const val HOME = "\u0000home"
/** 左栏第一项「豆瓣找片」 */
private const val DOUBAN = "\u0000douban"

/** 一个站点一个分类（含筛选条件组合）的列表，存在单例里：切走再回来不重拉，不同筛选条件严格分桶无串页 */
internal class SitePage {
    val items = mutableStateListOf<Title>()
    var classes by mutableStateOf<List<VodClass>?>(null)
    var filters by mutableStateOf<Map<String, List<VodFilter>>>(emptyMap())
    var page = 0
    var loading by mutableStateOf(false)
    var end by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    /** 海报宽高比（插件的 style），null = 竖版 */
    var ratio by mutableStateOf<Float?>(null)
    /** 这一页里的文件夹：条目 id → 站点里的 vod_id（点开用 categoryContent 拉下一层） */
    val folders = HashMap<String, String>()
    /** 这一页里的设置项（影视仓的 action）：条目 id → action。点了交给插件（[openAction]） */
    val actions = HashMap<String, String>()
}

/** 片源站点分类筛选的纯逻辑工具（TV 与手机端共用，独立可测） */
internal object SiteFilterLogic {
    /**
     * 从站点返回的 filters 字典解析当前分类对应的筛选维度列表：
     * - 首页（HOME）仅匹配显式 "home" / "0" / "*" 筛选；
     * - 分类页依次按 type_id -> type_name -> 通配键 "*" / "all" 匹配。
     */
    fun resolveFilters(
        primary: Map<String, List<VodFilter>>,
        fallback: Map<String, List<VodFilter>>,
        clsId: String,
        clsName: String = "",
    ): List<VodFilter> {
        fun lookup(m: Map<String, List<VodFilter>>): List<VodFilter>? {
            if (m.isEmpty()) return null
            if (clsId == HOME) {
                return m["home"] ?: m["0"] ?: m["*"]
            }
            return m[clsId]
                ?: clsName.takeIf { it.isNotBlank() }?.let { m[it] }
                ?: m["*"]
                ?: m["all"]
        }
        return (lookup(primary) ?: lookup(fallback)).orEmpty()
    }

    fun selectedIndex(filter: VodFilter, selected: Map<String, String>): Int {
        val chosen = selected[filter.key]
        if (chosen != null) {
            val idx = filter.values.indexOfFirst { it.value == chosen }
            if (idx >= 0) return idx
        }
        return filter.defaultIndex.coerceIn(filter.values.indices)
    }

    fun select(filters: List<VodFilter>, selected: Map<String, String>, key: String, index: Int): Map<String, String> {
        val f = filters.firstOrNull { it.key == key } ?: return selected
        val opt = f.values.getOrNull(index) ?: return selected
        val defOpt = f.values.getOrNull(f.defaultIndex)
        val next = LinkedHashMap(selected)
        if (opt.value == defOpt?.value || opt.value.isEmpty()) {
            next.remove(key)
        } else {
            next[key] = opt.value
        }
        return next
    }

    fun effectiveExtend(filters: List<VodFilter>, selected: Map<String, String>): Map<String, String> {
        if (selected.isEmpty() || filters.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (f in filters) {
            val v = selected[f.key] ?: continue
            if (v.isNotEmpty() && f.values.any { it.value == v }) out[f.key] = v
        }
        return out
    }

    fun cacheSuffix(extend: Map<String, String>): String {
        if (extend.isEmpty()) return ""
        return "|e:" + extend.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${it.value}" }
    }

    fun activeSummary(filters: List<VodFilter>, selected: Map<String, String>): List<String> =
        filters.mapNotNull { f ->
            val v = selected[f.key]?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val defVal = f.values.getOrNull(f.defaultIndex)?.value
            if (v == defVal) return@mapNotNull null
            f.values.firstOrNull { it.value == v }?.name
        }

    fun buttonLabel(filters: List<VodFilter>, selected: Map<String, String>): String {
        val active = activeSummary(filters, selected)
        if (active.isNotEmpty()) return "筛选 · ${active.joinToString(" · ")}"
        val dims = filters.map { it.name }.filter { it.isNotBlank() }.take(3)
        return if (dims.isEmpty()) "筛选" else "筛选 · ${dims.joinToString(" / ")}"
    }
}

/** 按 (cfgUrl|siteKey|cls) 记住各分类已选筛选，切详情回来和跨端共享不丢失 */
internal object SiteFilterStore {
    private val map = mutableStateMapOf<String, Map<String, String>>()
    fun get(key: String): Map<String, String> = map[key].orEmpty()
    fun set(key: String, value: Map<String, String>) {
        if (value.isEmpty()) {
            map.remove(key)
        } else {
            if (map.size >= 40 && key !in map) map.remove(map.keys.first())
            map[key] = value
        }
    }
}

/** 点了站点里的设置项（网盘登录、清 Cookie…）：开插件进程里的设置页去调 action，插件弹的对话框才有地方挂 */
internal suspend fun openAction(ctx: Context, s: SiteCfg, action: String, cls: String?) {
    val cfg = runCatching { Sources.config() }.getOrNull() ?: return
    val jar = s.jar ?: cfg.spider ?: return
    dev.personal.tv.spider.PluginSettingsActivity.open(ctx, jar, if (s.jar == null) cfg.spiderMd5 else null, s, run = action, cls = cls)
}

internal object SitePages {
    private val pages = LinkedHashMap<String, SitePage>()
    fun get(key: String): SitePage = pages.getOrPut(key) {
        if (pages.size > 60) pages.remove(pages.keys.first())
        SitePage()
    }
}

/**
 * 拉站点 [s] 的 [c] 这一栏（[HOME] 是首页，文件夹也当一栏）下一页到这一页里。首页只有一页，分类表与 filters 也从首页拿。
 * [extend]：当前分类选中的筛选条件 map，按 TVBox 协议透传。
 * [onEmptyHome]：首页没有列表、只给了分类，参数是第一个分类的 id。电视和手机的站点浏览共用。
 */
internal fun SitePage.load(
    ctx: Context,
    scope: CoroutineScope,
    s: SiteCfg,
    c: String,
    extend: Map<String, String> = emptyMap(),
    onFilters: (Map<String, List<VodFilter>>) -> Unit = {},
    onEmptyHome: (String) -> Unit = {},
) {
    val p = this
    if (p.loading || p.end) return
    p.loading = true
    p.error = null
    scope.launch {
        try {
            val cfg = Sources.config()
            // 插件的阻塞调用取消不了：超时就不等了
            val job = dev.personal.tv.source.bgIoScope.async {
                val api = Sites.get(ctx.applicationContext, cfg, s)
                if (c == HOME) api.home() else api.category(c, p.page + 1, extend)
            }
            val got = try {
                withTimeoutOrNull(25_000) { job.await() } ?: error("站点 25 秒没回应")
            } finally {
                job.cancel()
            }
            if (c == HOME) {
                p.classes = got.classes
                p.filters = got.filters
            } else if (got.filters.isNotEmpty()) {
                // 若站点在 categoryContent 返回了顶层数组（归在 "*"），按当前分类 id 归一化
                val normalized = if (got.filters.size == 1 && got.filters.containsKey("*")) {
                    mapOf(c to got.filters.getValue("*"))
                } else got.filters
                p.filters = p.filters + normalized
                onFilters(normalized)
            }
            if (p.ratio == null) p.ratio = got.ratio ?: got.list.firstNotNullOfOrNull { it.ratio }
            val have = p.items.map { it.id }.toHashSet()
            val fresh = got.list.filter { it.id.isNotBlank() && it.name.isNotBlank() }.mapNotNull { v ->
                SourceSearch.siteTitle(s, v).takeIf { have.add(it.id) }?.also {
                    if (v.folder) p.folders[it.id] = v.id
                    if (v.action.isNotEmpty()) p.actions[it.id] = v.action
                }
            }
            p.items.addAll(fresh)
            p.page++
            if (c == HOME || fresh.isEmpty()) p.end = true
            p.error = null
            if (c == HOME && p.items.isEmpty() && got.classes.isNotEmpty()) onEmptyHome(got.classes.first().id)
        } catch (e: Throwable) {
            p.error = "这个站点打不开：${e.message?.take(70) ?: e.javaClass.simpleName}"
            if (c == HOME) p.classes = emptyList()
            p.end = true
        } finally { p.loading = false }
    }
}

/** 失败页重试：清掉 end/error 后重新拉第一页 */
internal fun SitePage.retry(
    ctx: Context,
    scope: CoroutineScope,
    s: SiteCfg,
    c: String,
    extend: Map<String, String> = emptyMap(),
    onFilters: (Map<String, List<VodFilter>>) -> Unit = {},
    onEmptyHome: (String) -> Unit = {},
) {
    if (loading) return
    error = null
    end = false
    if (c == HOME) classes = null
    load(ctx, scope, s, c, extend, onFilters = onFilters, onEmptyHome = onEmptyHome)
}

/** 站点浏览里列出来的站点：插件、CMS 能用的，设置里「不用」的和配置页、推送这类工具站不列 */
internal fun browsable(s: SiteCfg) = s.kind.supported && s.key !in Prefs.blocked && s.notVideo != "工具"

/**
 * 找片：左栏第一项是「豆瓣找片」（[FindScreen]，按豆瓣榜单和筛选找），下面是当前片源的各个站点——
 * 像影视仓那样直接逛每个站点自己的首页、分类和内置筛选（filters）。短剧、B站、动漫、网盘分享这类按豆瓣片名配不上的内容在站点里看；
 * 点开以后线路用这个站点自己的分集（见 [dev.personal.tv.source.Lines]），不按片名去别的站配。
 * 站点给的文件夹（vod_tag=folder，B站个人中心、媒体库目录）点开是下一层列表，返回键回上一层。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SitesScreen(mem: FocusMemory) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    var sites by remember { mutableStateOf<List<SiteCfg>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Sources.url) {
        if (Sources.empty) { err = "还没有片源，先到「设置 → 片源」里加一个"; sites = null; return@LaunchedEffect }
        err = null
        try { sites = Sources.config().sites.filter(::browsable) } catch (e: Throwable) { err = "片源配置加载失败：${e.message?.take(60)}" }
    }
    var siteKey by rememberSaveable { mutableStateOf(DOUBAN) }
    /** 左栏焦点停在哪个站点上：停 0.6 秒才切过去，免得上下翻的时候每个站都去拉一遍 */
    var hovered by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(hovered) { val h = hovered ?: return@LaunchedEffect; delay(600); siteKey = h }
    val list = sites
    val site = list?.firstOrNull { it.key == siteKey }
    val douban = site == null
    var cls by rememberSaveable(site?.key) { mutableStateOf(HOME) }
    /** 点进去的文件夹，一层一行「vod_id\u0001名字」；从详情回来要还在，所以存成字符串 */
    var trailS by rememberSaveable(site?.key, cls) { mutableStateOf("") }
    val trail = trailS.split('\n').filter { it.isNotEmpty() }.map { it.substringBefore('\u0001') to it.substringAfter('\u0001') }
    val folder = trail.lastOrNull()?.first
    fun popFolder() { trailS = trail.dropLast(1).joinToString("\n") { "${it.first}\u0001${it.second}" } }
    BackHandler(enabled = trail.isNotEmpty()) { popFolder() }

    val cfgUrl = Sources.url.orEmpty()
    val head = remember(cfgUrl, site?.key) { SitePages.get("$cfgUrl|${site?.key}|$HOME") }
    val basePage = remember(cfgUrl, site?.key, cls, folder) {
        SitePages.get("$cfgUrl|${site?.key}|$cls" + (folder?.let { "|f:$it" } ?: ""))
    }
    val classes = head.classes.orEmpty()
    val clsName = classes.firstOrNull { it.id == cls }?.name.orEmpty()
    val activeFilters: List<VodFilter> = if (site != null && folder == null) {
        SiteFilterLogic.resolveFilters(head.filters, basePage.filters, cls, clsName)
    } else emptyList()
    val filterStoreKey = "$cfgUrl|${site?.key}|$cls"
    val selectedFilters = if (activeFilters.isNotEmpty()) SiteFilterStore.get(filterStoreKey) else emptyMap()
    val effectiveExtend = SiteFilterLogic.effectiveExtend(activeFilters, selectedFilters)
    val extendSuffix = SiteFilterLogic.cacheSuffix(effectiveExtend)
    val page = remember(cfgUrl, site?.key, cls, folder, extendSuffix) {
        SitePages.get("$cfgUrl|${site?.key}|$cls" + (folder?.let { "|f:$it" } ?: "") + extendSuffix)
    }
    val scope = rememberCoroutineScope()

    /** 拉 [c] 这一栏的下一页到 [p]。首页没列表（不少插件只给分类）：直接进第一个分类 */
    fun load(p: SitePage, c: String, ext: Map<String, String> = emptyMap()) {
        val s = site ?: return
        p.load(
            ctx, scope, s, c, ext,
            onFilters = { fresh -> if (fresh.isNotEmpty()) head.filters = head.filters + fresh },
        ) { first -> if (cls == HOME && site?.key == s.key && trailS.isEmpty()) cls = first }
    }
    // 分类表和 filters 在首页的结果里：先拉首页，再拉选中的分类（带筛选条件）
    LaunchedEffect(head) { if (site != null && head.classes == null) load(head, HOME) }
    LaunchedEffect(page) {
        if (site != null && page !== head && page.items.isEmpty() && !page.end) {
            load(page, folder ?: cls, if (folder == null) effectiveExtend else emptyMap())
        }
    }

    val grid = rememberLazyGridState()
    var lastKey by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(site?.key, cls, folder, extendSuffix) {
        val k = "${site?.key}|$cls|$folder|$extendSuffix"
        if (k != lastKey) { if (lastKey.isNotEmpty()) runCatching { grid.scrollToItem(0) }; lastKey = k }
    }
    val size by rememberUpdatedState(page.items.size)
    val moreNow by rememberUpdatedState({ load(page, folder ?: cls, if (folder == null) effectiveExtend else emptyMap()) })
    LaunchedEffect(grid) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }.collect { last ->
            if (size > 0 && last >= size - 10) moreNow()
        }
    }

    Row(
        Modifier.fillMaxSize().padding(start = Dimens.SafeH, end = Dimens.SafeH, top = 66.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // ---------------- 左：站点 ----------------
        // 从标签栏、右边进来时落在当前选中的站点上，不然落到最上面的「豆瓣找片」，停一下就切过去了
        val selReq = remember { FocusRequester() }
        var selShown by remember { mutableStateOf(false) }
        val sel = Modifier.focusRequester(selReq)
        @Composable fun Shown() = DisposableEffect(Unit) { selShown = true; onDispose { selShown = false } }
        Column(Modifier.width(158.dp).fillMaxHeight().focusProperties { enter = { if (selShown) selReq else FocusRequester.Default } }.focusGroup()) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp), contentPadding = PaddingValues(bottom = Dimens.SafeV)) {
                item(key = DOUBAN) {
                    if (douban) Shown()
                    SiteItem(
                        "豆瓣找片", "榜单 · 筛选", douban,
                        Modifier.remembered(mem, "site:$DOUBAN", isDefault = douban).then(if (douban) sel else Modifier),
                        onFocus = { hovered = DOUBAN },
                    ) { hovered = null; siteKey = DOUBAN }
                }
                item(key = "\u0000head") {
                    T(
                        if (list == null) "片源里的站点" else "片源里的站点 · ${list.size}", 9.sp, Palette.T3, FontWeight.SemiBold,
                        lines = 2, modifier = Modifier.padding(start = 10.dp, top = 12.dp, bottom = 4.dp),
                    )
                }
                if (list == null) item(key = "\u0000wait") {
                    T(err ?: "正在加载…", 10.sp, Palette.T3, lines = 4, modifier = Modifier.padding(start = 10.dp))
                } else itemsIndexed(list, key = { i, s -> "$i:${s.key}" }) { _, s ->
                    val on = s.key == site?.key
                    if (on) Shown()
                    SiteItem(
                        SourceSearch.siteLabel(s.name), s.notVideo ?: if (!s.searchable) "仅浏览" else "", on,
                        Modifier.remembered(mem, "site:${s.key}", isDefault = on).then(if (on) sel else Modifier),
                        onFocus = { hovered = s.key },
                    ) { hovered = null; siteKey = s.key }
                }
            }
        }
        // ---------------- 右：分类 + 片源筛选 + 海报 ----------------
        Column(Modifier.weight(1f).fillMaxHeight()) {
            if (site == null) FindScreen(mem, embedded = true)
            else {
                val clsReq = remember { FocusRequester() }
                val filterBtnReq = remember { FocusRequester() }
                val firstFilterRowReq = remember { FocusRequester() }
                val backReq = remember { FocusRequester() }
                val firstPosterReq = remember { FocusRequester() }
                var clsAttached by remember(site.key, cls) { mutableStateOf(false) }
                var filterBtnAttached by remember(site.key, cls, activeFilters.size) { mutableStateOf(false) }
                var firstPosterAttached by remember(site.key, cls, folder, extendSuffix) { mutableStateOf(false) }
                var posterIdx by remember { mutableStateOf(-1) }
                var filterOpen by remember(site.key, cls) { mutableStateOf(false) }
                var wasFilterOpen by remember(site.key, cls) { mutableStateOf(false) }
                BackHandler(enabled = filterOpen) { filterOpen = false }
                LaunchedEffect(filterOpen) {
                    if (filterOpen) {
                        withFrameNanos { }
                        delay(30)
                        runCatching { firstFilterRowReq.requestFocus() }
                    } else if (wasFilterOpen) {
                        withFrameNanos { }
                        delay(30)
                        runCatching {
                            if (filterBtnAttached) filterBtnReq.requestFocus()
                            else if (clsAttached) clsReq.requestFocus()
                        }
                    }
                    wasFilterOpen = filterOpen
                }

                val hasActiveFilters = effectiveExtend.isNotEmpty()
                val showFilterBar = activeFilters.isNotEmpty() && folder == null
                LazyRow(
                    Modifier.fillMaxWidth().heightIn(min = 32.dp)
                        .focusProperties {
                            enter = { if (clsAttached) clsReq else FocusRequester.Default }
                            // 在任意分类标签按 ↓ 精准落到筛选按钮，不再因横向位置偏差跳过筛选直接掉进海报网格
                            down = if (showFilterBar && filterBtnAttached) filterBtnReq else FocusRequester.Default
                        }
                        .focusGroup(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    contentPadding = PaddingValues(horizontal = 4.dp),
                ) {
                    item(key = HOME) {
                        if (cls == HOME) {
                            DisposableEffect(site.key, cls) { clsAttached = true; onDispose { clsAttached = false } }
                        }
                        Chip(
                            "首页", cls == HOME,
                            {
                                if (cls == HOME && showFilterBar) filterOpen = !filterOpen else cls = HOME
                            },
                            Modifier.remembered(mem, "cls:$HOME").then(if (cls == HOME) Modifier.focusRequester(clsReq) else Modifier),
                            size = 11.5.sp, height = 28.dp, corner = 8.dp, underline = true,
                        )
                    }
                    itemsIndexed(classes, key = { i, c -> "c:$i:${c.id}" }) { _, c ->
                        val isSel = cls == c.id
                        if (isSel) {
                            DisposableEffect(site.key, cls) { clsAttached = true; onDispose { clsAttached = false } }
                        }
                        // 在当前已选分类上再按 OK 直接下拉展开/收起筛选栏（对齐 OK 影视操作直觉）
                        Chip(
                            if (isSel && showFilterBar) "${c.name} ${if (filterOpen) "▴" else "▾"}" else c.name,
                            isSel,
                            {
                                if (isSel && showFilterBar) filterOpen = !filterOpen else cls = c.id
                            },
                            Modifier.remembered(mem, "cls:${c.id}").then(if (isSel) Modifier.focusRequester(clsReq) else Modifier),
                            size = 11.5.sp, height = 28.dp, corner = 8.dp, underline = true,
                        )
                    }
                }
                // 片源分类内联下拉筛选栏：不弹窗遮挡画面，展开即可边选边看下方实时海报变化
                if (showFilterBar) {
                    DisposableEffect(site.key, cls, activeFilters.size) {
                        filterBtnAttached = true
                        onDispose { filterBtnAttached = false }
                    }
                    val countText = when {
                        page.error != null && page.items.isEmpty() -> "加载失败"
                        page.loading && page.items.isEmpty() -> "加载中…"
                        else -> "${page.items.size}${if (page.end) "" else "+"} 部"
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(start = 4.dp, top = 5.dp, bottom = 2.dp).heightIn(min = 28.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Focusable(
                            onClick = { filterOpen = !filterOpen },
                            modifier = Modifier.focusRequester(filterBtnReq).remembered(mem, "sfilter:${site.key}:$cls")
                                .focusProperties {
                                    up = if (clsAttached) clsReq else FocusRequester.Default
                                    down = if (filterOpen) firstFilterRowReq else FocusRequester.Default
                                },
                            corner = 8.dp, scale = 1.04f, ring = false,
                        ) { f ->
                            val fg = when {
                                f -> Palette.Bg
                                hasActiveFilters || filterOpen -> Palette.T1
                                else -> Palette.T1.copy(alpha = 0.86f)
                            }
                            val bg = when {
                                f -> Modifier.focusBubbleSurface(8.dp)
                                hasActiveFilters || filterOpen -> Modifier.background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
                                else -> Modifier.background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(8.dp))
                            }
                            Row(
                                Modifier.heightIn(min = 26.dp).then(bg).padding(horizontal = 10.dp, vertical = 3.5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                if (hasActiveFilters) {
                                    Box(Modifier.size(5.dp).background(if (f) Palette.Bg else Palette.AccentSoft, CircleShape))
                                }
                                T(
                                    SiteFilterLogic.buttonLabel(activeFilters, selectedFilters),
                                    10.sp, fg,
                                    if (f || hasActiveFilters) FontWeight.SemiBold else FontWeight.Medium,
                                    modifier = Modifier.widthIn(max = 360.dp),
                                )
                                Icon(
                                    if (filterOpen) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                                    null, Modifier.size(13.dp), tint = fg.copy(alpha = 0.78f),
                                )
                            }
                        }
                        if (hasActiveFilters) {
                            Focusable(
                                onClick = {
                                    SiteFilterStore.set(filterStoreKey, emptyMap())
                                    runCatching { filterBtnReq.requestFocus() }
                                },
                                modifier = Modifier.remembered(mem, "sreset:${site.key}:$cls"),
                                corner = 8.dp, scale = 1.04f, ring = false,
                            ) { f ->
                                Row(
                                    Modifier.heightIn(min = 26.dp)
                                        .then(if (f) Modifier.focusBubbleSurface(8.dp) else Modifier.background(Color.White.copy(alpha = 0.06f), RoundedCornerShape(8.dp)))
                                        .padding(horizontal = 8.dp, vertical = 3.5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(Icons.Filled.Close, null, Modifier.size(11.dp), tint = if (f) Palette.Bg else Palette.T2)
                                    T("重置", 9.5.sp, if (f) Palette.Bg else Palette.T2, if (f) FontWeight.SemiBold else FontWeight.Medium)
                                }
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        T(countText, 9.5.sp, Palette.T3)
                    }
                    AnimatedVisibility(
                        visible = filterOpen,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp, bottom = 6.dp)
                                .glassSurface(12.dp, GlassTone.PANEL)
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            activeFilters.forEachIndexed { i, f ->
                                FilterDimensionRow(
                                    label = f.name,
                                    options = f.values.map { it.name },
                                    selected = SiteFilterLogic.selectedIndex(f, selectedFilters),
                                    onSelect = { idx ->
                                        SiteFilterStore.set(filterStoreKey, SiteFilterLogic.select(activeFilters, selectedFilters, f.key, idx))
                                    },
                                    entryReq = if (i == 0) firstFilterRowReq else null,
                                )
                            }
                        }
                    }
                }
                if (trail.isNotEmpty()) Row(
                    Modifier.padding(start = 4.dp, top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Chip("‹ 返回上一层", false, { popFolder() }, Modifier.focusRequester(backReq), size = 10.5.sp, height = 26.dp, corner = 8.dp, idleBg = Palette.Ghost)
                    T(trail.joinToString(" › ") { it.second }, 10.sp, Palette.T2)
                }
                val status = when {
                    page.error != null && page.items.isEmpty() -> page.error!!
                    page.loading && page.items.isEmpty() -> "正在打开「${SourceSearch.siteLabel(site.name)}」…"
                    page.items.isEmpty() && page.end -> when {
                        hasActiveFilters -> "当前筛选条件下没有片子，按「筛选」或「重置」换个条件试试"
                        cls == HOME && folder == null && classes.isNotEmpty() -> "首页没有推荐，选一个分类看看"
                        else -> "这一栏是空的"
                    }
                    else -> ""
                }
                if (status.isNotEmpty()) {
                    Column(
                        Modifier.padding(start = 6.dp, top = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        T(status, 11.sp, if (page.error != null) Palette.Bad else Palette.T3, lines = 3)
                        if (page.error != null) {
                            PillButton(
                                onClick = {
                                    page.retry(ctx, scope, site, folder ?: cls, if (folder == null) effectiveExtend else emptyMap()) { first ->
                                        if (cls == HOME && site.key == siteKey && trailS.isEmpty()) cls = first
                                    }
                                },
                                height = 30.dp,
                                primary = true,
                            ) { fg ->
                                Icon(Icons.Filled.Refresh, null, Modifier.size(12.dp), tint = fg)
                                T("重新加载", 10.5.sp, fg, FontWeight.SemiBold)
                            }
                        } else if (hasActiveFilters && page.end) {
                            PillButton(
                                onClick = { SiteFilterStore.set(filterStoreKey, emptyMap()) },
                                height = 30.dp,
                            ) { fg ->
                                Icon(Icons.Filled.Close, null, Modifier.size(12.dp), tint = fg)
                                T("重置筛选", 10.5.sp, fg, FontWeight.SemiBold)
                            }
                        }
                    }
                } else TopAlignScroll(8.dp) {
                    val ratio = page.ratio ?: (2f / 3f)
                    val base = Prefs.cols(6)
                    // 横版海报一排少放几张
                    val cols = if (ratio >= 1.2f) maxOf(2, (base * 2 + 1) / 3) else base
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(cols),
                        state = grid,
                        modifier = Modifier.padding(top = 4.dp).fillMaxHeight()
                            .focusProperties {
                                enter = { if (firstPosterAttached) firstPosterReq else FocusRequester.Default }
                            }
                            .focusGroup()
                            .onPreviewKeyEvent { e ->
                                if (e.type != KeyEventType.KeyDown || e.key != Key.DirectionUp || posterIdx !in 0 until cols) false
                                else {
                                    val upTarget = when {
                                        trail.isNotEmpty() -> backReq
                                        filterOpen && showFilterBar -> firstFilterRowReq
                                        showFilterBar -> filterBtnReq
                                        else -> clsReq
                                    }
                                    runCatching { upTarget.requestFocus() }.isSuccess
                                }
                            },
                        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = Dimens.SafeV),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        itemsIndexed(page.items, key = { i, it -> "$i:${it.id}" }) { i, t ->
                            if (i == 0) {
                                DisposableEffect(site.key, cls, folder, extendSuffix, t.id) {
                                    firstPosterAttached = true
                                    onDispose { firstPosterAttached = false }
                                }
                            }
                            val dir = page.folders[t.id]
                            val act = page.actions[t.id]
                            PosterCell(
                                t,
                                focusModifier = Modifier.then(if (i == 0) Modifier.focusRequester(firstPosterReq) else Modifier).remembered(mem, "p:${t.id}"),
                                onFocus = { posterIdx = i },
                                onClick = {
                                    if (act != null) scope.launch { openAction(ctx, site, act, folder ?: cls.takeIf { it != HOME }) }
                                    else if (dir != null) trailS = (trail + (dir to t.name.replace('\n', ' '))).joinToString("\n") { "${it.first}\u0001${it.second}" }
                                    else { Catalog.putSource(listOf(t)); nav.openDetail(t.id) }
                                },
                                onMenu = if (dir != null || act != null) null else ({ Catalog.putSource(listOf(t)); nav.posterMenu(t) }),
                                sub = t.oneLiner.substringAfter(" · ", "").ifEmpty { t.genres.firstOrNull().orEmpty() },
                                badge = if (dir != null) "文件夹" else if (act != null) "设置" else null,
                                ratio = ratio,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SiteItem(label: String, sub: String, on: Boolean, modifier: Modifier, onFocus: () -> Unit, onClick: () -> Unit) {
    Focusable(onClick, modifier.fillMaxWidth(), corner = 9.dp, scale = 1.02f, ring = false, onFocus = onFocus) { f ->
        val fg = when { f -> Palette.Bg; on -> Palette.T1; else -> Palette.T2 }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 36.dp)
                .then(
                    when {
                        f -> Modifier.focusBubbleSurface(9.dp)
                        on -> Modifier.background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(9.dp))
                        else -> Modifier
                    },
                )
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .width(2.5.dp)
                    .height(16.dp)
                    .background(if (on && !f) Palette.T1 else Color.Transparent, RoundedCornerShape(1.5.dp)),
            )
            Column(verticalArrangement = Arrangement.Center) {
                T(label, 11.5.sp, fg, if (on || f) FontWeight.SemiBold else FontWeight.Normal)
                if (sub.isNotEmpty()) T(sub, 8.sp, if (f) Palette.Bg.copy(alpha = 0.6f) else Palette.T3)
            }
        }
    }
}
