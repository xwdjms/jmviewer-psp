package com.jmviewer.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jmviewer.JMApp
import com.jmviewer.data.ComicItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class FeedState(
    val items: List<ComicItem> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val page: Int = 1,
    val total: Int = 0,
    val error: String? = null,
    val category: String = "all",
    val order: String = "mr",
    val time: String = "a",
) {
    val canLoadMore: Boolean get() = items.size < total && total > 0 && !loadingMore && !loading
}

/** 发现页 / 分类浏览 */
class HomeViewModel : ViewModel() {

    private val app get() = JMApp.instance
    private val _state = MutableStateFlow(FeedState())
    val state: StateFlow<FeedState> = _state.asStateFlow()
    private var job: Job? = null

    init {
        reload()
    }

    fun selectCategory(category: String) {
        if (category == _state.value.category) return
        _state.value = _state.value.copy(category = category)
        reload()
    }

    fun selectOrder(order: String) {
        if (order == _state.value.order) return
        _state.value = _state.value.copy(order = order)
        reload()
    }

    fun selectTime(time: String) {
        if (time == _state.value.time) return
        _state.value = _state.value.copy(time = time)
        reload()
    }

    fun reload() {
        job?.cancel()
        val s = _state.value
        _state.value = s.copy(loading = true, error = null, page = 1, items = emptyList())
        job = viewModelScope.launch {
            try {
                app.client.refreshAppVersion()
                val result = app.client.filter(
                    page = 1,
                    category = s.category,
                    order = s.order,
                    time = s.time,
                )
                _state.value = _state.value.copy(
                    items = result.items,
                    total = result.total,
                    page = 1,
                    loading = false,
                )
            } catch (t: Throwable) {
                _state.value = _state.value.copy(loading = false, error = t.message ?: "加载失败")
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        if (!s.canLoadMore) return
        _state.value = s.copy(loadingMore = true)
        viewModelScope.launch {
            try {
                val next = s.page + 1
                val result = app.client.filter(
                    page = next,
                    category = s.category,
                    order = s.order,
                    time = s.time,
                )
                _state.value = _state.value.copy(
                    items = (_state.value.items + result.items).distinctBy { it.id },
                    page = next,
                    total = result.total,
                    loadingMore = false,
                )
            } catch (t: Throwable) {
                _state.value = _state.value.copy(loadingMore = false, error = t.message)
            }
        }
    }
}
