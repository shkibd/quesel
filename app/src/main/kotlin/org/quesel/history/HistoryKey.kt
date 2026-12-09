package org.quesel.history

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import org.quesel.App
import org.quesel.core.history.HistorySeal
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The history's data key ([HistorySeal]). On disk it exists only wrapped by a non-exportable
 * Keystore key that works only while the device is unlocked, so history files copied off the
 * phone, or read from it while it is locked, cannot be decrypted. Unwrapped on first use and
 * held in memory until the screen locks ([forget]). [destroy] deletes both keys: after a clear,
 * old copies of the history left on the flash cannot be read either.
 *
 * Keystore calls block: everything here runs on the history's background queue.
 */
internal object HistoryKey {
    private const val ALIAS = "quesel.history.v1"
    private const val NONCE = 12

    sealed interface State {
        class Ready(val seal: HistorySeal) : State
        /** The device is locked (or the Keystore is busy): try again later, keep the files. */
        object Unavailable : State
        /** The wrapped key can never be opened again (Keystore reset, corrupt file): the history is unreadable. */
        object Lost : State
    }

    @Volatile private var seal: HistorySeal? = null

    private fun file() = File(File(App.instance.noBackupFilesDir, "history"), "key")

    fun exists() = file().isFile

    /** The data key; with [create] a new one is made when none exists yet. */
    @Synchronized fun get(create: Boolean): State {
        seal?.let { return State.Ready(it) }
        val f = file()
        val raw = if (f.isFile) {
            val wrapped = f.readBytes()
            val key = try { keystoreKey() } catch (_: Exception) { return State.Unavailable } ?: return State.Lost
            try {
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, wrapped, 0, NONCE))
                c.doFinal(wrapped, NONCE, wrapped.size - NONCE)
            } catch (e: GeneralSecurityException) {
                return if (e is KeyPermanentlyInvalidatedException || e is AEADBadTagException || wrapped.size <= NONCE) State.Lost
                else State.Unavailable // locked: UserNotAuthenticatedException and its kin
            }
        } else {
            if (!create) return State.Unavailable
            val fresh = HistorySeal.newKey()
            try {
                val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, keystoreKey() ?: newKeystoreKey()) }
                val wrapped = c.iv + c.doFinal(fresh)
                f.parentFile?.mkdirs()
                val tmp = File(f.path + ".tmp")
                tmp.writeBytes(wrapped)
                if (!tmp.renameTo(f)) { tmp.delete(); return State.Unavailable }
            } catch (_: Exception) {
                return State.Unavailable // locked or Keystore busy while creating: nothing was written
            }
            fresh
        }
        return State.Ready(HistorySeal(raw).also { raw.fill(0); seal = it })
    }

    /** Drops the unwrapped key from memory (screen off); the next use unwraps it again. */
    fun forget() { seal = null }

    /** Deletes the wrapped key and the Keystore key: everything sealed with them is gone for good. */
    @Synchronized fun destroy() {
        seal = null
        file().delete()
        try { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
        catch (_: Exception) { /* Keystore unreachable: without the wrapped key file its key opens nothing */ }
    }

    private fun keystoreKey(): SecretKey? =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(ALIAS, null) as? SecretKey

    private fun newKeystoreKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUnlockedDeviceRequired(true)
            .build())
    }.generateKey()
}
