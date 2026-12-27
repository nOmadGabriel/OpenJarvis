package app.assistente

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Guarda a chave do Gemini cifrada por uma chave que não sai do cofre do Android. */
class KeyVault(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("cofre", Context.MODE_PRIVATE)

    fun has() = prefs.contains(NAME)

    fun save(value: String) {
        val cipher = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, secret()) }
        val sealed = cipher.iv + cipher.doFinal(value.toByteArray())
        prefs.edit().putString(NAME, Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    /** Nulo se não há chave ou se o cofre do Android não a abre mais. */
    fun read(): String? = runCatching {
        val sealed = Base64.decode(prefs.getString(NAME, null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(MODE)
        cipher.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, sealed, 0, IV_SIZE))
        cipher.doFinal(sealed, IV_SIZE, sealed.size - IV_SIZE).decodeToString()
    }.getOrNull()

    fun clear() = prefs.edit().remove(NAME).apply()

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(NAME, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(spec) }.generateKey()
    }

    private companion object {
        const val NAME = "gemini"
        const val STORE = "AndroidKeyStore"
        const val MODE = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}
