package dev.personal.tv.source

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.gson.JsonObject

/**
 * 网盘登录：插件配置中心里各家网盘的登录状态和扫码登录，按网盘分开列。
 * 能扫码的（夸克、UC、百度、115、天翼、光鸭、哔哩）在电视上直接出那家的登录二维码，用那家的 App 扫；
 * 要输手机号 / 密码的（迅雷、移动、123）让手机扫码打开配置中心的对应一栏。
 */
object PanLogin {

    /**
     * @param qr 扫码登录的 provider（loginStart 用），null = 不能扫码
     * @param clear 退出登录的接口
     * @param page 配置中心页面里的分类，手机打开时直接跳到这一栏
     */
    class Pan(
        val key: String, val name: String, val qr: String?, val clear: String, val page: String, val how: String,
        private val flag: String, private val text: String,
    ) {
        fun on(s: JsonObject?): Boolean = s?.get(flag)?.takeIf { it.isJsonPrimitive }?.asBoolean == true
        /** 插件给的状态文字：已登录时照用（可能是「有效」「已过期」之类），没登录时统一叫「未登录」，失效了单说 */
        fun status(s: JsonObject?): String {
            val t = s?.get(text)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            return when {
                s == null -> ""
                "失效" in t || "过期" in t -> t
                on(s) -> t.takeIf { it.isNotBlank() && it !in NOT_SET && it != "已配置" } ?: "已登录"
                else -> "未登录"
            }
        }
        fun expired(s: JsonObject?) = status(s).let { "失效" in it || "过期" in it }
    }

    private val NOT_SET = setOf("未扫码", "未配置", "未登录")

    val all = listOf(
        Pan("quark", "夸克网盘", "quark", "clearQuarkCookie", "quark", "用夸克 App 扫码", "quarkCookie", "quarkLoginText"),
        Pan("ucCookie", "UC 网盘 · Cookie", "ucCookie", "clearUc", "uc", "用 UC 浏览器扫码；UC 会员用这个", "ucCookie", "ucCookieLoginText"),
        Pan("ucToken", "UC 网盘 · TV Token", "ucToken", "clearUc", "uc", "用 UC 浏览器扫码；不是会员用这个", "ucTvToken", "ucTvTokenLoginText"),
        Pan("baidu", "百度网盘", "baidu", "clearBaiduCookie", "baidu", "用百度网盘 App 扫码", "baiduCookie", "baiduLoginText"),
        Pan("pan115", "115 网盘", "pan115", "clearPan115Cookie", "pan115", "用 115 App 扫码", "pan115Cookie", "pan115LoginText"),
        Pan("pan189", "天翼云盘", "pan189", "clearPan189Cookie", "pan189", "用天翼云盘 App 扫码", "pan189Cookie", "pan189CookieText"),
        Pan("thunder", "迅雷云盘", null, "clearThunder", "thunder", "手机号收验证码登录", "thunderLogin", "thunderLoginText"),
        Pan("pan139", "移动云盘", null, "clearPan139", "pan139", "手机号收验证码登录", "pan139Cookie", "pan139CookieText"),
        Pan("pan123", "123 网盘", null, "clearPan123Account", "pan123", "账号密码登录", "pan123Configured", "pan123LoginText"),
        Pan("guangya", "光鸭云盘", "guangya", "clearGuangYaToken", "guangya", "用光鸭 App 扫码", "guangYaToken", "guangYaLoginText"),
        Pan("bili", "哔哩哔哩", "bili", "clearBiliCookie", "bili", "用哔哩哔哩 App 扫码；B 站线路登录后清晰度更高", "biliCookie", "biliLoginText"),
    )

    /** 最近一次读到的状态（设置页显示「已登录：夸克、百度」用），进网盘登录页或后台静默同步时刷新 */
    var last by mutableStateOf<JsonObject?>(null)

    private var sp: android.content.SharedPreferences? = null
    /** 当前活跃片源的隔离域 ID（不同片源插件的网盘登录互不串扰） */
    @Volatile private var scopeId: String = "default"
    /** 经真实播放成功验证过的网盘（如「夸克」），按片源隔离并跨重启持久化 */
    private val unlocked: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
    /** 本次或历史明确收到「需扫码登录/失效」报错的网盘（如「UC」），按片源隔离，避免 A 源未登污染 B 源 */
    private val locked: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
    /** 内存分源快照（无 SharedPreferences 的单测与同会话切源直接复用） */
    private val memUnlocked = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
    private val memLocked = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()

    private fun scopeKey(sourceUrl: String?): String =
        sourceUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { ColdResume.configId(it) } ?: "default"

    fun init(ctx: android.content.Context, initialSourceUrl: String? = Sources.url) {
        val p = ctx.applicationContext.getSharedPreferences("pan_login", android.content.Context.MODE_PRIVATE)
        sp = p
        loadScope(scopeKey(initialSourceUrl), migrateLegacyUnlocked = true)
    }

    /** 切换片源或重载片源时隔离网盘登录状态，清掉上一片源的配置中心缓存，防止跨源串味 */
    fun onSourceChanged(sourceUrl: String?) {
        last = null
        loadScope(scopeKey(sourceUrl), migrateLegacyUnlocked = false)
    }

    private fun loadScope(id: String, migrateLegacyUnlocked: Boolean) {
        scopeId = id
        unlocked.clear()
        locked.clear()
        val p = sp
        if (p != null) {
            val uKey = "unlocked_$id"
            val lKey = "locked_$id"
            val savedU = p.getStringSet(uKey, null)
            if (savedU != null) {
                unlocked.addAll(savedU)
            } else if (migrateLegacyUnlocked) {
                // 仅迁移旧版已验证成功的网盘，绝不继承旧版全局 locked 防止误伤其它片源
                p.getStringSet("unlocked", null)?.let { unlocked.addAll(it) }
            }
            p.getStringSet(lKey, null)?.let { locked.addAll(it) }
        } else {
            memUnlocked[id]?.let { unlocked.addAll(it) }
            memLocked[id]?.let { locked.addAll(it) }
        }
    }

    fun markUnlocked(pan: String) {
        if (pan.isBlank()) return
        locked.remove(pan)
        if (unlocked.add(pan)) persist()
    }

    fun markLocked(pan: String) {
        if (pan.isBlank()) return
        unlocked.remove(pan)
        if (locked.add(pan)) persist()
    }

    fun isConfirmedUnlocked(pan: String): Boolean = pan in unlocked
    fun isConfirmedLocked(pan: String): Boolean = pan in locked

    /** 仅用于测试重置 */
    internal fun resetForTest() {
        last = null
        scopeId = "default"
        unlocked.clear()
        locked.clear()
        memUnlocked.clear()
        memLocked.clear()
    }

    private fun persist() {
        val id = scopeId
        val uSnap = HashSet(unlocked)
        val lSnap = HashSet(locked)
        memUnlocked[id] = uSnap
        memLocked[id] = lSnap
        sp?.edit()
            ?.putStringSet("unlocked_$id", uSnap)
            ?.putStringSet("locked_$id", lSnap)
            ?.apply()
    }

    fun updateStatus(st: JsonObject) {
        last = st
        val on = loggedIn(st).toSet()
        for (p in all) {
            val short = p.name.substringBefore(" ·").removeSuffix("网盘").removeSuffix("云盘").trim()
            if (on.any { short in it }) markUnlocked(short) else markLocked(short)
        }
    }

    /** 后台静默同步一次配置中心网盘状态（仅当当前片源有 /proxy?do=pan 接口时有效，不打扰 UI） */
    suspend fun syncInBackground(ctx: android.content.Context) {
        if (Sources.empty) return
        val b = PluginPortal.base(ctx).getOrNull() ?: return
        val st = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { PluginPortal.api(b, "status") } }
            .getOrNull()?.takeIf { it.get("code")?.asInt == 0 } ?: return
        updateStatus(st)
    }

    /** 已登录的网盘名字（UC 两种算一个） */
    fun loggedIn(s: JsonObject? = last): List<String> =
        all.filter { it.on(s) && !it.expired(s) }.map { it.name.substringBefore(" ·") }.distinct()
}
