package dev.personal.tv.source

/**
 * 片源里的片名 ↔ 豆瓣条目。片源的名字很乱：「庆余年第二季」「庆余年2」「庆余年 第二季[国语]」「庆余年第二季(2024)」，
 * 都要认成同一部；「庆余年」（第一季）不能认成第二季；同名不同年的电影（翻拍）也不能混。
 */
object Match {
    data class Key(val base: String, val season: Int)

    private val CN = mapOf('一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9, '十' to 10)

    private fun cnNum(s: String): Int? {
        s.toIntOrNull()?.let { return it }
        if (s.isEmpty() || s.any { it !in CN }) return null
        // 十一、二十、二十三
        val i = s.indexOf('十')
        if (i < 0) return CN[s[0]]
        val tens = if (i == 0) 1 else CN[s[0]] ?: return null
        val ones = if (i == s.lastIndex) 0 else CN[s[i + 1]] ?: return null
        return tens * 10 + ones
    }

    private val TRAILING_CJK_TAG = Regex(
        "(?:[\\s._\\-/|+·]+)?(?:" +
            "(?:更新至|更至|连载至|全)\\s*\\d+\\s*[集话期]?|" +
            "(?:国语|粤语|普通话|台配|日语|英语|韩语|中字|中英|双语|简繁|内封|内嵌|特效|无水印)(?:中字|双语|字幕|版)?|" +
            "(?:杜比视界|杜比|60帧|高码率?|高帧率?|臻彩|原画|原盘|蓝光|超清|高清|完整版|未删减版?|加长版|导演剪辑版|tv版|剧场版|典藏版|珍藏版)|" +
            "(?:夸克|夸父|优汐|百度|百渡|度盘|阿里|阿狸|天翼|天意|迅雷|雷盘|移动|和彩云|光鸭)(?:网盘|云盘|盘|资源|分享)?|" +
            "(?:115|123|139|189|uc)(?:网盘|云盘|盘)|" +
            "(?:网盘|云盘)(?:资源|分享)?" +
            ")$",
        RegexOption.IGNORE_CASE,
    )
    private val TRAILING_LATIN_TAG = Regex(
        "(?:[\\s._\\-/|+·]+|(?<=[^\\x00-\\x7F]))(?:" +
            "4k|2160p|1080p|720p|480p|uhd|fhd|hd|hdr10\\+?|hdr|dv|dolby\\s*vision|60fps|remux|web-?dl|blu-?ray|bdrip|x265|x264|hevc|avc|h265|h264|10bit|aac|ddp|atmos|tc|ts|uc|quark|baidu|pikpak" +
            ")$",
        RegexOption.IGNORE_CASE,
    )
    private val TRAILING_YEAR = Regex("[\\s._\\-/|+·]+(19|20)\\d{2}$")

    /** 去掉括号里的东西、语言版本、清晰度标记、网盘分享后缀、标点和空格，统一小写和半角 */
    fun norm(name: String): String {
        var s = name.trim()
            .map { c -> if (c in '！'..'～') (c - 0xFEE0) else if (c == '　') ' ' else c }.joinToString("")
            .lowercase()
        s = s.replace(Regex("[\\[【(（].*?[\\]】)）]"), " ").trim()
        // 迭代剥离网盘分享常见尾部标签（如「庆余年 2024 全46集 4K HDR 杜比视界 夸克网盘」），但绝不把片名剥空
        repeat(8) {
            val next = s
                .replace(TRAILING_CJK_TAG, "")
                .replace(TRAILING_LATIN_TAG, "")
                .replace(TRAILING_YEAR, "")
                .trim()
            if (next.isEmpty() || next == s) return@repeat
            s = next
        }
        return s.replace(Regex("[\\s\\p{P}\\p{S}·]"), "")
    }

    fun key(name: String): Key {
        val n = norm(name)
        Regex("^(.+?)第([一二两三四五六七八九十\\d]+)[季部]$").find(n)?.let { m ->
            cnNum(m.groupValues[2])?.let { return Key(m.groupValues[1], it) }
        }
        Regex("^(.+?)(?:season|s)(\\d{1,2})$").find(n)?.let { m -> return Key(m.groupValues[1], m.groupValues[2].toInt()) }
        // 末尾一两位数字当季数（流浪地球2、庆余年2），但纯数字片名（1917、2046）不拆
        Regex("^(.*\\D)(\\d{1,2})$").find(n)?.let { m ->
            if (m.groupValues[1].length >= 2) return Key(m.groupValues[1], m.groupValues[2].toInt())
        }
        return Key(n, 1)
    }

    /** 拿去片源搜索的词：去掉季数，取空格前的主名（「毛骗 终结篇」搜「毛骗」，结果再按完整名字比） */
    fun query(name: String): String {
        var s = name.trim().replace(Regex("[\\[【(（].*?[\\]】)）]"), "").trim()
        s = s.replace(Regex("\\s*(第[一二两三四五六七八九十\\d]+[季部]|season\\s*\\d+)\\s*$", RegexOption.IGNORE_CASE), "")
        val head = s.substringBefore(' ').trim()
        if (head.length >= 2 && head != s) s = head
        s = s.replace(Regex("(?<=\\D)\\d{1,2}$"), "")
        return s.trim().ifEmpty { name.trim() }
    }

    /**
     * 是不是同一部。年份两边都有才比：电影差 1 年以内（上映年 / 出品年），剧集差 2 年以内（有的站写首季年份）。
     */
    fun same(doubanName: String, doubanYear: Int, isMovie: Boolean, vodName: String, vodYear: String): Boolean {
        val a = key(doubanName)
        val b = key(vodName)
        if (a != b) return false
        val vy = Regex("(19|20)\\d{2}").find(vodYear)?.value?.toInt() ?: return true
        if (doubanYear <= 0) return true
        return kotlin.math.abs(vy - doubanYear) <= if (isMovie) 1 else 2
    }

    /**
     * 站点给的年份、地区跟豆瓣比（名字已经对上了）：-1 对不上（同名的另一部），1 有资料而且对得上，0 站点没给资料。
     * 很多插件搜索结果里没有年份，详情里才有，所以详情拿到以后要再比一次。
     */
    fun check(doubanYear: Int, isMovie: Boolean, doubanRegion: String, vodYear: String, vodArea: String): Int {
        var ok = 0
        val vy = Regex("(19|20)\\d{2}").find(vodYear)?.value?.toInt()
        if (vy != null && doubanYear > 0) {
            if (kotlin.math.abs(vy - doubanYear) > if (isMovie) 1 else 2) return -1
            ok = 1
        }
        val a = regions(doubanRegion)
        val b = regions(vodArea)
        if (a.isNotEmpty() && b.isNotEmpty()) {
            if (a.none { it in b }) return -1
            ok = 1
        }
        return ok
    }

    /**
     * 地区归成几大块再比：各站把合拍片、港台片标成「大陆」、把加拿大拍的美国片标成「加拿大」的很常见，分得太细会误伤。
     * 认不出的（「欧美」以外的笼统写法、空的）返回空，不拿来比。
     */
    internal fun regions(s: String): Set<String> {
        val r = HashSet<String>()
        if (Regex("中国|大陆|内地|国产|香港|台湾|港台|华语|港剧|台剧").containsMatchIn(s)) r += "华语"
        if (Regex("美国|英国|加拿大|澳大利亚|澳洲|新西兰|爱尔兰|欧美|美剧|英剧").containsMatchIn(s)) r += "英语"
        if (Regex("法国|德国|西班牙|意大利|比利时|荷兰|丹麦|瑞典|挪威|芬兰|俄罗斯|波兰|瑞士|奥地利|葡萄牙|欧美|欧洲").containsMatchIn(s)) r += "欧洲"
        if (Regex("日本|日韩|日剧").containsMatchIn(s)) r += "日本"
        if (Regex("韩国|日韩|韩剧").containsMatchIn(s)) r += "韩国"
        if (Regex("泰国|泰剧").containsMatchIn(s)) r += "泰国"
        if ("印度" in s) r += "印度"
        return r
    }
}
