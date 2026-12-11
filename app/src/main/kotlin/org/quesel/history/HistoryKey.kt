package org.quesel.history

import android.app.KeyguardManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import org.quesel.App
import org.quesel.core.io.replaceDurably
import org.quesel.core.history.HistorySeal
import org.quesel.core.history.WrappedKey
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The history's data key ([HistorySeal]). On disk it exists only wrapped by a non-exportable
 * Keystore key ([WrappedKey] layout), so history files copied off the phone cannot be decrypted.
 * It is unwrapped and used only while the device is unlocked, and held in memory until the screen
 * turns off ([forget]). [destroy] deletes both keys: after a clear, old copies of the history left
 * on the flash cannot be read either.
 *
 * The Keystore enforces the unlocked device itself only from Android 15: on 12 to 14 such a key
 * cannot be made without a secure lock screen and is deleted when the lock screen is removed, so
 * there the app checks the lock instead. Keystore calls block: callers run on the history's queue
 * ([HistoryStore]) or on a background thread decoding thumbnails.
 */
internal object HistoryKey {
    private const val ALIAS = "quesel.history.v1"

    sealed interface State {
        class Ready(val seal: HistorySeal) : State
        /** Locked, Keystore busy, a damaged or newer key file: try again later, keep the files. */
        object Unavailable : State
        /** The data key is gone for good (no key, or the Keystore invalidated it): sealed history is unreadable. */
        object Lost : State
    }

    /** Guards [seal] and [generation] only, never a Keystore call: [forget] runs on the main thread. */
    private val cacheLock = Any()
    private var seal: HistorySeal? = null
    /** Bumped by [forget]: an unwrap that started before the screen went off is not kept. */
    private var generation = 0

    // The key and the parsed entries leave memory with the screen, also for people who use only
    // the assistant gesture or a tile, with no accessibility service to do it. Registered when the
    // history is first used, for the life of the process; system broadcasts still reach a receiver
    // that is not exported.
    init {
        androidx.core.content.ContextCompat.registerReceiver(App.instance, object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context?, i: android.content.Intent?) { forget(); HistoryStore.release() }
        }, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun file() = File(File(App.instance.noBackupFilesDir, "history"), "key")

    /**
     * The data key; with [create] a new one is made when there is no key file. Without [create], a
     * missing key file is [State.Lost]: the caller asks only when it holds something sealed.
     */
    @Synchronized fun get(create: Boolean): State {
        // Checked on every Android version, so one rule holds everywhere: nothing opens while locked.
        if (deviceLocked()) return State.Unavailable
        val gen = synchronized(cacheLock) { seal?.let { return State.Ready(it) }; generation }
        val raw = try {
            val f = file()
            if (f.isFile) unwrap(f.readBytes()) ?: return State.Unavailable
            else if (create) newDataKey(f) ?: return State.Unavailable
            else return State.Lost
        } catch (_: LostKey) {
            return State.Lost
        } catch (_: IOException) {
            return State.Unavailable // the key file could not be read or written now
        } catch (e: RuntimeException) {
            // ProviderException ("Keystore operation failed") and any other provider failure: try
            // later. Escaping, it would end the history queue's task without a word.
            if (org.quesel.BuildConfig.DEBUG) android.util.Log.w("Quesel", "history key unavailable: ${e.javaClass.simpleName}")
            return State.Unavailable
        }
        val s = try { HistorySeal(raw) } catch (_: IllegalArgumentException) { return State.Lost } finally { raw.fill(0) }
        synchronized(cacheLock) { if (generation == gen) seal = s }
        return State.Ready(s)
    }

    /** Drops the unwrapped key from memory (screen off); the next use unwraps it again. */
    fun forget() = synchronized(cacheLock) { generation++; seal = null }

    /**
     * Deletes the Keystore key and the wrapped key: everything sealed with them is gone for good.
     * False when either may have survived (the caller says the clear failed).
     */
    @Synchronized fun destroy(): Boolean {
        forget()
        val keystoreGone = try {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS); true
        } catch (e: Exception) {
            if (org.quesel.BuildConfig.DEBUG) android.util.Log.w("Quesel", "history Keystore key not deleted: ${e.javaClass.simpleName}")
            false
        }
        val f = file()
        return (!f.exists() || f.delete()) && keystoreGone
    }

    private class LostKey : Exception()

    /** The data key from the key file; null while it cannot be opened now; [LostKey] when it never can. */
    private fun unwrap(file: ByteArray): ByteArray? {
        val at = when (val l = WrappedKey.layout(file)) {
            is WrappedKey.Layout.Readable -> l.at
            WrappedKey.Layout.Newer -> return null // a later build's format: kept for it
            WrappedKey.Layout.Damaged -> throw LostKey()
        }
        val key = try { keystoreKey() } catch (_: GeneralSecurityException) { return null } ?: throw LostKey()
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, file, at, WrappedKey.NONCE_BYTES))
            c.doFinal(file, at + WrappedKey.NONCE_BYTES, file.size - at - WrappedKey.NONCE_BYTES)
        } catch (_: KeyPermanentlyInvalidatedException) {
            throw LostKey()
        } catch (_: GeneralSecurityException) {
            // Locked (UserNotAuthenticatedException and its kin), or a tag that does not match. A
            // provider may report a key it will not use now as a bad tag, so that never deletes.
            null
        }
    }

    /** A new data key, written wrapped through a temporary file; null when nothing was written. */
    private fun newDataKey(f: File): ByteArray? {
        val fresh = HistorySeal.newKey()
        var kept = false
        try {
            val c = try { wrapCipher(keystoreKey() ?: newKeystoreKey()) } catch (_: KeyPermanentlyInvalidatedException) {
                // A Keystore key left over without its key file, and invalidated: replace it once.
                KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
                wrapCipher(newKeystoreKey())
            }
            val bytes = WrappedKey.encode(c.iv, c.doFinal(fresh))
            f.parentFile?.mkdirs()
            f.replaceDurably(bytes) // an IOException reaches get(): Unavailable, nothing kept
            kept = true
        } catch (_: GeneralSecurityException) {
            // Keystore busy or refusing while creating: nothing was written.
        } catch (_: IllegalArgumentException) {
            // A provider that returned an unexpected nonce size: nothing was written.
        } finally {
            if (!kept) fresh.fill(0) // also when get() handles an I/O or provider failure
        }
        return if (kept) fresh else null
    }

    private fun wrapCipher(key: SecretKey) = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }

    private fun deviceLocked() = App.instance.getSystemService(KeyguardManager::class.java)?.isDeviceLocked ?: true

    private fun keystoreKey(): SecretKey? =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(ALIAS, null) as? SecretKey

    private fun newKeystoreKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            // Android 12-14 cannot make such a key without a secure lock screen, and delete it when
            // the lock screen is removed (documented on this flag). deviceLocked() covers those.
            .apply { if (Build.VERSION.SDK_INT >= 35) setUnlockedDeviceRequired(true) }
            .build())
    }.generateKey()
}
