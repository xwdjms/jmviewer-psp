package com.jmviewer.net

/**
 * 纯 Kotlin 的 Base64 编解码，避免依赖 android.util.Base64，
 * 以便在 JVM 单元测试里直接验证解密逻辑。
 */
object Base64Codec {

    private const val CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun decode(input: String): ByteArray {
        val s = input.filter { it != '\n' && it != '\r' && it != ' ' && it != '\t' }
        val out = java.io.ByteArrayOutputStream(s.length * 3 / 4 + 3)
        var buffer = 0
        var bits = 0
        for (c in s) {
            if (c == '=') break
            val v = CHARS.indexOf(c)
            if (v < 0) continue
            buffer = (buffer shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    fun encode(bytes: ByteArray): String {
        val sb = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
            sb.append(CHARS[b0 shr 2])
            sb.append(CHARS[((b0 and 0x03) shl 4) or (b1 shr 4)])
            sb.append(if (i + 1 < bytes.size) CHARS[((b1 and 0x0F) shl 2) or (b2 shr 6)] else '=')
            sb.append(if (i + 2 < bytes.size) CHARS[b2 and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }
}
