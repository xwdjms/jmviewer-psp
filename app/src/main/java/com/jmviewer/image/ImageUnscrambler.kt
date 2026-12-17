package com.jmviewer.image

import android.graphics.Bitmap
import com.jmviewer.net.JmClient

/**
 * JM 的图片在服务端被切成 N 段并按特定顺序打乱，
 * 这里按客户端一致的算法还原。
 *
 * 算法（num 段，原图高度 h）：
 *   over  = h % num
 *   move  = h / num
 *   i 段源区间 [h - move*(i+1) - over, +move)，第 0 段额外 +over
 *   目标起点：i==0 时为 0，否则 move*i + over
 */
object ImageUnscrambler {

    fun unscramble(src: Bitmap, num: Int): Bitmap {
        if (num <= 1) return src
        val w = src.width
        val h = src.height
        if (h < num) return src

        val dst = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(dst)
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)

        val over = h % num
        val move = h / num
        for (i in 0 until num) {
            var segHeight = move
            val ySrc = h - move * (i + 1) - over
            var yDst = move * i
            if (i == 0) {
                segHeight += over
            } else {
                yDst += over
            }
            if (segHeight <= 0 || ySrc < 0 || yDst + segHeight > h) continue
            val piece = Bitmap.createBitmap(src, 0, ySrc, w, segHeight)
            canvas.drawBitmap(piece, 0f, yDst.toFloat(), paint)
            if (piece !== src) piece.recycle()
        }
        return dst
    }

    /** 计算采样率，避免超大图 OOM */
    fun sampleSizeFor(width: Int, height: Int, maxSide: Int = 4096): Int {
        var sample = 1
        var w = width
        var h = height
        while (w / 2 >= maxSide || h / 2 >= maxSide) {
            w /= 2
            h /= 2
            sample *= 2
        }
        return sample
    }

    /**
     * 条漫（滚动模式）用的采样率：按**总像素预算**降采样，而不是按最长边。
     * 条漫又窄又高（800×12000），按最长边降会把宽度压到 100 像素左右，滚动时糊成一片；
     * 按像素预算降则能保住宽度分辨率。
     */
    fun sampleSizeForPixels(width: Int, height: Int, maxPixels: Int): Int {
        var sample = 1
        while (width.toLong() / sample * (height.toLong() / sample) > maxPixels.toLong()) sample *= 2
        return sample
    }

    /**
     * 解码 + 还原。
     * @param scrambleId 服务端返回的 scramble_id
     * @param chapterId 章节 id
     * @param fileName 图片文件名（00001.webp）
     * @param maxPixels >0 时按像素预算采样（条漫），否则按 [maxSide] 最长边采样
     */
    fun decodeAndUnscramble(
        bytes: ByteArray,
        chapterId: String,
        fileName: String,
        scrambleId: Long,
        client: JmClient,
        maxSide: Int = 4096,
        maxPixels: Int = 0,
    ): Bitmap? {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val opts = android.graphics.BitmapFactory.Options().apply {
            inSampleSize = if (maxPixels > 0)
                sampleSizeForPixels(bounds.outWidth, bounds.outHeight, maxPixels)
            else
                sampleSizeFor(bounds.outWidth, bounds.outHeight, maxSide)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: return null

        val num = client.scrambleNum(chapterId, scrambleId, fileName)
        if (num <= 1) return raw
        val fixed = unscramble(raw, num)
        if (fixed !== raw) raw.recycle()
        return fixed
    }
}
