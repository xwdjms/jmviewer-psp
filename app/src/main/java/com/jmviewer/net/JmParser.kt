package com.jmviewer.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import com.jmviewer.data.AlbumComment
import com.jmviewer.data.AlbumDetail
import com.jmviewer.data.ChapterDetail
import com.jmviewer.data.ComicItem
import com.jmviewer.data.CommentPage
import com.jmviewer.data.FavoriteFolder
import com.jmviewer.data.FavoritePage
import com.jmviewer.data.SearchResult
import com.jmviewer.data.SeriesItem

/**
 * 服务端返回字段类型不稳定（string / number / null 混用），
 * 统一用 JsonElement 手写解析，避免序列化器崩在个别脏字段上。
 */
object JmParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
    private fun JsonElement?.arr(): JsonArray? = this as? JsonArray

    private fun JsonElement?.str(): String = when (this) {
        null -> ""
        is JsonPrimitive -> contentOrNull ?: ""
        else -> ""
    }

    private fun JsonElement?.int(): Int = when (this) {
        is JsonPrimitive -> intOrNull ?: contentOrNull?.toIntOrNull() ?: 0
        else -> 0
    }

    private fun JsonElement?.long(): Long = when (this) {
        is JsonPrimitive -> longOrNull ?: contentOrNull?.toLongOrNull() ?: 0L
        else -> 0L
    }

    /**
     * 布尔兜底。
     *
     * 服务端的布尔字段并不可靠：`is_favorite` 在多数版本返回数字 `1` / `0`，
     * 偶尔返回字符串 `"1"` / `"true"` / `"yes"`。只认 `booleanOrNull` 会让
     * 「已收藏」永远解析成 false —— 红心不亮、点收藏反而把服务端已有的收藏 toggle 掉，
     * 都是这一个函数引起的。
     */
    private fun JsonElement?.bool(): Boolean = when (this) {
        is JsonPrimitive -> booleanOrNull
            ?: when (contentOrNull?.trim()?.lowercase()) {
                "1", "true", "yes", "y", "on" -> true
                else -> false
            }
        else -> false
    }

    private fun strings(e: JsonElement?): List<String> = when (e) {
        null -> emptyList()
        is JsonArray -> e.mapNotNull { it.str().takeIf { s -> s.isNotBlank() } }
        is JsonPrimitive -> e.contentOrNull?.takeIf { it.isNotBlank() }?.let { listOf(it) } ?: emptyList()
        else -> emptyList()
    }

    /**
     * 人名列表（作者 / 汉化组）。
     *
     * 服务端有时候给数组 `["A","B"]`，有时候给单个字符串 `"A / B"`。
     * 后者如果原样当一个人名，界面上点 A 就搜不到 B，所以这里统一按分隔符拆开。
     * 只认全角/半角斜杠和顿号，不拆空格 —— 有些作者名本身带空格（"Mika Pikazo"）。
     */
    private fun people(e: JsonElement?): List<String> =
        strings(e)
            .flatMap { raw -> raw.split('/', '／', '、', '，', ',') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    fun parseRoot(text: String): JsonObject? = try {
        json.parseToJsonElement(text).obj()
    } catch (t: Throwable) {
        null
    }

    fun parseCard(e: JsonElement): ComicItem? {
        val o = e.obj() ?: return null
        val id = o["id"].str().ifBlank { return null }
        return ComicItem(
            id = id,
            name = o["name"].str(),
            author = o["author"].str(),
            category = o["category"].obj()?.get("title").str(),
            updateAt = o["update_at"].long(),
            addDate = o["adddate"].str(),
            tags = strings(o["tags"]),
        )
    }

    fun parseSearch(data: JsonObject, page: Int): SearchResult {
        val redirect = data["redirect_aid"].str()
        val items = data["content"].arr()?.mapNotNull { parseCard(it) } ?: emptyList()
        return SearchResult(
            total = data["total"].int(),
            page = page,
            items = items,
            tagSuggestions = strings(data["tags"]),
            redirectAlbumId = redirect.takeIf { it.isNotBlank() && it != "0" },
        )
    }

    fun parseAlbum(data: JsonObject): AlbumDetail {
        val series = data["series"].arr()?.mapNotNull { s ->
            val o = s.obj() ?: return@mapNotNull null
            val sid = o["id"].str()
            if (sid.isBlank()) null
            else SeriesItem(id = sid, name = o["name"].str(), sort = o["sort"].int())
        }?.sortedBy { it.sort } ?: emptyList()

        val related = data["related_list"].arr()?.mapNotNull { parseCard(it) } ?: emptyList()
        val name = data["name"].str()
        val authors = people(data["author"])

        return AlbumDetail(
            id = data["id"].str(),
            name = name,
            description = data["description"].str(),
            addTime = data["addtime"].str(),
            totalPhotos = data["total_photos"].int(),
            totalViews = data["total_views"].str(),
            likes = data["likes"].str(),
            commentTotal = data["comment_total"].str(),
            authors = authors,
            translators = parseTranslators(data, name, authors),
            tags = strings(data["tags"]),
            works = strings(data["works"]),
            actors = strings(data["actors"]),
            seriesId = data["series_id"].str().ifBlank { "0" },
            series = series,
            related = related,
            isFavorite = data["is_favorite"].bool(),
        )
    }

    /**
     * 汉化组。
     *
     * 服务端并不是每个版本都给这个字段：优先读显式键
     * （`translator` / `translators` / `groups` / `trans_group`），
     * 都没有时退回从标题前缀推断 —— JM 上的汉化组几乎都写在标题最前面的
     * 方括号里，形如 `[汉化组名] 作品名`。推断时排除掉作者名，
     * 免得把 `[作者]` 这种写法误当汉化组。
     */
    private fun parseTranslators(data: JsonObject, name: String, authors: List<String>): List<String> {
        val explicit = mutableListOf<String>()
        explicit += people(data["translator"])
        explicit += people(data["translators"])
        explicit += people(data["trans_group"])
        explicit += people(data["groups"])
        val cleaned = explicit.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isNotEmpty()) return cleaned.distinct()

        val head = name.trimStart()
        if (!head.startsWith("[") && !head.startsWith("【")) return emptyList()
        // 标题前面可能连着好几个方括号（[DL版][汉化组] 标题），逐个看，取第一个像汉化组的
        val hints = listOf("汉化", "漢化", "翻译", "翻譯", "字幕", "组", "組", "社", "制作", "製作", "扫图", "掃圖")
        var cursor = 0
        repeat(4) {
            if (cursor >= head.length) return@repeat
            val open = head[cursor]
            if (open != '[' && open != '【') return@repeat
            val close = (cursor until head.length).firstOrNull {
                head[it] == ']' || head[it] == '】'
            } ?: return@repeat
            val inner = head.substring(cursor + 1, close).trim()
            cursor = close + 1
            if (inner.isEmpty()) return@repeat
            val lower = inner.lowercase()
            // 作者名出现在方括号里时不算汉化组
            if (authors.any { it.isNotBlank() && (lower == it.lowercase() || lower.contains(it.lowercase())) }) {
                return@repeat
            }
            if (hints.none { lower.contains(it) }) return@repeat
            return listOf(inner)
        }
        return emptyList()
    }

    fun parseChapter(data: JsonObject): ChapterDetail = ChapterDetail(
        id = data["id"].str(),
        name = data["name"].str(),
        images = strings(data["images"]),
        seriesId = data["series_id"].str().ifBlank { "0" },
        tags = strings(data["tags"]).flatMap { it.split(' ', '，', ',') }
            .map { it.trim() }.filter { it.isNotEmpty() },
    )

    fun parseSettingAppVersion(data: JsonObject): String {
        val v = data["jm3_version"].str()
        return if (v.isBlank()) JmConstants.DEFAULT_APP_VERSION else v
    }

    // ------------------------------------------------------------ 云端收藏

    /**
     * /favorite 返回体。
     *
     * 结构（第三方协议文档实测）：`{ "list": [卡片...], "total": 123, "folder_list": [...] }`
     * 但不同版本服务端字段名有出入，这里把几种常见写法都兜住：
     * - 列表：list / content
     * - 总数：total / count
     * - 收藏夹：folder_list / folders
     */
    fun parseFavoritePage(data: JsonObject, page: Int = 1): FavoritePage {
        val list = data["list"].arr()
            ?: data["content"].arr()
            ?: data["data"].arr()
            ?: JsonArray(emptyList())
        val items = list.mapNotNull { parseCard(it) }
        // 部分线路不给 total / 给 0，此时按「已拿到的条数」估一个下限，
        // 否则 maxPage 恒为 1，触底加载永远不触发。
        val declared = data["total"].int().takeIf { it > 0 }
            ?: data["count"].int().takeIf { it > 0 }
        val total = declared ?: run {
            val base = (page - 1) * 20 + items.size
            if (items.size >= 20) base + 1 else base
        }
        return FavoritePage(
            items = items,
            total = total,
            folders = parseFavoriteFolders(data),
        )
    }

    fun parseFavoriteFolders(data: JsonObject): List<FavoriteFolder> {
        val raw = data["folder_list"].arr() ?: data["folders"].arr() ?: return emptyList()
        return raw.mapNotNull { e ->
            val o = e.obj() ?: return@mapNotNull null
            val fid = o["FID"].str().ifBlank { o["folder_id"].str() }
                .ifBlank { o["id"].str() }
            if (fid.isBlank()) return@mapNotNull null
            FavoriteFolder(id = fid, name = o["name"].str().ifBlank { "收藏夹 $fid" })
        }
    }

    /** /favorite_folder 接口的返回：只关心成功与否和错误信息 */
    fun parseActionResult(data: JsonObject): String? {
        val err = data["errorMsg"].str().ifBlank { data["msg"].str() }
        return err.takeIf { it.isNotBlank() }
    }

    // ------------------------------------------------------------ 评论

    /**
     * 评论列表。
     *
     * 服务端结构：`{ "list": [ { "cid", "username", "content", "addtime", "likes", "uid" } ], "total": N }`
     * 各版本键名有差异（`content` / `comment`、`addtime` / `time`、`cid` / `id`），全部兜住。
     * 纯图片评论（content 为空但有 `image`）保留成「[图片]」占位，避免整条消失。
     */
    fun parseComments(data: JsonObject, page: Int): CommentPage {
        val raw = data["list"].arr()
            ?: data["content"].arr()
            ?: data["comments"].arr()
            ?: JsonArray(emptyList())
        val items = raw.mapNotNull { e ->
            val o = e.obj() ?: return@mapNotNull null
            val cid = o["cid"].str().ifBlank { o["id"].str() }
            val user = o["username"].str().ifBlank { o["nickname"].str() }
                .ifBlank { o["user_name"].str() }
            val text = o["content"].str().ifBlank { o["comment"].str() }
                .ifBlank { o["text"].str() }
            val hasImage = o["image"].str().isNotBlank() ||
                (o["images"] as? JsonArray)?.isNotEmpty() == true
            val content = when {
                text.isNotBlank() && hasImage -> "$text [图片]"
                text.isNotBlank() -> text
                hasImage -> "[图片]"
                else -> ""
            }
            if (cid.isBlank() && user.isBlank() && content.isBlank()) return@mapNotNull null
            AlbumComment(
                id = cid.ifBlank { user + content.take(16) },
                user = user.ifBlank { "匿名" },
                content = content,
                time = o["addtime"].str().ifBlank { o["time"].str() },
                likes = o["likes"].str().ifBlank { o["like"].str() },
                isMine = o["is_mine"].bool() || o["mine"].bool(),
            )
        }
        val total = data["total"].int().takeIf { it > 0 } ?: data["count"].int()
        return CommentPage(items = items, total = total, page = page)
    }
}
