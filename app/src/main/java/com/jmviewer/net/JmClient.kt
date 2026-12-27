package com.jmviewer.net

import com.jmviewer.data.AlbumDetail
import com.jmviewer.data.ChapterDetail
import com.jmviewer.data.CommentPage
import com.jmviewer.data.FavoriteFolder
import com.jmviewer.data.FavoritePage
import com.jmviewer.data.SearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 接口异常。[code] 是业务错误码（401 表示登录态失效），0 表示纯网络/解析错误。
 * 401 会被上层识别为「可以用保存的账号密码静默重登」的信号。
 */
class JmApiException(
    message: String,
    val code: Int = 0,
) : Exception(message) {
    val needLogin: Boolean get() = code == 401
}

/**
 * JM 移动端接口客户端。
 *
 * - 多条 API 线路自动容灾（某条线路失败后自动换下一条）
 * - token/tokenparam 头签名
 * - 返回值 base64 + AES-ECB 解密
 * - /chapter_view_template 需要单独的密钥
 */
class JmClient(
    private val settings: HostSettings = HostSettings(),
) {

    interface HostSettings {
        fun apiHost(): String?
        fun imageHost(): String?
        fun appVersion(): String
        fun cookie(): String
        fun onAppVersionFromServer(version: String)
        fun onApiHostFallback(host: String)

        /** 登录用户名，用于 cookie 过期后的静默重登 */
        fun username(): String = ""

        /** 登录密码，用于 cookie 过期后的静默重登 */
        fun password(): String = ""

        /** 静默重登成功后回写新的 cookie */
        fun onLoginCookie(cookie: String, username: String) {}

        /** 上次成功拉到的收藏 aid 集合（落盘），网络失败时用它兜底点亮红心 */
        fun cachedFavoriteIds(): Set<String> = emptySet()

        /** 收藏集合拉取成功后落盘 */
        fun onFavoriteIds(ids: Set<String>) {}

        /**
         * 收藏集合是否**完整同步过一次**（所有收藏夹都翻到底）。
         *
         * 只有为 true 才允许用「集合里没有」判否；否则空集合会把所有已收藏的
         * 本子显示成没收藏 —— 红心不亮的主因。
         */
        var favoriteIdsSynced: Boolean
            get() = false
            set(_) {}

        /** 上次完整同步时间戳（毫秒） */
        var favoriteIdsSyncedAt: Long
            get() = 0L
            set(_) {}
    }

    private val cookieJar = object : CookieJar {
        private val store = ConcurrentHashMap<String, MutableList<Cookie>>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val list = store.getOrPut(url.host) { mutableListOf() }
            cookies.forEach { c ->
                list.removeAll { it.name == c.name }
                list.add(c)
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            store[url.host]?.toList() ?: emptyList()

        /** 把某个 host 上拿到的 cookie 拼成请求头字符串 */
        fun dump(host: String): String =
            store[host]?.joinToString("; ") { "${it.name}=${it.value}" }.orEmpty()

        fun clearHost(host: String) {
            store.remove(host)
        }

        fun clear() = store.clear()
    }

    private val http: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .build()

    private val hostMutex = Mutex()
    private var currentHost: String? = null

    /** 当前生效的 API 线路 */
    fun activeHost(): String =
        currentHost ?: settings.apiHost()?.takeIf { it.isNotBlank() } ?: JmConstants.API_HOSTS.first()

    /**
     * 清掉「上次成功的线路」。
     *
     * [hostCandidates] 把 currentHost 排在最前面，所以用户在设置页手动选了新线路后，
     * 只要不清它，所有请求仍会先打旧线路 —— 看起来像设置没生效。
     */
    fun resetHost() {
        currentHost = null
    }

    private fun hostCandidates(): List<String> {
        val custom = settings.apiHost()?.takeIf { it.isNotBlank() }
        val list = mutableListOf<String>()
        currentHost?.let { list.add(it) }
        custom?.let { list.add(it) }
        list.addAll(JmConstants.API_HOSTS)
        return list.distinct()
    }

    private fun imageHost(): String =
        settings.imageHost()?.takeIf { it.isNotBlank() } ?: JmConstants.IMAGE_HOSTS.first()

    // ------------------------------------------------------------------ 请求

    private val authMutex = Mutex()

    /**
     * 用保存的用户名/密码静默重登，成功后把新 cookie 回写。
     *
     * 解决「必须手动重新登录，云端收藏才不报 401」：
     * 服务端下发的 cookie 有时效，进程重启后内存 cookieJar 也是空的，
     * 只靠一次登录落盘的那串 cookie 迟早过期，过期后所有需要登录态的接口都会 401。
     */
    suspend fun silentRelogin(): Boolean {
        val u = settings.username().trim()
        val p = settings.password()
        if (u.isBlank() || p.isBlank()) return false
        val result = authenticate(u, p, retries = 1)
        if (!result.ok) return false
        settings.onLoginCookie(result.cookie, u)
        return true
    }

    /**
     * GET 请求。遇到 401 且保存了账号密码时，自动重登一次再重放。
     *
     * @param requireNonEmpty 把「code=200 但 data 为空」也当成这条线路失败，
     *   继续换下一条线路。各线路的索引并不同步：同一个 aid 在 cdnhjk.net
     *   返回空数组、在 cdngwc.cc 却有完整数据（封面 CDN 走的是另一套，
     *   所以封面能开、详情报「不存在」）。只有详情类接口该打开它 ——
     *   搜索、列表这类接口的「空」是真的没有结果，不能当失败。
     */
    private suspend fun request(
        path: String,
        params: Map<String, String> = emptyMap(),
        secret: String = JmConstants.TOKEN_SECRET,
        rawText: Boolean = false,
        retries: Int = 2,
        requireNonEmpty: Boolean = false,
    ): String? {
        try {
            return requestInner(path, params, secret, rawText, retries, requireNonEmpty)
        } catch (e: JmApiException) {
            if (e.needLogin && silentRelogin()) {
                return requestInner(path, params, secret, rawText, retries, requireNonEmpty)
            }
            throw e
        }
    }

    private suspend fun requestInner(
        path: String,
        params: Map<String, String>,
        secret: String,
        rawText: Boolean,
        retries: Int,
        requireNonEmpty: Boolean,
    ): String? = withContext(Dispatchers.IO) {
        var lastError: Throwable? = null
        repeat(retries) { attempt ->
            for (host in hostCandidates()) {
                val ts = (System.currentTimeMillis() / 1000).toString()
                val token = JmCrypto.token(ts, secret)
                val url = buildString {
                    append("https://").append(host).append(path)
                    if (params.isNotEmpty()) {
                        append('?')
                        append(params.entries.joinToString("&") { (k, v) ->
                            "${enc(k)}=${enc(v)}"
                        })
                    }
                }
                val builder = Request.Builder()
                    .url(url)
                    .header("User-Agent", JmConstants.USER_AGENT)
                    .header("token", token)
                    .header("tokenparam", JmCrypto.tokenParam(ts, settings.appVersion()))
                    .header("Accept", "application/json, text/plain, */*")
                    .header("X-Requested-With", JmConstants.X_REQUESTED_WITH)
                    .header("Referer", "https://$host/")
                val cookie = settings.cookie()
                if (cookie.isNotBlank()) builder.header("Cookie", cookie)

                try {
                    http.newCall(builder.get().build()).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            // HTTP 401 也要当成登录态失效，而不是普通网络错误
                            lastError = JmApiException(
                                "HTTP ${resp.code} @ $host$path",
                                if (resp.code == 401) 401 else 0,
                            )
                            return@use
                        }
                        val body = resp.body?.string() ?: ""
                        if (rawText) {
                            hostMutex.withLock { currentHost = host }
                            return@withContext body
                        }
                        val root = JmParser.parseRoot(body)
                            ?: run {
                                lastError = JmApiException("响应不是 JSON: ${body.take(120)}")
                                return@use
                            }
                        // 用 content 取原值，避免 JSON 转义（如 \/）混进 base64
                        val code = (root["code"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
                        if (code != 200) {
                            val msg = (root["errorMsg"] as? JsonPrimitive)?.contentOrNull
                                ?: (root["msg"] as? JsonPrimitive)?.contentOrNull
                                ?: serverMessage(code)
                            // 401 是账号态问题，换线路没有意义，直接抛给上层触发重登
                            if (code == 401) throw JmApiException(msg, 401)
                            lastError = JmApiException(msg, code)
                            return@use
                        }
                        hostMutex.withLock { currentHost = host }
                        settings.onApiHostFallback(host)
                        val dataElement = root["data"]
                        val plain = when {
                            dataElement == null -> "{}"
                            dataElement is JsonPrimitive && dataElement.isString -> {
                                val b64 = dataElement.content
                                if (b64.isBlank()) "{}" else JmCrypto.decrypt(b64, ts)
                            }

                            else -> dataElement.toString()
                        }
                        // 详情类接口：data 是空数组 / 空对象说明这条线路没这本的索引，
                        // 不能当成「查到了但内容为空」，换下一条线路再试。
                        if (requireNonEmpty && isEmptyPayload(plain)) {
                            lastError = JmApiException("线路 $host 无此内容索引：$path")
                            return@use
                        }
                        return@withContext plain
                    }
                } catch (e: JmApiException) {
                    if (e.needLogin) throw e
                    lastError = e
                } catch (t: Throwable) {
                    lastError = t
                }
            }
        }
        throw lastError as? JmApiException
            ?: JmApiException(lastError?.message ?: "请求失败：$path")
    }

    /**
     * 响应体是否「空」：`{}` / `[]` / `{"data":[]}` 之类。
     * 只用于 [requireNonEmpty] 的详情类接口，列表接口不要拿它判失败。
     */
    private fun isEmptyPayload(plain: String): Boolean {
        val t = plain.trim()
        if (t.isEmpty()) return true
        if (t == "{}" || t == "[]" || t == "null") return true
        val root = JmParser.parseRoot(t) ?: return false
        val data = root["data"]
        if (data == null) return root.isEmpty()
        return when (data) {
            is JsonPrimitive -> !data.isString && data.content.isBlank()
            else -> data.toString().let { it == "[]" || it == "{}" }
        }
    }

    private fun serverMessage(code: Int): String = when (code) {
        401 -> "需要登录（Cookie 失效）"
        403 -> "IP 被限制，请更换线路"
        404 -> "内容不存在"
        500 -> "服务端异常"
        else -> "接口返回错误码 $code"
    }

    private fun enc(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private suspend fun requestObject(
        path: String,
        params: Map<String, String> = emptyMap(),
        requireNonEmpty: Boolean = false,
    ): JsonObject {
        val text = request(path, params, requireNonEmpty = requireNonEmpty) ?: "{}"
        return JmParser.parseRoot(text) ?: JsonObject(emptyMap())
    }

    private data class LoginHttpResult(
        val ok: Boolean,
        val cookie: String = "",
        val host: String = "",
        val message: String = "",
    )

    /**
     * 登录专用 POST。
     *
     * 不复用旧 Cookie 头、先清空内存 CookieJar，避免过期会话或上一个账号的
     * Cookie 干扰登录；只有服务端明确返回了新的 Set-Cookie 才算成功。
     */
    private suspend fun authenticate(
        username: String,
        password: String,
        retries: Int = 2,
    ): LoginHttpResult = authMutex.withLock {
        cookieJar.clear()
        val result = postForm(
            "/login",
            mapOf("username" to username, "password" to password),
            retries = retries,
        )
        if (!result.ok) {
            // 失败响应也会带匿名 Set-Cookie；清掉，避免覆盖 prefs 里仍可能有效的旧 Cookie。
            cookieJar.clear()
            return@withLock result
        }
        result
    }

    /**
     * POST 表单请求。登录接口只接受 POST，且失败时返回 HTTP 401 + errorMsg。
     * 成功后把 Set-Cookie 收进 cookieJar，并把整串 cookie 回传给调用方持久化。
     */
    private suspend fun postForm(
        path: String,
        form: Map<String, String>,
        secret: String = JmConstants.TOKEN_SECRET,
        retries: Int = 2,
    ): LoginHttpResult = withContext(Dispatchers.IO) {
        var lastError: Throwable? = null
        var lastMessage = ""
        repeat(retries) {
            for (host in hostCandidates()) {
                cookieJar.clearHost(host)
                val ts = (System.currentTimeMillis() / 1000).toString()
                val token = JmCrypto.token(ts, secret)
                val body = form.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
                val builder = Request.Builder()
                    .url("https://$host$path")
                    .header("User-Agent", JmConstants.USER_AGENT)
                    .header("token", token)
                    .header("tokenparam", JmCrypto.tokenParam(ts, settings.appVersion()))
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("X-Requested-With", JmConstants.X_REQUESTED_WITH)
                    .header("Referer", "https://$host/")
                    .post(body.toRequestBody("application/x-www-form-urlencoded".toMediaType()))

                try {
                    http.newCall(builder.build()).execute().use { resp ->
                        val text = resp.body?.string().orEmpty()
                        val root = JmParser.parseRoot(text)
                        val code = (root?.get("code") as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                            ?: resp.code
                        val msg = (root?.get("errorMsg") as? JsonPrimitive)?.contentOrNull
                            ?: (root?.get("msg") as? JsonPrimitive)?.contentOrNull
                            ?: ""
                        if (code == 200) {
                            val freshCookie = cookieJar.dump(host)
                            if (freshCookie.isBlank()) {
                                lastMessage = "服务端未返回登录 Cookie"
                                lastError = JmApiException(lastMessage)
                                return@use
                            }
                            if (!verifyFreshSession(host, freshCookie)) {
                                lastMessage = "登录响应已返回，但会话校验失败，请切换线路后重试"
                                lastError = JmApiException(lastMessage)
                                return@use
                            }
                            hostMutex.withLock { currentHost = host }
                            settings.onApiHostFallback(host)
                            return@withContext LoginHttpResult(
                                ok = true,
                                cookie = freshCookie,
                                host = host,
                            )
                        }
                        lastMessage = msg.ifBlank { serverMessage(code) }
                        lastError = JmApiException(lastMessage, code)
                        // 401 且带明确错误信息说明是账号密码问题，不必换线路重试
                        if (code == 401 && msg.isNotBlank()) {
                            return@withContext LoginHttpResult(ok = false, message = msg)
                        }
                    }
                } catch (t: Throwable) {
                    lastError = t
                }
            }
        }
        LoginHttpResult(
            ok = false,
            message = lastMessage.ifBlank { lastError?.message ?: "登录失败" },
        )
    }

    /**
     * 用登录刚收到的 Cookie 探测一次需要登录态的收藏接口。
     * 防止服务端返回 200 但实际未建立会话，导致界面显示“登录成功”而收藏仍失败。
     */
    private suspend fun verifyFreshSession(host: String, cookie: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val ts = (System.currentTimeMillis() / 1000).toString()
            val builder = Request.Builder()
                .url("https://$host/favorite?page=1&folder_id=0")
                .header("User-Agent", JmConstants.USER_AGENT)
                .header("token", JmCrypto.token(ts, JmConstants.TOKEN_SECRET))
                .header("tokenparam", JmCrypto.tokenParam(ts, settings.appVersion()))
                .header("Accept", "application/json, text/plain, */*")
                .header("X-Requested-With", JmConstants.X_REQUESTED_WITH)
                .header("Referer", "https://$host/")
                .header("Cookie", cookie)
                .get()
            http.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                val root = JmParser.parseRoot(resp.body?.string().orEmpty()) ?: return@use false
                val code = (root["code"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                code == 200
            }
        } catch (_: Throwable) {
            false
        }
    }

    // ------------------------------------------------------------------ 账号

    /** 账号密码登录，成功返回 cookie 串 */
    suspend fun login(username: String, password: String): LoginOutcome {
        val trimmed = username.trim()
        val result = authenticate(trimmed, password, retries = 2)
        return if (result.ok) {
            LoginOutcome.Success(result.cookie, trimmed)
        } else {
            LoginOutcome.Failure(result.message)
        }
    }

    /** 校验当前 cookie 是否还有效（拿 /favorite 列表试探） */
    suspend fun checkLogin(): Boolean = try {
        requestObject("/favorite", mapOf("page" to "1", "folder_id" to "0"))
        true
    } catch (t: Throwable) {
        false
    }

    /**
     * 保证当前处于有效登录态。
     *
     * 「必须手动重新登录一次，云端收藏才不报 401」的根因是：cookie 落盘后迟早过期，
     * 而旧的实现只在收到 401 之后才尝试静默重登，第一次请求必定先失败一次。
     * 这里在拉云端数据之前先主动探一次，探不通就直接用保存的账号密码续期。
     */
    suspend fun ensureLogin(): Boolean {
        if (settings.cookie().isNotBlank() && checkLogin()) return true
        return silentRelogin()
    }

    /** 清掉内存里的 cookie */
    fun clearCookies() = cookieJar.clear()

    sealed interface LoginOutcome {
        data class Success(val cookie: String, val username: String) : LoginOutcome
        data class Failure(val message: String) : LoginOutcome
    }

    /**
     * POST 表单并解析 data。与 [postForm] 的区别：这里只关心业务结果对象，
     * 401 之类的错误统一抛 [JmApiException]，带上服务端 errorMsg。
     *
     * 401 且存了账号密码时先静默重登再重放一次，避免用户手动重新登录。
     */
    private suspend fun postObject(
        path: String,
        form: Map<String, String>,
        retries: Int = 2,
    ): JsonObject {
        try {
            return postObjectInner(path, form, retries)
        } catch (e: JmApiException) {
            if (e.needLogin && silentRelogin()) {
                return postObjectInner(path, form, retries)
            }
            throw e
        }
    }

    private suspend fun postObjectInner(
        path: String,
        form: Map<String, String>,
        retries: Int,
    ): JsonObject = withContext(Dispatchers.IO) {
        var lastError: Throwable? = null
        var lastMessage = ""
        repeat(retries) {
            for (host in hostCandidates()) {
                val ts = (System.currentTimeMillis() / 1000).toString()
                val token = JmCrypto.token(ts, JmConstants.TOKEN_SECRET)
                val body = form.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
                val builder = Request.Builder()
                    .url("https://$host$path")
                    .header("User-Agent", JmConstants.USER_AGENT)
                    .header("token", token)
                    .header("tokenparam", JmCrypto.tokenParam(ts, settings.appVersion()))
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("X-Requested-With", JmConstants.X_REQUESTED_WITH)
                    .header("Referer", "https://$host/")
                    .post(body.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                val cookie = settings.cookie()
                if (cookie.isNotBlank()) builder.header("Cookie", cookie)

                try {
                    http.newCall(builder.build()).execute().use { resp ->
                        val text = resp.body?.string().orEmpty()
                        val root = JmParser.parseRoot(text)
                        val code = (root?.get("code") as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                            ?: resp.code
                        val msg = (root?.get("errorMsg") as? JsonPrimitive)?.contentOrNull
                            ?: (root?.get("msg") as? JsonPrimitive)?.contentOrNull
                            ?: ""
                        if (code == 200) {
                            hostMutex.withLock { currentHost = host }
                            settings.onApiHostFallback(host)
                            val dataElement = root?.get("data")
                            val plain = when {
                                dataElement == null -> "{}"
                                dataElement is JsonPrimitive && dataElement.isString -> {
                                    val b64 = dataElement.content
                                    if (b64.isBlank()) "{}" else JmCrypto.decrypt(b64, ts)
                                }

                                else -> dataElement.toString()
                            }
                            return@withContext JmParser.parseRoot(plain) ?: JsonObject(emptyMap())
                        }
                        lastMessage = msg.ifBlank { serverMessage(code) }
                        lastError = JmApiException(lastMessage, code)
                        if (code == 401) throw JmApiException(lastMessage, 401)
                    }
                } catch (e: JmApiException) {
                    if (e.needLogin) throw e
                    lastError = e
                } catch (t: Throwable) {
                    lastError = t
                }
            }
        }
        throw lastError as? JmApiException
            ?: JmApiException(lastMessage.ifBlank { lastError?.message ?: "操作失败：$path" })
    }

    // ------------------------------------------------------------------ 云端收藏

    /**
     * 云端收藏列表。
     *
     * `GET /favorite?page=N&folder_id=F&o=ORDER`，服务端每页 20 条；返回体里的
     * `folder_list` 是当前账号的全部收藏夹（**不含** id=0 的「全部」，客户端自己补）。
     *
     * `folder_id` 必须一直带上（「全部」就是 `0`）：不带这个参数时部分线路会
     * 按「未选择收藏夹」处理，直接返回空列表。
     */
    suspend fun favorites(
        folderId: String = "0",
        page: Int = 1,
        order: String = JmConstants.ORDER_LATEST,
    ): FavoritePage {
        val params = linkedMapOf(
            "page" to page.toString(),
            "folder_id" to folderId.ifBlank { "0" },
            "o" to order,
        )
        val data = requestObject("/favorite", params)
        return JmParser.parseFavoritePage(data, page)
    }

    /** 只取收藏夹分组列表（顺带能判断登录态是否有效） */
    suspend fun favoriteFolders(): List<FavoriteFolder> =
        JmParser.parseFavoriteFolders(
            requestObject("/favorite", mapOf("page" to "1", "folder_id" to "0")),
        )

    /**
     * 加/取消收藏。
     *
     * 服务端把收藏做成同一个端点的**纯切换**：`POST /favorite` 带 `aid` 就翻转状态，
     * 没有「设为 true / 设为 false」的写法，也没有幂等语义。
     *
     * 因此这里只做一件事：**按调用方给的当前状态决定要不要翻，翻了就认账**。
     * 绝不「先读云端 → 翻 → 再读云端 → 不一致就补翻一次」：
     *
     * - 收藏列表有缓存、且五条线路索引不同步（同一个 aid 在 cdngwc 系能查到、
     *   cdnhjk 系查不到），翻完之后立刻回读经常读到**翻转前**的旧值；
     * - 于是补翻把刚加上的又取消掉，界面还显示「已加入云端收藏」。
     *   这就是「点红心收藏不成功」的直接原因。
     *
     * 云端列表只用来**点亮**（[refreshFavorite]），不用来做写路径上的判否依据。
     *
     * @param believed 界面上当前认为的状态。写路径完全依赖它，传错就会点反。
     * @return 操作之后的状态（与 [favorite] 一致）
     */
    suspend fun setFavorite(
        albumId: String,
        favorite: Boolean,
        folderId: String? = null,
        believed: Boolean? = null,
    ): Boolean {
        // 写路径的「当前状态」优先级：本次会话里刚确认过的 > 调用方界面状态 > 落盘缓存。
        // 不用云端列表：它滞后且跨线路不一致，拿它当 toggle 前置判定会把方向点反。
        val current = localFavoriteState(albumId) ?: believed ?: isFavoriteCached(albumId)

        if (current == favorite) {
            // 状态已经对了，不重复发 toggle（发了就变成反向操作）
            syncFavoriteCache(albumId, favorite)
            rememberLocalFavorite(albumId, favorite)
            if (favorite && !folderId.isNullOrBlank() && folderId != "0") {
                runCatching { moveFavorite(albumId, folderId) }
            }
            return favorite
        }

        // /favorite 是纯 toggle：发一次翻转一次，没有幂等写法
        postObject("/favorite", mapOf("aid" to albumId))
        if (favorite && !folderId.isNullOrBlank() && folderId != "0") {
            runCatching { moveFavorite(albumId, folderId) }
        }
        // 作废内存集合，但**不回读**：回读只会读到滞后值再引发二次 toggle
        invalidateFavoriteIds()
        syncFavoriteCache(albumId, favorite)
        rememberLocalFavorite(albumId, favorite)
        return favorite
    }

    /**
     * 本会话内确认过的收藏状态（albumId → 状态 + 时间戳）。
     *
     * toggle 型接口必须靠它兜底：翻完立刻回读会读到滞后值，
     * 需要一个短时权威记录压住云端列表的旧数据。
     */
    private val localFav = ConcurrentHashMap<String, Pair<Boolean, Long>>()

    private fun rememberLocalFavorite(albumId: String, favorite: Boolean) {
        localFav[albumId] = favorite to System.currentTimeMillis()
    }

    /** 宽限期内以本机记录为准，过期后交给云端列表 */
    private fun localFavoriteState(albumId: String): Boolean? {
        val e = localFav[albumId] ?: return null
        if (System.currentTimeMillis() - e.second > FAV_LOCAL_GRACE_MS) {
            localFav.remove(albumId)
            return null
        }
        return e.first
    }

    /** 落盘缓存同步翻转，下次进页面即使网络没拉通红心也是对的 */
    private fun syncFavoriteCache(albumId: String, favorite: Boolean) {
        val cached = settings.cachedFavoriteIds().toMutableSet()
        if (favorite) cached.add(albumId) else cached.remove(albumId)
        settings.onFavoriteIds(cached)
    }

    // ------------------------------------------------------- 收藏 ID 集合

    private val favMutex = Mutex()
    private var favIds: Set<String>? = null
    private var favIdsAt = 0L

    /** 上次尝试拉取收藏集合的时间（成败都记），用于失败后不立刻重试 */
    private var favAttemptAt = 0L

    /** 收藏集合作废，下次重新全量拉一遍 */
    suspend fun invalidateFavoriteIds() = favMutex.withLock {
        favIds = null
        favIdsAt = 0L
    }

    /**
     * 云端收藏的**全部** aid 集合，红心的唯一权威来源。
     *
     * 为什么不能信 `/album` 的 `is_favorite`：实测（未登录与已登录都试过）
     * 这个字段恒为 `false`，服务端并没有按当前账号回填。以前红心不亮、
     * 点收藏点反，根子都在这里。
     *
     * 为什么不能只翻 `folder_id=0`：`0` 只是「全部」这个虚拟夹，部分线路
     * 只回未分类的作品；用户把本子收进自建收藏夹后，只翻 `0` 会漏掉，
     * 表现就是「明明收藏了，红心却不亮」。这里先取夹列表，再逐个夹翻页，
     * 最后并入 `0` 的结果取并集。
     *
     * 拉取失败时退回落盘缓存，避免网络抖动把红心闪灭。
     * 结果缓存 [FAVORITE_IDS_TTL_MS]，任何收藏改动都会主动作废。
     */
    suspend fun favoriteIds(force: Boolean = false): Set<String> =
        favoriteIdsOrNull(force) ?: settings.cachedFavoriteIds()

    /**
     * 同 [favoriteIds]，但**区分「确实没收藏」和「没拉到」**：
     * 所有夹都拉不通时返回 null，让调用方保留原有判定，而不是被空集合误判成未收藏。
     */
    suspend fun favoriteIdsOrNull(force: Boolean = false): Set<String>? = favMutex.withLock {
        val now = System.currentTimeMillis()
        favIds?.let { if (!force && now - favIdsAt < FAVORITE_IDS_TTL_MS) return@withLock it }
        // 刚试过还没超过 TTL 就不要再打网络：拉失败后连着进几个详情页会把
        // 收藏夹反复翻几十遍，页面全卡在等这个结果上。
        if (!force && favIds == null && now - favAttemptAt < FAVORITE_IDS_TTL_MS) {
            return@withLock null
        }
        favAttemptAt = now

        val sync = fetchFavoriteIds() ?: return@withLock null
        favIds = sync.ids
        favIdsAt = now
        // 只拿到部分夹时**并集**写入，不能整体替换：替换会把上次同步成功、
        // 这次没拉到的收藏从缓存里抹掉，表现就是「已收藏的本子红心突然不亮」。
        val merged = if (sync.complete) {
            sync.ids
        } else {
            settings.cachedFavoriteIds() + sync.ids
        }
        if (merged.isNotEmpty() || sync.complete) {
            settings.onFavoriteIds(merged)
            settings.favoriteIdsSyncedAt = now
            if (sync.complete) settings.favoriteIdsSynced = true
        }
        if (sync.complete) merged else sync.ids
    }

    /**
     * 冷启动 / 登录后预热收藏集合。
     *
     * 详情页的红心初值只读缓存（不能为它翻几十页），缓存空就意味着全灭。
     * 所以在后台先同步一次，用户点进详情页时集合已经热了。
     */
    fun prewarmFavorites(scope: kotlinx.coroutines.CoroutineScope) {
        scope.launch {
            runCatching { ensureLogin() }
            runCatching { favoriteIdsOrNull(force = true) }
        }
    }

    /** 退出登录 / 切换账号时清空收藏集合缓存，避免把上一个账号的收藏点亮 */
    fun clearFavoriteCache() {
        favIds = null
        favIdsAt = 0L
        favAttemptAt = 0L
        localFav.clear()
        settings.onFavoriteIds(emptySet())
        settings.favoriteIdsSynced = false
        settings.favoriteIdsSyncedAt = 0L
    }

    /**
     * 真正去网络拉一遍收藏 aid 并集。
     *
     * 返回 `complete = true` 表示**所有夹都翻到底了**，此时集合可当作权威判否依据；
     * `complete = false` 表示只拉到一部分（某个夹超时 / 中途失败），
     * 这时集合只能用来「点亮」，不能用来判否。全部失败返回 null。
     */
    private suspend fun fetchFavoriteIds(): FavIdSync? {
        val all = LinkedHashSet<String>()
        var anyPageOk = false
        var allPagesOk = true

        // 夹列表：0（全部/未分类）+ 所有自建夹
        val folders = LinkedHashSet<String>()
        folders.add("0")
        val folderList = runCatching { favoriteFolders() }.getOrNull()
        if (folderList == null) allPagesOk = false
        folderList?.forEach { folders.add(it.id) }

        for (fid in folders) {
            var page = 1
            var folderOk = false
            while (page <= FAVORITE_IDS_MAX_PAGE) {
                val p = runCatching { favorites(folderId = fid, page = page) }.getOrNull()
                if (p == null) {
                    allPagesOk = false
                    break
                }
                anyPageOk = true
                folderOk = true
                p.items.forEach { all.add(it.id) }
                // 空页 / 不足一页 / 已经翻到 total 都是终点
                if (p.items.isEmpty() || p.items.size < p.pageSize) break
                if (p.total > 0 && page * p.pageSize >= p.total) break
                page++
                // 保险丝：翻到上限还没到底，说明这夹没拉全
                if (page > FAVORITE_IDS_MAX_PAGE) allPagesOk = false
            }
            if (!folderOk) allPagesOk = false
        }
        return if (anyPageOk) FavIdSync(all, allPagesOk) else null
    }

    /** 收藏集合同步结果：ids 是并集，complete 表示是否翻完了所有夹 */
    private data class FavIdSync(val ids: Set<String>, val complete: Boolean)

    /**
     * 不联网的快速判定，用于详情页首帧。
     *
     * 顺序：本会话确认记录 → 内存集合（未过期）→ 落盘缓存 → `/album` 字段。
     * 详情页必须先出内容再校正红心，不能为了翻全部收藏夹把正文卡住 ——
     * 收藏多的账号那是几十个请求。真正校正交给 [refreshFavorite] 异步做。
     */
    fun isFavoriteCached(albumId: String, albumFlag: Boolean = false): Boolean {
        // 刚在别的页面 toggle 过的，本机记录最新：不加这一条，
        // 书库里取消收藏后立刻进详情页，红心还会因为落盘缓存亮着
        localFavoriteState(albumId)?.let { return it }
        val mem = favIds
        if (mem != null && System.currentTimeMillis() - favIdsAt < FAVORITE_IDS_TTL_MS) {
            if (mem.contains(albumId)) return true
        }
        if (settings.cachedFavoriteIds().contains(albumId)) return true
        return albumFlag
    }

    /**
     * 是否已收藏。
     *
     * 三路取或，任何一路说「收藏了」就点亮：
     * 1. 云端收藏集合（多夹并集，权威）
     * 2. 落盘缓存（上次成功拉到的结果，抗网络抖动）
     * 3. `/album` 的 `is_favorite`（实测恒 false，只在前两路都拿不到时兜底）
     *
     * 只有**完整同步过**的集合才允许用来判否：否则空集合会把所有已收藏的
     * 本子显示成没收藏。
     */
    suspend fun isFavorite(albumId: String): Boolean {
        val ids = favoriteIdsOrNull()
        if (ids != null) {
            if (ids.contains(albumId)) return true
            if (settings.cachedFavoriteIds().contains(albumId)) return true
            if (settings.favoriteIdsSynced) return false
        } else if (settings.cachedFavoriteIds().contains(albumId)) {
            return true
        }
        return runCatching {
            JmParser.parseAlbum(requestObject("/album", mapOf("id" to albumId))).isFavorite
        }.getOrDefault(false)
    }

    /**
     * 详情页的红心校正。
     *
     * 与 [isFavorite] 的区别：这里会主动核对云端集合，但**不会**每次都全量翻一遍
     * 收藏夹 —— 收藏多的账号那是几十个请求，进一次详情页就卡一次。
     * 只在「从没完整同步过」或 [force] 时才强制拉，其余走 [FAVORITE_IDS_TTL_MS] 内的内存集合。
     *
     * 拉取失败 / 只拉到一部分时保留原有判定，绝不把红心熄掉。
     * 返回 null 表示「这次没拿到可信结论」，调用方应保持当前界面状态。
     *
     * @param trustCache 是否允许落盘缓存直接把结果短路成「已收藏」。
     *   详情页首帧要它（不能为红心等几十页网络）。
     */
    suspend fun refreshFavorite(
        albumId: String,
        current: Boolean,
        force: Boolean = false,
        trustCache: Boolean = true,
    ): Boolean? {
        // 本会话刚 toggle 过的，以本机记录为准，别让滞后的云端列表把红心改回去
        localFavoriteState(albumId)?.let { return it }

        // 落盘缓存命中直接点亮，不用等网络
        if (trustCache && settings.cachedFavoriteIds().contains(albumId)) return true

        // 没完整同步过就强制拉一次，但别每次进详情页都重拉一遍：
        // 上一次尝试（无论成败）在 60 秒内就沿用内存集合 / TTL，避免连续翻页
        // 时把收藏夹反复翻几十遍。
        val sinceLast = System.currentTimeMillis() - settings.favoriteIdsSyncedAt
        val needForce = force || (!settings.favoriteIdsSynced && sinceLast > 60_000L)
        val ids = favoriteIdsOrNull(force = needForce)
        if (ids == null) return if (current) true else null
        if (ids.contains(albumId)) return true
        // 只有完整同步过才敢说「没收藏」；否则保持现状
        return if (settings.favoriteIdsSynced) false else current
    }

    /** 把某个本子移动到指定收藏夹 */
    suspend fun moveFavorite(albumId: String, folderId: String) {
        postObject(
            "/favorite_folder",
            mapOf("type" to "move", "folder_id" to folderId, "aid" to albumId),
        )
    }

    /** 新建收藏夹，返回服务端给的错误信息（成功为空串） */
    suspend fun createFavoriteFolder(name: String): String {
        val data = postObject("/favorite_folder", mapOf("type" to "add", "folder_name" to name))
        return JmParser.parseActionResult(data).orEmpty()
    }

    /** 删除收藏夹 */
    suspend fun deleteFavoriteFolder(folderId: String): String {
        val data = postObject("/favorite_folder", mapOf("type" to "del", "folder_id" to folderId))
        return JmParser.parseActionResult(data).orEmpty()
    }

    // ------------------------------------------------------------------ 评论

    /**
     * 评论列表。
     *
     * `GET /comments?aid=&page=` —— 注意是复数 `/comments`，
     * 单数 `/comment` 是发评论用的。这个区别踩过一次。
     */
    suspend fun comments(albumId: String, page: Int = 1): CommentPage {
        val data = requestObject(
            "/comments",
            mapOf("aid" to albumId, "page" to page.toString()),
        )
        return JmParser.parseComments(data, page)
    }

    /**
     * 发评论。服务端要求登录，未登录会返回 401 + errorMsg（这里抛 [JmApiException]）。
     *
     * `comment_id` 非空时是回复某条评论。
     */
    suspend fun postComment(albumId: String, text: String, replyToId: String? = null) {
        val form = linkedMapOf(
            "aid" to albumId,
            "comment" to text.trim(),
            "originator" to "",
        )
        if (!replyToId.isNullOrBlank()) {
            form["comment_id"] = replyToId
            form["originator"] = replyToId
        }
        postObject("/comment", form)
    }

    // ------------------------------------------------------------------ 接口

    /** 首页 / 分类列表 */
    suspend fun filter(
        page: Int,
        category: String = "all",
        order: String = JmConstants.ORDER_LATEST,
        time: String = JmConstants.TIME_ALL,
    ): SearchResult {
        // 时间维度是拼在排序参数后面的：mv + t -> mv_t（今日榜）。
        // 对不支持的排序（mr/mp/tf/tr/md）服务端会忽略后缀，实测无副作用。
        val o = if (time == JmConstants.TIME_ALL) order else "${order}_$time"
        val data = requestObject(
            "/categories/filter",
            mapOf("page" to page.toString(), "order" to "", "c" to category, "o" to o),
        )
        return JmParser.parseSearch(data, page)
    }

    /** 搜索 */
    suspend fun search(
        query: String,
        page: Int,
        order: String = JmConstants.ORDER_LATEST,
        time: String = JmConstants.TIME_ALL,
        mainTag: Int = 0,
    ): SearchResult {
        val data = requestObject(
            "/search",
            mapOf(
                "search_query" to query,
                "page" to page.toString(),
                "o" to order,
                "t" to time,
                "main_tag" to mainTag.toString(),
            ),
        )
        return JmParser.parseSearch(data, page)
    }

    /** 本子详情 */
    suspend fun album(id: String): AlbumDetail = album(id, depth = 0)

    private suspend fun album(id: String, depth: Int): AlbumDetail {
        val data = requestObject("/album", mapOf("id" to id), requireNonEmpty = true)
        val album = JmParser.parseAlbum(data)
        if (album.id.isBlank()) throw JmApiException("本子不存在：$id")
        // 传入的可能是章节 id，服务端会给出所属合集 id；最多跟随一层
        val parent = album.seriesId
        if (depth == 0 && parent != "0" && parent != album.id && parent != id) {
            return album(parent, depth = 1)
        }
        return album
    }

    /** 章节（图片列表） */
    suspend fun chapter(id: String): ChapterDetail {
        val data = requestObject("/chapter", mapOf("id" to id), requireNonEmpty = true)
        val chapter = JmParser.parseChapter(data)
        if (chapter.id.isBlank()) throw JmApiException("章节不存在：$id")
        return chapter
    }

    /** 图片切片参数（scramble_id），失败时回退到 220980 */
    suspend fun scrambleId(chapterId: String): Long {
        val text = try {
            request(
                path = "/chapter_view_template",
                params = mapOf(
                    "id" to chapterId,
                    "mode" to "vertical",
                    "page" to "0",
                    "app_img_shunt" to "1",
                    "express" to "off",
                    "v" to (System.currentTimeMillis() / 1000).toString(),
                ),
                secret = JmConstants.TOKEN_SECRET_TEMPLATE,
                rawText = true,
                retries = 1,
            )
        } catch (t: Throwable) {
            null
        }
        val m = SCRAMBLE_PATTERN.find(text ?: "") ?: return JmConstants.SCRAMBLE_220980
        return m.groupValues[1].toLongOrNull() ?: JmConstants.SCRAMBLE_220980
    }

    /** /setting：服务端若有更高版本号则跟随 */
    suspend fun refreshAppVersion() {
        try {
            val data = requestObject("/setting")
            val v = JmParser.parseSettingAppVersion(data)
            if (v.isNotBlank() && v != settings.appVersion()) settings.onAppVersionFromServer(v)
        } catch (_: Throwable) {
        }
    }

    // ------------------------------------------------------------- 线路自检

    /** 单条线路的自检结果 */
    data class HostProbe(
        val host: String,
        val ok: Boolean,
        val latencyMs: Long,
        val detail: String,
    )

    /**
     * 逐条探测 API 线路：用 /setting 量延迟，再核对一次详情索引。
     *
     * 索引核对用 [indexProbeAlbumId]（调用方传一个已知在本机可开的 aid）；
     * 该 aid 在某条线路上返回空，说明这条线路缺索引，会让「明明有这本却报不存在」。
     */
    suspend fun probeApiHosts(indexProbeAlbumId: String? = null): List<HostProbe> =
        withContext(Dispatchers.IO) {
            val hosts = (listOfNotNull(settings.apiHost()?.takeIf { it.isNotBlank() }) +
                JmConstants.API_HOSTS).distinct()
            hosts.map { host ->
                val started = System.currentTimeMillis()
                val ts = (started / 1000).toString()
                val builder = Request.Builder()
                    .url("https://$host/setting")
                    .header("User-Agent", JmConstants.USER_AGENT)
                    .header("token", JmCrypto.token(ts, JmConstants.TOKEN_SECRET))
                    .header("tokenparam", JmCrypto.tokenParam(ts, settings.appVersion()))
                    .header("Accept", "application/json, text/plain, */*")
                    .header("X-Requested-With", JmConstants.X_REQUESTED_WITH)
                    .header("Referer", "https://$host/")
                val base = try {
                    http.newCall(builder.get().build()).execute().use { resp ->
                        val text = resp.body?.string().orEmpty()
                        val code = JmParser.parseRoot(text)
                            ?.let { (it["code"] as? JsonPrimitive)?.contentOrNull }
                            ?.toIntOrNull()
                        if (!resp.isSuccessful || code != 200) {
                            return@map HostProbe(
                                host, false, System.currentTimeMillis() - started,
                                "HTTP ${resp.code} / code=$code",
                            )
                        }
                        System.currentTimeMillis() - started
                    }
                } catch (t: Throwable) {
                    return@map HostProbe(
                        host, false, System.currentTimeMillis() - started,
                        t.message?.take(60) ?: "连接失败",
                    )
                }
                if (indexProbeAlbumId.isNullOrBlank()) {
                    return@map HostProbe(host, true, base, "连通正常")
                }
                val index = try {
                    val raw = requestOn(host, "/album", mapOf("id" to indexProbeAlbumId))
                    if (isEmptyPayload(raw ?: "{}")) "缺索引（本机打不开该本）" else "索引正常"
                } catch (t: Throwable) {
                    "索引探测失败：${t.message?.take(40)}"
                }
                HostProbe(host, true, base, index)
            }
        }

    /**
     * 探测图片 CDN：拉一张已知封面，按「首字节耗时」排序。
     *
     * 封面比内页小得多，只用来判断域名活不活、快不快；真正决定阅读体验的
     * 内页图带宽会在此基础上浮动。
     */
    suspend fun probeImageHosts(albumId: String): List<HostProbe> = withContext(Dispatchers.IO) {
        val hosts = (listOfNotNull(settings.imageHost()?.takeIf { it.isNotBlank() }) +
            JmConstants.IMAGE_HOSTS).distinct()
        hosts.map { host ->
            val started = System.currentTimeMillis()
            val url = "https://$host/media/albums/${albumId}_3x4.jpg"
            try {
                val req = Request.Builder().url(url)
                    .header("User-Agent", JmConstants.IMAGE_USER_AGENT)
                    .build()
                http.newCall(req).execute().use { resp ->
                    val bytes = resp.body?.bytes()?.size ?: 0
                    val ms = System.currentTimeMillis() - started
                    HostProbe(
                        host,
                        resp.isSuccessful && bytes > 1024,
                        ms,
                        if (bytes > 1024) "${bytes / 1024} KB" else "空响应 ${resp.code}",
                    )
                }
            } catch (t: Throwable) {
                HostProbe(
                    host, false, System.currentTimeMillis() - started,
                    t.message?.take(50) ?: "连接失败",
                )
            }
        }
    }

    /**
     * 用**指定线路**发一次 GET，不受 [currentHost] / 设置里的线路影响。
     * 只给线路自检用，正常业务走 [request]。
     */
    private suspend fun requestOn(host: String, path: String, params: Map<String, String>): String? =
        withContext(Dispatchers.IO) {
            val ts = (System.currentTimeMillis() / 1000).toString()
            val url = buildString {
                append("https://").append(host).append(path)
                if (params.isNotEmpty()) {
                    append('?')
                    append(params.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" })
                }
            }
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", JmConstants.USER_AGENT)
                .header("token", JmCrypto.token(ts, JmConstants.TOKEN_SECRET))
                .header("tokenparam", JmCrypto.tokenParam(ts, settings.appVersion()))
                .header("Accept", "application/json, text/plain, */*")
                .header("X-Requested-With", JmConstants.X_REQUESTED_WITH)
                .header("Referer", "https://$host/")
            http.newCall(builder.get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string().orEmpty()
                val root = JmParser.parseRoot(body) ?: return@withContext null
                val code = (root["code"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
                if (code != 200) return@withContext null
                val dataElement = root["data"] ?: return@withContext "{}"
                when {
                    dataElement is JsonPrimitive && dataElement.isString -> {
                        val b64 = dataElement.content
                        if (b64.isBlank()) "{}" else JmCrypto.decrypt(b64, ts)
                    }

                    else -> dataElement.toString()
                }
            }
        }

    // ------------------------------------------------------------------ 图片

    fun coverUrl(albumId: String, big: Boolean = false): String {
        val suffix = if (big) "" else "_3x4"
        return "https://${imageHost()}/media/albums/$albumId$suffix.jpg"
    }

    fun photoUrl(chapterId: String, fileName: String): String =
        "https://${imageHost()}/media/photos/$chapterId/$fileName"

    /**
     * 图片切片数量。aid 小于等于阈值时是整张图。
     *
     * 注意：参与散列的文件名**不带扩展名**（服务端用的是 00001 而不是 00001.webp），
     * 这一点用真实图片做过验证，带扩展名会算错。
     */
    fun scrambleNum(chapterId: String, scrambleId: Long, fileName: String): Int {
        val aid = chapterId.toLongOrNull() ?: return 0
        if (aid <= scrambleId) return 0
        if (aid < JmConstants.SCRAMBLE_268850) return 10
        val x = if (aid < JmConstants.SCRAMBLE_421926) 10 else 8
        val base = fileName.substringBeforeLast('.', fileName)
        val md5 = JmCrypto.md5Hex("$aid$base")
        var num = md5.last().code % x
        num = num * 2 + 2
        return num
    }

    fun imageHeaders(): Map<String, String> = mapOf(
        "User-Agent" to JmConstants.IMAGE_USER_AGENT,
        "Accept" to "image/avif,image/webp,image/apng,image/*,*/*;q=0.8",
        "X-Requested-With" to JmConstants.X_REQUESTED_WITH,
        "Referer" to "https://${activeHost()}/",
        "Accept-Language" to "zh-CN,zh;q=0.9,en-US;q=0.8",
    )

    /** 图片直链下载（带客户端头） */
    suspend fun downloadBytes(url: String): ByteArray = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url)
        imageHeaders().forEach { (k, v) -> builder.header(k, v) }
        http.newCall(builder.get().build()).execute().use { resp ->
            if (!resp.isSuccessful) throw JmApiException("图片下载失败 HTTP ${resp.code}")
            resp.body?.bytes() ?: throw JmApiException("图片为空")
        }
    }

    companion object {
        private val SCRAMBLE_PATTERN = Regex("var scramble_id = (\\d+);")
        private val RANK_ORDERS = setOf(
            JmConstants.ORDER_DAY, JmConstants.ORDER_WEEK, JmConstants.ORDER_MONTH,
        )
        const val PAGE_SIZE = 80

        /** 收藏 aid 集合缓存时长：3 分钟内复用，避免每次进详情页都全量翻页 */
        private const val FAVORITE_IDS_TTL_MS = 3 * 60 * 1000L

        /** 全量翻页的保险丝，防止 total 异常时死循环 */
        private const val FAVORITE_IDS_MAX_PAGE = 100

        /**
         * 本机收藏记录的权威期。
         *
         * toggle 型接口翻完立刻回读会读到滞后值，这段时间内以本机记录为准，
         * 过期后才交给云端列表校正。取 5 分钟：足够覆盖「翻完 → 退出去 →
         * 再进来」的常规节奏，又不至于让别的设备上的改动长期不可见。
         */
        private const val FAV_LOCAL_GRACE_MS = 5 * 60 * 1000L
    }
}

/** 默认设置实现（由 App 层提供持久化） */
class HostSettings(
    private val api: String? = null,
    private val image: String? = null,
    private val version: String = JmConstants.DEFAULT_APP_VERSION,
    private val cookie: String = "",
) : JmClient.HostSettings {
    override fun apiHost(): String? = api
    override fun imageHost(): String? = image
    override fun appVersion(): String = version
    override fun cookie(): String = cookie
    override fun onAppVersionFromServer(version: String) {}
    override fun onApiHostFallback(host: String) {}
}
