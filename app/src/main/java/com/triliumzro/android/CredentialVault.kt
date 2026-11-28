package com.triliumzro.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * API 26+ local-only password storage. The caller must disable application backup
 * (android:allowBackup="false"); neither passwords nor keys have an export API.
 *
 * Identity is HTTP(S) scheme + lowercase host + effective port + exact raw base
 * path. Default ports and an empty root path are canonicalized; path case,
 * escaping, and trailing slashes otherwise remain distinct. User info, query
 * strings, and fragments are rejected: supply the server's base URL only.
 * Invalid server URLs throw IllegalArgumentException. Save/clear failures are
 * surfaced to the caller; unavailable keys or damaged records load as null.
 */
internal class CredentialVault(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )

    fun save(server: String, password: String) {
        val canonical = canonicalServer(server)
        synchronized(lock) {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            // AndroidKeyStore generates a fresh randomized IV for every encryption.
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            cipher.updateAAD(canonical.toByteArray(Charsets.UTF_8))
            val plaintext = password.toByteArray(Charsets.UTF_8)
            val ciphertext = try {
                cipher.doFinal(plaintext)
            } finally {
                plaintext.fill(0)
            }
            val record = "1:${encode(cipher.iv)}:${encode(ciphertext)}"
            check(preferences.edit().putString(recordKey(canonical), record).commit()) {
                "Could not persist encrypted credential"
            }
        }
    }

    fun load(server: String): String? {
        val canonical = canonicalServer(server)
        val recordKey = recordKey(canonical)
        synchronized(lock) {
            return try {
                val record = preferences.getString(recordKey, null) ?: return null
                val parts = record.split(':')
                require(parts.size == 3 && parts[0] == "1")
                val iv = Base64.decode(parts[1], Base64.NO_WRAP)
                val ciphertext = Base64.decode(parts[2], Base64.NO_WRAP)
                require(iv.size == 12 && ciphertext.size >= 16)
                val key = existingKey() ?: error("Credential key unavailable")
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                cipher.updateAAD(canonical.toByteArray(Charsets.UTF_8))
                val plaintext = cipher.doFinal(ciphertext)
                try {
                    String(plaintext, Charsets.UTF_8)
                } finally {
                    plaintext.fill(0)
                }
            } catch (_: Exception) {
                // Includes missing/invalidated keys, wrong preference types,
                // malformed encodings, and authentication failures. Never log data.
                // Removal updates the in-memory preferences even if disk is unavailable.
                runCatching { preferences.edit().remove(recordKey).commit() }
                null
            }
        }
    }

    fun clear(server: String) {
        val key = recordKey(canonicalServer(server))
        synchronized(lock) {
            check(preferences.edit().remove(key).commit()) {
                "Could not remove encrypted credential"
            }
        }
    }

    private fun existingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
    }

    // All accesses are guarded by the shared lock, including across vault instances.
    private fun getOrCreateKey(): SecretKey {
        existingKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun canonicalServer(server: String): String {
        val uri = try {
            URI(server)
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid server base URL")
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        require(scheme == "https" || scheme == "http") { "Server must use HTTP(S)" }
        require(!uri.isOpaque && uri.rawUserInfo == null) { "Server must not contain user info" }
        require(uri.rawQuery == null && uri.rawFragment == null) { "Use a server base URL only" }
        val host = uri.host?.lowercase(Locale.ROOT)
        require(!host.isNullOrEmpty()) { "Server must have a valid host" }
        val port = uri.port
        require(port == -1 || port in 1..65535) { "Invalid server port" }
        // URI accepts an empty explicit port; reject it instead of guessing identity.
        require(!uri.rawAuthority.endsWith(':')) { "Invalid server port" }
        val defaultPort = if (scheme == "https") 443 else 80
        val portSuffix = if (port == -1 || port == defaultPort) "" else ":$port"
        val path = uri.rawPath.orEmpty().ifEmpty { "/" }
        require(path.startsWith('/')) { "Invalid server base path" }
        // Reparse as a single URI to encode any non-ASCII path without double escaping.
        return URI("$scheme://$host$portSuffix$path").toASCIIString()
    }

    private fun recordKey(canonical: String): String = MessageDigest.getInstance("SHA-256")
        .digest(canonical.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private companion object {
        const val PREFERENCES_NAME = "credential_vault_v1"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "com.triliumzro.android.credential_vault.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        val lock = Any()
    }
}
