package chat.neto.krypta.data

import chat.neto.krypta.data.dao.MessageDao
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/**
 * D-6 de `docs/AUDITORIA-2026-12-14.md`: un estado de mensaje que solo debe subir. Corre en la
 * JVM contra SQLite de verdad con **la misma cadena** del `@Query`, como `MessageWindowSqlTest`.
 */
class MessageStatusSqlTest {

    private lateinit var db: Connection

    @Before
    fun abrir() {
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        // El `createSql` de `messages` en data/schemas/…/10.json, tal cual.
        db.createStatement().use { st ->
            st.executeUpdate(
                "CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `conversationId` TEXT NOT NULL, " +
                    "`senderId` TEXT NOT NULL, `payload` BLOB NOT NULL, `encrypted` INTEGER NOT NULL DEFAULT 1, " +
                    "`timestamp` INTEGER NOT NULL, `status` TEXT NOT NULL, PRIMARY KEY(`id`))",
            )
        }
    }

    @After
    fun cerrar() = db.close()

    private fun insertar(id: String, status: String) =
        db.prepareStatement(
            "INSERT INTO messages (id, conversationId, senderId, payload, encrypted, timestamp, status) " +
                "VALUES (?, 'ana', 'self', ?, 0, 1, ?)",
        ).use {
            it.setString(1, id); it.setBytes(2, byteArrayOf(1)); it.setString(3, status); it.executeUpdate()
        }

    /** Ejecuta `UPDATE_STATUS_SQL` enlazando los parámetros con nombre en orden, como Room. */
    private fun cambiar(id: String, status: String) {
        val sql = MessageDao.UPDATE_STATUS_SQL
        val nombres = Regex(":(\\w+)").findAll(sql).map { it.groupValues[1] }.toList()
        val valores = mapOf("id" to id, "status" to status, "read" to "READ")
        db.prepareStatement(sql.replace(Regex(":\\w+"), "?")).use { st ->
            nombres.forEachIndexed { i, n -> st.setString(i + 1, valores.getValue(n)) }
            st.executeUpdate()
        }
    }

    private fun estado(id: String): String =
        db.prepareStatement("SELECT status FROM messages WHERE id = ?").use { st ->
            st.setString(1, id)
            st.executeQuery().use { rs -> rs.next(); rs.getString(1) }
        }

    @Test
    fun `el acuse de lectura que llega antes del envio no se pierde`() {
        insertar("m1", "PENDING")
        cambiar("m1", "READ") // el otro tenía el chat abierto: el acuse llega primero
        cambiar("m1", "SENT") // y luego vuelve el envío
        assertEquals("READ", estado("m1"))
        cambiar("m1", "FAILED") // ni un fallo tardío lo rebaja (ni lo manda a reintentar)
        assertEquals("READ", estado("m1"))
    }

    @Test
    fun `los demas cambios de estado siguen funcionando`() {
        insertar("m2", "PENDING")
        cambiar("m2", "SENT")
        assertEquals("SENT", estado("m2"))
        cambiar("m2", "FAILED")
        assertEquals("FAILED", estado("m2"))
        cambiar("m2", "PENDING") // reintento
        assertEquals("PENDING", estado("m2"))
        cambiar("m2", "READ")
        assertEquals("READ", estado("m2"))
    }
}
