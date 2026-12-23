package chat.neto.krypta.core

/**
 * Cifrado autenticado extremo a extremo de los payloads. La clave de sesión se deriva del
 * `sharedSecret` del contacto (ver [model.Contact]); la infraestructura (relay, buzón,
 * wake) nunca ve texto plano. La implementación concreta se inyecta vía Hilt.
 */
interface MessageCipher {

    /** Cifra [plaintext] para el contacto cuyo secreto compartido es [sharedSecret]. */
    fun encrypt(sharedSecret: ByteArray, plaintext: ByteArray): ByteArray

    /**
     * Descifra [ciphertext]. Lanza si la autenticación falla (manipulación o clave
     * incorrecta) — el dato no debe usarse en ese caso.
     */
    fun decrypt(sharedSecret: ByteArray, ciphertext: ByteArray): ByteArray

    /**
     * Lo mismo que [encrypt] y [decrypt] con [secret], derivando la clave **una sola vez**: para lo
     * que cifra muchas veces seguidas con un secreto que después debe desaparecer, como una llamada.
     * No guarda [secret], así que quien lo creó puede borrarlo al volver.
     */
    fun session(secret: ByteArray): CipherSession
}

/**
 * Cifrado con una clave que vive lo que esta sesión. Después de [close] no la guarda nadie y las dos
 * operaciones **lanzan**: quien aún estuviera enviando se para, en vez de seguir con otra clave.
 */
interface CipherSession : AutoCloseable {
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray): ByteArray
    override fun close()
}
