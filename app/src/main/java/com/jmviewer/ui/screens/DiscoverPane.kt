package com.jmviewer.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jmviewer.net.JmConstants
import com.jmviewer.ui.Action
import com.jmviewer.ui.CoverCard
import com.jmviewer.ui.Notice
import com.jmviewer.ui.RefreshButton
import com.jmviewer.ui.primary
import com.jmviewer.vm.HomeViewModel
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text

/** 发现页：顶部分类/排序筛选，下面是自适应网格。 */
@Composable
internal fun DiscoverPane(home: HomeViewModel, onOpen: (String) -> Unit) {
    val state by home.state.collectAsState()
    Column(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().height(56.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("发现", color = primary, fontSize = 22.sp)
                Box(modifier = Modifier.weight(1f))
                RefreshButton(enabled = !state.loading, onClick = { home.reload() })
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                JmConstants.CATEGORIES.forEach { (id, name) ->
                    Action(
                        label = name,
                        selected = state.category == id,
                        onClick = { home.selectCategory(id) },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                JmConstants.ORDERS.forEach { (id, name) ->
                    Action(
                        label = name,
                        selected = state.order == id,
                        onClick = { home.selectOrder(id) },
                    )
                }
                JmConstants.TIMES.forEach { (id, name) ->
                    Action(
                        label = name,
                        selected = state.time == id,
                        onClick = { home.selectTime(id) },
                    )
                }
            }
        }
        val error = state.error
        when {
            state.loading && state.items.isEmpty() -> Notice("正在载入…")
            error != null && state.items.isEmpty() -> Notice(error) { home.reload() }
            !state.loading && state.items.isEmpty() -> Notice("没有找到内容")
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(160.dp),
                modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 36.dp),
            ) {
                items(state.items, key = { it.id }) { item ->
                    CoverCard(item = item, onClick = { onOpen(item.id) })
                }
                if (state.canLoadMore) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Action(label = if (state.loadingMore) "加载中…" else "加载更多", enabled = !state.loadingMore, onClick = { home.loadMore() })
                        }
                    }
                }
            }
        }
    }
}
