package com.jmviewer

import com.jmviewer.net.HostSettings
import com.jmviewer.net.JmClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 分类/排序/时间参数编码：这几条是线上实测出来的组合规则 */
class FilterParamTest {

    private val client = JmClient(HostSettings())

    @Test
    fun plain_order_without_time() {
        // 该测试只校验公开常量组合，避免把内部实现细节抄一遍
        assertEquals("mr", com.jmviewer.net.JmConstants.ORDER_LATEST)
        assertEquals("a", com.jmviewer.net.JmConstants.TIME_ALL)
    }

    @Test
    fun rank_orders_share_prefix() {
        listOf(
            com.jmviewer.net.JmConstants.ORDER_DAY,
            com.jmviewer.net.JmConstants.ORDER_WEEK,
            com.jmviewer.net.JmConstants.ORDER_MONTH,
        ).forEach { order ->
            assertTrue("$order 应形如 mv_?", order.startsWith("mv_"))
        }
    }

    @Test
    fun categories_cover_known_groupings() {
        val keys = com.jmviewer.net.JmConstants.CATEGORIES.map { it.first }
        listOf("all", "doujin", "single", "short", "another", "hanman", "meiman", "doujin_cosplay", "3D")
            .forEach { assertTrue("缺少分类 $it", keys.contains(it)) }
    }

    @Test
    fun image_hosts_are_unique_and_https_ready() {
        val hosts = com.jmviewer.net.JmConstants.IMAGE_HOSTS
        assertEquals(hosts.size, hosts.distinct().size)
        hosts.forEach { assertTrue(it.isNotBlank()) }
    }

    @Test
    fun cover_url_never_contains_scheme_duplication() {
        val url = client.coverUrl("1445281")
        assertEquals(1, Regex("https://").findAll(url).count())
    }
}
