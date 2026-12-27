package com.jmviewer.net

/**
 * 与 JM 服务端通信所需的固定常量。
 * 这些值来自客户端协议本身的公开常量（token 派生规则、图片切片规则等）。
 */
object JmConstants {

    /** 普通接口 token 派生密钥 */
    const val TOKEN_SECRET = "185Hcomic3PAPP7R"

    /** /chapter_view_template 接口专用密钥 */
    const val TOKEN_SECRET_TEMPLATE = "18comicAPPContent"

    /** 返回值 AES-ECB 解密密钥 */
    const val DATA_SECRET = "185Hcomic3PAPP7R"

    /** 默认客户端版本号，服务端 /setting 返回更高版本时会自动跟随 */
    const val DEFAULT_APP_VERSION = "2.1.13"

    /**
     * 移动端 API 线路（可被设置页覆盖）。
     *
     * 顺序按实测「索引完整度 + 延迟」排：gwc 系比 hjk 系新，同一个 aid 在
     * hjk 系可能返回空索引而 gwc 系有数据（1498053 就是这样），所以 gwc 放前面。
     * 下面 5 条是 2026-12 实测全部可用的；`cdnhjk.club` 已 404、`cdngwc.xyz`
     * 已不解析，不要加回来。
     */
    val API_HOSTS: List<String> = listOf(
        "www.cdngwc.net",
        "www.cdngwc.cc",
        "www.cdngwc.club",
        "www.cdnhjk.net",
        "www.cdnhjk.cc",
    )

    /**
     * 网页版线路（可被设置页覆盖）。
     *
     * 和 [API_HOSTS] 是两套域名：API 线路只给客户端接口用，浏览器直接打开
     * 既没有页面也没有证书，分享出去对方打不开。这里放的是真正能渲染
     * 漫画详情页的站点域名，且与接口使用同一套作品 ID。
     */
    val WEB_HOSTS: List<String> = listOf(
        "18comic.vip",
        "jmcomic.me",
        "18comic.org",
    )

    /**
     * 图片 CDN 线路（可被设置页覆盖）。
     *
     * 2026-12 实测全部返回同一张封面（77868 字节）。前 4 条是 jmapiproxy 系，
     * 后 3 条是 /chapter_view_template 里 4 个图源分别下发的域名 —— 也就是说
     * 「图源 1~4」本质就是这几套 CDN，不是四套不同的图。
     */
    val IMAGE_HOSTS: List<String> = listOf(
        "cdn-msp.jmapiproxy1.cc",
        "cdn-msp.jmapiproxy2.cc",
        "cdn-msp.jmapiproxy3.cc",
        "cdn-msp2.jmapiproxy3.cc",
        "cdn-msp3.jmapiproxy3.cc",
        "cdn-msp.jmdanjonproxy.vip",
        "cdn-msp3.jmdanjonproxy.vip",
        "cdn-msp2.jmapiproxy2.cc",
        "cdn-msp3.jmapiproxy2.cc",
        "cdn-msp.jmapinodeudzn.net",
        "cdn-msp3.jmapinodeudzn.net",
    )

    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 9; V1938CT Build/PQ3A.190705.11211812; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/91.0.4472.114 Safari/537.36"

    const val IMAGE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 9; V1938CT Build/PQ3A.190705.11211812; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/91.0.4472.114 Safari/537.36"

    const val X_REQUESTED_WITH = "com.JMComic3.app"

    // ---- 图片切片阈值 ----
    const val SCRAMBLE_220980 = 220980L
    const val SCRAMBLE_268850 = 268850L
    const val SCRAMBLE_421926 = 421926L

    // ---- 排序参数 ----
    const val ORDER_LATEST = "mr"
    const val ORDER_VIEW = "mv"
    const val ORDER_PICTURE = "mp"
    const val ORDER_LIKE = "tf"
    const val ORDER_SCORE = "tr"
    const val ORDER_COMMENT = "md"
    const val ORDER_DAY = "mv_t"
    const val ORDER_WEEK = "mv_w"
    const val ORDER_MONTH = "mv_m"

    // ---- 时间范围 ----
    const val TIME_ALL = "a"
    const val TIME_TODAY = "t"
    const val TIME_WEEK = "w"
    const val TIME_MONTH = "m"

    /** 首页分类（c 参数） */
    val CATEGORIES: List<Pair<String, String>> = listOf(
        "all" to "全部",
        "doujin" to "同人",
        "single" to "单本",
        "short" to "短篇",
        "another" to "其他",
        "hanman" to "韩漫",
        "meiman" to "美漫",
        "doujin_cosplay" to "Cosplay",
        "3D" to "3D",
    )

    val ORDERS: List<Pair<String, String>> = listOf(
        ORDER_LATEST to "最新",
        ORDER_VIEW to "观看",
        ORDER_PICTURE to "图片",
        ORDER_LIKE to "喜欢",
        ORDER_SCORE to "评分",
        ORDER_COMMENT to "评论",
    )

    val TIMES: List<Pair<String, String>> = listOf(
        TIME_ALL to "全部时间",
        TIME_TODAY to "今日",
        TIME_WEEK to "本周",
        TIME_MONTH to "本月",
    )
}
