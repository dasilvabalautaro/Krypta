package chat.neto.krypta.p2p

import chat.neto.krypta.core.model.Contact
import chat.neto.krypta.core.repository.MessageRepository
import chat.neto.krypta.p2p.Outbox.Companion.SELF
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * **Acuses de lectura**, en los dos sentidos: mandar los de lo que se acaba de leer y aplicar los
 * que llegan. Se separó de `ChatService` el 12 oct 2026 (§5 de docs/AUDITORIA-2026-10-12.md),
 * junto con el arreglo de O-2 del mismo informe.
 */
internal class ReadReceipts(
    private val messages: MessageRepository,
    private val outbox: Outbox,
    private val scope: CoroutineScope,
) {
    /**
     * Marca como READ nuestros mensajes salientes **de esa conversación** cuyo id venga en el
     * acuse. Exigir la conversación importa porque los ids del acuse los elige quien lo
     * envía: sin esa condición, un contacto podría marcar como leídos mensajes dirigidos a
     * otro (auditoría A-9). Una sentencia por lote: antes era una consulta por id, dentro de la
     * transacción del ratchet (O-2).
     */
    suspend fun markOutgoingRead(conversationId: String, ids: List<String>) {
        messages.markOutgoingRead(conversationId, SELF, ids)
    }

    /**
     * Acuses que no salieron por ninguna vía, por contacto, para mandarlos con el siguiente.
     * Vive en memoria y con tope: perderlo al morir el proceso solo deja algún ✓✓ sin llegar al
     * otro extremo, que es lo mismo que pasaría con el móvil apagado.
     */
    private val pendingReceipts = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    /** Serializa los acuses: la UI los pide al abrir el chat y con cada mensaje nuevo. */
    private val receiptLock = Mutex()

    /**
     * Envía un **acuse de lectura** de lo que estaba sin leer en la conversación de [contact]
     * (best-effort: directo, y si falla, buzón). Se llama al abrir/ver la conversación; el
     * emisor pondrá esos mensajes en READ. No persiste nada ni crea burbujas.
     *
     * Cita **solo lo que acaba de pasar de no leído a leído** ([MessageRepository.markIncomingRead]),
     * en lotes de [RECEIPT_BATCH]. Hasta el 12 oct 2026 citaba todos los ids recibidos del
     * historial menos los de una caché de 500 que moría con el proceso: con 2.000 mensajes eran
     * 74 KB al abrir el chat —más que el blob máximo del buzón—, 55 KB con cada mensaje nuevo, y
     * su tamaño le decía al nodo cuántos mensajes llevaba la conversación (O-2 de
     * docs/AUDITORIA-2026-10-12.md).
     *
     * El trabajo corre en el scope de la app y quien llama solo lo espera. La UI llama desde
     * `viewModelScope`, que muere al cerrar la app con el proceso vivo, y desde que un mensaje se
     * marca como leído hasta que su acuse sale nadie más sabe que falta: cancelarlo ahí lo perdía
     * para siempre, porque la siguiente lectura ya no lo encuentra sin leer (23 dic 2026).
     */
    suspend fun markConversationRead(contact: Contact) {
        scope.async { receiptLock.withLock { markAndSend(contact) } }.await()
    }

    /** Lo que hace [markConversationRead], con [receiptLock] tomado. */
    private suspend fun markAndSend(contact: Contact) {
        // Vista local: limpia el badge de no leídos aunque el acuse de red falle.
        val unread = runCatching { messages.markIncomingRead(contact.id) }.getOrDefault(emptyList())
        // A un bloqueado no se le acusa nada: el historial se puede seguir leyendo aquí, pero
        // él no debe recibir ninguna señal (ni siquiera un ✓✓) de este dispositivo.
        if (contact.blocked) {
            pendingReceipts.remove(contact.id)
            return
        }
        contact.sharedSecret ?: return
        val ids = (pendingReceipts.remove(contact.id).orEmpty() + unread).distinct()
        if (ids.isEmpty()) return
        val failed = mutableListOf<String>()
        for (lote in ids.chunked(RECEIPT_BATCH)) {
            val ok = runSuspendCatching { outbox.deliver(contact, outbox.seal(contact, MessageEnvelope.encodeRead(lote))) }.isSuccess
            if (!ok) failed += lote
        }
        if (failed.isNotEmpty()) pendingReceipts[contact.id] = failed.takeLast(MAX_PENDING_RECEIPTS)
    }

    companion object {
    /** Ids por acuse: ~3,7 KB, dentro del tramo de 4 KiB del relleno (O-2). */
    const val RECEIPT_BATCH = 100
    /** Acuses pendientes de reintento por contacto, como mucho. */
    const val MAX_PENDING_RECEIPTS = 1000
    }
}
