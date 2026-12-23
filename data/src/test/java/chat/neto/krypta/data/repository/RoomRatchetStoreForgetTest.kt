package chat.neto.krypta.data.repository

import chat.neto.krypta.data.dao.RatchetDao
import chat.neto.krypta.data.entity.RatchetSeenEntity
import chat.neto.krypta.data.entity.RatchetSessionEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/**
 * Lo que queda en la base al borrar un contacto (**E-12**). [RoomRatchetStore] de verdad sobre un
 * DAO que ejecuta en SQLite **las mismas cadenas** que van en los `@Query` de [RatchetDao].
 *
 * Dos cosas a la vez, y tiran en sentidos opuestos: las huellas de la época 0 tienen que sobrevivir
 * (esa época se rederiva del secreto compartido, que no cambia al volver a añadir al contacto) y el
 * contacto borrado no puede quedar nombrado en ninguna fila.
 */
class RoomRatchetStoreForgetTest {

    private lateinit var db: Connection
    private lateinit var store: RoomRatchetStore
    private val ana = "12D3KooWAna"
    private val luis = "12D3KooWLuis"

    @Before
    fun abrir() {
        db = DriverManager.getConnection("jdbc:sqlite::memory:")
        db.createStatement().use { st ->
            st.executeUpdate(
                "CREATE TABLE ratchet_seen (conversationId TEXT NOT NULL, digest TEXT NOT NULL, " +
                    "seenAt INTEGER NOT NULL, pinned INTEGER NOT NULL DEFAULT 0, " +
                    "PRIMARY KEY (conversationId, digest))",
            )
        }
        store = RoomRatchetStore(JdbcDao(db))
    }

    @After
    fun cerrar() = db.close()

    /** Las huellas, en SQLite con el SQL del DAO; las sesiones, que aquí no importan, en memoria. */
    private class JdbcDao(private val db: Connection) : RatchetDao {
        private val sessions = mutableMapOf<String, RatchetSessionEntity>()

        override suspend fun findSession(conversationId: String) = sessions[conversationId]
        override suspend fun upsertSession(session: RatchetSessionEntity) {
            sessions[session.conversationId] = session
        }
        override suspend fun deleteSession(conversationId: String) { sessions.remove(conversationId) }

        override suspend fun countSeen(conversationId: String, digest: String): Int =
            db.createStatement().use { st ->
                st.executeQuery(sql(RatchetDao.COUNT_SEEN_SQL, conversationId, digest)).use { it.next(); it.getInt(1) }
            }

        override suspend fun insertSeen(seen: RatchetSeenEntity) = run(
            "INSERT OR REPLACE INTO ratchet_seen VALUES " +
                "('${seen.conversationId}', '${seen.digest}', ${seen.seenAt}, ${if (seen.pinned) 1 else 0})",
        )

        override suspend fun keepPinned(conversationId: String) = run(sql(RatchetDao.KEEP_PINNED_SQL, conversationId))
        override suspend fun deleteSeen(conversationId: String) = run(sql(RatchetDao.DELETE_SEEN_SQL, conversationId))
        override suspend fun pruneSeen(conversationId: String, cutoff: Long, keep: Int) = run(
            sql(RatchetDao.PRUNE_SEEN_SQL, conversationId)
                .replace(":cutoff", "$cutoff").replace(":keep", "$keep"),
        )

        private fun sql(query: String, conversationId: String, digest: String = "") =
            query.replace(":conversationId", "'$conversationId'").replace(":digest", "'$digest'")

        private fun run(statement: String) {
            db.createStatement().use { it.executeUpdate(statement) }
        }
    }

    private fun filas(): List<Triple<String, String, Long>> = db.createStatement().use { st ->
        st.executeQuery("SELECT conversationId, digest, seenAt FROM ratchet_seen ORDER BY digest").use { rs ->
            buildList { while (rs.next()) add(Triple(rs.getString(1), rs.getString(2), rs.getLong(3))) }
        }
    }

    @Test
    fun `al borrar el contacto las huellas de la epoca 0 se siguen reconociendo`() = runTest {
        store.save(ana, byteArrayOf(1))
        store.markSeen(ana, "cero", at = 5_000, permanent = true)
        store.markSeen(ana, "normal", at = 6_000)

        store.deleteSession(ana)

        assertNull("la sesión se va", store.load(ana))
        assertTrue("reproducirlo tiene que salir como ya visto", store.seen(ana, "cero"))
        assertFalse("la normal no hace falta: su clave ya no existe", store.seen(ana, "normal"))
    }

    @Test
    fun `lo que queda no dice de quien era ni cuando llego`() = runTest {
        store.markSeen(ana, "cero", at = 5_000, permanent = true)
        store.markSeen(ana, "normal", at = 6_000)

        store.deleteSession(ana)

        assertEquals(listOf(Triple("", "cero", 0L)), filas())
    }

    @Test
    fun `borrar un contacto no toca las huellas de los demas`() = runTest {
        store.markSeen(ana, "cero-ana", at = 5_000, permanent = true)
        store.markSeen(luis, "cero-luis", at = 7_000, permanent = true)
        store.markSeen(luis, "normal-luis", at = 8_000)

        store.deleteSession(ana)

        assertEquals(
            listOf(
                Triple("", "cero-ana", 0L),
                Triple(luis, "cero-luis", 7_000L),
                Triple(luis, "normal-luis", 8_000L),
            ),
            filas(),
        )
    }

    /** Las huellas sin nombre son permanentes: aguantan más borrados y las podas de cualquiera. */
    @Test
    fun `aguantan volver a borrar y las podas que vengan`() = runTest {
        store.markSeen(ana, "primera", at = 5_000, permanent = true)
        store.deleteSession(ana)
        store.markSeen(ana, "segunda", at = 9_000, permanent = true)
        store.deleteSession(ana)

        val ahora = 90L * 24 * 60 * 60 * 1000
        repeat(700) { i -> store.markSeen(ana, "n$i", at = ahora + i) }

        assertTrue(store.seen(ana, "primera"))
        assertTrue(store.seen(ana, "segunda"))
    }

    /** Un proceso que muere siempre antes de las 64 inserciones también tiene que podar. */
    @Test
    fun `la primera insercion de cada proceso poda`() = runTest {
        repeat(600) { i -> store.markSeen(ana, "vieja$i", at = 1_000L + i) }
        val hoy = 90L * 24 * 60 * 60 * 1000
        RoomRatchetStore(JdbcDao(db)).markSeen(ana, "nueva", at = hoy)
        assertEquals("las 500 últimas", 500, filas().size)
    }
}
