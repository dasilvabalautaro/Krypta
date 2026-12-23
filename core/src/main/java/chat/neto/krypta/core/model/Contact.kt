package chat.neto.krypta.core.model

/**
 * Contacto. `sharedSecret` es la semilla del rendezvous diario (HKDF(sharedSecret, fecha)) y
 * de la clave de cifrado E2EE; es null mientras no se haya podido derivar. **No se guarda en
 * disco**: se deriva por ECDH de nuestra identidad y del PeerID del contacto cada vez que se
 * lee el contacto, porque persistirlo hacía que la base de datos por sí sola abriera todo el
 * historial. `peerId` es la identidad libp2p del
 * contacto (a quién dirigir los streams). `verified` = el usuario cotejó el número de
 * seguridad fuera de banda (anti-MITM). `blocked` = el usuario lo bloqueó: no se anuncia su
 * rendezvous, lo que llegue de él se descarta sin persistir ni avisar, y no se le envía nada.
 */
data class Contact(
    val id: String,
    val displayName: String,
    val peerId: String,
    val publicKey: ByteArray,
    val sharedSecret: ByteArray?,
    val verified: Boolean = false,
    val blocked: Boolean = false,
    /**
     * Versión de protocolo que el contacto **ha anunciado** (0 = aún no ha dicho nada, o su
     * cliente es anterior al anuncio). Es lo que permite encender el ratchet contacto a
     * contacto en vez de esperar a que todo el mundo actualice.
     */
    val peerProtocol: Int = 0,
    /** Versión que ya le hemos anunciado nosotros: que **salió**, no que le llegara. */
    val announcedProtocol: Int = 0,
    /**
     * Versión nuestra que el contacto **ha demostrado conocer** (E-13): la que dice tener apuntada
     * en su anuncio, o la que prueba un sobre suyo de ratchet. Mientras no llegue a la que hablamos,
     * el anuncio se repite con espera creciente; `announcedAt` y `announceAttempts` llevan la cuenta.
     */
    val confirmedProtocol: Int = 0,
    /** Cuándo salió el último anuncio (ms, 0 = nunca). */
    val announcedAt: Long = 0,
    /** Cuántas veces ha salido el anuncio de `announcedProtocol` sin que lo confirme. */
    val announceAttempts: Int = 0,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Contact) return false
        return id == other.id &&
            displayName == other.displayName &&
            peerId == other.peerId &&
            publicKey.contentEquals(other.publicKey) &&
            (sharedSecret?.contentEquals(other.sharedSecret) ?: (other.sharedSecret == null)) &&
            verified == other.verified &&
            blocked == other.blocked &&
            peerProtocol == other.peerProtocol &&
            announcedProtocol == other.announcedProtocol &&
            confirmedProtocol == other.confirmedProtocol &&
            announcedAt == other.announcedAt &&
            announceAttempts == other.announceAttempts
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + displayName.hashCode()
        result = 31 * result + peerId.hashCode()
        result = 31 * result + publicKey.contentHashCode()
        result = 31 * result + (sharedSecret?.contentHashCode() ?: 0)
        result = 31 * result + verified.hashCode()
        result = 31 * result + blocked.hashCode()
        result = 31 * result + peerProtocol
        result = 31 * result + announcedProtocol
        result = 31 * result + confirmedProtocol
        result = 31 * result + announcedAt.hashCode()
        result = 31 * result + announceAttempts
        return result
    }

    /**
     * Sin `sharedSecret`, del que sale todo lo cifrado con este contacto: un `data class` imprime el
     * contenido de sus `ByteArray`, y bastaba con meter un contacto en una línea de registro.
     */
    override fun toString(): String =
        "Contact(id=$id, verified=$verified, blocked=$blocked, peerProtocol=$peerProtocol, " +
            "announcedProtocol=$announcedProtocol, confirmedProtocol=$confirmedProtocol)"
}
