package com.smartqasa.view.connection

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.smartqasa.view.Configuration
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Refresh credentials are bound to the exact origins approved during setup. */
object Vault {
    private const val ALIAS = "view.session"
    private const val PROVIDER = "AndroidKeyStore"

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(create)
        val spec = KeyGenParameterSpec.Builder(
            ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            .apply { init(spec) }.generateKey()
    }

    // Preserve the exact binding of installations that predate optional internal URLs.
    private fun binding(origin: String, remote: String?, internalOrigin: String?) =
        (origin + "|" + remote.orEmpty() + (internalOrigin?.let { "|internal=$it" } ?: "")).toByteArray()

    fun seal(token: String, origin: String, remote: String?, internalOrigin: String? = null): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(binding(origin, remote, internalOrigin))
        check(cipher.iv.size == 12)
        return Base64.encodeToString(cipher.iv + cipher.doFinal(token.toByteArray()), Base64.NO_WRAP)
    }

    fun open(blob: String, origin: String, remote: String?, internalOrigin: String? = null): String {
        val bytes = Base64.decode(blob, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(binding(origin, remote, internalOrigin))
        return String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }
}

internal fun Configuration.openCredential() =
    Vault.open(checkNotNull(credential), dashboard.origin, remote, internalOrigin)

internal fun Configuration.openWebhook() =
    Vault.open(checkNotNull(webhook), "hook:" + dashboard.origin, remote, internalOrigin)
