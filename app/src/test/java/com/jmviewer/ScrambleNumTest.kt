package com.jmviewer

import com.jmviewer.net.HostSettings
import com.jmviewer.net.JmClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrambleNumTest {

    private val client = JmClient(HostSettings())

    @Test
    fun below_threshold_is_not_scrambled() {
        assertEquals(0, client.scrambleNum("100", 220980, "00001.webp"))
        assertEquals(0, client.scrambleNum("220980", 220980, "00001.webp"))
    }

    @Test
    fun between_220980_and_268850_is_ten_parts() {
        assertEquals(10, client.scrambleNum("220981", 220980, "00001.webp"))
        assertEquals(10, client.scrambleNum("268849", 220980, "00001.webp"))
    }

    /**
     * 参考值来自真实线上图片：把图片按该分段数还原后，画面拼接处连续。
     * 注意散列用的是不带扩展名的文件名。
     */
    @Test
    fun matches_verified_online_images() {
        assertEquals(16, client.scrambleNum("1445281", 220980, "00001.webp"))
        assertEquals(14, client.scrambleNum("1485625", 220980, "00001.webp"))
        assertEquals(20, client.scrambleNum("279092", 220980, "00001.webp"))
    }

    @Test
    fun extension_does_not_change_result() {
        assertEquals(
            client.scrambleNum("1445281", 220980, "00001"),
            client.scrambleNum("1445281", 220980, "00001.webp"),
        )
        assertEquals(
            client.scrambleNum("1445281", 220980, "00001.jpg"),
            client.scrambleNum("1445281", 220980, "00001"),
        )
    }

    @Test
    fun result_is_even_and_within_range() {
        for (aid in 268850L..500000L step 137) {
            val n = client.scrambleNum(aid.toString(), 220980, "00001.webp")
            assertEquals(0, n % 2)
            assertTrue(n in 2..20)
        }
    }

    @Test
    fun cover_url_uses_3x4_suffix_for_lists() {
        val url = client.coverUrl("100")
        assertTrue(url.endsWith("/media/albums/100_3x4.jpg"))
        val big = client.coverUrl("100", big = true)
        assertTrue(big.endsWith("/media/albums/100.jpg"))
    }

    @Test
    fun photo_url_layout() {
        assertEquals(
            "https://cdn-msp.jmapiproxy1.cc/media/photos/100/00001.webp",
            client.photoUrl("100", "00001.webp"),
        )
    }
}
