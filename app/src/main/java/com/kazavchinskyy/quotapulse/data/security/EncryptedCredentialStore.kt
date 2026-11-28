package com.kazavchinskyy.quotapulse.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.kazavchinskyy.quotapulse.domain.model.AccountCredentials
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore (AES-256-GCM) credential vault.
 * Keeps isolated session cookies, OAuth tokens, and API keys per subscription account
 * so multiple accounts of the same provider (e.g. Personal + Work Claude) never collide.
 */
class EncryptedCredentialStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class StoredCredentials(
        val cookieHeader: String? = null,
        val accessToken: String? = null,
        val refreshToken: String? = null,
        val accountOrOrgId: String? = null,
        val apiKey: String? = null,
    )

    fun save(accountId: String, credentials: AccountCredentials) {
        val payload = json.encodeToString(
            StoredCredentials(
                cookieHeader = credentials.cookieHeader,
                accessToken = credentials.accessToken,
                refreshToken = credentials.refreshToken,
                accountOrOrgId = credentials.accountOrOrgId,
                apiKey = credentials.apiKey,
            )
        )
        val encrypted = encrypt(payload.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(keyFor(accountId), encrypted).apply()
    }

    fun read(accountId: String): AccountCredentials? {
        val encoded = prefs.getString(keyFor(accountId), null) ?: return null
        return runCatching {
            val plaintext = decrypt(encoded).toString(Charsets.UTF_8)
            val dto = json.decodeFromString<StoredCredentials>(plaintext)
            AccountCredentials(
                cookieHeader = dto.cookieHeader,
                accessToken = dto.accessToken,
                refreshToken = dto.refreshToken,
                accountOrOrgId = dto.accountOrOrgId,
                apiKey = dto.apiKey,
            )
        }.getOrNull()
    }

    fun delete(accountId: String) {
        prefs.edit().remove(keyFor(accountId)).apply()
    }

    private fun keyFor(accountId: String): String = "cred_$accountId"

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encrypt(plaintext: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)
        val buffer = ByteBuffer.allocate(4 + iv.size + ciphertext.size)
        buffer.putInt(iv.size)
        buffer.put(iv)
        buffer.put(ciphertext)
        return Base64.encodeToString(buffer.array(), Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): ByteArray {
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        val buffer = ByteBuffer.wrap(bytes)
        val ivLength = buffer.int
        require(ivLength in 12..16) { "Invalid IV length: $ivLength" }
        val iv = ByteArray(ivLength)
        buffer.get(iv)
        val ciphertext = ByteArray(buffer.remaining())
        buffer.get(ciphertext)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "quota_pulse_cred_master_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PREFS_NAME = "quota_pulse_encrypted_creds"
    }
}
