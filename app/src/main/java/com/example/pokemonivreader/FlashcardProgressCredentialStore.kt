package com.example.pokemonivreader

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

/** Separate app/device purpose; token never enters a WebView, backup, or SharedPreferences. */
internal class FlashcardProgressCredentialStore(context: Context) : FlashcardProgressDevice.CredentialStore {
    private val file = AtomicFile(File(context.noBackupFilesDir, ALIAS))

    override fun load(): FlashcardProgressDevice.Credential? {
        val bytes = try {
            file.openRead().use { input ->
                val buffer = ByteArray(1025)
                var used = 0
                while (used < buffer.size) {
                    val read = input.read(buffer, used, buffer.size - used)
                    if (read < 0) break
                    used += read
                }
                buffer.copyOf(used)
            }
        } catch (_: FileNotFoundException) { return null }
        return try {
            require(bytes.size in 40..1024)
            val (iv, body) = bytes.toString(Charsets.US_ASCII).split('.', limit = 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            cipher.updateAAD(AAD)
            val json = JSONObject(cipher.doFinal(Base64.decode(body, Base64.NO_WRAP)).toString(Charsets.UTF_8))
            FlashcardProgressDevice.Credential(json.getString("connection"), json.getLong("expires_at"), json.getString("scope"))
        } catch (_: Exception) {
            // Re-pair after invalidated key or damaged ciphertext; local study data is separate.
            clear()
            null
        }
    }

    override fun save(credential: FlashcardProgressDevice.Credential) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(AAD)
        val payload = JSONObject().put("connection", credential.connection).put("expires_at", credential.expiresAt).put("scope", credential.scope)
        val sealed = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + "." +
            Base64.encodeToString(cipher.doFinal(payload.toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        val persisted = sealed.toByteArray(Charsets.US_ASCII)
        val out = file.startWrite()
        try {
            out.write(persisted)
            file.finishWrite(out)
        } catch (error: Exception) {
            file.failWrite(out)
            throw error
        }
        // Android's AtomicFile may log a replace failure rather than throw.
        val actual = load()
        check(actual != null && actual.connection == credential.connection &&
            actual.expiresAt == credential.expiresAt && actual.scope == credential.scope)
    }

    override fun clear() {
        file.delete()
        check(!file.baseFile.exists())
    }

    companion object {
        private const val ALIAS = "reader-flashcard-progress-v1"
        private val AAD = ALIAS.toByteArray(Charsets.US_ASCII)

        @Synchronized
        private fun key(): SecretKey {
            val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (keystore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build())
                generateKey()
            }
        }
    }
}
