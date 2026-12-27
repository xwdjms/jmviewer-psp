package com.jmviewer

import android.app.Application
import coil.Coil
import coil.ImageLoader
import com.jmviewer.data.LibraryStore
import com.jmviewer.data.Prefs
import com.jmviewer.net.JmClient
import com.jmviewer.net.JmConstants
import com.jmviewer.net.buildImageLoader
import com.yuha.picosharpqnn.qnn.QnnSharpPipeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import com.pico.spatial.ui.foundation.dsl.launch as spatialLaunch

/** 跨 Window / ViewModel 共享的登录态，避免设置页登录后书库仍读旧的 false。 */
data class AuthSnapshot(
    val hasCookie: Boolean = false,
    val username: String = "",
    val revision: Long = 0L,
)

class JMApp : Application() {

    lateinit var prefs: Prefs
        private set

    lateinit var library: LibraryStore
        private set

    lateinit var client: JmClient
        private set

    lateinit var imageLoader: ImageLoader
        private set

    private val _auth = MutableStateFlow(AuthSnapshot())
    val auth: StateFlow<AuthSnapshot> = _auth.asStateFlow()
    private var authRevision = 0L
    private var lastHasCookie = false
    private var lastUsername = ""

    /** 真·ML-Sharp (SHARP) QNN HTP 3DGS 推理管线；模型权重放在应用外部目录 qnn_bin/v81。 */
    val sharpPipeline: QnnSharpPipeline by lazy { QnnSharpPipeline(this) }

    /** 应用级作用域：不随任何页面销毁，用于预热 / 后台同步 */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        instance = this
        // ML-Sharp (SHARP) QNN HTP native pipeline. Only the arm64 package carries libsharp_qnn.so.
        if (android.os.Build.SUPPORTED_ABIS?.contains("arm64-v8a") == true) {
            try {
                System.loadLibrary("sharp_qnn")
            } catch (t: Throwable) {
                android.util.Log.e("JMApp", "sharp_qnn load failed", t)
            }
        }
        prefs = Prefs(this)
        syncAuthState()
        library = LibraryStore(this)
        client = JmClient(object : JmClient.HostSettings {
            override fun apiHost(): String? = prefs.apiHost
            override fun imageHost(): String? = prefs.imageHost
            override fun appVersion(): String =
                prefs.appVersion.ifBlank { JmConstants.DEFAULT_APP_VERSION }

            override fun cookie(): String = prefs.cookie
            override fun username(): String = prefs.username
            override fun password(): String = prefs.password
            override fun onLoginCookie(cookie: String, username: String) {
                prefs.cookie = cookie
                if (username.isNotBlank()) prefs.username = username
                this@JMApp.syncAuthState()
            }

            override fun cachedFavoriteIds(): Set<String> = prefs.favoriteIds

            override fun onFavoriteIds(ids: Set<String>) {
                prefs.favoriteIds = ids
            }

            override var favoriteIdsSynced: Boolean
                get() = prefs.favoriteIdsSynced
                set(v) {
                    prefs.favoriteIdsSynced = v
                }

            override var favoriteIdsSyncedAt: Long
                get() = prefs.favoriteIdsSyncedAt
                set(v) {
                    prefs.favoriteIdsSyncedAt = v
                }

            override fun onAppVersionFromServer(version: String) {
                prefs.appVersion = version
            }

            override fun onApiHostFallback(host: String) {
                if (prefs.apiHost.isNullOrBlank()) prefs.apiHost = host
            }
        })
        imageLoader = buildImageLoader(this)
        // 必须注册为单例，SubcomposeAsyncImage 才会用上自定义 Fetcher
        Coil.setImageLoader(imageLoader)

        // 冷启动预热收藏集合：详情页红心初值只读缓存，缓存空就等于全灭。
        // 但也不能每次启动都全量翻一遍收藏夹（收藏多的账号几十个请求），
        // 所以只在「从没同步过」或「上次同步超过 10 分钟」时才拉。
        val hasLogin = prefs.cookie.isNotBlank() || prefs.username.isNotBlank()
        val stale = System.currentTimeMillis() - prefs.favoriteIdsSyncedAt > 10 * 60 * 1000L
        if (hasLogin && (!prefs.favoriteIdsSynced || stale)) {
            appScope.launch {
                runCatching { client.ensureLogin() }
                runCatching { client.favoriteIdsOrNull(force = true) }
            }
        }
        // 启动 PICO Spatial 窗口容器（Home + Reader）
        spatialLaunch(::mainApp)
    }

    companion object {
        lateinit var instance: JMApp
            private set
    }

    /** 在 cookie / username 写入 Prefs 后调用，让所有页面立即看到最新登录态。 */
    fun syncAuthState(force: Boolean = false) {
        val hasCookie = prefs.cookie.isNotBlank()
        val username = prefs.username
        if (force || hasCookie != lastHasCookie || username != lastUsername) {
            authRevision++
            lastHasCookie = hasCookie
            lastUsername = username
            _auth.value = AuthSnapshot(hasCookie, username, authRevision)
        }
    }
}
