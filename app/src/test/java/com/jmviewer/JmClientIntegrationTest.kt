package com.jmviewer

import com.jmviewer.net.HostSettings
import com.jmviewer.net.JmClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * 真机网络集成测试：直接驱动**正式代码**（JmClient）打真实接口，
 * 验证 token 签名 / AES 解密 / 域名容灾 / 图片直链是否真的可用。
 *
 * 默认跳过（CI 无网/被墙时不该红）。开启方式：
 *   PowerShell: $env:JMVIEWER_IT="1"; ./gradlew :app:testDebugUnitTest
 *
 * 注意：首页"最新"排序会混入刚入库、尚未生成页面的条目（total_photos=0），
 * 所以取样时按"观看"排序并跳过空条目，否则会误判成解析失败。
 */
class JmClientIntegrationTest {

    private lateinit var client: JmClient

    @Before
    fun setUp() {
        assumeTrue("未设置 JMVIEWER_IT=1，跳过联网集成测试", System.getenv("JMVIEWER_IT") == "1")
        client = JmClient(HostSettings())
    }

    /** 取一个确实有页面的本子，避开刚入库的空条目 */
    private suspend fun pickPopulatedAlbum(): String {
        val list = client.filter(page = 1, order = "mv")
        val withPhotos = list.items.firstOrNull { client.album(it.id).totalPhotos > 0 }
            ?: list.items.first()
        return withPhotos.id
    }

    @Test
    fun home_filter_returns_items() = runBlocking {
        val result = client.filter(page = 1, category = "all", order = "mr", time = "a")
        println("filter total=${result.total} items=${result.items.size} host=${client.activeHost()}")
        assertTrue("列表返回为空", result.items.isNotEmpty())
        val first = result.items.first()
        assertTrue(first.id.toLongOrNull() != null)
        assertTrue("标题为空", first.name.isNotBlank())
    }

    @Test
    fun search_returns_items() = runBlocking {
        val result = client.search(query = "巨乳", page = 1)
        println("search total=${result.total} items=${result.items.size}")
        assertTrue(result.items.isNotEmpty())
    }

    @Test
    fun search_by_jm_id_redirects_to_album() = runBlocking {
        // 用一个确定存在的 JM 号当关键词，服务端应给出 redirect_aid
        val existing = "1445281"
        val result = client.search(query = existing, page = 1)
        println("query=$existing redirect=${result.redirectAlbumId} total=${result.total}")
        assertTrue(
            "搜 JM 号应命中重定向或直接返回结果",
            result.redirectAlbumId == existing || result.items.any { it.id == existing },
        )
    }

    @Test
    fun album_and_chapter_parse() = runBlocking {
        val albumId = pickPopulatedAlbum()
        val album = client.album(albumId)
        println("album ${album.id} '${album.name}' pages=${album.totalPhotos} series=${album.series.size}")
        assertTrue(album.name.isNotBlank())
        assertTrue("专辑页数应为正", album.totalPhotos > 0)

        val chapterId = album.series.firstOrNull()?.id ?: album.id
        val chapter = client.chapter(chapterId)
        println("chapter ${chapter.id} pages=${chapter.images.size} first=${chapter.images.firstOrNull()}")
        assertTrue("章节图片列表为空", chapter.images.isNotEmpty())
        assertTrue(chapter.images.first().endsWith(".webp") || chapter.images.first().endsWith(".jpg"))
    }

    @Test
    fun scramble_id_and_image_download() = runBlocking {
        val albumId = pickPopulatedAlbum()
        val album = client.album(albumId)
        val chapterId = album.series.firstOrNull()?.id ?: album.id
        val chapter = client.chapter(chapterId)

        val scramble = client.scrambleId(chapterId)
        println("scrambleId=$scramble albumId=$albumId chapterId=$chapterId")
        assertEquals(220980L, scramble)

        val fileName = chapter.images.first()
        val bytes = client.downloadBytes(client.photoUrl(chapterId, fileName))
        println("image $fileName bytes=${bytes.size} magic=${bytes.take(4)} num=${client.scrambleNum(chapterId, scramble, fileName)}")
        assertTrue("图片太小，可能不是真图", bytes.size > 2000)
        // WEBP: RIFF....WEBP / JPEG: FFD8FF
        val isWebp = bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte()
        val isJpeg = bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
        assertTrue("既不是 WEBP 也不是 JPEG", isWebp || isJpeg)
    }

    @Test
    fun cover_url_is_downloadable() = runBlocking {
        val id = pickPopulatedAlbum()
        val bytes = client.downloadBytes(client.coverUrl(id))
        println("cover $id bytes=${bytes.size}")
        assertTrue(bytes.size > 1000)
    }

    @Test
    fun login_with_invalid_credentials_is_rejected() = runBlocking {
        val outcome = client.login("__jmviewer_invalid_user__", "invalid-password")
        assertTrue("错误账号不应返回登录成功", outcome is JmClient.LoginOutcome.Failure)
        println("login failure=${(outcome as JmClient.LoginOutcome.Failure).message.take(80)}")
    }
}
