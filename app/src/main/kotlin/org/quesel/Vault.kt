package org.quesel

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * API credentials sealed with a non-exportable AES-256-GCM key in the Android Keystore
 * (hardware-backed where available). Only ciphertext touches disk, in a private prefs file
 * that is excluded from settings export and from backups. Each value is bound to its name
 * (GCM associated data), so a ciphertext copied into another name's slot does not open.
 */
object Vault {
    private const val ALIAS = "quesel.vault.v1"
    private const val FILE = "vault"

    /** Format of values written since names were bound; older values have no prefix and no binding. */
    private const val V2 = "v2:"

    /** One caller at a time: two first uses must not each make a key under the same alias. */
    @Synchronized private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun prefs(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun put(c: Context, name: String, secret: String?) {
        if (secret.isNullOrBlank()) { prefs(c).edit().remove(name).apply(); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()); updateAAD(aad(name)) }
        val ct = cipher.doFinal(secret.trim().toByteArray())
        val blob = V2 + Base64.encodeToString(cipher.iv + ct, Base64.NO_WRAP)
        prefs(c).edit().putString(name, blob).apply()
    }

    /**
     * The secret, or null when there is none or it does not open (the Keystore key was reset, or
     * the value was changed or moved): the caller then asks for the key again. An unbound value
     * from before is rewritten bound on its first read.
     */
    fun get(c: Context, name: String): String? {
        val blob = prefs(c).getString(name, null) ?: return null
        val bound = blob.startsWith(V2)
        val secret = runSafely {
            val raw = Base64.decode(blob.removePrefix(V2), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
            if (bound) cipher.updateAAD(aad(name))
            String(cipher.doFinal(raw, 12, raw.size - 12))
        }.onFailure { if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "vault value $name does not open: ${it.javaClass.simpleName}") }
            .getOrNull()
        if (secret != null && !bound) put(c, name, secret)
        return secret
    }

    private fun aad(name: String) = "quesel-vault:$name".toByteArray()

    fun has(c: Context, name: String) = prefs(c).contains(name)
}
