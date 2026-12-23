package chat.neto.krypta.data.dao

import androidx.room.Dao
import androidx.room.Query
import chat.neto.krypta.data.entity.ContactEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ContactDao {

    @Query("SELECT * FROM contacts ORDER BY displayName")
    fun observeAll(): Flow<List<ContactEntity>>

    /**
     * Alta o sustitución del contacto **sin bajar nunca `peerProtocol` ni `announcedProtocol`** y
     * sin tocar la cuenta del anuncio (el contrato está en `ContactRepository.upsert`).
     *
     * Sustituye al `@Insert(onConflict = REPLACE)` de antes, que escribía la fila tal como
     * llegara: verificar o bloquear desde una copia leída antes de que llegara el anuncio del
     * contacto lo devolvía a v1, y como el anuncio sale una sola vez por versión, para siempre
     * (hallazgo H-2 de `docs/REVISION-protocolo-2026-09-14.md`). Va en una sola sentencia para
     * que no haya ventana entre leer la versión guardada y escribir la nueva.
     */
    @Query(UPSERT_SQL)
    suspend fun upsert(
        id: String,
        displayName: String,
        peerId: String,
        publicKey: ByteArray,
        verified: Boolean,
        blocked: Boolean,
        peerProtocol: Int,
        announcedProtocol: Int,
    )

    /** Sube `peerProtocol` si [protocol] es mayor; no toca nada más. */
    @Query(RAISE_PEER_PROTOCOL_SQL)
    suspend fun raisePeerProtocol(id: String, protocol: Int)

    /** Solo `verified` (O-3): verificar desde una copia vieja no debe reescribir nada más. */
    @Query(SET_VERIFIED_SQL)
    suspend fun setVerified(id: String, verified: Boolean)

    /** Solo `blocked` (O-3). */
    @Query(SET_BLOCKED_SQL)
    suspend fun setBlocked(id: String, blocked: Boolean)

    /** Sube `announcedProtocol` si [protocol] es mayor y cuenta el intento; nada más (O-3, E-13). */
    @Query(MARK_ANNOUNCED_SQL)
    suspend fun markAnnounced(id: String, protocol: Int, at: Long)

    /** Lo que el contacto dice tener apuntado de nosotros, suba o baje (E-13). */
    @Query(REPORT_CONFIRMED_SQL)
    suspend fun reportConfirmed(id: String, protocol: Int, at: Long)

    /** Sube `confirmedProtocol` si [protocol] es mayor (E-13). */
    @Query(RAISE_CONFIRMED_SQL)
    suspend fun raiseConfirmed(id: String, protocol: Int)

    /** Pone a cero lo confirmado por **todos** los contactos: cambia nuestra identidad (E-13). */
    @Query(FORGET_CONFIRMATIONS_SQL)
    suspend fun forgetConfirmations()

    @Query("SELECT * FROM contacts WHERE id = :id")
    suspend fun findById(id: String): ContactEntity?

    @Query("SELECT * FROM contacts WHERE peerId = :peerId LIMIT 1")
    suspend fun findByPeerId(peerId: String): ContactEntity?

    @Query("DELETE FROM contacts WHERE id = :id")
    suspend fun delete(id: String)

    companion object {
        /**
         * El SQL del alta, en una constante para que el test de la JVM (`ContactUpsertSqlTest`)
         * ejecute **la misma cadena** que se envía (el patrón de `RatchetDao.PRUNE_SEEN_SQL`).
         * Las subconsultas se evalúan antes de que `REPLACE` borre la fila vieja, así que leen lo
         * que había. Las tres últimas columnas no son parámetros a propósito: una copia vieja del
         * contacto no puede ni dar por confirmado un anuncio ni reiniciar su espera.
         */
        const val UPSERT_SQL =
            "INSERT OR REPLACE INTO contacts " +
                "(id, displayName, peerId, publicKey, verified, blocked, peerProtocol, announcedProtocol, " +
                "confirmedProtocol, announcedAt, announceAttempts) " +
                "VALUES (:id, :displayName, :peerId, :publicKey, :verified, :blocked, " +
                "MAX(:peerProtocol, IFNULL((SELECT peerProtocol FROM contacts WHERE id = :id), 0)), " +
                "MAX(:announcedProtocol, IFNULL((SELECT announcedProtocol FROM contacts WHERE id = :id), 0)), " +
                "IFNULL((SELECT confirmedProtocol FROM contacts WHERE id = :id), 0), " +
                "IFNULL((SELECT announcedAt FROM contacts WHERE id = :id), 0), " +
                "IFNULL((SELECT announceAttempts FROM contacts WHERE id = :id), 0))"

        const val RAISE_PEER_PROTOCOL_SQL =
            "UPDATE contacts SET peerProtocol = MAX(peerProtocol, :protocol) WHERE id = :id"

        const val SET_VERIFIED_SQL = "UPDATE contacts SET verified = :verified WHERE id = :id"

        const val SET_BLOCKED_SQL = "UPDATE contacts SET blocked = :blocked WHERE id = :id"

        const val MARK_ANNOUNCED_SQL =
            "UPDATE contacts SET " +
                "announceAttempts = CASE WHEN announcedProtocol < :protocol THEN 1 ELSE announceAttempts + 1 END, " +
                "announcedProtocol = MAX(announcedProtocol, :protocol), announcedAt = :at WHERE id = :id"

        // En un UPDATE, SQLite lee siempre los valores de antes: el orden de las columnas da igual.
        const val REPORT_CONFIRMED_SQL =
            "UPDATE contacts SET " +
                "announceAttempts = CASE WHEN :protocol < confirmedProtocol THEN 1 ELSE announceAttempts END, " +
                "announcedAt = CASE WHEN :protocol < confirmedProtocol THEN :at ELSE announcedAt END, " +
                "confirmedProtocol = :protocol WHERE id = :id"

        const val RAISE_CONFIRMED_SQL =
            "UPDATE contacts SET confirmedProtocol = MAX(confirmedProtocol, :protocol) WHERE id = :id"

        const val FORGET_CONFIRMATIONS_SQL =
            "UPDATE contacts SET confirmedProtocol = 0, announcedAt = 0, announceAttempts = 0"
    }
}
