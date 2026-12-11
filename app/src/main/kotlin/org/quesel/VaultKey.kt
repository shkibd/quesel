package org.quesel

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** The Keystore key behind [Vault]: made on first use, cached, and replaced once it is lost. */
internal object VaultKey {
    private const val ALIAS = "quesel.vault.v1"

    /** The key handle, kept so each value does not cost a Keystore lookup; dropped when it fails. */
    private var cached: SecretKey? = null

    /** One caller at a time: two first uses must not each make a key under the same alias. */
    @Synchronized fun key(): SecretKey {
        cached?.let { return it }
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { cached = it; return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey().also { cached = it }
    }

    /**
     * The Keystore key can no longer be used (a reset, a removed screen lock): every value sealed
     * with it is lost already. Deletes the key so the next [key] makes a new one.
     */
    @Synchronized fun drop() {
        cached = null
        runSafely { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
            .onFailure { if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "vault key delete: ${it.javaClass.simpleName}") }
    }

    fun lost(e: Throwable) =
        e is android.security.keystore.KeyPermanentlyInvalidatedException || e is java.security.UnrecoverableKeyException

    fun encryptCipher(): Cipher = try {
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
    } catch (e: java.security.GeneralSecurityException) {
        if (!lost(e)) throw e
        drop() // saving a new key must not fail for good after a Keystore reset: one retry with a new key
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
    }
}
