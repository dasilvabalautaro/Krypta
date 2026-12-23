package chat.neto.krypta.data.repository

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import chat.neto.krypta.core.KeyExchange
import chat.neto.krypta.core.model.Message
import chat.neto.krypta.core.model.MessageStatus
import chat.neto.krypta.data.KryptaDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * E-10 de `docs/AUDITORIA-2026-12-18.md`: borrar un contacto es **una** transacción de Room que borra
 * sus mensajes, su fila y su sesión. Los dobles de la JVM no ven dos cosas: que `RatchetDao.forget`,
 * que ya es `@Transaction`, funciona anidada, y que si algo falla no queda nada a medias.
 *
 *     adb shell am instrument -w -e class chat.neto.krypta.data.repository.DeleteContactTransactionTest \
 *         chat.neto.krypta.data.test/androidx.test.runner.AndroidJUnitRunner
 */
@RunWith(AndroidJUnit4::class)
class DeleteContactTransactionTest {

    private lateinit var db: KryptaDatabase
    private lateinit var messages: RoomMessageRepository
    private lateinit var contacts: RoomContactRepository
    private lateinit var ratchets: RoomRatchetStore
    private val ana = "12D3KooWAna"

    @Before
    fun preparar() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext, KryptaDatabase::class.java,
        ).build()
        messages = RoomMessageRepository(db.messageDao(), db)
        contacts = RoomContactRepository(
            db.contactDao(),
            object : KeyExchange {
                override fun localPeerId() = "yo"
                override fun sharedSecretWith(peerId: String) = ByteArray(32)
                override fun forget(peerId: String) = Unit
                override fun identityStorage() = chat.neto.krypta.core.IdentityStorage(wrapped = true)
            },
        )
        ratchets = RoomRatchetStore(db.ratchetDao())
        db.contactDao().upsert(ana, "Ana", ana, ByteArray(0), false, false, 4, 4)
        messages.save(
            Message(
                id = "m1", conversationId = ana, senderId = ana, payload = byteArrayOf(1),
                timestamp = 1L, status = MessageStatus.DELIVERED,
            ),
        )
        ratchets.save(ana, byteArrayOf(1))
        ratchets.markSeen(ana, "cero", at = 5L, permanent = true)
    }

    @After
    fun cerrar() = db.close()

    private suspend fun borrar(alFinal: () -> Unit = {}) = RoomTransactionRunner(db).inTransaction {
        messages.deleteConversation(ana)
        contacts.delete(ana)
        ratchets.deleteSession(ana)
        alFinal()
    }

    @Test
    fun seVaTodoMenosLaHuellaDeLaEpocaCero() = runBlocking {
        borrar()
        assertNull(messages.findById("m1"))
        assertNull(contacts.findById(ana))
        assertNull(ratchets.load(ana))
        assertTrue(ratchets.seen(ana, "cero"))
        assertEquals(1, db.ratchetDao().countSeen("", "cero"))
    }

    @Test
    fun siFallaNoQuedaAMedias() = runBlocking {
        assertTrue(runCatching { borrar { error("el proceso muere") } }.isFailure)
        assertNotNull(messages.findById("m1"))
        assertNotNull(contacts.findById(ana))
        assertNotNull(ratchets.load(ana))
        assertEquals("la huella sigue siendo suya", 0, db.ratchetDao().countSeen("", "cero"))
    }
}
