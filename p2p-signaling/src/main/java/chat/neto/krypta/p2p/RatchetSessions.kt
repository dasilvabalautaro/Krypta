package chat.neto.krypta.p2p

import chat.neto.krypta.core.KeyExchange
import chat.neto.krypta.core.RatchetStore
import chat.neto.krypta.core.TransactionRunner
import chat.neto.krypta.core.model.Contact
import chat.neto.krypta.core.repository.ContactRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** El contacto se borró mientras se le enviaba o se recibía algo suyo: no se ha guardado nada. */
class ContactGoneException(id: String) : Exception("el contacto ${short(id)} ya no está")

/**
 * Une el [Ratchet] (que no guarda nada) con su almacén, y **es el sitio donde viven las dos
 * garantías** de las que depende que el ratchet sea seguro en un móvil de verdad:
 *
 * 1. **Atomicidad** (§4.2 del diseño): descifrar consume la clave del mensaje, así que si el
 *    estado quedara guardado y el mensaje no, la reentrega del buzón ya no se podría abrir y el
 *    mensaje se perdería para siempre — la misma familia de fallo que costó las notas de voz del
 *    5 de julio. Por eso [receive] y [send] no devuelven el texto para que el llamante lo guarde
 *    por su cuenta: **reciben el guardado como lambda** y lo ejecutan dentro de la misma
 *    transacción que el avance del ratchet.
 * 2. **Exclusión por conversación** (hallazgo H-0 de `docs/REVISION-protocolo-2026-09-14.md`).
 *    Leer el estado, cifrar y guardar el avanzado son tres pasos, y leer suspende. Sin cerrojo,
 *    dos operaciones sobre la misma conversación que se crucen —el acuse de lectura al abrir un
 *    chat mientras el buzón entrega, un texto mientras sale un archivo, una señal de llamada, un
 *    reengache— parten **del mismo estado** y cifran con **la misma clave de mensaje y el mismo
 *    nonce de AES-GCM**: la forma clásica de romper del todo un cifrado autenticado (expone el
 *    XOR de los dos textos y permite falsificar), y además el receptor descarta el segundo por
 *    clave gastada. Una recepción cruzada con un envío hacía lo mismo por otro camino: guardaba
 *    su estado encima del del envío y **devolvía el contador hacia atrás**. Lo encontró la
 *    revisión del protocolo; los tests de propiedades no podían, porque son secuenciales.
 *
 * Y desde el 23 dic 2026 (E-10 de `docs/AUDITORIA-2026-12-18.md`), una tercera: **borrar un contacto
 * pasa por el mismo cerrojo**, y nada se guarda de quien ya no está. Todo lo que envía o recibe trabaja
 * con una copia del contacto leída antes; sin esto, lo que se cruzaba con el borrado dejaba mensajes sin
 * contacto y una sesión con el PeerID de alguien a quien el usuario acababa de borrar.
 */
@Singleton
class RatchetSessions @Inject constructor(
    private val ratchet: Ratchet,
    private val store: RatchetStore,
    private val transactions: TransactionRunner,
    private val keyExchange: KeyExchange,
    private val contacts: ContactRepository,
) {

    /**
     * Un cerrojo por conversación. No es reentrante, y no hace falta: nada de lo que se ejecuta
     * dentro (los `persist` de [ChatService]) espera a otra operación del ratchet; lo que envía
     * como reacción a lo recibido —reengaches, anuncios— va **lanzado**, y espera su turno.
     */
    private val locks = ConcurrentHashMap<String, Mutex>()

    private fun lockFor(conversationId: String): Mutex = locks.computeIfAbsent(conversationId) { Mutex() }

    /** Con el cerrojo de [contact] y la seguridad de que sigue existiendo mientras dure [block]. */
    private suspend fun <T> locked(contact: Contact, block: suspend () -> T): T = lockFor(contact.id).withLock {
        if (contacts.findById(contact.id) == null) throw ContactGoneException(contact.id)
        block()
    }

    /**
     * Guarda algo de [contact] que no pasa por el ratchet (la clave estática, una fila local) en una
     * transacción, si sigue existiendo. Lanza [ContactGoneException] si no.
     */
    suspend fun <T> persist(contact: Contact, block: suspend () -> T): T =
        locked(contact) { transactions.inTransaction(block) }

    /**
     * Como [persist], para un sobre [wire] que abrió con la **clave estática**: lo guarda una vez y apunta
     * su huella en la misma transacción. Esa clave no cambia nunca, así que quien guardara el sobre podía
     * volver a entregarlo en cuanto su id saliera del historial, con solo vaciar el chat (E-14 de
     * `docs/AUDITORIA-2026-12-18.md`). Por lo mismo la huella no se poda, igual que en la época 0.
     */
    suspend fun <T> receiveStatic(contact: Contact, wire: ByteArray, persist: suspend () -> T): Received<T> =
        locked(contact) {
            val digest = digestOf(wire)
            if (store.seen(contact.id, digest)) return@locked Received.Duplicate
            transactions.inTransaction {
                val value = persist()
                store.markSeen(contact.id, digest, System.currentTimeMillis(), permanent = true)
                Received.Opened(value)
            }
        }

    /** Sin que entre ni salga nada de [contact] mientras tanto (vaciar el chat). */
    suspend fun <T> exclusive(contact: Contact, block: suspend () -> T): T = lockFor(contact.id).withLock { block() }

    /** Resultado de [receive]: o se abrió, o era una reentrega que ya se procesó. */
    sealed interface Received<out T> {
        data class Opened<T>(val value: T) : Received<T>

        /**
         * Ciphertext ya visto. El buzón reentrega lo que no se acusa, y su clave ya está
         * borrada: hay que reconocerlo aquí y **acusarlo** en el nodo, no tratarlo como basura.
         */
        data object Duplicate : Received<Nothing>
    }

    /**
     * Cifra [plaintext] para [contact] y persiste con [persist] (que recibe el ciphertext ya
     * listo para la red) en la misma transacción que el avance del ratchet.
     *
     * [pad] rellena el texto en claro por tramos para que su tamaño no delate qué es (ver
     * [Padding]); al recibir no hace falta decirlo, porque lo dice la cabecera del mensaje.
     */
    suspend fun <T> send(
        contact: Contact,
        plaintext: ByteArray,
        pad: Boolean = false,
        v4: Boolean = false,
        persist: suspend (ciphertext: ByteArray) -> T,
    ): T = locked(contact) {
        val sealed = ratchet.encrypt(stateFor(contact, v4), plaintext, pad, v4)
        transactions.inTransaction {
            val value = persist(sealed.ciphertext)
            store.save(contact.id, sealed.state.encode())
            value
        }
    }

    /**
     * Descifra [wire] de [contact] y persiste con [persist] (que recibe el texto en claro) en la
     * misma transacción que el avance del ratchet. Lanza [RatchetException] si no se puede
     * abrir; en ese caso no se ha guardado nada y el mensaje se puede volver a intentar.
     *
     * [alongside] corre después de [persist] **en la misma transacción**: es para lo que hay que apuntar
     * por haber abierto el sobre, diga lo que diga. Fuera de ella, si fallaba se perdía para siempre,
     * porque la reentrega sale como duplicado (E-10). `restartedTo` es el linaje nuevo si el sobre hizo
     * pasar a otro en una conversación que ya había salido de la época 0 (en la sesión de ese momento o
     * en una anterior, que un relevo pudo devolver a la 0): el otro reinstaló o restauró, o alguien con
     * S forzó una sesión (W-4). Es para el aviso del chat (R3, `docs/DISENO-ratchet.md` §1.13).
     *
     * Los dos escriben **solo en la base**: lo demás no se deshace con la transacción.
     */
    suspend fun <T> receive(
        contact: Contact,
        wire: ByteArray,
        v4: Boolean = false,
        alongside: suspend (restartedTo: Long?) -> Unit = {},
        persist: suspend (plaintext: ByteArray) -> T,
    ): Received<T> = locked(contact) {
        // Dentro del cerrojo también: dos entregas del mismo sobre a la vez (buzón y directo)
        // pasarían las dos la comprobación y las dos lo abrirían desde el mismo estado.
        val digest = digestOf(wire)
        if (store.seen(contact.id, digest)) return@locked Received.Duplicate

        // Fuera de la transacción a propósito: descifrar es una función pura y puede costar un
        // X25519. Lo que no puede quedar a medias es lo de dentro.
        val before = stateFor(contact, v4)
        val opened = ratchet.decrypt(before, secretOf(contact), wire, v4)
        val restarted = opened.state.lineage.takeIf { it != before.lineage && before.established }
        transactions.inTransaction {
            val value = persist(opened.plaintext)
            alongside(restarted)
            store.save(contact.id, opened.state.encode())
            // Los de la época 0 no se podan: esa época se rederiva del secreto compartido, y lo
            // único que impide reproducirlos pasada la ventana es esta huella (W-2).
            store.markSeen(contact.id, digest, System.currentTimeMillis(), permanent = Ratchet.isEpochZero(wire))
            Received.Opened(value)
        }
    }

    /**
     * **Relevo** (R2, `docs/DISENO-ratchet.md` §1.13). [wire] no se pudo abrir y su cabecera dice que el
     * otro está en una sesión que no tenemos (perdimos el estado con el reloj atrasado o adelantado,
     * W-6; o alguien con S lo metió en una forjada, W-4). Se crea una por encima de la suya, para que la
     * adopte con lo siguiente que le mandemos. Devuelve el linaje nuevo, o null si no procede
     * ([Ratchet.relayTarget] dice cuándo).
     *
     * La cabecera **no está autenticada**: un nodo puede fabricarla para forzar relevos. No lee nada (la
     * época 0 solo se abre con S), lo acotan el tope ([Ratchet.relayLineage]) y el límite de ritmo de
     * quien llama, y **no pierde nada de lo que venía de camino**: la sesión que se deja queda aparcada
     * y se sigue abriendo (E-7). Lo que sí consigue es devolver la pareja a la época 0.
     */
    suspend fun relay(contact: Contact, wire: ByteArray, v4: Boolean = false, now: Long = System.currentTimeMillis()): Long? =
        locked(contact) {
            val current = stateFor(contact, v4)
            val lineage = ratchet.relayTarget(current, secretOf(contact), wire, now) ?: return@locked null
            val restarted = ratchet.restart(current, secretOf(contact), lineage, v4, now)
            transactions.inTransaction { store.save(contact.id, restarted.encode()) }
            lineage
        }

    /**
     * Olvida la sesión (al borrar el contacto). Volver a añadirlo arranca un linaje nuevo. Las huellas
     * de la época 0 y de v1 se quedan, sin nombre: `S` será la misma y podrían reproducirse (E-12, E-14).
     *
     * [alongside] borra **en la misma transacción** el resto de lo suyo, el contacto incluido: desde que
     * se suelta el cerrojo, quien tenga una copia vieja ya no puede guardar nada. [before] corre antes,
     * también con el cerrojo, para lo que está fuera de la base (los archivos).
     */
    suspend fun forget(contact: Contact, before: suspend () -> Unit = {}, alongside: suspend () -> Unit = {}) =
        lockFor(contact.id).withLock {
            before()
            transactions.inTransaction {
                alongside()
                store.deleteSession(contact.id)
            }
        }

    /**
     * Estado guardado o, si no hay —o no se puede leer—, una sesión nueva en la época 0.
     *
     * Que un estado ilegible **no** sea un error fatal es la propiedad que Signal no puede
     * tener: la época 0 se deriva del secreto compartido, así que el otro extremo siempre sabe
     * abrir lo que se envíe desde ella, y como el linaje nuevo es la hora actual —mayor que el
     * suyo— lo adopta y la conversación se reengancha sola.
     */
    private suspend fun stateFor(contact: Contact, v4: Boolean): RatchetState {
        val stored = store.load(contact.id)
        if (stored != null) {
            runCatching { RatchetState.decode(stored) }.getOrNull()?.let { return it }
        }
        return ratchet.initial(secretOf(contact), keyExchange.localPeerId(), contact.peerId, v4 = v4)
    }

    private fun secretOf(contact: Contact): ByteArray =
        requireNotNull(contact.sharedSecret) { "contacto ${contact.id} sin secreto compartido" }

    /** Huella del ciphertext tal cual llegó, que es lo único común entre una entrega y su copia. */
    private fun digestOf(wire: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(wire).joinToString("") { "%02x".format(it) }
}
