package chat.neto.krypta.p2p

import chat.neto.krypta.core.CipherSession
import chat.neto.krypta.core.MessageCipher
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * AEAD con AES-256-GCM. La clave de sesión (32 bytes) se deriva del secreto compartido con
 * `HKDF(sharedSecret, info="krypta-msg-key-v1")`. Cada mensaje usa un nonce aleatorio de
 * 12 bytes que se antepone al texto cifrado: `salida = nonce(12) || ciphertext+tag(16)`.
 *
 * Esto es la v1, sin secreto hacia adelante: la clave sale del secreto estático. Con quien habla v2 o
 * más, los mensajes van por el ratchet ([Ratchet]).
 *
 * **No guarda claves.** Hubo una caché de 64, de cuando el historial se descifraba al pintarlo; ya no
 * hacía falta y retenía la clave de cada llamada mucho después de colgar (E-21). Quien cifre muchas
 * veces con el mismo secreto usa [session].
 */
@Singleton
class AesGcmMessageCipher @Inject constructor() : MessageCipher {

    private val random = SecureRandom()

    override fun encrypt(sharedSecret: ByteArray, plaintext: ByteArray): ByteArray =
        session(sharedSecret).use { it.encrypt(plaintext) }

    override fun decrypt(sharedSecret: ByteArray, ciphertext: ByteArray): ByteArray =
        session(sharedSecret).use { it.decrypt(ciphertext) }

    override fun session(secret: ByteArray): CipherSession {
        val key = Hkdf.derive(
            ikm = secret,
            salt = ByteArray(0),
            info = "krypta-msg-key-v1".toByteArray(Charsets.UTF_8),
            length = KEY_BYTES,
        )
        return Session(SecretKeySpec(key, "AES"))
    }

    private inner class Session(key: SecretKeySpec) : CipherSession {
        @Volatile
        private var key: SecretKeySpec? = key

        override fun encrypt(plaintext: ByteArray): ByteArray {
            val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
            return nonce + aes(Cipher.ENCRYPT_MODE, nonce).doFinal(plaintext)
        }

        override fun decrypt(ciphertext: ByteArray): ByteArray {
            require(ciphertext.size > NONCE_BYTES) { "ciphertext too short" }
            val nonce = ciphertext.copyOfRange(0, NONCE_BYTES)
            return aes(Cipher.DECRYPT_MODE, nonce).doFinal(ciphertext, NONCE_BYTES, ciphertext.size - NONCE_BYTES)
        }

        private fun aes(mode: Int, nonce: ByteArray): Cipher {
            val k = checkNotNull(key) { "sesión de cifrado cerrada" }
            return Cipher.getInstance(TRANSFORMATION).apply { init(mode, k, GCMParameterSpec(TAG_BITS, nonce)) }
        }

        override fun close() {
            key = null
        }
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BYTES = 32
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128
    }
}
