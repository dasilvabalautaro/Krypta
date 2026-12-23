package chat.neto.krypta.ui

import chat.neto.krypta.core.IdentityStorage
import chat.neto.krypta.core.model.Contact
import chat.neto.krypta.core.model.DecodedMessage
import chat.neto.krypta.core.model.Message
import chat.neto.krypta.core.model.MessageStatus
import chat.neto.krypta.p2p.BootstrapResult
import chat.neto.krypta.p2p.ChatClient
import chat.neto.krypta.p2p.ChatService
import chat.neto.krypta.p2p.WanStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.util.Collections

/**
 * Doble de [ChatClient] en memoria para los tests de ViewModel. No cifra: lo que
 * [decodeMessage] devuelve lo fija el test en [decoded], por id de mensaje (un id ausente
 * se comporta como un mensaje que no se puede abrir). Las llamadas que cambian algo se
 * apuntan en listas sincronizadas, porque algunos caminos del ViewModel saltan a `Dispatchers.IO`.
 */
class FakeChatClient : ChatClient {

    val contacts = MutableStateFlow<List<Contact>>(emptyList())
    val messages = MutableStateFlow<List<Message>>(emptyList())
    val unread = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** Contenido de cada mensaje, por id. */
    val decoded: MutableMap<String, DecodedMessage> = Collections.synchronizedMap(mutableMapOf())

    /** Ids de los mensajes que se han decodificado, uno por llamada. */
    val decodeCalls: MutableList<String> = Collections.synchronizedList(mutableListOf())

    val sentTexts: MutableList<Pair<String, String?>> = Collections.synchronizedList(mutableListOf())
    val sentFiles: MutableList<SentFile> = Collections.synchronizedList(mutableListOf())
    val actions: MutableList<String> = Collections.synchronizedList(mutableListOf())

    data class SentFile(val name: String, val mime: String, val size: Int, val localPath: String?, val replyTo: String?)

    var addContactError: Throwable? = null
    var clearError: Throwable? = null
    var retryError: Throwable? = null
    var blockError: Throwable? = null

    // Ajustes de red (SettingsViewModel).
    var bootstrapAddr: String? = null
    var bootstrapResult: BootstrapResult = BootstrapResult.OK
    var setBootstrapError: Throwable? = null
    val bootstrapsSet: MutableList<String> = Collections.synchronizedList(mutableListOf())
    @Volatile var lan = false
    var setLanError: Throwable? = null
    val diagnoses: MutableList<String> = Collections.synchronizedList(mutableListOf())
    @Volatile var latencyProbes = 0

    override val onlinePeers = MutableStateFlow<Set<String>>(emptySet())
    override val wanStatus = MutableStateFlow(WanStatus.DISABLED)
    override val log = MutableStateFlow<List<String>>(emptyList())

    override suspend fun start() {}

    override fun observeContacts(): Flow<List<Contact>> = contacts

    override fun observeLastMessages(): Flow<List<Message>> = messages.map { all ->
        all.groupBy { it.conversationId }.values.map { conv -> conv.maxBy { it.timestamp } }
    }

    override fun observeUnreadCounts(): Flow<Map<String, Int>> = unread

    override fun observeRecent(conversationId: String, limit: Int): Flow<List<Message>> =
        messages.map { all -> all.filter { it.conversationId == conversationId }.sortedBy { it.timestamp }.takeLast(limit) }

    override suspend fun windowToInclude(conversationId: String, id: String): Int {
        val conv = messages.value.filter { it.conversationId == conversationId }.sortedBy { it.timestamp }
        val i = conv.indexOfFirst { it.id == id }
        return if (i < 0) 0 else conv.size - i
    }

    override suspend fun findMessage(conversationId: String, id: String): Message? =
        messages.value.firstOrNull { it.id == id && it.conversationId == conversationId }

    override fun decodeMessage(contact: Contact, message: Message): DecodedMessage {
        decodeCalls += message.id
        return decoded[message.id] ?: throw IllegalStateException("no se puede abrir ${message.id}")
    }

    override fun notificationText(contact: Contact, message: Message): String = "resumen de ${message.id}"

    override suspend fun send(contact: Contact, plaintext: ByteArray, replyTo: String?): Message {
        sentTexts += String(plaintext) to replyTo
        return message("enviado-${sentTexts.size}", contact.id, SELF, 0)
    }

    override suspend fun sendImage(contact: Contact, jpeg: ByteArray, replyTo: String?): Message {
        actions += "sendImage"
        return message("imagen", contact.id, SELF, 0)
    }

    override suspend fun sendFile(
        contact: Contact,
        name: String,
        mime: String,
        bytes: ByteArray,
        localPath: String?,
        replyTo: String?,
    ): Message {
        sentFiles += SentFile(name, mime, bytes.size, localPath, replyTo)
        return message("archivo", contact.id, SELF, 0)
    }

    override suspend fun retry(contact: Contact, messageId: String): Message? {
        retryError?.let { throw it }
        actions += "retry:$messageId"
        return null
    }

    override suspend fun markConversationRead(contact: Contact) { actions += "read:${contact.id}" }

    /** Lo que lanza la identidad guardada cuando no se puede abrir. */
    var identityError: Throwable? = null
    var storage = IdentityStorage(wrapped = true)

    override fun myPeerId(): String = identityError?.let { throw it } ?: "yo"

    override fun identityStorage(): IdentityStorage = identityError?.let { throw it } ?: storage

    override suspend fun findContact(peerId: String): Contact? = contacts.value.firstOrNull { it.id == peerId }

    override suspend fun addContact(displayName: String, peerId: String): Contact {
        addContactError?.let { throw it }
        actions += "add:$displayName:$peerId"
        val added = contact(peerId, displayName)
        contacts.value = contacts.value.filterNot { it.id == peerId } + added
        return added
    }

    override fun safetyNumber(contact: Contact): String = "00000"

    override fun protectionOf(contact: Contact): ChatService.Protection = ChatService.Protection.RATCHET_PADDED

    override suspend fun setVerified(contact: Contact, verified: Boolean) { actions += "verified:${contact.id}:$verified" }

    override suspend fun setBlocked(contact: Contact, blocked: Boolean) {
        blockError?.let { throw it }
        actions += "blocked:${contact.id}:$blocked"
    }

    override suspend fun clearConversation(contact: Contact) {
        clearError?.let { throw it }
        actions += "clear:${contact.id}"
    }

    override suspend fun deleteContact(contact: Contact) { actions += "delete:${contact.id}" }

    override suspend fun bootstrap(): String? = bootstrapAddr

    override suspend fun setBootstrap(addr: String): BootstrapResult {
        setBootstrapError?.let { throw it }
        bootstrapsSet += addr
        return bootstrapResult
    }

    override suspend fun lanDiscovery(): Boolean = lan

    override suspend fun setLanDiscovery(enabled: Boolean) {
        setLanError?.let { throw it }
        lan = enabled
    }

    override fun diagnose(msg: String) { diagnoses += msg }

    override suspend fun latencyProbe(count: Int, intervalMs: Int) { latencyProbes++ }

    companion object {
        /** Remitente de los mensajes propios (cualquier id que no sea el del contacto). */
        const val SELF = "self"

        fun contact(id: String, name: String = id) =
            Contact(id = id, displayName = name, peerId = id, publicKey = ByteArray(0), sharedSecret = ByteArray(32))

        fun message(id: String, conversationId: String, senderId: String, timestamp: Long, status: MessageStatus = MessageStatus.SENT) =
            Message(id, conversationId, senderId, payload = id.toByteArray(), timestamp = timestamp, status = status)
    }
}
