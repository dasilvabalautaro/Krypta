package chat.neto.krypta.core

/**
 * Acuerdo de claves basado en la identidad libp2p. El secreto compartido con un contacto
 * se deriva por ECDH (X25519) entre nuestra clave privada y la pública del contacto, que
 * va embebida en su PeerID — por eso para dar de alta a alguien basta con su PeerID.
 */
interface KeyExchange {
    /** PeerID de este dispositivo (identidad pública a compartir). */
    fun localPeerId(): String

    /** Secreto compartido (32 B) con el contacto identificado por [peerId]. */
    fun sharedSecretWith(peerId: String): ByteArray

    /**
     * Olvida lo que se tuviera en memoria de [peerId], porque el usuario lo ha borrado (E-5). Si se
     * vuelve a pedir su secreto, se deriva otra vez y es el mismo.
     */
    fun forget(peerId: String)

    /**
     * Cómo está guardada nuestra identidad. Lanza si está guardada y no se puede abrir.
     *
     * Sin cuerpo por defecto a propósito: una implementación que lo olvidara diría que todo va
     * bien, que es justo lo que E-4 vino a corregir.
     */
    fun identityStorage(): IdentityStorage
}
