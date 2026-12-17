package com.jmviewer

import com.jmviewer.net.JmParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JmParserTest {

    @Test
    fun parse_search_payload() {
        val json = """
            {"search_query":"巨乳","total":10000,"content":[
              {"id":"1143797","author":"제랙","name":"[제랙] 寶石魔女","image":"",
               "category":{"id":"5","title":"韓漫"},
               "category_sub":{"id":null,"title":null},
               "liked":false,"is_favorite":false,"update_at":1794298246,"adddate":"2025-04-30"}
            ]}
        """.trimIndent()
        val root = JmParser.parseRoot(json)!!
        val r = JmParser.parseSearch(root, 1)
        assertEquals(10000, r.total)
        assertEquals(1, r.items.size)
        val item = r.items[0]
        assertEquals("1143797", item.id)
        assertEquals("韓漫", item.category)
        assertEquals("제랙", item.author)
        assertEquals(1794298246L, item.updateAt)
        assertNull(r.redirectAlbumId)
    }

    @Test
    fun parse_redirect_search_payload() {
        val json = """
            {"search_query":"310311","total":1,"redirect_aid":"310311","content":[]}
        """.trimIndent()
        val r = JmParser.parseSearch(JmParser.parseRoot(json)!!, 1)
        assertEquals("310311", r.redirectAlbumId)
        assertTrue(r.items.isEmpty())
    }

    @Test
    fun parse_album_payload() {
        val json = """
            {"id":"1114751","name":"某某教学","images":[],"addtime":"1520841495",
             "description":"desc","total_views":"54646","total_photos":27,"likes":"7019",
             "series":[{"id":"1114751","name":"上部","sort":"1"},{"id":"146418","name":"4-6","sort":"2"}],
             "series_id":"1114751","comment_total":"32",
             "author":["作者A"],"tags":["C88","制服"],"works":["作品X"],"actors":["角色Y"],
             "related_list":[{"id":"38","author":"作者B","name":"相关本","image":""}],
             "liked":false,"is_favorite":true}
        """.trimIndent()
        val album = JmParser.parseAlbum(JmParser.parseRoot(json)!!)
        assertEquals("1114751", album.id)
        assertEquals(27, album.totalPhotos)
        assertEquals(2, album.series.size)
        assertEquals("4-6", album.series[1].name)
        assertEquals(2, album.series[1].sort)
        assertTrue(album.isSeries)
        assertTrue(album.isFavorite)
        assertEquals(listOf("作者A"), album.authors)
        assertEquals(listOf("C88", "制服"), album.tags)
        assertEquals(1, album.related.size)
        assertEquals("38", album.related[0].id)
    }

    @Test
    fun parse_chapter_payload() {
        val json = """
            {"id":"100","series":[],"tags":"C88 制服 黑白",
             "name":"某章节","images":["00001.webp","00002.webp"],
             "addtime":"1520841495","series_id":"0","is_favorite":false}
        """.trimIndent()
        val chapter = JmParser.parseChapter(JmParser.parseRoot(json)!!)
        assertEquals("100", chapter.id)
        assertEquals(2, chapter.pageCount)
        assertEquals(listOf("C88", "制服", "黑白"), chapter.tags)
    }

    @Test
    fun parse_setting_version() {
        val json = """{"jm3_version":"2.1.14"}"""
        assertEquals("2.1.14", JmParser.parseSettingAppVersion(JmParser.parseRoot(json)!!))
    }

    @Test
    fun malformed_json_returns_null() {
        assertNull(JmParser.parseRoot("<html>oops</html>"))
    }

    @Test
    fun numeric_and_string_ids_are_tolerated() {
        val json = """{"id":123,"name":"x","series":[],"total_photos":"9"}"""
        val album = JmParser.parseAlbum(JmParser.parseRoot(json)!!)
        assertNotNull(album)
        assertEquals("123", album.id)
        assertEquals(9, album.totalPhotos)
    }

    /**
     * 多作者：服务端既可能给数组，也可能给 "A / B" 这种单个字符串。
     * 后者必须在解析层就拆开，否则界面上点谁都只能搜到第一个人。
     */
    @Test
    fun parse_album_splits_multi_author_string() {
        val json = """
            {"id":"1","name":"x","series":[],"author":"作者A / 作者B","total_photos":1}
        """.trimIndent()
        val album = JmParser.parseAlbum(JmParser.parseRoot(json)!!)
        assertEquals(listOf("作者A", "作者B"), album.authors)
    }

    @Test
    fun parse_album_keeps_author_array_and_splits_inside_entries() {
        val json = """
            {"id":"1","name":"x","series":[],"author":["作者A","作者B／作者C"],"total_photos":1}
        """.trimIndent()
        val album = JmParser.parseAlbum(JmParser.parseRoot(json)!!)
        assertEquals(listOf("作者A", "作者B", "作者C"), album.authors)
    }

    /** 名字里本身带空格的不拆（"Mika Pikazo" 是一个人，不是两个） */
    @Test
    fun parse_album_does_not_split_on_whitespace() {
        val json = """
            {"id":"1","name":"x","series":[],"author":"Mika Pikazo","total_photos":1}
        """.trimIndent()
        val album = JmParser.parseAlbum(JmParser.parseRoot(json)!!)
        assertEquals(listOf("Mika Pikazo"), album.authors)
    }

    /** 汉化组：标题前缀带「汉化」才认，[DL版] 这种不算 */
    @Test
    fun parse_album_infers_translator_from_title_prefix() {
        val ok = """{"id":"1","name":"[某某汉化组] 作品名","series":[],"author":["作者A"]}"""
        assertEquals(
            listOf("某某汉化组"),
            JmParser.parseAlbum(JmParser.parseRoot(ok)!!).translators,
        )

        val dl = """{"id":"1","name":"[DL版] 作品名","series":[],"author":["作者A"]}"""
        assertTrue(JmParser.parseAlbum(JmParser.parseRoot(dl)!!).translators.isEmpty())

        // 方括号里是作者名时也不能当成汉化组
        val authorOnly = """{"id":"1","name":"[作者A] 作品名","series":[],"author":["作者A"]}"""
        assertTrue(JmParser.parseAlbum(JmParser.parseRoot(authorOnly)!!).translators.isEmpty())
    }

    /** 显式给了 translator 字段就以它为准，不再去标题里猜 */
    @Test
    fun parse_album_prefers_explicit_translator_field() {
        val json = """
            {"id":"1","name":"[标题里的组] 作品名","series":[],
             "author":["作者A"],"translator":"字段里的组"}
        """.trimIndent()
        assertEquals(
            listOf("字段里的组"),
            JmParser.parseAlbum(JmParser.parseRoot(json)!!).translators,
        )
    }

    @Test
    fun parse_comments_payload() {
        val json = """
            {"total":3,"list":[
              {"cid":"9","username":"甲","content":"好看","addtime":"2025-01-02","likes":"5"},
              {"cid":"10","username":"乙","content":"","image":"x.jpg"},
              {"cid":"11","username":"丙","comment":"换字段名","time":"2025-01-03"}
            ]}
        """.trimIndent()
        val page = JmParser.parseComments(JmParser.parseRoot(json)!!, 1)
        assertEquals(3, page.total)
        assertEquals(3, page.items.size)
        assertEquals("好看", page.items[0].content)
        assertEquals("5", page.items[0].likes)
        assertEquals("[图片]", page.items[1].content)
        assertEquals("换字段名", page.items[2].content)
        assertEquals("2025-01-03", page.items[2].time)
    }
}
