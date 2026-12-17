package com.jmviewer.stereo

import android.content.Context
import android.util.Log
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * ZipDepth 256x256 int8 model on the CPU. Output is [1,256,256] float32 relative inverse
 * depth: nearer pixels have higher values, matching the precomputed page depth maps.
 */
internal class ZipDepth(context: Context) : AutoCloseable {

    private val input = ByteBuffer.allocateDirect(SIDE * SIDE * 3 * 4).order(ByteOrder.nativeOrder())
    private val output = ByteBuffer.allocateDirect(SIDE * SIDE * 4).order(ByteOrder.nativeOrder())
    private val values = FloatArray(SIDE * SIDE)
    private val normalized = FloatArray(SIDE * SIDE)
    private val bins = IntArray(256)

    private val model: ByteBuffer = run {
        val stream = context.assets.open("depth/zipdepth_256_int8dr.tflite")
        val bytes = stream.use { it.readBytes() }
        ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply {
            put(bytes)
            rewind()
        }
    }

    private val interpreter = Interpreter(
        model,
        Interpreter.Options()
            .setNumThreads(1)
            .setUseXNNPACK(false),
    ).also { it ->
        runCatching {
            val i = it.getInputTensor(0)
            val o = it.getOutputTensor(0)
            Log.i(TAG, "in shape=${i.shape().contentToString()} type=${i.dataType()} bytes=${i.numBytes()}; " +
                "out shape=${o.shape().contentToString()} type=${o.dataType()} bytes=${o.numBytes()}")
        }
    }

    /** Runs the model on a SIDE x SIDE RGB byte array and returns a SIDE x SIDE R8 depth map. */
    fun estimate(rgb: ByteArray): ByteArray {
        val started = android.os.SystemClock.elapsedRealtime()
        input.clear()
        var o = 0
        repeat(SIDE * SIDE) {
            val r = rgb[o++].toInt() and 255
            val g = rgb[o++].toInt() and 255
            val b = rgb[o++].toInt() and 255
            input.putFloat((r / 255f - .485f) / .229f)
            input.putFloat((g / 255f - .456f) / .224f)
            input.putFloat((b / 255f - .406f) / .225f)
        }
        input.rewind()
        output.clear()
        interpreter.run(input, output)
        output.rewind()
        output.asFloatBuffer().get(values)
        val map = normalize(values, normalized, bins)
        Log.i(TAG, "estimate ${SIDE}x$SIDE in ${android.os.SystemClock.elapsedRealtime() - started} ms")
        return map
    }

    override fun close() {
        runCatching { interpreter.close() }
    }

    private companion object {
        const val SIDE = ComicPage.SIDE
        const val TAG = "ZipDepth"

        /** Percentile-trimmed min/max so page borders do not compress the whole scene. */
        fun normalize(values: FloatArray, out: FloatArray, bins: IntArray): ByteArray {
            var low = Float.POSITIVE_INFINITY
            var high = Float.NEGATIVE_INFINITY
            for (v in values) if (v.isFinite()) { low = minOf(low, v); high = maxOf(high, v) }
            val full = high - low
            if (full.isFinite() && full > 1e-5f) {
                bins.fill(0)
                var count = 0
                for (v in values) if (v.isFinite()) {
                    bins[((v - low) / full * 255f).toInt().coerceIn(0, 255)]++
                    count++
                }
                val trim = count / 40
                var first = 0
                var last = 255
                var n = 0
                while (first < last && n + bins[first] <= trim) n += bins[first++]
                n = 0
                while (last > first && n + bins[last] <= trim) n += bins[last--]
                if (last - first >= 10) {
                    high = low + full * (last + 1).coerceAtMost(255) / 255f
                    low += full * (first - 1).coerceAtLeast(0) / 255f
                }
            }
            val range = high - low
            for (i in values.indices) {
                out[i] = if (range.isFinite() && range > 1e-5f && values[i].isFinite()) {
                    ((values[i] - low) / range).coerceIn(0f, 1f)
                } else {
                    .5f
                }
            }
            val map = ByteArray(values.size)
            for (i in values.indices) map[i] = (out[i] * 255f + .5f).toInt().toByte()
            return map
        }
    }
}
