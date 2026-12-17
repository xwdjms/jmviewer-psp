package com.jmviewer.net

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * JM 接口的签名与解密实现。
 *
 * 请求头：
 *   token      = md5(ts + TOKEN_SECRET)
 *   tokenparam = "ts,appVersion"
 *
 * 响应体：{"code":200,"data":"<base64(AES-ECB(md5(ts+DATA_SECRET)))>"}
 */
object JmCrypto {

    fun md5Hex(text: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            if (v < 0x10) sb.append('0')
            sb.append(Integer.toHexString(v))
        }
        return sb.toString()
    }

    fun token(ts: String, secret: String = JmConstants.TOKEN_SECRET): String = md5Hex(ts + secret)

    fun tokenParam(ts: String, version: String): String = "$ts,$version"

    /**
     * 解密接口返回值。
     * @param data base64 密文
     * @param ts 本次请求使用的时间戳（必须与请求头一致）
     */
    fun decrypt(data: String, ts: String, secret: String = JmConstants.DATA_SECRET): String {
        val cipherBytes = Base64Codec.decode(data)
        val key = md5Hex(ts + secret).toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
        val plain = cipher.doFinal(cipherBytes)
        val pad = if (plain.isNotEmpty()) (plain[plain.size - 1].toInt() and 0xFF) else 0
        val len = if (pad in 1..16 && pad <= plain.size) plain.size - pad else plain.size
        return String(plain, 0, len, Charsets.UTF_8)
    }
}
