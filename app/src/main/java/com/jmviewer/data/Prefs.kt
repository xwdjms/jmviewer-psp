package com.jmviewer.data

import android.content.Context
import android.content.SharedPreferences

/** 全局设置 */
class Prefs(context: Context) {

    private val sp: SharedPreferences =
        context.getSharedPreferences("jm_viewer_prefs", Context.MODE_PRIVATE)

    var apiHost: String?
        get() = sp.getString(KEY_API_HOST, null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString(KEY_API_HOST, v).apply()

    var imageHost: String?
        get() = sp.getString(KEY_IMAGE_HOST, null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString(KEY_IMAGE_HOST, v).apply()

    /** 分享用的网页版域名（与 API 线路分开，浏览器必须能打开） */
    var webHost: String?
        get() = sp.getString(KEY_WEB_HOST, null)?.takeIf { it.isNotBlank() }
        set(v) = sp.edit().putString(KEY_WEB_HOST, v).apply()

    var cookie: String
        get() = sp.getString(KEY_COOKIE, "") ?: ""
        set(v) = sp.edit().putString(KEY_COOKIE, v).apply()

    /** 登录后的用户名，仅用于界面展示 */
    var username: String
        get() = sp.getString(KEY_USERNAME, "") ?: ""
        set(v) = sp.edit().putString(KEY_USERNAME, v).apply()

    /**
     * 登录密码，只用于 cookie 失效时的静默重登。
     * 存在应用私有 SharedPreferences 里，不上传、不写日志。
     */
    var password: String
        get() = sp.getString(KEY_PASSWORD, "") ?: ""
        set(v) = sp.edit().putString(KEY_PASSWORD, v).apply()

    var appVersion: String
        get() = sp.getString(KEY_APP_VERSION, com.jmviewer.net.JmConstants.DEFAULT_APP_VERSION)
            ?: com.jmviewer.net.JmConstants.DEFAULT_APP_VERSION
        set(v) = sp.edit().putString(KEY_APP_VERSION, v).apply()

    /** 阅读方向：true = 从右往左（日漫） */
    var rightToLeft: Boolean
        get() = sp.getBoolean(KEY_RTL, true)
        set(v) = sp.edit().putBoolean(KEY_RTL, v).apply()

    /** 阅读模式：0 = 左右翻页，1 = 上下滚动 */
    var readMode: Int
        get() = sp.getInt(KEY_READ_MODE, 0)
        set(v) = sp.edit().putInt(KEY_READ_MODE, v).apply()

    /** 页面布局：0 = 单页，1 = 双页，2 = 自动（宽屏双页） */
    var pageLayout: Int
        get() = sp.getInt(KEY_PAGE_LAYOUT, 2)
        set(v) = sp.edit().putInt(KEY_PAGE_LAYOUT, v).apply()

    /** 是否预加载后面若干页 */
    var preload: Boolean
        get() = sp.getBoolean(KEY_PRELOAD, true)
        set(v) = sp.edit().putBoolean(KEY_PRELOAD, v).apply()

    /** 预加载页数（当前页之后 N 页） */
    var preloadCount: Int
        get() = sp.getInt(KEY_PRELOAD_COUNT, 5)
        set(v) = sp.edit().putInt(KEY_PRELOAD_COUNT, v.coerceIn(0, 12)).apply()

    /** 阅读页双指缩放 */
    var zoomEnabled: Boolean
        get() = sp.getBoolean(KEY_ZOOM, true)
        set(v) = sp.edit().putBoolean(KEY_ZOOM, v).apply()

    /** 全屏（隐藏状态栏） */
    var fullscreen: Boolean
        get() = sp.getBoolean(KEY_FULLSCREEN, true)
        set(v) = sp.edit().putBoolean(KEY_FULLSCREEN, v).apply()

    /** 阅读时保持屏幕常亮 */
    var keepScreenOn: Boolean
        get() = sp.getBoolean(KEY_KEEP_ON, true)
        set(v) = sp.edit().putBoolean(KEY_KEEP_ON, v).apply()

    /** 是否显示页码 */
    var showPageNumber: Boolean
        get() = sp.getBoolean(KEY_PAGE_NUMBER, true)
        set(v) = sp.edit().putBoolean(KEY_PAGE_NUMBER, v).apply()

    /**
     * 上次成功拉到的云端收藏 aid 集合（落盘缓存）。
     *
     * 红心不能只靠现场网络判定：收藏夹可能分在多个自定义夹里，某些线路
     * 对 `folder_id=0` 只回「未分类」，全量拉取也可能超时。把成功结果留在
     * 本地，下次进详情页先按缓存点亮，再由网络校正 —— 已收藏的本子不会
     * 因为一次拉取失败就显示成没收藏。
     */
    var favoriteIds: Set<String>
        get() = sp.getStringSet(KEY_FAVORITE_IDS, null)?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet(KEY_FAVORITE_IDS, v.toSet()).apply()

    /**
     * 收藏 id 集合是否**完整同步过一次**。
     *
     * 只有同步过，才敢用「集合里没有 = 没收藏」来判定；没同步过时集合是空的，
     * 拿它判否会把所有已收藏的本子显示成没收藏（红心不亮）。
     * 换账号 / 退出登录时清掉。
     */
    var favoriteIdsSynced: Boolean
        get() = sp.getBoolean(KEY_FAVORITE_IDS_SYNCED, false)
        set(v) = sp.edit().putBoolean(KEY_FAVORITE_IDS_SYNCED, v).apply()

    /** 上次完整同步收藏集合的时间戳（毫秒），用于冷启动判断要不要预热 */
    var favoriteIdsSyncedAt: Long
        get() = sp.getLong(KEY_FAVORITE_IDS_SYNCED_AT, 0L)
        set(v) = sp.edit().putLong(KEY_FAVORITE_IDS_SYNCED_AT, v).apply()

    /** 缩略图最大边 */
    var maxImageSide: Int
        get() = sp.getInt(KEY_MAX_SIDE, 3000)
        set(v) = sp.edit().putInt(KEY_MAX_SIDE, v).apply()

    /** 阅读进度为空的章节是否跳过 */
    var autoMarkRead: Boolean
        get() = sp.getBoolean(KEY_AUTO_MARK_READ, true)
        set(v) = sp.edit().putBoolean(KEY_AUTO_MARK_READ, v).apply()

    private companion object {
        const val KEY_API_HOST = "api_host"
        const val KEY_IMAGE_HOST = "image_host"
        const val KEY_WEB_HOST = "web_host"
        const val KEY_COOKIE = "cookie"
        const val KEY_USERNAME = "username"
        const val KEY_PASSWORD = "password"
        const val KEY_APP_VERSION = "app_version"
        const val KEY_RTL = "rtl"
        const val KEY_READ_MODE = "read_mode"
        const val KEY_PAGE_LAYOUT = "page_layout"
        const val KEY_PRELOAD = "preload"
        const val KEY_PRELOAD_COUNT = "preload_count"
        const val KEY_ZOOM = "zoom"
        const val KEY_FULLSCREEN = "fullscreen"
        const val KEY_KEEP_ON = "keep_screen_on"
        const val KEY_PAGE_NUMBER = "page_number"
        const val KEY_FAVORITE_IDS = "favorite_ids"
        const val KEY_FAVORITE_IDS_SYNCED = "favorite_ids_synced"
        const val KEY_FAVORITE_IDS_SYNCED_AT = "favorite_ids_synced_at"
        const val KEY_MAX_SIDE = "max_side"
        const val KEY_AUTO_MARK_READ = "auto_mark_read"
    }
}
