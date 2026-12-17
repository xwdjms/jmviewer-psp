package com.jmviewer.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jmviewer.JMApp
import com.jmviewer.data.AlbumDetail
import com.jmviewer.data.ChapterDetail
import com.jmviewer.data.ComicItem
import com.jmviewer.data.DownloadEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

data class DetailState(
    val albumId: String = "",
    val album: AlbumDetail? = null,
    val chapter: ChapterDetail? = null,
    val loading: Boolean = true,
    val error: String? = null,
    val isFavorite: Boolean = false,
    val readingPage: Int = 0,
    val download: DownloadEntry? = null,
    /** 一次性提示（云端同步结果），消费后置空 */
    val message: String? = null,
    val comments: List<com.jmviewer.data.AlbumComment> = emptyList(),
    val commentTotal: Int = 0,
    val commentPage: Int = 1,
    val commentsLoading: Boolean = false,
    val commentsError: String? = null,
    val postingComment: Boolean = false,
) {
    val related: List<ComicItem> get() = album?.related ?: emptyList()
    val canLoadMoreComments: Boolean
        get() = commentTotal > 0 && comments.size < commentTotal && !commentsLoading
}

class DetailViewModel : ViewModel() {

    private val app get() = JMApp.instance
    private val _state = MutableStateFlow(DetailState())
    val state: StateFlow<DetailState> = _state.asStateFlow()

    fun load(albumId: String, chapterId: String? = null) {
        _state.value = _state.value.copy(albumId = albumId, loading = true, error = null)
        viewModelScope.launch {
            try {
                val album = app.client.album(albumId)
                // 上次读到哪一章：优先用「阅读进度」，其次历史，最后第一话
                val progress = app.library.progressFor(album.id)
                val target = chapterId
                    ?: progress?.chapterId?.takeIf { it.isNotBlank() }
                    ?: app.library.historyFor(album.id, "")?.chapterId
                    ?: album.series.firstOrNull()?.id
                    ?: album.id
                val chapter = app.client.chapter(target)
                val resumePage = when {
                    progress != null && progress.chapterId == target -> progress.page
                    else -> app.library.historyFor(album.id, target)?.page ?: 0
                }
                // 收藏状态先走**本地同步判定**（内存集合 → 落盘缓存 → /album 字段）。
                // 不能在这里等云端集合：收藏多的账号要翻几十页，会把正文卡住。
                // 真正的校正交给 refreshFavoriteState 异步做。
                val known = app.client.isFavoriteCached(album.id, album.isFavorite)
                _state.value = DetailState(
                    albumId = album.id,
                    album = album,
                    chapter = chapter,
                    loading = false,
                    isFavorite = known,
                    readingPage = resumePage,
                    download = app.library.downloadFor(target),
                )
                loadComments()
                refreshFavoriteState(album.id)
            } catch (t: Throwable) {
                _state.value = _state.value.copy(loading = false, error = t.message ?: "加载失败")
            }
        }
    }

    fun loadChapter(chapterId: String) {        val album = _state.value.album ?: return
        viewModelScope.launch {
            try {
                val chapter = app.client.chapter(chapterId)
                val history = app.library.historyFor(album.id, chapterId)
                val downloaded = app.library.downloadFor(chapterId)
                _state.value = _state.value.copy(
                    chapter = chapter,
                    readingPage = history?.page ?: 0,
                    download = downloaded,
                )
            } catch (t: Throwable) {
                _state.value = _state.value.copy(error = t.message)
            }
        }
    }

    /**
     * 异步校正红心。
     *
     * [load] 里先按缓存给初值，进页面后再拉一次云端收藏集合校正。
     * 走 [JmClient.refreshFavorite]：拉取失败或只拉到一部分夹时返回 null，
     * 此时**保留**当前判定 —— 不能把空集合当成「没收藏」把刚点亮的红心熄掉。
     *
     * 用 [favEpoch] 挡住竞态：这次校正还在路上时用户点了红心，
     * 回来的旧结果必须丢弃，否则会把刚翻转的状态又改回去。
     */
    private fun refreshFavoriteState(albumId: String) {
        val epoch = favEpoch
        viewModelScope.launch {
            try {
                val resolved = app.client.refreshFavorite(albumId, _state.value.isFavorite)
                    ?: return@launch
                if (epoch != favEpoch) return@launch
                if (_state.value.albumId == albumId && _state.value.isFavorite != resolved) {
                    _state.value = _state.value.copy(isFavorite = resolved)
                }
            } catch (_: Throwable) {
                // 拉不到就保持当前值，不打断正文
            }
        }
    }

    /** 每次用户手动翻红心就 +1，用来作废在途的云端校正结果 */
    private var favEpoch = 0

    /**
     * 收藏 / 取消收藏。
     *
     * 服务端 `/favorite` 是纯 toggle，没有「设为某状态」的写法。
     * 写路径的方向完全由界面上当前的状态决定（[JmClient.setFavorite] 内部
     * 优先用本会话刚确认过的记录，其次用这里传的 believed），
     * 绝不在发请求前后回读云端列表 —— 那个列表有缓存、跨线路还不同步，
     * 拿它判定会把 toggle 点反。
     */
    fun toggleFavorite() {
        val album = _state.value.album ?: return
        val wasFavorite = _state.value.isFavorite
        val willFavorite = !wasFavorite
        favEpoch++
        _state.value = _state.value.copy(isFavorite = willFavorite)

        viewModelScope.launch {
            try {
                val actual = app.client.setFavorite(
                    albumId = album.id,
                    favorite = willFavorite,
                    believed = wasFavorite,
                )
                _state.value = _state.value.copy(
                    isFavorite = actual,
                    message = if (actual) "已加入云端收藏" else "已取消云端收藏",
                )
            } catch (t: Throwable) {
                _state.value = _state.value.copy(
                    isFavorite = wasFavorite,
                    message = "云端同步失败：${t.message ?: "未知错误"}",
                )
            }
        }
    }

    fun consumeMessage() {
        if (_state.value.message != null) _state.value = _state.value.copy(message = null)
    }

    fun saveProgress(page: Int) {
        val album = _state.value.album ?: return
        val chapter = _state.value.chapter ?: return
        app.library.recordHistory(
            com.jmviewer.data.HistoryEntry(
                albumId = album.id,
                albumName = album.name,
                chapterId = chapter.id,
                chapterName = chapter.name,
                page = page,
                total = chapter.images.size,
            ),
        )
    }

    fun refreshDownload() {
        val chapter = _state.value.chapter ?: return
        _state.value = _state.value.copy(download = app.library.downloadFor(chapter.id))
    }

    // ------------------------------------------------------------ 评论区

    /**
     * 拉评论第一页。进入详情页时调用，失败不阻塞正文（只记 commentsError）。
     * 服务端 `/comments` 不带登录态也能读，未登录只影响发评论。
     */
    fun loadComments() {
        val album = _state.value.album ?: return
        if (_state.value.commentsLoading) return
        _state.value = _state.value.copy(commentsLoading = true, commentsError = null)
        viewModelScope.launch {
            try {
                val page = app.client.comments(album.id, 1)
                _state.value = _state.value.copy(
                    comments = page.items,
                    commentTotal = if (page.total > 0) page.total else page.items.size,
                    commentPage = 1,
                    commentsLoading = false,
                )
            } catch (t: Throwable) {
                _state.value = _state.value.copy(
                    commentsLoading = false,
                    commentsError = t.message ?: "评论加载失败",
                )
            }
        }
    }

    fun loadMoreComments() {
        val album = _state.value.album ?: return
        val s = _state.value
        if (s.commentsLoading || !s.canLoadMoreComments) return
        _state.value = s.copy(commentsLoading = true, commentsError = null)
        viewModelScope.launch {
            try {
                val next = s.commentPage + 1
                val page = app.client.comments(album.id, next)
                val merged = (_state.value.comments + page.items)
                    .distinctBy { it.id }
                _state.value = _state.value.copy(
                    comments = merged,
                    commentTotal = if (page.total > 0) page.total else merged.size,
                    commentPage = next,
                    commentsLoading = false,
                )
            } catch (t: Throwable) {
                _state.value = _state.value.copy(
                    commentsLoading = false,
                    commentsError = t.message ?: "评论加载失败",
                )
            }
        }
    }

    /** 发评论，成功后刷新第一页并把结果通过 message 抛给界面 */
    fun postComment(text: String) {
        val album = _state.value.album ?: return
        val body = text.trim()
        if (body.isEmpty() || _state.value.postingComment) return
        _state.value = _state.value.copy(postingComment = true)
        viewModelScope.launch {
            try {
                app.client.postComment(album.id, body)
                _state.value = _state.value.copy(postingComment = false, message = "评论已发布")
                loadComments()
            } catch (t: Throwable) {
                _state.value = _state.value.copy(
                    postingComment = false,
                    message = "评论失败：${t.message ?: "未知错误"}",
                )
            }
        }
    }

    fun clearCommentsError() {
        if (_state.value.commentsError != null) {
            _state.value = _state.value.copy(commentsError = null)
        }
    }

    fun deleteDownload() {
        val d = _state.value.download ?: return
        runCatching { File(d.dir).deleteRecursively() }
        app.library.removeDownload(d.chapterId)
        _state.value = _state.value.copy(download = null)
    }
}
