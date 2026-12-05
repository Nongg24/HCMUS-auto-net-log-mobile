package io.github.hcmus.autolognet.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.hcmus.autolognet.state.AppConfig
import io.github.hcmus.autolognet.state.Credentials
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface CipherEngine {
    fun encrypt(plaintext: String): String
    fun decrypt(encoded: String): String?
}

class AesGcmCipherEngine(
    private val keyProvider: () -> SecretKey,
) : CipherEngine {

    override fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return Base64.getEncoder().encodeToString(combined)
    }

    override fun decrypt(encoded: String): String? {
        if (encoded.isEmpty()) return null
        return try {
            val combined = Base64.getDecoder().decode(encoded)
            if (combined.size <= GCM_IV_BYTES) return null
            val iv = combined.copyOfRange(0, GCM_IV_BYTES)
            val payload = combined.copyOfRange(GCM_IV_BYTES, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(payload), Charsets.UTF_8)
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}

class AndroidKeystoreKeyProvider(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) : () -> SecretKey {

    override fun invoke(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(keyAlias, null) as? SecretKey)?.let { return it }

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_KEY_ALIAS = "AutoLogNetCredKey"
    }
}

interface ConfigStore {
    fun loadConfig(): AppConfig
    fun saveConfig(config: AppConfig)
    fun loadCredentials(): Credentials
    fun saveCredentials(creds: Credentials)
}

class SharedPrefsConfigStore(
    context: Context,
    private val cipher: CipherEngine = AesGcmCipherEngine(AndroidKeystoreKeyProvider()),
) : ConfigStore {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    override fun loadConfig(): AppConfig {
        val cacheRaw = prefs.getString(KEY_PORTAL_CACHE, "").orEmpty()
        val cache = cacheRaw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val trusted = prefs.getStringSet(KEY_TRUSTED_ORIGINS, emptySet())
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()

        return AppConfig(
            autoLogin = prefs.getBoolean(KEY_AUTO_LOGIN, true),
            startOnBoot = prefs.getBoolean(KEY_START_ON_BOOT, true),
            termsAccepted = prefs.getBoolean(KEY_TERMS_ACCEPTED, false),
            showLoginAlerts = prefs.getBoolean(KEY_SHOW_LOGIN_ALERTS, true),
            portalCache = cache,
            trustedPasswordOrigins = trusted,
        )
    }

    @Synchronized
    override fun saveConfig(config: AppConfig) {
        prefs.edit()
            .putBoolean(KEY_AUTO_LOGIN, config.autoLogin)
            .putBoolean(KEY_START_ON_BOOT, config.startOnBoot)
            .putBoolean(KEY_TERMS_ACCEPTED, config.termsAccepted)
            .putBoolean(KEY_SHOW_LOGIN_ALERTS, config.showLoginAlerts)
            .putString(KEY_PORTAL_CACHE, config.portalCache.joinToString("\n"))
            .putStringSet(KEY_TRUSTED_ORIGINS, config.trustedPasswordOrigins)
            .apply()
    }

    @Synchronized
    override fun loadCredentials(): Credentials {
        val encUser = prefs.getString(KEY_ENC_USER, null)
        val encPass = prefs.getString(KEY_ENC_PASS, null)
        if (encUser.isNullOrEmpty() && encPass.isNullOrEmpty()) {
            return Credentials()
        }
        val user = encUser?.let { cipher.decrypt(it) }.orEmpty()
        val pass = encPass?.let { cipher.decrypt(it) }.orEmpty()
        return Credentials(username = user, password = pass)
    }

    @Synchronized
    override fun saveCredentials(creds: Credentials) {
        val cleanUser = creds.username.trim()
        if (cleanUser.isEmpty() && creds.password.isEmpty()) {
            prefs.edit()
                .remove(KEY_ENC_USER)
                .remove(KEY_ENC_PASS)
                .apply()
            return
        }
        prefs.edit()
            .putString(KEY_ENC_USER, cipher.encrypt(cleanUser))
            .putString(KEY_ENC_PASS, cipher.encrypt(creds.password))
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "autolognet_prefs"
        private const val KEY_AUTO_LOGIN = "auto_login"
        private const val KEY_START_ON_BOOT = "start_on_boot"
        private const val KEY_TERMS_ACCEPTED = "terms_accepted"
        private const val KEY_SHOW_LOGIN_ALERTS = "show_login_alerts"
        private const val KEY_PORTAL_CACHE = "portal_cache"
        private const val KEY_TRUSTED_ORIGINS = "trusted_password_origins"
        private const val KEY_ENC_USER = "enc_username"
        private const val KEY_ENC_PASS = "enc_password"
    }
}
