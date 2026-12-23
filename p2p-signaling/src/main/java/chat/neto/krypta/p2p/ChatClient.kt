package chat.neto.krypta.p2p

import chat.neto.krypta.core.IdentityStorage
import chat.neto.krypta.core.model.Contact
import chat.neto.krypta.core.model.DecodedMessage
import chat.neto.krypta.core.model.Message
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Lo que las **pantallas** ven de [ChatService]: listas, envíos, acciones sobre un contacto y
 * los ajustes de red. Existe para que los ViewModel de `:app` dependan de una interfaz y se puedan
 * probar con un doble (A-13 de docs/AUDITORIA-2026-09-07.md, §5 de docs/AUDITORIA-2026-12-14.md).
 * Hasta el 14 dic 2026 dependían de la clase concreta y `:app` no tenía ni un test de ViewModel.
 *
 * Vive aquí y no en `:core` porque habla con tipos de este módulo ([WanStatus],
 * [BootstrapResult], [ChatService.Protection]). Moverlos a `:core` solo para la interfaz no
 * aportaba nada: `:app` ya depende de `:p2p-signaling`.
 *
 * Lo que solo usan los servicios del proceso (el latido, el servicio en primer plano, el
 * notificador) se queda en [ChatService]: esto es la superficie de la UI, no toda la clase.
 * Los valores por defecto de los parámetros están aquí porque Kotlin no deja repetirlos en la
 * implementación.
 */
interface ChatClient {

    // --- Estado ------------------------------------------------------------------------------

    /** PeerIDs conectados ahora mismo. */
    val onlinePeers: StateFlow<Set<String>>

    /** Estado de la conexión WAN. */
    val wanStatus: StateFlow<WanStatus>

    /** Registro de diagnóstico (últimas líneas). */
    val log: StateFlow<List<String>>

    /** Arranca host + descubrimiento. Idempotente. */
    suspend fun start()

    // --- Lectura -----------------------------------------------------------------------------

    fun observeContacts(): Flow<List<Contact>>

    /** Último mensaje de cada conversación. */
    fun observeLastMessages(): Flow<List<Message>>

    /** No leídos por conversación. */
    fun observeUnreadCounts(): Flow<Map<String, Int>>

    /** Los [limit] mensajes más recientes de la conversación. */
    fun observeRecent(conversationId: String, limit: Int): Flow<List<Message>>

    /** Tamaño de ventana que incluye el mensaje [id]; 0 si no está. */
    suspend fun windowToInclude(conversationId: String, id: String): Int

    /** Un mensaje de esa conversación por id, o null. */
    suspend fun findMessage(conversationId: String, id: String): Message?

    /** Contenido de [message] y el id del que cita, si es una respuesta. */
    fun decodeMessage(contact: Contact, message: Message): DecodedMessage

    /** Resumen de una línea de [message] (notificación y lista de conversaciones). */
    fun notificationText(contact: Contact, message: Message): String

    // --- Envío -------------------------------------------------------------------------------

    suspend fun send(contact: Contact, plaintext: ByteArray, replyTo: String? = null): Message

    suspend fun sendImage(contact: Contact, jpeg: ByteArray, replyTo: String? = null): Message

    suspend fun sendFile(
        contact: Contact,
        name: String,
        mime: String,
        bytes: ByteArray,
        localPath: String? = null,
        replyTo: String? = null,
    ): Message

    /** Reintenta un mensaje fallido; null si no existe. */
    suspend fun retry(contact: Contact, messageId: String): Message?

    suspend fun markConversationRead(contact: Contact)

    // --- Contactos ---------------------------------------------------------------------------

    fun myPeerId(): String

    /** Cómo está guardada nuestra identidad. Lanza, como [myPeerId], si no se puede abrir. */
    fun identityStorage(): IdentityStorage

    suspend fun findContact(peerId: String): Contact?

    suspend fun addContact(displayName: String, peerId: String): Contact

    fun safetyNumber(contact: Contact): String

    fun protectionOf(contact: Contact): ChatService.Protection

    suspend fun setVerified(contact: Contact, verified: Boolean)

    suspend fun setBlocked(contact: Contact, blocked: Boolean)

    suspend fun clearConversation(contact: Contact)

    suspend fun deleteContact(contact: Contact)

    // --- Red y diagnóstico -------------------------------------------------------------------

    suspend fun bootstrap(): String?

    suspend fun setBootstrap(addr: String): BootstrapResult

    suspend fun lanDiscovery(): Boolean

    suspend fun setLanDiscovery(enabled: Boolean)

    /** Escribe una línea en el diagnóstico. */
    fun diagnose(msg: String)

    /** Mide el RTT al nodo y lo escribe en el diagnóstico. Nunca lanza. */
    suspend fun latencyProbe(count: Int = 50, intervalMs: Int = 20)
}
