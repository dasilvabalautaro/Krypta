package chat.neto.krypta.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import chat.neto.krypta.core.model.MessageStatus
import chat.neto.krypta.data.entity.MessageEntity
import kotlinx.coroutines.flow.Flow

/** Recuento de mensajes entrantes sin ver de una conversación (badge de no leídos). */
data class UnreadCountRow(val conversationId: String, val count: Int)

@Dao
interface MessageDao {

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC")
    fun observeConversation(conversationId: String): Flow<List<MessageEntity>>

    // Ventana de los [limit] más recientes, en orden cronológico (lo que pinta el chat; O-9).
    @Query(OBSERVE_RECENT_SQL)
    fun observeRecent(conversationId: String, limit: Int): Flow<List<MessageEntity>>

    // Cuántos mensajes hay desde [id] hasta el final: el tamaño de ventana que lo incluye.
    @Query(COUNT_SINCE_SQL)
    suspend fun countSince(conversationId: String, id: String): Int

    // GROUP BY + MAX(timestamp): SQLite garantiza que las columnas sueltas salen de la
    // fila que da el máximo → el mensaje más reciente de cada conversación.
    @Query(
        "SELECT id, conversationId, senderId, payload, encrypted, MAX(timestamp) AS timestamp, status " +
            "FROM messages GROUP BY conversationId"
    )
    fun observeLastMessages(): Flow<List<MessageEntity>>

    // Entrante ⇔ senderId = conversationId (los salientes llevan senderId = "self").
    @Query(
        "SELECT conversationId, COUNT(*) AS count FROM messages " +
            "WHERE senderId = conversationId AND status = :status GROUP BY conversationId"
    )
    fun observeUnreadCounts(status: MessageStatus): Flow<List<UnreadCountRow>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: MessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(messages: List<MessageEntity>)

    // Conversión del historial: filas que aún guardan ciphertext de la clave estática.
    @Query("SELECT * FROM messages WHERE encrypted = 1 LIMIT :limit OFFSET :offset")
    suspend fun findEncrypted(limit: Int, offset: Int): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun findById(id: String): MessageEntity?

    // Reconciliación: los FALLIDOS más recientes primero, para reintentarlos al reconectar.
    @Query("SELECT * FROM messages WHERE status = :status ORDER BY timestamp DESC LIMIT :limit")
    suspend fun findByStatus(status: MessageStatus, limit: Int): List<MessageEntity>

    // Un READ no se rebaja nunca (D-6): ver UPDATE_STATUS_SQL.
    @Query(UPDATE_STATUS_SQL)
    suspend fun updateStatus(id: String, status: MessageStatus, read: MessageStatus)

    @Query(
        "UPDATE messages SET status = :read " +
            "WHERE conversationId = :conversationId AND senderId = :conversationId AND status != :read"
    )
    suspend fun markIncomingRead(conversationId: String, read: MessageStatus)

    // Ids de los entrantes aún sin leer: los que hay que acusar al abrir el chat.
    @Query(
        "SELECT id FROM messages " +
            "WHERE conversationId = :conversationId AND senderId = :conversationId AND status = :delivered"
    )
    suspend fun unreadIncomingIds(conversationId: String, delivered: MessageStatus): List<String>

    // Acuse recibido: los salientes citados pasan a READ, solo los de esa conversación.
    @Query(
        "UPDATE messages SET status = :read " +
            "WHERE conversationId = :conversationId AND senderId = :senderId " +
            "AND status != :read AND id IN (:ids)"
    )
    suspend fun markReadByIds(conversationId: String, senderId: String, ids: List<String>, read: MessageStatus)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteConversation(conversationId: String)

    companion object {
        // En constantes para que `MessageWindowSqlTest` ejecute en la JVM las mismas cadenas.
        const val OBSERVE_RECENT_SQL =
            "SELECT * FROM (SELECT * FROM messages WHERE conversationId = :conversationId " +
                "ORDER BY timestamp DESC LIMIT :limit) ORDER BY timestamp ASC"

        /**
         * Cambia el estado de un mensaje **salvo que ya esté leído** (D-6 de
         * docs/AUDITORIA-2026-12-14.md). El acuse de lectura puede llegar antes de que el envío
         * vuelva: el SENT que escribía `Outbox` después devolvía el ✓✓ a ✓, y un FAILED lo
         * reenviaba. READ es el último estado de un saliente; como `peerProtocol` (H-2), solo
         * sube. `MessageStatusSqlTest` corre esta cadena en la JVM.
         */
        const val UPDATE_STATUS_SQL =
            "UPDATE messages SET status = :status WHERE id = :id AND status != :read"

        const val COUNT_SINCE_SQL =
            "SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId AND timestamp >= " +
                "(SELECT timestamp FROM messages WHERE id = :id AND conversationId = :conversationId)"
    }
}
