package com.jmviewer.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jmviewer.JMApp
import com.jmviewer.data.ComicItem
import com.jmviewer.data.FavoriteFolder
import com.jmviewer.data.HistoryEntry
import com.jmviewer.net.JmClient
import com.jmviewer.net.JmConstants
import com.jmviewer.update.UpdateChecker
import com.jmviewer.update.UpdateCheckResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class LibraryUiState(
    val history: List<HistoryEntry> = emptyList(),
    val downloads: List<com.jmviewer.data.DownloadEntry> = emptyList(),
    /** 云端收藏（当前收藏夹的这一页） */
    val cloudFavorites: List<ComicItem> = emptyList(),
    val folders: List<FavoriteFolder> = emptyList(),
    val selectedFolder: String = "0",
    val cloudTotal: Int = 0,
    val cloudPage: Int = 1,
    val cloudLoading: Boolean = false,
    val cloudLoadingMore: Boolean = false,
    /** 下拉刷新中：列表保持可见，只在顶部转圈，不整屏替换 */
    val cloudRefreshing: Boolean = false,
    /** 云端收藏是否可用（已登录且请求成功过） */
    val cloudReady: Boolean = false,
    /** 上次成功拉到云端收藏的时间，用于回前台时判断要不要自动刷新 */
    val cloudLoadedAt: Long = 0L,
    val cloudError: String? = null,
    val loggedIn: Boolean = false,
)

/** 云端收藏超过这个时长就认为过期，回书库时自动静默重拉一次 */
private const val CLOUD_STALE_MS = 60_000L

/**
 * 书库状态。收藏只走 JM 云端收藏夹，本地不再保存收藏副本。
 *
 * cookie 过期时 [JmClient] 会用保存的账号密码静默重登，
 * 所以这里不需要再提示用户「重新登录一次」。
 */
class LibraryViewModel : ViewModel() {
    private val app get() = JMApp.instance
    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()
    /** 登录态切换后递增，防止切账号 / 退出前发出的收藏请求回来覆盖当前账号的界面。 */
    private var authEpoch = 0
    private var lastAuthRevision = -1L

    init {
        viewModelScope.launch {
            app.library.snapshot.collect { snap ->
                _state.value = _state.value.copy(
                    history = snap.history,
                    downloads = snap.downloads,
                )
            }
        }
        viewModelScope.launch {
            app.auth.collect { auth ->
                val sessionChanged = auth.revision != lastAuthRevision
                lastAuthRevision = auth.revision
                authEpoch++
                val current = _state.value
                if (!auth.hasCookie) {
                    _state.value = current.copy(
                        loggedIn = false,
                        cloudFavorites = emptyList(),
                        folders = emptyList(),
                        cloudTotal = 0,
                        cloudPage = 1,
                        cloudLoading = false,
                        cloudLoadingMore = false,
                        cloudRefreshing = false,
                        cloudReady = false,
                        cloudLoadedAt = 0L,
                        cloudError = null,
                    )
                } else if (sessionChanged) {
                    // 首次进入或重新登录 / 切换账号：清掉旧账号收藏，重新拉新会话的数据。
                    _state.value = current.copy(
                        loggedIn = true,
                        cloudFavorites = emptyList(),
                        folders = emptyList(),
                        cloudTotal = 0,
                        cloudPage = 1,
                        cloudLoading = false,
                        cloudLoadingMore = false,
                        cloudRefreshing = false,
                        cloudReady = false,
                        cloudLoadedAt = 0L,
                        cloudError = null,
                    )
                    loadCloud()
                } else {
                    _state.value = current.copy(loggedIn = true)
                }
            }
        }
    }

    // ------------------------------------------------------------- 云端收藏

    /** 拉取收藏夹列表 + 第一页内容；folderId 为空时沿用当前选中的夹 */
    fun loadCloud(folderId: String? = null) {
        val folder = folderId ?: _state.value.selectedFolder
        val epoch = authEpoch
        _state.value = _state.value.copy(
            selectedFolder = folder,
            cloudLoading = true,
            cloudError = null,
            cloudPage = 1,
        )
        viewModelScope.launch {
            try {
                // 先主动续期：cookie 过期时旧实现要等第一次请求 401 才重登，
                // 用户看到的就是「必须手动重新登录一次」。
                app.client.ensureLogin()
                val page = app.client.favorites(folderId = folder, page = 1)
                if (epoch != authEpoch || !app.auth.value.hasCookie) return@launch
                // 顺手把这一页的 aid 记进落盘缓存：用户看过收藏列表后，
                // 再进详情页红心必须立刻是亮的，不用等收藏集合全量拉完。
                if (page.items.isNotEmpty()) {
                    val merged = app.prefs.favoriteIds + page.items.map { it.id }
                    app.prefs.favoriteIds = merged
                }
                _state.value = _state.value.copy(
                    cloudFavorites = page.items,
                    cloudTotal = page.total,
                    cloudPage = 1,
                    cloudLoading = false,
                    cloudReady = true,
                    cloudError = null,
                    loggedIn = true,
                    cloudLoadedAt = System.currentTimeMillis(),
                    folders = mergeAllFolder(page.folders, _state.value.folders),
                )
            } catch (t: Throwable) {
                if (epoch != authEpoch) return@launch
                _state.value = _state.value.copy(
                    cloudLoading = false,
                    cloudError = describeCloudError(t),
                    loggedIn = app.prefs.cookie.isNotBlank(),
                )
            }
        }
    }

    /**
     * 服务端的 `folder_list` 里没有 id=0 的「全部」这个虚拟夹，
     * 客户端必须自己补在最前面，否则用户在某个收藏夹里就再也回不到「全部」。
     */
    private fun mergeAllFolder(
        fetched: List<FavoriteFolder>,
        previous: List<FavoriteFolder>,
    ): List<FavoriteFolder> {
        val real = fetched.ifEmpty { previous }.filterNot { it.isAll }
        val all = FavoriteFolder(id = "0", name = "全部")
        return listOf(all) + real.sortedBy { it.name }
    }

    /**
     * 下拉刷新：重拉当前收藏夹第一页。
     *
     * 和 [loadCloud] 的区别是**不清空列表、不整屏转圈**：刷新时旧内容留在屏幕上，
     * 只在顶部显示指示器，拉到结果再整体替换。失败也保留旧列表，只弹提示。
     * 同时作废收藏集合缓存，否则刷新完进详情页红心还按旧集合判定。
     */
    fun refreshCloud(onDone: (String?) -> Unit = {}) {
        val folder = _state.value.selectedFolder
        if (_state.value.cloudRefreshing) {
            onDone(null)
            return
        }
        val epoch = authEpoch
        _state.value = _state.value.copy(cloudRefreshing = true, cloudError = null)
        viewModelScope.launch {
            try {
                app.client.ensureLogin()
                runCatching { app.client.invalidateFavoriteIds() }
                val page = app.client.favorites(folderId = folder, page = 1)
                if (epoch != authEpoch || !app.auth.value.hasCookie) {
                    onDone(null)
                    return@launch
                }
                if (page.items.isNotEmpty()) {
                    app.prefs.favoriteIds = app.prefs.favoriteIds + page.items.map { it.id }
                }
                // 列表整体替换成第一页：翻到第 5 页再下拉时应该回到顶部内容，
                // 不能把旧的第 2~5 页拼在下面（云端可能已经删掉中间那些）。
                _state.value = _state.value.copy(
                    cloudFavorites = page.items,
                    cloudTotal = page.total,
                    cloudPage = 1,
                    cloudRefreshing = false,
                    cloudLoading = false,
                    cloudReady = true,
                    cloudError = null,
                    loggedIn = true,
                    cloudLoadedAt = System.currentTimeMillis(),
                    folders = mergeAllFolder(page.folders, _state.value.folders),
                )
                onDone(null)
            } catch (t: Throwable) {
                if (epoch != authEpoch) {
                    onDone(null)
                    return@launch
                }
                val msg = describeCloudError(t)
                _state.value = _state.value.copy(
                    cloudRefreshing = false,
                    cloudError = msg,
                )
                onDone(msg)
            }
        }
    }

    /**
     * 回到书库页 / App 回前台时调用。
     *
     * 用户抱怨「只能重开软件才能刷新收藏」，根因是收藏页只在 `cloudReady == false`
     * 时拉一次，之后进进出出都复用内存里那份旧列表。这里补两条：
     * 没拉过就拉；拉过但已经超过 [CLOUD_STALE_MS] 就静默重拉第一页。
     * 静默重拉不显示整屏转圈，也不覆盖用户已经翻到的页数（只在第 1 页时替换）。
     */
    fun onResume() {
        refreshLocal()
        val s = _state.value
        if (app.prefs.cookie.isBlank()) return
        if (s.cloudLoading || s.cloudRefreshing) return
        val stale = System.currentTimeMillis() - s.cloudLoadedAt > CLOUD_STALE_MS
        when {
            !s.cloudReady -> loadCloud()
            stale && s.cloudPage <= 1 -> refreshCloud()
        }
    }

    /** 下拉刷新本地部分：历史 / 下载从磁盘重读（下载服务写盘后也能立刻看到） */
    fun refreshLocal() {
        app.library.reload()
    }

    /**
     * 把异常翻成人话。
     *
     * 401 且没存密码时是唯一需要用户手动介入的情况：
     * 老版本只存了 cookie，没有账号密码就没法自动续期。
     */
    private fun describeCloudError(t: Throwable): String {
        val loginExpired = t is com.jmviewer.net.JmApiException && t.needLogin
        if (loginExpired && app.prefs.password.isBlank()) {
            return "登录已过期，请到设置里用账号密码重新登录一次（会保存凭据，之后自动续期）"
        }
        return t.message ?: "加载云端收藏失败"
    }

    /** 触底加载下一页 */
    fun loadMoreCloud() {
        val s = _state.value
        if (s.cloudLoading || s.cloudLoadingMore || !s.cloudReady) return
        val maxPage = if (s.cloudTotal <= 0) 1 else (s.cloudTotal + 19) / 20
        if (s.cloudPage >= maxPage) return
        val epoch = authEpoch
        _state.value = s.copy(cloudLoadingMore = true)
        viewModelScope.launch {
            try {
                val next = s.cloudPage + 1
                val page = app.client.favorites(folderId = s.selectedFolder, page = next)
                if (epoch != authEpoch) return@launch
                if (page.items.isNotEmpty()) {
                    app.prefs.favoriteIds = app.prefs.favoriteIds + page.items.map { it.id }
                }
                val merged = _state.value.cloudFavorites.toMutableList()
                page.items.forEach { item ->
                    if (merged.none { it.id == item.id }) merged.add(item)
                }
                _state.value = _state.value.copy(
                    cloudFavorites = merged,
                    cloudPage = next,
                    cloudLoadingMore = false,
                    cloudTotal = if (page.total > 0) page.total else _state.value.cloudTotal,
                )
            } catch (t: Throwable) {
                if (epoch != authEpoch) return@launch
                _state.value = _state.value.copy(
                    cloudLoadingMore = false,
                    cloudError = t.message,
                )
            }
        }
    }

    /** 取消收藏：只动云端，本地不再有收藏副本 */
    fun unfavorite(albumId: String, onResult: (String) -> Unit = {}) {
        _state.value = _state.value.copy(
            cloudFavorites = _state.value.cloudFavorites.filterNot { it.id == albumId },
            cloudTotal = (_state.value.cloudTotal - 1).coerceAtLeast(0),
        )
        viewModelScope.launch {
            try {
                // setFavorite 内部会 syncFavoriteCache（落盘缓存）并作废内存集合，
                // 这里不要再手写 prefs.favoriteIds —— 绕过同步逻辑会让详情页的
                // 首帧判定读到旧集合，红心就熄不掉。
                // believed = true：书库里这一条就是从云端收藏列表里来的，
                // 界面上必然处于「已收藏」，明确告诉写路径别把方向点反。
                app.client.setFavorite(albumId, favorite = false, believed = true)
                onResult("已从云端收藏移除")
            } catch (t: Throwable) {
                onResult("云端同步失败：${t.message ?: "未知错误"}")
                // 失败要把刚才乐观删掉的那条拿回来，用静默刷新避免整屏转圈
                refreshCloud()
            }
        }
    }

    fun createFolder(name: String, onResult: (String) -> Unit = {}) {
        val n = name.trim()
        if (n.isEmpty()) return
        viewModelScope.launch {
            try {
                val err = app.client.createFavoriteFolder(n)
                if (err.isBlank()) {
                    onResult("已新建收藏夹：$n")
                    // 用静默刷新而不是 loadCloud：后者会整屏转圈把列表清掉，
                    // 建个夹子而已，不值得让用户等一屏白
                    refreshCloud()
                } else {
                    onResult("新建失败：$err")
                }
            } catch (t: Throwable) {
                onResult("新建失败：${t.message ?: "未知错误"}")
            }
        }
    }

    fun deleteFolder(folderId: String, onResult: (String) -> Unit = {}) {
        if (folderId == "0") return
        viewModelScope.launch {
            try {
                val err = app.client.deleteFavoriteFolder(folderId)
                if (err.isBlank()) {
                    onResult("已删除收藏夹")
                    // 删的是当前选中的夹就得回「全部」，否则刷新会去拉一个已不存在的夹
                    if (_state.value.selectedFolder == folderId) {
                        _state.value = _state.value.copy(selectedFolder = "0")
                    }
                    refreshCloud()
                } else {
                    onResult("删除失败：$err")
                }
            } catch (t: Throwable) {
                onResult("删除失败：${t.message ?: "未知错误"}")
            }
        }
    }

    /** 把本子移动到指定收藏夹 */
    fun moveToFolder(albumId: String, folderId: String, onResult: (String) -> Unit = {}) {
        viewModelScope.launch {
            try {
                app.client.moveFavorite(albumId, folderId)
                onResult("已移动到收藏夹")
                refreshCloud()
            } catch (t: Throwable) {
                onResult("移动失败：${t.message ?: "未知错误"}")
            }
        }
    }

    fun consumeCloudError() {
        if (_state.value.cloudError != null) _state.value = _state.value.copy(cloudError = null)
    }

    fun clearHistory() = app.library.clearHistory()

    fun removeDownload(chapterId: String) {
        val entry = app.library.downloadFor(chapterId) ?: return
        runCatching { java.io.File(entry.dir).deleteRecursively() }
        app.library.removeDownload(chapterId)
    }
}

class SettingsViewModel : ViewModel() {
    private val app get() = JMApp.instance

    private val _refresh = MutableStateFlow(0)
    val refresh: StateFlow<Int> = _refresh.asStateFlow()

    val prefs get() = app.prefs

    fun touch() {
        _refresh.value = _refresh.value + 1
    }

    fun setApiHost(host: String?) {
        app.prefs.apiHost = host?.trim()?.takeIf { it.isNotBlank() }
        // 不清 currentHost 的话，请求仍会先打上次成功的旧线路，用户会以为设置没生效
        app.client.resetHost()
        touch()
    }

    fun setImageHost(host: String?) { app.prefs.imageHost = host?.trim()?.takeIf { it.isNotBlank() }; touch() }
    fun setWebHost(host: String?) { app.prefs.webHost = host?.trim()?.takeIf { it.isNotBlank() }; touch() }
    fun setCookie(c: String) {
        app.client.clearCookies()
        app.client.clearFavoriteCache()
        app.prefs.cookie = c.trim()
        app.syncAuthState(force = true)
        touch()
    }
    fun setAppVersion(v: String) { app.prefs.appVersion = v.trim(); touch() }

    fun setRtl(v: Boolean) { app.prefs.rightToLeft = v; touch() }
    fun setReadMode(v: Int) { app.prefs.readMode = v; touch() }
    fun setPageLayout(v: Int) { app.prefs.pageLayout = v; touch() }
    fun setPreload(v: Boolean) { app.prefs.preload = v; touch() }
    fun setPreloadCount(v: Int) { app.prefs.preloadCount = v; touch() }
    fun setZoom(v: Boolean) { app.prefs.zoomEnabled = v; touch() }
    fun setFullscreen(v: Boolean) { app.prefs.fullscreen = v; touch() }
    fun setKeepScreenOn(v: Boolean) { app.prefs.keepScreenOn = v; touch() }
    fun setShowPageNumber(v: Boolean) { app.prefs.showPageNumber = v; touch() }
    fun setMaxSide(v: Int) { app.prefs.maxImageSide = v; touch() }
    fun setAutoMarkRead(v: Boolean) { app.prefs.autoMarkRead = v; touch() }

    /** 账号密码登录；成功后把 cookie 与凭据落盘，回调 (提示文案, 是否成功) */
    fun login(username: String, password: String, onResult: (String, Boolean) -> Unit) {
        viewModelScope.launch {
            when (val r = app.client.login(username, password)) {
                is JmClient.LoginOutcome.Success -> {
                    // 换账号必须先清掉上一个账号的收藏缓存，否则红心会按旧账号点亮
                    app.client.clearFavoriteCache()
                    app.prefs.cookie = r.cookie
                    app.prefs.username = r.username
                    // 存密码是为了 cookie 过期时能静默重登，不再要求用户手动重新登录
                    app.prefs.password = password
                    app.syncAuthState(force = true)
                    touch()
                    onResult("登录成功：${r.username}", true)
                    // 登录后立刻把云端收藏集合拉热，进详情页红心才是亮的
                    runCatching { app.client.favoriteIdsOrNull(force = true) }
                }

                is JmClient.LoginOutcome.Failure -> onResult("登录失败：${r.message}", false)
            }
        }
    }

    fun logout() {
        app.client.clearCookies()
        app.client.clearFavoriteCache()
        app.prefs.cookie = ""
        app.prefs.username = ""
        app.prefs.password = ""
        app.syncAuthState(force = true)
        touch()
    }

    fun currentVersionName(): String = runCatching {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: JmConstants.DEFAULT_APP_VERSION

    /** 请求 GitHub Releases 最新版本并与当前安装版本比较。 */
    fun checkForUpdate(onResult: (UpdateCheckResult) -> Unit) {
        viewModelScope.launch {
            onResult(UpdateChecker.checkUpdate(currentVersionName()))
        }
    }

    fun testConnection(onResult: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val r = app.client.filter(1, "all", "mr", "a")
                onResult("连通正常，返回 ${r.items.size} 项（线路 ${app.client.activeHost()}）")
            } catch (t: Throwable) {
                onResult("失败：${t.message}")
            }
        }
    }

    /**
     * 逐条自检 API 线路。
     *
     * [indexProbeAlbumId] 传一个「本机能打开」的 aid 用来核对索引完整度：
     * 各线路索引不同步，只测延迟会选出「快但缺索引」的线路。
     */
    fun probeApiLines(indexProbeAlbumId: String?, onResult: (List<JmClient.HostProbe>) -> Unit) {
        viewModelScope.launch {
            onResult(app.client.probeApiHosts(indexProbeAlbumId))
        }
    }

    /** 逐条自检图片 CDN，用一张真实封面量延迟 */
    fun probeImageLines(albumId: String, onResult: (List<JmClient.HostProbe>) -> Unit) {
        viewModelScope.launch {
            onResult(app.client.probeImageHosts(albumId))
        }
    }
}
