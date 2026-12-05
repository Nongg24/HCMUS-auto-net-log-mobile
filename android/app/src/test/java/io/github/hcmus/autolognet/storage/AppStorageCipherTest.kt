package io.github.hcmus.autolognet.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class AppStorageCipherTest {

    private fun testSecretKey(): SecretKey {
        val gen = KeyGenerator.getInstance("AES")
        gen.init(256)
        return gen.generateKey()
    }

    @Test
    fun aesGcmCipherRoundtripsUnicodeAndReturnsNullOnTamperedCiphertext() {
        val key = testSecretKey()
        val engine = AesGcmCipherEngine { key }

        val plain = "mật_khẩu_KHTN_!@#_2026"
        val enc1 = engine.encrypt(plain)
        val enc2 = engine.encrypt(plain)

        assertNotEquals(enc1, enc2)
        assertEquals(plain, engine.decrypt(enc1))
        assertEquals(plain, engine.decrypt(enc2))

        val tampered = enc1.dropLast(4) + "AAAA"
        assertNull(engine.decrypt(tampered))
        assertNull(engine.decrypt("not-valid-base64!!!"))
    }
}
