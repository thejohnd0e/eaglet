package com.thejohnd0e.eaglet.connection

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES/GCM with a key that never leaves the Android Keystore. A block is a version (1 byte), an IV (12) and the ciphertext with its tag.
 * `context` is authenticated too: a block written for one host cannot be decrypted for another.
 */
class SecretStore(private val alias: String = "eaglet.connection") {
    private val keyStore: KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    @Synchronized
    fun encrypt(plain: ByteArray, context: String): ByteArray = try {
        seal(plain, context)
    } catch (_: GeneralSecurityException) {
        // The key exists but is unusable. The old secrets cannot be read any more, so it may be replaced.
        deleteKey()
        seal(plain, context)
    }

    /** `null` when the key is lost, or the block is damaged or was written for another `context`. */
    @Synchronized
    fun decrypt(sealed: ByteArray, context: String): ByteArray? {
        if (sealed.size <= HEADER || sealed[0] != VERSION) return null
        return try {
            val key = existingKey() ?: return null
            Cipher.getInstance(TRANSFORMATION).run {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 1, IV_BYTES))
                updateAAD(context.toByteArray())
                doFinal(sealed, HEADER, sealed.size - HEADER)
            }
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    @Synchronized
    fun deleteKey() {
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    private fun seal(plain: ByteArray, context: String): ByteArray =
        Cipher.getInstance(TRANSFORMATION).run {
            // The Keystore picks the IV: it refuses one from outside, so an IV is never reused.
            init(Cipher.ENCRYPT_MODE, existingKey() ?: createKey())
            updateAAD(context.toByteArray())
            check(iv.size == IV_BYTES)
            byteArrayOf(VERSION) + iv + doFinal(plain)
        }

    private fun existingKey(): SecretKey? = keyStore.getKey(alias, null) as? SecretKey

    private fun createKey(): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val VERSION: Byte = 1
        const val IV_BYTES = 12
        const val HEADER = 1 + IV_BYTES
        const val TAG_BITS = 128
    }
}
