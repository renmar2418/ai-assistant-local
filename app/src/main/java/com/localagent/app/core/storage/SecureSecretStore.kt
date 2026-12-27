package com.localagent.app.core.storage

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * Pluggable AES-GCM encryption backend so production uses Android Keystore while
 * JVM unit tests can run cleanly with [JvmAesGcmCryptoBackend].
 */
interface SecretCryptoBackend {
    val isHardwareBacked: Boolean
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray): ByteArray
    fun resetKey() {}
}

/**
 * Pluggable key-value backing store for [SecureSecretStore].
 */
interface SecretKeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
    fun clear()
    fun contains(key: String): Boolean = getString(key) != null
}

class SharedPreferencesSecretKeyValueStore(
    private val prefs: SharedPreferences
) : SecretKeyValueStore {
    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    override fun clear() {
        prefs.edit().clear().apply()
    }

    override fun contains(key: String): Boolean = prefs.contains(key)
}

class InMemorySecretKeyValueStore : SecretKeyValueStore {
    private val map = ConcurrentHashMap<String, String>()

    override fun getString(key: String): String? = map[key]

    override fun putString(key: String, value: String) {
        map[key] = value
    }

    override fun remove(key: String) {
        map.remove(key)
    }

    override fun clear() {
        map.clear()
    }

    override fun contains(key: String): Boolean = map.containsKey(key)
}

/**
 * Zero-dependency Android Keystore AES-256-GCM backend (minSdk 26+).
 * Uses KeyGenParameterSpec with hardware-backed TEE/StrongBox when available.
 */
class AndroidKeystoreCryptoBackend(
    private val keyAlias: String = DEFAULT_KEY_ALIAS
) : SecretCryptoBackend {

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    override val isHardwareBacked: Boolean
        get() = runCatching {
            val key = getOrCreateKey()
            val factory = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE)
            val info = factory.getKeySpec(key, KeyInfo::class.java) as? KeyInfo ?: return@runCatching false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                info.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                    info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
            } else {
                @Suppress("DEPRECATION")
                info.isInsideSecureHardware
            }
        }.getOrDefault(false)

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val key = getOrCreateKey()
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        require(iv != null && iv.isNotEmpty() && iv.size <= 255) { "Invalid GCM IV from AndroidKeyStore" }
        val encrypted = cipher.doFinal(plaintext)
        return packIvAndCiphertext(iv, encrypted)
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        val (iv, encrypted) = unpackIvAndCiphertext(ciphertext)
        val key = getOrCreateKey()
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(encrypted)
    }

    @Synchronized
    override fun resetKey() {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (keyStore.containsAlias(keyAlias)) {
            keyStore.deleteEntry(keyAlias)
        }
    }

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "local_agent_master_aes256_gcm_v1"
        internal const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        internal const val GCM_TAG_BITS = 128

        internal fun packIvAndCiphertext(iv: ByteArray, encrypted: ByteArray): ByteArray {
            val out = ByteArray(1 + iv.size + encrypted.size)
            out[0] = iv.size.toByte()
            System.arraycopy(iv, 0, out, 1, iv.size)
            System.arraycopy(encrypted, 0, out, 1 + iv.size, encrypted.size)
            return out
        }

        internal fun unpackIvAndCiphertext(blob: ByteArray): Pair<ByteArray, ByteArray> {
            require(blob.size >= 1 + 12 + 16) { "Encrypted payload too short" }
            val ivLen = blob[0].toInt() and 0xFF
            require(ivLen in 12..16 && blob.size >= 1 + ivLen + 16) { "Invalid GCM IV length: $ivLen" }
            val iv = blob.copyOfRange(1, 1 + ivLen)
            val encrypted = blob.copyOfRange(1 + ivLen, blob.size)
            return iv to encrypted
        }
    }
}

/**
 * Standard JCE AES-256-GCM backend for JVM unit tests (no Android Keystore dependency).
 */
class JvmAesGcmCryptoBackend(
    initialKey: SecretKey = generateAes256Key(),
    override val isHardwareBacked: Boolean = false
) : SecretCryptoBackend {
    @Volatile
    private var key: SecretKey = initialKey
    private val secureRandom = SecureRandom()

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(AndroidKeystoreCryptoBackend.AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(AndroidKeystoreCryptoBackend.GCM_TAG_BITS, iv))
        val encrypted = cipher.doFinal(plaintext)
        return AndroidKeystoreCryptoBackend.packIvAndCiphertext(iv, encrypted)
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        val (iv, encrypted) = AndroidKeystoreCryptoBackend.unpackIvAndCiphertext(ciphertext)
        val cipher = Cipher.getInstance(AndroidKeystoreCryptoBackend.AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(AndroidKeystoreCryptoBackend.GCM_TAG_BITS, iv))
        return cipher.doFinal(encrypted)
    }

    override fun resetKey() {
        key = generateAes256Key()
    }

    companion object {
        fun generateAes256Key(): SecretKey {
            val gen = KeyGenerator.getInstance("AES")
            gen.init(256)
            return gen.generateKey()
        }
    }
}

/**
 * Hardware-backed secret vault for API keys, GitHub PAT, HuggingFace token, and MCP auth headers.
 * Encrypted payloads are prefixed with [ENC_PREFIX] so legacy plaintext values decode losslessly on first read.
 */
class SecureSecretStore(
    private val kvStore: SecretKeyValueStore,
    private val cryptoBackend: SecretCryptoBackend
) {
    constructor(
        context: Context,
        prefsName: String = DEFAULT_PREFS_NAME,
        keyAlias: String = AndroidKeystoreCryptoBackend.DEFAULT_KEY_ALIAS
    ) : this(
        kvStore = SharedPreferencesSecretKeyValueStore(
            (context.applicationContext ?: context).getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        ),
        cryptoBackend = AndroidKeystoreCryptoBackend(keyAlias)
    )

    fun putSecret(key: String, value: String) {
        if (value.isEmpty()) {
            removeSecret(key)
            return
        }
        kvStore.putString(key, encryptText(value))
    }

    fun getSecret(key: String): String? {
        val raw = kvStore.getString(key) ?: return null
        if (raw.isEmpty()) return null
        if (!raw.startsWith(ENC_PREFIX)) {
            // Lossless transparent migration if a legacy plaintext value sits inside this store
            runCatching { kvStore.putString(key, encryptText(raw)) }
            return raw
        }
        return decryptTextOrNull(raw)
    }

    fun removeSecret(key: String) {
        kvStore.remove(key)
    }

    fun resetAllSecrets() {
        kvStore.clear()
        runCatching { cryptoBackend.resetKey() }
    }

    fun isHardwareKeystoreActive(): Boolean = cryptoBackend.isHardwareBacked

    /**
     * Encrypts [plain] to `"enc:v1:<base64>"`. Empty strings stay empty and already-encrypted
     * payloads are returned unchanged to avoid double encryption.
     */
    fun encryptText(plain: String): String {
        if (plain.isEmpty()) return ""
        if (plain.startsWith(ENC_PREFIX)) return plain
        val encrypted = runCatching {
            cryptoBackend.encrypt(plain.toByteArray(Charsets.UTF_8))
        }.getOrElse {
            // Recover gracefully from corrupted OEM Keystore keys by resetting once, or fall back safely without crashing launch
            runCatching {
                cryptoBackend.resetKey()
                cryptoBackend.encrypt(plain.toByteArray(Charsets.UTF_8))
            }.getOrNull() ?: return plain
        }
        return ENC_PREFIX + Base64.getEncoder().encodeToString(encrypted)
    }

    /**
     * Decrypts `"enc:v1:<base64>"` payloads; returns legacy plaintext values untouched so
     * existing unencrypted values migrate losslessly on first read.
     * Returns `""` if an encrypted payload cannot be decrypted (e.g., after keystore reset).
     */
    fun decryptText(cipherOrLegacyPlain: String): String {
        if (cipherOrLegacyPlain.isEmpty()) return ""
        if (!cipherOrLegacyPlain.startsWith(ENC_PREFIX)) return cipherOrLegacyPlain
        return decryptTextOrNull(cipherOrLegacyPlain).orEmpty()
    }

    /**
     * Like [decryptText], but returns `null` when an `"enc:v1:"` payload fails authentication/decryption.
     */
    fun decryptTextOrNull(cipherOrLegacyPlain: String): String? {
        if (cipherOrLegacyPlain.isEmpty()) return ""
        if (!cipherOrLegacyPlain.startsWith(ENC_PREFIX)) return cipherOrLegacyPlain
        val encoded = cipherOrLegacyPlain.removePrefix(ENC_PREFIX)
        return runCatching {
            val rawBytes = Base64.getDecoder().decode(encoded)
            val plainBytes = cryptoBackend.decrypt(rawBytes)
            String(plainBytes, Charsets.UTF_8)
        }.getOrNull()
    }

    /**
     * Losslessly migrates a legacy plaintext key from [legacyPrefs] into this encrypted store
     * and removes the plaintext entry from [legacyPrefs]. Idempotent on repeated calls.
     */
    fun migrateLegacyPrefIfPresent(
        legacyPrefs: SharedPreferences,
        key: String,
        targetKey: String = key
    ): String? {
        return migrateLegacyStoreIfPresent(
            legacyStore = SharedPreferencesSecretKeyValueStore(legacyPrefs),
            legacyKey = key,
            targetKey = targetKey
        )
    }

    /**
     * JVM-testable counterpart of [migrateLegacyPrefIfPresent].
     */
    fun migrateLegacyStoreIfPresent(
        legacyStore: SecretKeyValueStore,
        legacyKey: String,
        targetKey: String = legacyKey
    ): String? {
        if (legacyStore.contains(legacyKey)) {
            val legacyValue = legacyStore.getString(legacyKey)
            if (!legacyValue.isNullOrBlank()) {
                if (getSecret(targetKey).isNullOrBlank()) {
                    putSecret(targetKey, legacyValue)
                }
            }
            legacyStore.remove(legacyKey)
        }
        return getSecret(targetKey)
    }

    companion object {
        const val ENC_PREFIX = "enc:v1:"
        const val DEFAULT_PREFS_NAME = "local_agent_secure_secrets"

        fun isEncryptedPayload(value: String?): Boolean =
            value != null && value.startsWith(ENC_PREFIX)
    }
}
