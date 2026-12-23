package chat.neto.krypta.p2p

import chat.neto.krypta.core.KeyExchange
import chat.neto.krypta.core.RatchetStore
import chat.neto.krypta.core.TransactionRunner
import chat.neto.krypta.core.model.Contact
import chat.neto.krypta.core.repository.ContactRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** Almacén de ratchet en memoria, con la misma semántica que el de Room. */
class FakeRatchetStore : RatchetStore {
    val sessions = mutableMapOf<String, ByteArray>()
    val seen = mutableSetOf<Pair<String, String>>()

    /** Las huellas que se marcaron como permanentes (época 0). */
    val permanent = mutableSetOf<Pair<String, String>>()

    override suspend fun load(conversationId: String) = sessions[conversationId]
    /** Hace fallar el **siguiente** guardado: el proceso muere, o el disco se llena, sin confirmar. */
    var failNextSave = false

    override suspend fun save(conversationId: String, state: ByteArray) {
        if (failNextSave) { failNextSave = false; error("Room: transacción sin confirmar") }
        sessions[conversationId] = state
    }

    override suspend fun deleteSession(conversationId: String) {
        sessions.remove(conversationId)
        // Las permanentes pasan al cajón sin nombre, como `RatchetDao.KEEP_PINNED_SQL`.
        val fijadas = permanent.filter { it.first == conversationId }.map { "" to it.second }
        seen.removeAll { it.first == conversationId }
        permanent.removeAll { it.first == conversationId }
        seen += fijadas
        permanent += fijadas
    }

    /** Se ejecuta con el cerrojo de la conversación ya cogido: para cruzar otra operación ahí. */
    var duringSeen: (suspend () -> Unit)? = null

    override suspend fun seen(conversationId: String, digest: String): Boolean {
        duringSeen?.also { duringSeen = null }?.invoke()
        return (conversationId to digest) in seen || ("" to digest) in seen
    }

    override suspend fun markSeen(conversationId: String, digest: String, at: Long, permanent: Boolean) {
        seen += conversationId to digest
        if (permanent) this.permanent += conversationId to digest
    }
}

/**
 * Transacción de mentira con la propiedad que importa: si el bloque lanza, **deshace lo
 * escrito**. Sin eso, los tests del rollback pasarían por accidente.
 */
class RollbackTransactionRunner(private val store: FakeRatchetStore) : TransactionRunner {
    override suspend fun <T> inTransaction(block: suspend () -> T): T {
        val sessions = store.sessions.toMap()
        val seen = store.seen.toSet()
        val permanent = store.permanent.toSet()
        return runCatching { block() }.getOrElse {
            store.sessions.clear(); store.sessions.putAll(sessions)
            store.seen.clear(); store.seen.addAll(seen)
            store.permanent.clear(); store.permanent.addAll(permanent)
            throw it
        }
    }
}

/** Contactos para los tests que no los miran: existe cualquiera por el que se pregunte. */
object EverybodyKnown : ContactRepository {
    override suspend fun findById(id: String) = Contact(id = id, displayName = id, peerId = id, publicKey = ByteArray(0), sharedSecret = null)
    override suspend fun findByPeerId(peerId: String) = findById(peerId)
    override fun observeAll(): Flow<List<Contact>> = emptyFlow()
    override suspend fun upsert(contact: Contact) = Unit
    override suspend fun delete(id: String) = Unit
    override suspend fun setVerified(id: String, verified: Boolean) = Unit
    override suspend fun setBlocked(id: String, blocked: Boolean) = Unit
    override suspend fun markAnnounced(id: String, protocol: Int, at: Long) = Unit
    override suspend fun reportConfirmed(id: String, protocol: Int, at: Long) = Unit
    override suspend fun raiseConfirmed(id: String, protocol: Int) = Unit
    override suspend fun forgetConfirmations() = Unit
}

/** [RatchetSessions] listo para un test, con X25519 del JDK y almacén en memoria. */
fun testSessions(
    keyExchange: KeyExchange,
    store: FakeRatchetStore = FakeRatchetStore(),
    contacts: ContactRepository = EverybodyKnown,
): RatchetSessions = RatchetSessions(
    ratchet = Ratchet(JdkCurve25519()),
    store = store,
    transactions = RollbackTransactionRunner(store),
    keyExchange = keyExchange,
    contacts = contacts,
)
