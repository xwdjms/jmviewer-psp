package com.jmviewer.net

import android.content.Context
import android.graphics.Bitmap
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.key.Keyer
import coil.request.Options
import com.jmviewer.JMApp
import com.jmviewer.image.ImageUnscrambler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Coil 用的图片请求描述 */
data class JmImageRequest(
    val url: String,
    val chapterId: String = "",
    val fileName: String = "",
    val scrambleId: Long = 0L,
)

object ImageRequests {
    fun cover(url: String) = JmImageRequest(url = url)
    fun photo(url: String, chapterId: String, fileName: String, scrambleId: Long) =
        JmImageRequest(url, chapterId, fileName, scrambleId)
}

/**
 * 统一走 OkHttp 拉图：带上移动客户端头、透明解 gzip，
 * 需要去混淆的图片在后台线程做完再交给 Coil 解码。
 */
class JmImageFetcher(
    private val data: JmImageRequest,
    private val options: Options,
) : Fetcher {

    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        val app = JMApp.instance
        val client = app.client

        val builder = Request.Builder().url(data.url)
        client.imageHeaders().forEach { (k, v) -> builder.header(k, v) }
        builder.header("Cookie", app.prefs.cookie)

        val bytes = http.newCall(builder.get().build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} ${data.url}")
            resp.body?.bytes() ?: throw IOException("empty body")
        }

        val payload = if (data.chapterId.isNotBlank() && data.fileName.isNotBlank()) {
            // 只有需要切片的图才解码；避免列表页放大图
            val num = client.scrambleNum(data.chapterId, data.scrambleId, data.fileName)
            if (num <= 1) {
                bytes
            } else {
                val bitmap = ImageUnscrambler.decodeAndUnscramble(
                    bytes = bytes,
                    chapterId = data.chapterId,
                    fileName = data.fileName,
                    scrambleId = data.scrambleId,
                    client = client,
                    maxSide = app.prefs.maxImageSide,
                )
                if (bitmap == null) {
                    bytes
                } else {
                    val out = ByteArrayOutputStream(bytes.size + 4096)
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                    bitmap.recycle()
                    out.toByteArray()
                }
            }
        } else {
            bytes
        }

        SourceResult(
            source = ImageSource(Buffer().write(payload), options.context),
            mimeType = if (payload === bytes) null else "image/jpeg",
            dataSource = DataSource.NETWORK,
        )
    }

    class Factory : Fetcher.Factory<JmImageRequest> {
        override fun create(data: JmImageRequest, options: Options, imageLoader: ImageLoader): Fetcher =
            JmImageFetcher(data, options)
    }

    private companion object {
        val http: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}

/** 磁盘缓存键要区分是否去混淆，否则会串图 */
class JmImageKeyer : Keyer<JmImageRequest> {
    override fun key(data: JmImageRequest, options: Options): String? =
        if (data.chapterId.isBlank()) "${data.url}#cover"
        else "${data.url}#${data.scrambleId}#${data.fileName}"
}

fun buildImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
    .components {
        add(JmImageFetcher.Factory())
        add(JmImageKeyer())
    }
    .crossfade(true)
    .respectCacheHeaders(false)
    .build()
