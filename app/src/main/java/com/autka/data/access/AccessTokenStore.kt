package com.autka.data.access

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import kotlinx.serialization.json.Json

internal class AccessTokenStore @Inject constructor(
    @param:ApplicationContext context: Context,
    private val json: Json,
) {
    private val preferences = context.getSharedPreferences("autka_access", Context.MODE_PRIVATE)

    fun load(): AccessTokens? {
        val encoded = preferences.getString("session", null) ?: return null
        val keyStore = openKeystore()
        return try {
            val key = keyStore.getKey(KEY_ALIAS, null) as? SecretKey ?: return discard()
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            if (payload.size <= IV_SIZE + 16) return discard()
            // Decryption uses the IV stored with this ciphertext.
            val cipher = sessionCipher()
            // nosemgrep: gcm-detection
            val iv = GCMParameterSpec(128, payload, 0, IV_SIZE)
            cipher.init(Cipher.DECRYPT_MODE, key, iv)
            val decrypted = cipher.doFinal(payload, IV_SIZE, payload.size - IV_SIZE)
            json.decodeFromString<AccessTokens>(decrypted.decodeToString())
        } catch (_: IllegalArgumentException) {
            discard()
        } catch (_: AEADBadTagException) {
            discard()
        } catch (_: KeyPermanentlyInvalidatedException) {
            keyStore.deleteEntry(KEY_ALIAS)
            discard()
        }
    }

    private fun discard(): AccessTokens? {
        preferences.edit().remove("session").apply()
        return null
    }

    fun save(session: AccessTokens?) {
        val edit = preferences.edit()
        if (session == null) {
            edit.remove("session")
        } else {
            val cipher = sessionCipher()
            cipher.init(Cipher.ENCRYPT_MODE, key())
            check(cipher.iv.size == IV_SIZE)
            val encrypted = cipher.doFinal(json.encodeToString(session).encodeToByteArray())
            edit.putString("session", Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP))
        }
        if (!edit.commit()) throw IOException("Could not save Access session")
    }

    // Android Keystore generates a fresh IV for each encryption.
    // nosemgrep: gcm-detection
    private fun sessionCipher(): Cipher = Cipher.getInstance("AES/GCM/NoPadding")

    private fun openKeystore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(): SecretKey =
        openKeystore().getKey(KEY_ALIAS, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setRandomizedEncryptionRequired(true)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build(),
                )
            }
            .generateKey()

    private companion object {
        const val KEY_ALIAS = "autka-access-v1"
        const val IV_SIZE = 12
    }
}
