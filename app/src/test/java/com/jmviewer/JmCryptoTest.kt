package com.jmviewer

import com.jmviewer.net.Base64Codec
import com.jmviewer.net.JmCrypto
import org.junit.Assert.assertEquals
import org.junit.Test

class JmCryptoTest {

    /** Python 端生成的固定向量，用来锁死 MD5 / AES-ECB 的实现细节 */
    private val ts = "1700566805"
    private val secret = "185Hcomic3PAPP7R"
    private val vectorToken = "cce2cb071cd0cf371a2e34fd5ad66fd6"
    private val vectorCipher =
        "SIsb6SOZ7iNcNyLCOIEB3J7HXKrCk88rHWaE2ZURnzfj1WbehK+H1Mw0BDOnvL8t"
    private val vectorPlain = "{\"code\":200,\"data\":{\"hello\":\"JM\"}}"

    @Test
    fun md5_matches_reference() {
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", JmCrypto.md5Hex(""))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", JmCrypto.md5Hex("abc"))
    }

    @Test
    fun token_is_md5_of_ts_plus_secret() {
        assertEquals(vectorToken, JmCrypto.token(ts, secret))
    }

    @Test
    fun decrypt_roundtrip_matches_reference_vector() {
        assertEquals(vectorPlain, JmCrypto.decrypt(vectorCipher, ts, secret))
    }

    @Test
    fun base64_roundtrip() {
        val bytes = ByteArray(257) { (it * 7 % 256).toByte() }
        val encoded = Base64Codec.encode(bytes)
        val decoded = Base64Codec.decode(encoded)
        assertEquals(bytes.size, decoded.size)
        for (i in bytes.indices) assertEquals(bytes[i], decoded[i])
    }

    @Test
    fun token_param_format() {
        assertEquals("1700566805,2.1.12", JmCrypto.tokenParam(ts, "2.1.12"))
    }
}
