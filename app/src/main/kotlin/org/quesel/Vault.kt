package org.quesel

import android.content.Context
import android.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

/**
 * API credentials sealed with a non-exportable AES-256-GCM key in the Android Keystore
 * (hardware-backed where available). Only ciphertext touches disk, in a private prefs file
 * that is excluded from settings export and from backups. Each value is bound to its name
 * (GCM associated data), so a ciphertext copied into another name's slot does not open.
 */
object Vault {
    private const val FILE = "vault"

    /** Format of values written since names were bound; older values have no prefix and no binding. */
    private const val V2 = "v2:"
    private const val IV = 12
    private const val TAG = 16

    private fun prefs(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun put(c: Context, name: String, secret: String?) {
        // Answers cached under the old or removed key must not stand in for it: clear before and after the write commits.
        clearAnswers()
        if (secret.isNullOrBlank()) { prefs(c).edit().remove(name).apply(); clearAnswers(); return }
        val cipher = VaultKey.encryptCipher().apply { updateAAD(aad(name)) }
        // The String itself cannot be wiped; the byte copy made here can.
        val plain = secret.trim().toByteArray()
        val ct = try { cipher.doFinal(plain) } finally { plain.fill(0) }
        val blob = V2 + Base64.encodeToString(cipher.iv + ct, Base64.NO_WRAP)
        prefs(c).edit().putString(name, blob).apply()
        clearAnswers()
    }

    private fun clearAnswers() { org.quesel.net.Net.clearCache(); org.quesel.net.CloudOcr.clearCache() }

    /**
     * The secret, or null when there is none or it does not open (the Keystore key was reset, or
     * the value was changed or moved): the caller then asks for the key again. An unbound value
     * from before is rewritten bound on its first read.
     */
    fun get(c: Context, name: String): String? {
        val blob = prefs(c).getString(name, null) ?: return null
        val bound = blob.startsWith(V2)
        val opened = runSafely {
            val raw = Base64.decode(blob.removePrefix(V2), Base64.NO_WRAP)
            if (raw.size < IV + TAG) throw javax.crypto.AEADBadTagException("value too short")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, VaultKey.key(), GCMParameterSpec(TAG * 8, raw, 0, IV))
            if (bound) cipher.updateAAD(aad(name))
            val plain = cipher.doFinal(raw, IV, raw.size - IV)
            try { String(plain) } finally { plain.fill(0) }
        }.onFailure { if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "vault value $name does not open: ${it.javaClass.simpleName}") }
        val failure = opened.exceptionOrNull()
        // A value that can never open again (lost key, wrong tag) is removed, so has() stops
        // saying a key is stored and the settings ask for it again. Other failures keep it.
        // A wrong tag is not a passing state here: unlike the history key, this key has no
        // lock-screen or authentication binding, so a tag that fails means the key was replaced
        // (an alias lost and generated again) or the value was changed, and it never opens later.
        if (failure != null && (VaultKey.lost(failure) || failure is javax.crypto.AEADBadTagException)) {
            if (VaultKey.lost(failure)) VaultKey.drop()
            prefs(c).edit().remove(name).apply()
        }
        val secret = opened.getOrNull()
        if (secret != null && !bound) put(c, name, secret)
        return secret
    }

    private fun aad(name: String) = "quesel-vault:$name".toByteArray()

    fun has(c: Context, name: String) = prefs(c).contains(name)

    /** The names of the stored secrets (no value is opened): for removing ones nothing refers to any more. */
    fun names(c: Context): Set<String> = prefs(c).all.keys.toSet()
}
