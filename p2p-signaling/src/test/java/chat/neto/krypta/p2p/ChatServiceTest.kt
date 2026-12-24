package chat.neto.krypta.p2p

import chat.neto.krypta.core.ISignalingService
import chat.neto.krypta.core.KeyExchange
import chat.neto.krypta.core.SignalingEvent
import chat.neto.krypta.core.model.Contact
import chat.neto.krypta.core.model.Message
import chat.neto.krypta.core.model.MessageContent
import chat.neto.krypta.core.model.MessageStatus
import chat.neto.krypta.core.repository.ContactRepository
import chat.neto.krypta.core.repository.MessageRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatServiceTest {

    private val cipher = AesGcmMessageCipher()
    private val secret = ByteArray(32) { it.toByte() }
    private val contact = Contact(
        id = "c1",
        displayName = "Bob",
        peerId = "12D3KooWBob",
        publicKey = ByteArray(0),
        sharedSecret = secret,
    )

    private class FakeSignaling : ISignalingService {
        override val events = MutableSharedFlow<SignalingEvent>()
        val allowedPeers = mutableListOf<String>()
        /** Si está puesta, el **siguiente** `setAllowedPeers` espera a que se complete. */
        var allowedGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        override suspend fun setAllowedPeers(peers: String) {
            allowedGate?.also { allowedGate = null }?.await()
            allowedPeers.add(peers)
        }
        var sentCiphertext: ByteArray? = null
        /** Simula que el arranque del host/mDNS revienta (p. ej. datos móviles sin multicast). */
        var failOnStart = false
        var bootstrapAddr: String? = null
        var connectedBootstrap: String? = null
        var lastSetBootstrap: String? = null
        override suspend fun start() {
            if (failOnStart) error("mDNS no disponible (sin interfaz multicast)")
        }
        override suspend fun stop() = Unit
        val announced = mutableListOf<ByteArray>()
        /** Plazos que recibieron las últimas llamadas al puente. */
        var lastAnnounceTimeoutMs = -1L
        var lastFindTimeoutMs = -1L
        var lastReserveTimeoutMs = -1L
        // Estos dos entran con `withContext(Dispatchers.IO)`, que no empieza si ya está cancelado.
        override suspend fun announce(rendezvous: ByteArray, timeoutMs: Long) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            lastAnnounceTimeoutMs = timeoutMs
            announced.add(rendezvous)
        }
        /** Se ejecuta en cada búsqueda (una DHT lenta, o un contacto anunciado que ya no contesta). */
        var duringFind: (suspend () -> Unit)? = null
        override suspend fun findPeers(rendezvous: ByteArray, timeoutMs: Long): List<String> {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            lastFindTimeoutMs = timeoutMs
            duringFind?.invoke()
            return emptyList()
        }
        override suspend fun bootstrap(): String? = bootstrapAddr
        override suspend fun setBootstrap(addr: String) { lastSetBootstrap = addr }
        var connectCalls = 0
        /** Plazo que recibió cada `connectDht` (lo que se le pasa al puente). */
        val connectTimeouts = mutableListOf<Long>()
        /**
         * Simula un nodo que acepta el TCP y deja el handshake colgado. Bloquea **como el puente
         * real** (D-1 de docs/AUDITORIA-2026-12-14.md): no obedece a la cancelación y solo
         * vuelve cuando vence el plazo que recibe, como hace Go. Antes era `awaitCancellation()`,
         * que sí obedece, y por eso los tests no veían que los plazos de Kotlin no cortaban nada.
         */
        var hangOnConnect = false
        /** Simula un dial que falla de inmediato. */
        var failOnConnect = false
        override suspend fun connectDht(bootstrap: String, timeoutMs: Long) {
            connectCalls++
            connectedBootstrap = bootstrap
            connectTimeouts += timeoutMs
            if (hangOnConnect) blockLikeTheBridge(timeoutMs)
            if (failOnConnect) error("connect bootstrap: i/o timeout")
        }
        override suspend fun selfAddrs(): List<String> = emptyList()
        override suspend fun reserveRelay(timeoutMs: Long): String { lastReserveTimeoutMs = timeoutMs; return "" }
        override suspend fun pingProbe(count: Int, intervalMs: Int): String =
            "n=$count/$count min=1ms p50=1ms p95=2ms max=3ms"
        override val incomingCallStreams =
            MutableSharedFlow<Pair<String, chat.neto.krypta.core.CallStream>>()
        override suspend fun openCallStream(contact: Contact, timeoutMs: Long): chat.neto.krypta.core.CallStream =
            error("sin streams de llamada en este fake")
        override val incomingVideoStreams =
            MutableSharedFlow<Pair<String, chat.neto.krypta.core.CallStream>>()
        override suspend fun openVideoStream(contact: Contact, timeoutMs: Long): chat.neto.krypta.core.CallStream =
            error("sin streams de vídeo en este fake")
        var failOnSend = false
        /** Intentos de entrega que fallan por las dos vías (directo y buzón) antes de ir bien. */
        var flakyAttempts = 0
        val sentAll = mutableListOf<ByteArray>()
        /** Se ejecuta en mitad de cada envío directo: para meter acciones del usuario en esa ventana. */
        var duringSend: (suspend () -> Unit)? = null
        override suspend fun send(contact: Contact, ciphertext: ByteArray) {
            duringSend?.invoke()
            if (failOnSend || flakyAttempts > 0) error("failed to dial ${contact.peerId}: no addresses")
            sentCiphertext = ciphertext
            sentAll.add(ciphertext)
        }
        var failOnMailbox = false
        var mailboxDeposits = mutableListOf<Pair<String, ByteArray>>()
        /** Etiquetas con las que se depositó (vacía = camino antiguo por PeerID). */
        val depositLabels = mutableListOf<String>()
        override suspend fun sendOffline(contact: Contact, ciphertext: ByteArray, label: String) {
            // El de verdad entra con `withContext(Dispatchers.IO)`, que no empieza si ya está cancelado.
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (flakyAttempts > 0) { flakyAttempts--; error("buzón lleno") }
            if (failOnMailbox) error("connect buzón: sin ruta al nodo")
            mailboxDeposits.add(contact.peerId to ciphertext)
            depositLabels.add(label)
        }
        var mailboxPending = 0
        var fetchCalls = 0
        /** Etiquetas pedidas en la última retirada (una por línea). */
        var fetchedLabels: String = ""
        /** Simula un nodo que acepta la retirada y no contesta nunca (bloquea como el puente). */
        var hangOnFetch = false
        /** Plazo que recibió cada retirada (lo que se le pasa al puente). */
        val fetchTimeouts = mutableListOf<Long>()
        /** Si está puesta, cada retirada espera a que se complete (una retirada lenta, en curso). */
        var fetchGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var fetchesInFlight = 0
        var maxFetchesInFlight = 0
        override suspend fun fetchMailbox(labels: String, timeoutMs: Long): Int {
            fetchCalls++
            fetchTimeouts += timeoutMs
            if (hangOnFetch) blockLikeTheBridge(timeoutMs)
            fetchGate?.let { gate ->
                fetchesInFlight++
                maxFetchesInFlight = maxOf(maxFetchesInFlight, fetchesInFlight)
                try { gate.await() } finally { fetchesInFlight-- }
            }
            fetchedLabels = labels
            return mailboxPending.also { mailboxPending = 0 }
        }
        var wakeRunning = false
        var wakeLabels: String = ""
        /** Lo que tarda `startWake` en surtir efecto: cruza a Go, y eso no se cancela. */
        var startWakeDelayMs = 0L
        override suspend fun startWake(labels: String) {
            if (startWakeDelayMs > 0) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                kotlinx.coroutines.delay(startWakeDelayMs)
            }
            wakeRunning = true
            wakeLabels = labels
        }
        override suspend fun stopWake() { wakeRunning = false }
        var wakeUp = false
        override suspend fun wakeConnected(): Boolean = wakeUp
        /** Procesador de los directos registrado por ChatService (lo que contesta el acuse). */
        var registeredDirectProcessor: (suspend (String, ByteArray) -> Boolean)? = null
        override fun setDirectProcessor(processor: suspend (fromPeerId: String, ciphertext: ByteArray) -> Boolean) {
            registeredDirectProcessor = processor
        }
        /** Procesador registrado por ChatService: los tests lo invocan como haría el fetch. */
        var registeredMailboxProcessor: (suspend (String, ByteArray, String, Long, String) -> Boolean)? = null
        override fun setMailboxProcessor(
            processor: suspend (
                fromPeerId: String,
                ciphertext: ByteArray,
                envelopeId: String,
                timestamp: Long,
                label: String,
            ) -> Boolean,
        ) { registeredMailboxProcessor = processor }
    }

    private class FakeMessages : MessageRepository {
        val saved = mutableListOf<Message>()
        /** Simula un fallo de Room al persistir (disco lleno, etc.). */
        var failOnSave = false
        /** Corre después de leer la conversación y antes de devolverla: la ventana de quien la recorre. */
        var afterRead: (suspend () -> Unit)? = null
        override fun observeConversation(conversationId: String): Flow<List<Message>> = kotlinx.coroutines.flow.flow {
            val leidos = saved.filter { it.conversationId == conversationId }
            afterRead?.also { afterRead = null }?.invoke()
            emit(leidos)
        }
        override fun observeRecent(conversationId: String, limit: Int): Flow<List<Message>> =
            flowOf(saved.filter { it.conversationId == conversationId }.sortedBy { it.timestamp }.takeLast(limit))
        override suspend fun countSince(conversationId: String, id: String): Int {
            val target = saved.find { it.id == id && it.conversationId == conversationId } ?: return 0
            return saved.count { it.conversationId == conversationId && it.timestamp >= target.timestamp }
        }
        override fun observeLastMessages(): Flow<List<Message>> =
            flowOf(
                saved.groupBy { it.conversationId }
                    .mapNotNull { (_, msgs) -> msgs.maxByOrNull { it.timestamp } },
            )
        override fun observeUnreadCounts(): Flow<Map<String, Int>> =
            flowOf(
                saved.filter { it.senderId == it.conversationId && it.status == MessageStatus.DELIVERED }
                    .groupingBy { it.conversationId }.eachCount(),
            )
        // Como Room (@Insert REPLACE): un save con el mismo id sustituye, no duplica.
        /** Hace fallar una sola vez el guardado de lo que cumpla la condición. */
        var failOnceIf: ((Message) -> Boolean)? = null
        override suspend fun save(message: Message) {
            if (failOnSave) error("Room: disco lleno")
            if (failOnceIf?.invoke(message) == true) { failOnceIf = null; error("Room: disco lleno") }
            val i = saved.indexOfFirst { it.id == message.id }
            if (i >= 0) saved[i] = message else saved.add(message)
        }
        override suspend fun saveAll(messages: List<Message>) { messages.forEach { save(it) } }
        override suspend fun findEncrypted(limit: Int, offset: Int): List<Message> =
            saved.filter { it.encrypted }.drop(offset).take(limit)
        override suspend fun findById(id: String): Message? = saved.find { it.id == id }
        override suspend fun findByStatus(status: MessageStatus, limit: Int): List<Message> =
            saved.filter { it.status == status }.sortedByDescending { it.timestamp }.take(limit)
        // Como `MessageDao.UPDATE_STATUS_SQL`: un READ no se rebaja (D-6).
        override suspend fun updateStatus(id: String, status: MessageStatus) {
            val i = saved.indexOfFirst { it.id == id }
            if (i >= 0 && saved[i].status != MessageStatus.READ) saved[i] = saved[i].copy(status = status)
        }
        /** Corre con los mensajes ya marcados y antes de devolver sus ids (Room vuelve de otro hilo). */
        var afterMarkRead: (suspend () -> Unit)? = null
        override suspend fun markIncomingRead(conversationId: String): List<String> {
            val ids = saved.filter {
                it.conversationId == conversationId && it.senderId == conversationId &&
                    it.status == MessageStatus.DELIVERED
            }.map { it.id }
            saved.replaceAll {
                if (it.conversationId == conversationId && it.senderId == conversationId) {
                    it.copy(status = MessageStatus.READ)
                } else it
            }
            afterMarkRead?.invoke()
            return ids
        }
        override suspend fun markOutgoingRead(conversationId: String, senderId: String, ids: List<String>) {
            saved.replaceAll {
                if (it.id in ids && it.conversationId == conversationId && it.senderId == senderId) {
                    it.copy(status = MessageStatus.READ)
                } else it
            }
        }
        override suspend fun deleteConversation(conversationId: String) {
            saved.removeAll { it.conversationId == conversationId }
        }
    }

    private class FakeContacts(all: List<Contact>) : ContactRepository {
        val store = all.associateBy { it.id }.toMutableMap()
        /** Simula que la base no se deja leer. */
        var failOnObserve = false
        override fun observeAll() = if (failOnObserve) error("Room: no se pudo leer") else flowOf(store.values.toList())
        // El contrato de `ContactRepository.upsert` (y del SQL de Room): las versiones no bajan y la
        // cuenta del anuncio no se escribe desde aquí.
        override suspend fun upsert(contact: Contact) {
            val previa = store[contact.id]
            store[contact.id] = contact.copy(
                peerProtocol = maxOf(previa?.peerProtocol ?: 0, contact.peerProtocol),
                announcedProtocol = maxOf(previa?.announcedProtocol ?: 0, contact.announcedProtocol),
                confirmedProtocol = previa?.confirmedProtocol ?: 0,
                announcedAt = previa?.announcedAt ?: 0,
                announceAttempts = previa?.announceAttempts ?: 0,
            )
        }
        override suspend fun findById(id: String) = store[id]
        /** Corre justo después de resolver a quien escribe, antes de que nadie use la copia. */
        var afterResolve: (suspend () -> Unit)? = null
        override suspend fun findByPeerId(peerId: String): Contact? {
            val encontrado = store.values.find { it.peerId == peerId }
            afterResolve?.also { afterResolve = null }?.invoke()
            return encontrado
        }
        override suspend fun delete(id: String) { store.remove(id) }
        override suspend fun setVerified(id: String, verified: Boolean) {
            store[id]?.let { store[id] = it.copy(verified = verified) }
        }
        override suspend fun setBlocked(id: String, blocked: Boolean) {
            store[id]?.let { store[id] = it.copy(blocked = blocked) }
        }
        override suspend fun markAnnounced(id: String, protocol: Int, at: Long) {
            store[id]?.let {
                store[id] = it.copy(
                    announcedProtocol = maxOf(it.announcedProtocol, protocol), announcedAt = at,
                    announceAttempts = if (it.announcedProtocol < protocol) 1 else it.announceAttempts + 1,
                )
            }
        }
        override suspend fun reportConfirmed(id: String, protocol: Int, at: Long) {
            store[id]?.let {
                store[id] =
                    if (protocol < it.confirmedProtocol) it.copy(confirmedProtocol = protocol, announceAttempts = 1, announcedAt = at)
                    else it.copy(confirmedProtocol = protocol)
            }
        }
        /** Hace fallar una vez [raiseConfirmed]. */
        var failNextRaise = false
        override suspend fun raiseConfirmed(id: String, protocol: Int) {
            if (failNextRaise) { failNextRaise = false; error("Room: disco lleno") }
            store[id]?.let { store[id] = it.copy(confirmedProtocol = maxOf(it.confirmedProtocol, protocol)) }
        }
        override suspend fun forgetConfirmations() {
            store.replaceAll { _, c -> c.copy(confirmedProtocol = 0, announcedAt = 0, announceAttempts = 0) }
        }
    }

    private class FakeKeyExchange(private val me: String = "12D3KooWSelf") : KeyExchange {
        override fun localPeerId() = me
        override fun sharedSecretWith(peerId: String) = ByteArray(32) { 7 }
        var storage: () -> chat.neto.krypta.core.IdentityStorage = { chat.neto.krypta.core.IdentityStorage(wrapped = true) }
        var onForget: (String) -> Unit = {}
        override fun forget(peerId: String) = onForget(peerId)
        override fun identityStorage() = storage()
    }

    /** Reensambla en memoria (sin disco), para probar el troceado de archivos. */
    private class FakeFileStore : chat.neto.krypta.core.FileStore {
        private var meta: chat.neto.krypta.core.IncomingFileMeta? = null
        private val chunks = mutableMapOf<Int, ByteArray>()
        /** Simula un fallo de staging (p. ej. escritura a disco) al guardar un trozo. */
        var failOnChunk = false
        override suspend fun onMeta(conversationId: String, fileId: String, m: chat.neto.krypta.core.IncomingFileMeta) =
            run { meta = m; assemble() }
        override suspend fun onChunk(conversationId: String, fileId: String, index: Int, bytes: ByteArray) =
            run {
                if (failOnChunk) error("staging: no se pudo escribir el trozo")
                chunks[index] = bytes
                assemble()
            }
        private fun assemble(): chat.neto.krypta.core.AssembledFile? {
            val m = meta ?: return null
            if (chunks.size < m.totalChunks) return null
            val all = (0 until m.totalChunks).fold(ByteArray(0)) { acc, i -> acc + chunks[i]!! }
            return chat.neto.krypta.core.AssembledFile(m.name, m.mime, m.size, "/tmp/${m.name}", m.replyTo).also {
                assembled = all
            }
        }
        var assembled: ByteArray? = null
        /** Simula que no se pudo guardar la copia del emisor (o una fila de antes de guardarla). */
        var failSaveSent = false
        /** Borrados pedidos al vaciar un chat: (fileId, path de la copia local). */
        val deleted = mutableListOf<Pair<String, String?>>()
        /** Copias propias del emisor, por ruta. */
        val saved = mutableMapOf<String, ByteArray>()
        override suspend fun read(path: String): ByteArray? = saved[path]
        override suspend fun saveSent(name: String, bytes: ByteArray): String? =
            if (failSaveSent) null else "/fake/sent/$name".also { saved[it] = bytes }
        override suspend fun deleteLocal(conversationId: String, fileId: String, path: String?) {
            deleted.add(fileId to path)
        }
        /**
         * Segunda fase, como el real: suelta el staging. Después, un trozo de ese archivo ya no
         * lo completa (no hay meta), que es lo que hacía perder el archivo cuando el real borraba
         * el staging al ensamblar, antes de que la fila estuviera confirmada (D-3).
         */
        val commits = mutableListOf<String>()
        override suspend fun commit(conversationId: String, fileId: String) {
            commits.add(fileId)
            meta = null
            chunks.clear()
        }
    }

    @Test
    fun `send cifra para la red, guarda el sobre en claro y marca SENT`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val plaintext = "hola camarada".toByteArray()
        val sent = chat.send(contact, plaintext)

        // lo transmitido es ciphertext de un sobre cuyo cuerpo descifra al plaintext
        val env = MessageEnvelope.decode(cipher.decrypt(secret, signaling.sentCiphertext!!))
        assertArrayEquals(plaintext, (env as MessageEnvelope.Decoded.Text).body)
        assertEquals(sent.id, env.id) // el id del sobre = el id del mensaje persistido
        // persistido y marcado SENT
        assertEquals(MessageStatus.SENT, sent.status)
        assertEquals(MessageStatus.SENT, messages.saved.single().status)
        // Lo guardado es el SOBRE EN CLARO, no lo que viajó: desde la v8 el historial no se
        // puede guardar cifrado con la clave de transporte, porque el ratchet la borra al
        // usarla (ver docs/DISENO-ratchet.md §4). Lo que lo protege es el cifrado de la base.
        val guardado = messages.saved.single()
        assertFalse("no debe guardarse ya la clave de transporte", guardado.encrypted)
        assertFalse(
            "lo guardado no puede ser lo mismo que viajó por la red",
            guardado.payload.contentEquals(signaling.sentCiphertext!!),
        )
        val guardadoEnv = MessageEnvelope.decode(guardado.payload)
        assertArrayEquals(plaintext, (guardadoEnv as MessageEnvelope.Decoded.Text).body)
    }

    /** El fallo del envío directo cae al buzón (entrega offline) y el mensaje queda SENT. */
    @Test
    fun `send falls back to mailbox when dialing fails and marks SENT`() = runTest {
        val signaling = FakeSignaling().apply { failOnSend = true }
        val messages = FakeMessages()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val plaintext = "hola offline".toByteArray()
        val result = chat.send(contact, plaintext)

        assertEquals(MessageStatus.SENT, result.status)
        assertEquals(MessageStatus.SENT, messages.saved.single().status)
        // lo depositado es ciphertext para el peer correcto; el cuerpo del sobre descifra al plaintext
        val (to, blob) = signaling.mailboxDeposits.single()
        assertEquals(contact.peerId, to)
        val env = MessageEnvelope.decode(cipher.decrypt(secret, blob))
        assertArrayEquals(plaintext, (env as MessageEnvelope.Decoded.Text).body)
    }

    /** Regresión: si fallan directo Y buzón, marca FAILED y NO lanza (no crashea). */
    @Test
    fun `send marks FAILED and does not throw when direct and mailbox both fail`() = runTest {
        val signaling = FakeSignaling().apply { failOnSend = true; failOnMailbox = true }
        val messages = FakeMessages()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val result = chat.send(contact, "hola".toByteArray())

        assertEquals(MessageStatus.FAILED, result.status)
        assertEquals(MessageStatus.FAILED, messages.saved.single().status)
        // Y el sobre queda guardado igual, para poder reintentarlo (aunque el envío fallara).
        val env = MessageEnvelope.decode(messages.saved.single().payload)
        assertArrayEquals("hola".toByteArray(), (env as MessageEnvelope.Decoded.Text).body)
    }

    /** Una reentrega del buzón (ack perdido) con el mismo id de sobre no duplica el mensaje. */
    @Test
    fun `mailbox redelivery with same envelope id does not duplicate`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        // Sin sobre (legado): el id del Message cae al del buzón (mailboxId) → dedup por id.
        val ciphertext = cipher.encrypt(secret, "del buzón".toByteArray())
        val first = chat.onReceived(contact.peerId, ciphertext, mailboxId = "mbx-001", ts = 1234L)!!
        // La reentrega ya está guardada: null, que la confirma en el buzón sin volver a avisar
        // (antes se reescribía y volvía a quedar sin leer; ver O-7).
        val again = chat.onReceived(contact.peerId, ciphertext, mailboxId = "mbx-001", ts = 1234L)

        assertEquals("mbx-001", first.id)
        assertEquals(1234L, first.timestamp) // conserva la hora del depósito
        assertNull(again)
        assertEquals(1, messages.saved.size) // sin duplicados
        assertEquals(MessageStatus.DELIVERED, messages.saved.single().status)
    }

    /** Enviar una imagen la persiste (SENT), transmite el sobre imagen, y `content` la recupera. */
    @Test
    fun `sendImage persists and content returns the image`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val jpeg = ByteArray(300) { (it % 256).toByte() }
        val sent = chat.sendImage(contact, jpeg)

        assertEquals(MessageStatus.SENT, sent.status)
        // lo transmitido es un sobre imagen que descifra al JPEG original
        val env = MessageEnvelope.decode(cipher.decrypt(secret, signaling.sentCiphertext!!))
        assertArrayEquals(jpeg, (env as MessageEnvelope.Decoded.Image).bytes)
        // content() lo clasifica como imagen
        val c = chat.content(contact, messages.saved.single())
        assertArrayEquals(jpeg, (c as chat.neto.krypta.core.model.MessageContent.Image).jpeg)
        // la notificación de una imagen es "📷 Foto"
        assertEquals("📷 Foto", chat.notificationText(contact, messages.saved.single()))
    }

    /** Una imagen entrante se persiste (DELIVERED) con el id del sobre y se recupera. */
    @Test
    fun `received image is stored and decodable`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val jpeg = ByteArray(128) { it.toByte() }
        val ciphertext = cipher.encrypt(secret, MessageEnvelope.encodeImage("img-9", jpeg))
        val received = chat.onReceived(contact.peerId, ciphertext)!!

        assertEquals("img-9", received.id)
        assertEquals(MessageStatus.DELIVERED, received.status)
        val c = chat.content(contact, received)
        assertArrayEquals(jpeg, (c as chat.neto.krypta.core.model.MessageContent.Image).jpeg)
    }

    /** Un archivo grande se trocea al enviar (emisor) y se reensambla idéntico al recibir (receptor). */
    @Test
    fun `sendFile chunks a file and it reassembles on receive`() = runTest {
        // Emisor y receptor son instancias distintas (como dos móviles).
        val senderSig = FakeSignaling()
        val sender = ChatService(senderSig, cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val rxFileStore = FakeFileStore()
        val receiver = ChatService(FakeSignaling(), cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), rxFileStore, backgroundScope, testSessions(FakeKeyExchange()))

        // 120 KiB → meta + 3 trozos de 48 KiB = 4 envíos.
        val fileBytes = ByteArray(120 * 1024) { (it % 251).toByte() }
        val sent = sender.sendFile(contact, "doc.bin", "application/octet-stream", fileBytes)
        assertEquals(MessageStatus.SENT, sent.status)
        assertEquals(4, senderSig.sentAll.size)

        val received = senderSig.sentAll.map { receiver.onReceived(contact.peerId, it) }
        assertNull(received[0]); assertNull(received[1]); assertNull(received[2])
        assertEquals(MessageStatus.DELIVERED, received[3]!!.status)
        assertArrayEquals(fileBytes, rxFileStore.assembled) // reensamblado idéntico al original
    }

    /** Una nota de voz (audio con copia local) deja la burbuja del emisor reproducible y notifica 🎤. */
    @Test
    fun `sendFile with localPath keeps sender copy and audio notification label`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val sent = chat.sendFile(
            contact, "nota-voz-1.m4a", "audio/mp4", ByteArray(1024) { 3 },
            localPath = "/data/notas/nota-voz-1.m4a",
        )

        assertEquals(MessageStatus.SENT, sent.status)
        val c = chat.content(contact, messages.saved.single()) as chat.neto.krypta.core.model.MessageContent.File
        assertEquals("audio/mp4", c.mime)
        assertEquals("/data/notas/nota-voz-1.m4a", c.localPath) // burbuja propia reproducible
        assertEquals("🎤 Nota de voz", chat.notificationText(contact, messages.saved.single()))
    }

    /**
     * Un GIF viaja **por el camino de archivos troceados y sin recodificar** (es la única forma
     * de conservar la animación: el sobre de imagen en línea no pasa de ~58 KiB y comprimirlo
     * lo dejaba en su primer fotograma). Debe llegar con sus bytes intactos, con copia local
     * para que la burbuja propia se anime, y rotularse "🎞 GIF" y no "📎 archivo.gif".
     */
    @Test
    fun `an animated GIF travels intact as a chunked file and is labelled as GIF`() = runTest {
        val senderSig = FakeSignaling()
        val messages = FakeMessages()
        val chat = ChatService(senderSig, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        // 100 KiB: por encima del límite del sobre en línea, así que obliga al troceado.
        val gif = ByteArray(100 * 1024) { (it % 251).toByte() }

        val sent = chat.sendFile(
            contact, "baile.gif", "image/gif", gif,
            localPath = "/data/krypta_files/sent/baile.gif",
        )

        assertEquals(MessageStatus.SENT, sent.status)
        assertEquals("🎞 GIF", chat.notificationText(contact, messages.saved.single()))
        val c = chat.content(contact, messages.saved.single()) as chat.neto.krypta.core.model.MessageContent.File
        assertEquals("image/gif", c.mime)
        assertEquals("/data/krypta_files/sent/baile.gif", c.localPath)

        // Y del otro lado los bytes se reensamblan **idénticos** (sin recodificar).
        val rxSig = FakeSignaling()
        val rxFileStore = FakeFileStore()
        ChatService(rxSig, cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), rxFileStore, backgroundScope, testSessions(FakeKeyExchange()))
        val processor: suspend (String, ByteArray, String, Long) -> Boolean =
            { p, c, i, t -> rxSig.registeredMailboxProcessor!!(p, c, i, t, "") }
        senderSig.sentAll.forEachIndexed { i, env ->
            assertTrue(processor(contact.peerId, env, "env-$i", i.toLong()))
        }
        assertArrayEquals(gif, rxFileStore.assembled)
    }

    /** Reintentar un mensaje FALLIDO lo reenvía (mismo id) y, si ahora va, queda SENT. */
    /**
     * Responder cita **solo el id** del mensaje citado: nunca viaja una copia de su texto.
     * Los dos extremos guardan cada mensaje con el mismo id (el del sobre), así que cada uno
     * resuelve la cita contra su propia base — y una cita no resucita lo que el otro borró.
     */
    @Test
    fun `a reply carries the quoted id end to end and never a copy of the quoted text`() = runTest {
        val senderSig = FakeSignaling()
        val senderMessages = FakeMessages()
        val sender = ChatService(senderSig, cipher, senderMessages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val rxMessages = FakeMessages()
        val receiver = ChatService(FakeSignaling(), cipher, rxMessages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        // Un primer mensaje, que será el citado.
        val quoted = sender.send(contact, "el texto del mensaje citado".toByteArray())
        sender.send(contact, "respuesta".toByteArray(), replyTo = quoted.id)

        // Burbuja propia: contenido y cita.
        val own = sender.decodeMessage(contact, senderMessages.saved.last())
        assertEquals("respuesta", (own.content as chat.neto.krypta.core.model.MessageContent.Text).text)
        assertEquals(quoted.id, own.replyTo)

        // Dentro del cifrado solo va el **id** del citado, no una copia de su texto.
        val plain = String(cipher.decrypt(secret, senderSig.sentCiphertext!!))
        assertTrue(plain.contains(quoted.id))
        assertFalse(plain.contains("el texto del mensaje citado"))

        // Y llega igual al otro lado.
        val delivered = receiver.onReceived(contact.peerId, senderSig.sentCiphertext!!)!!
        val got = receiver.decodeMessage(contact, delivered)
        assertEquals("respuesta", (got.content as chat.neto.krypta.core.model.MessageContent.Text).text)
        assertEquals(quoted.id, got.replyTo)

        // Un mensaje normal sigue sin cita (el sobre no cambia si no se responde a nada).
        sender.send(contact, "suelto".toByteArray())
        assertNull(sender.decodeMessage(contact, senderMessages.saved.last()).replyTo)
    }

    /**
     * Responder **con** una foto/nota de voz/archivo: la cita viaja en la META, porque la
     * burbuja del receptor no nace hasta tener todos los trozos (y el proceso puede morir
     * entre medias). Debe seguir ahí tras el reensamblado.
     */
    @Test
    fun `a voice note sent as a reply keeps its quote after reassembly`() = runTest {
        val senderSig = FakeSignaling()
        val sender = ChatService(senderSig, cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val rxMessages = FakeMessages()
        val receiver = ChatService(FakeSignaling(), cipher, rxMessages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val sent = sender.sendFile(
            contact, "nota.m4a", "audio/mp4", ByteArray(1024) { 7 },
            localPath = "/data/notas/nota.m4a", replyTo = "id-citado",
        )
        assertEquals(MessageStatus.SENT, sent.status)
        // La burbuja propia (descriptor local) también lleva la cita.
        assertEquals("id-citado", sender.decodeMessage(contact, sent).replyTo)

        senderSig.sentAll.forEach { receiver.onReceived(contact.peerId, it) }
        val persisted = rxMessages.saved.single()
        val decoded = receiver.decodeMessage(contact, persisted)
        assertEquals("audio/mp4", (decoded.content as chat.neto.krypta.core.model.MessageContent.File).mime)
        assertEquals("id-citado", decoded.replyTo)
    }

    /**
     * Regresión del 20 sep 2026 (dos móviles, PDF de 6,5 MB): reintentar un archivo FALLIDO
     * reenviaba **la fila**, que es el descriptor local — al otro lado salía una burbuja con
     * nombre y tamaño y sin archivo, y aquí quedaba como enviado. Tiene que reenviar la meta y
     * todos los trozos (mismo id) desde la copia local, y el receptor reensamblar el archivo.
     */
    @Test
    fun `reintentar un archivo fallido reenvia el archivo y no su descriptor`() = runTest {
        val senderSig = FakeSignaling().apply { failOnSend = true; failOnMailbox = true }
        val senderMessages = FakeMessages()
        val sender = ChatService(senderSig, cipher, senderMessages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val fileBytes = ByteArray(120 * 1024) { (it % 251).toByte() }

        val failed = sender.sendFile(contact, "libro.pdf", "application/pdf", fileBytes)
        assertEquals(MessageStatus.FAILED, failed.status)

        senderSig.failOnSend = false
        senderSig.sentAll.clear()
        val retried = sender.retry(contact, failed.id)!!

        assertEquals(MessageStatus.SENT, retried.status)
        assertEquals(failed.id, retried.id)
        assertEquals(4, senderSig.sentAll.size) // meta + 3 trozos, no un sobre suelto
        senderSig.sentAll.forEach {
            val env = MessageEnvelope.decode(cipher.decrypt(secret, it))
            assertFalse("viajó el descriptor local", env is MessageEnvelope.Decoded.FileDescriptor)
        }

        val rxFileStore = FakeFileStore()
        val rxMessages = FakeMessages()
        val receiver = ChatService(FakeSignaling(), cipher, rxMessages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), rxFileStore, backgroundScope, testSessions(FakeKeyExchange()))
        senderSig.sentAll.forEach { receiver.onReceived(contact.peerId, it) }
        assertArrayEquals(fileBytes, rxFileStore.assembled)
        assertEquals(failed.id, rxMessages.saved.single().id)
    }

    /** Un descriptor que llega por la red no pinta una burbuja de archivo inexistente. */
    @Test
    fun `un descriptor de archivo recibido por la red se descarta`() = runTest {
        val rxMessages = FakeMessages()
        val receiver = ChatService(FakeSignaling(), cipher, rxMessages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val descriptor = MessageEnvelope.encodeFileDescriptor(
            "libro.pdf", "application/pdf", 6_500_000, "/data/user/0/chat.neto.krypta/files/krypta_files/otro",
        )

        assertNull(receiver.onReceived(contact.peerId, cipher.encrypt(secret, descriptor)))
        assertNull(receiver.onReceived(contact.peerId, cipher.encrypt(secret, MessageEnvelope.encodeReply("x", descriptor))))
        assertTrue(rxMessages.saved.isEmpty())
    }

    /**
     * Una pieza que falla un momento (dial caído, buzón lleno a mitad de ráfaga) se reintenta
     * antes de dar el archivo por perdido: antes bastaba **un** fallo entre cientos de trozos.
     */
    @Test
    fun `una pieza que falla un momento se reintenta y el archivo sale entero`() = runTest {
        val senderSig = FakeSignaling().apply { flakyAttempts = 2 }
        val sender = ChatService(senderSig, cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val fileBytes = ByteArray(120 * 1024) { (it % 7).toByte() }

        val sent = sender.sendFile(contact, "doc.bin", "application/octet-stream", fileBytes)

        assertEquals(MessageStatus.SENT, sent.status)
        assertEquals(4, senderSig.sentAll.size)
        val rxFileStore = FakeFileStore()
        val receiver = ChatService(FakeSignaling(), cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), rxFileStore, backgroundScope, testSessions(FakeKeyExchange()))
        senderSig.sentAll.forEach { receiver.onReceived(contact.peerId, it) }
        assertArrayEquals(fileBytes, rxFileStore.assembled)
    }

    /** Sin copia local no hay nada que reenviar: se dice, no se manda nada ni se finge. */
    @Test
    fun `reintentar un archivo sin copia local falla con un aviso y no envia nada`() = runTest {
        val senderSig = FakeSignaling().apply { failOnSend = true; failOnMailbox = true }
        val messages = FakeMessages()
        val store = FakeFileStore().apply { failSaveSent = true }
        val sender = ChatService(senderSig, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), store, backgroundScope, testSessions(FakeKeyExchange()))
        val failed = sender.sendFile(contact, "viejo.pdf", "application/pdf", ByteArray(1024))

        senderSig.failOnSend = false
        senderSig.failOnMailbox = false
        val result = runCatching { sender.retry(contact, failed.id) }

        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("vuelve a adjuntarlo"))
        assertTrue(senderSig.sentAll.isEmpty())
        assertEquals(MessageStatus.FAILED, messages.saved.single().status)
    }

    /** La reconciliación de cada ciclo WAN también reenvía archivos, y los reenvía enteros. */
    @Test
    fun `retryFailed reenvia un archivo fallido desde su copia`() = runTest {
        val senderSig = FakeSignaling().apply { failOnSend = true; failOnMailbox = true }
        val messages = FakeMessages()
        val sender = ChatService(senderSig, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), scopeInmediato(), testSessions(FakeKeyExchange()))
        val failed = sender.sendFile(contact, "doc.bin", "application/octet-stream", ByteArray(100 * 1024) { 1 })
        assertEquals(MessageStatus.FAILED, failed.status)

        senderSig.failOnSend = false
        senderSig.sentAll.clear()
        sender.retryFailed() // lanza el reenvío en el scope, que aquí corre en el acto

        val diag = sender.log.value.joinToString("\n")
        assertEquals(diag, MessageStatus.SENT, messages.saved.single().status)
        assertEquals(diag, 4, senderSig.sentAll.size) // meta + 3 trozos
    }

    @Test
    fun `retry re-sends a FAILED message and marks SENT without duplicating`() = runTest {
        val signaling = FakeSignaling().apply { failOnSend = true; failOnMailbox = true }
        val messages = FakeMessages()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val failed = chat.send(contact, "hola".toByteArray())
        assertEquals(MessageStatus.FAILED, failed.status)

        // Ahora la red "vuelve": el reintento debe pasar a SENT, reusando el mismo id.
        signaling.failOnSend = false
        val retried = chat.retry(contact, failed.id)!!

        assertEquals(MessageStatus.SENT, retried.status)
        assertEquals(failed.id, retried.id)
        assertEquals(1, messages.saved.size) // sin duplicar
        assertEquals(MessageStatus.SENT, messages.saved.single().status)
    }

    @Test
    fun `received resolves contact by peerId, persists DELIVERED, and decrypts`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val ciphertext = cipher.encrypt(secret, MessageEnvelope.encodeText("mid-1", "buenas".toByteArray()))
        val received = chat.onReceived(contact.peerId, ciphertext)!!

        assertEquals("mid-1", received.id) // usa el id del sobre del emisor (para acusar luego)
        assertEquals(MessageStatus.DELIVERED, received.status)
        assertEquals(contact.id, received.conversationId)
        assertArrayEquals("buenas".toByteArray(), chat.decrypt(contact, received))
        assertEquals(1, messages.saved.size)
    }

    /** Un acuse de lectura entrante marca como READ el mensaje saliente que cita. */
    @Test
    fun `read receipt marks the sent message READ`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val sent = chat.send(contact, "hola".toByteArray())
        assertEquals(MessageStatus.SENT, sent.status)

        val receipt = cipher.encrypt(secret, MessageEnvelope.encodeRead(listOf(sent.id)))
        val res = chat.onReceived(contact.peerId, receipt)

        assertNull(res) // un acuse no crea mensaje visible
        assertEquals(MessageStatus.READ, messages.findById(sent.id)!!.status)
    }

    /** Al marcar leído, se envía un acuse citando los ids de los mensajes recibidos. */
    @Test
    fun `markConversationRead sends a read receipt citing received ids`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.onReceived(contact.peerId, cipher.encrypt(secret, MessageEnvelope.encodeText("rx-1", "hola".toByteArray())))

        chat.markConversationRead(contact)

        val decoded = MessageEnvelope.decode(cipher.decrypt(secret, signaling.sentCiphertext!!))
        assertEquals(listOf("rx-1"), (decoded as MessageEnvelope.Decoded.Read).ids)

        // No re-envía acuses ya emitidos (dedup interno).
        signaling.sentCiphertext = null
        chat.markConversationRead(contact)
        assertNull(signaling.sentCiphertext)
    }

    @Test
    fun `received from unknown peer is ignored`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        assertNull(chat.onReceived("12D3KooWStranger", ByteArray(28)))
        assertEquals(0, messages.saved.size)
    }

    /**
     * Regresión: el bug de los datos móviles. mDNS revienta sin interfaz multicast y eso NO
     * debe impedir el WAN (camino principal de Krypta). Aunque `signaling.start()` lance, el
     * bucle WAN debe arrancar y conectar a la DHT vía el bootstrap.
     */
    @Test
    fun `start launches WAN even when host-mDNS startup fails`() = runTest {
        val signaling = FakeSignaling().apply {
            failOnStart = true // mDNS revienta (datos móviles)
            bootstrapAddr = "/dns4/krypta.neto.chat/tcp/443/wss/p2p/12D3KooWNode"
        }
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.start() // no debe propagar la excepción de start()
        testScheduler.runCurrent() // deja correr la 1ª iteración del wanLoop (hasta su delay)

        assertEquals(signaling.bootstrapAddr, signaling.connectedBootstrap)
        assertEquals(WanStatus.CONNECTED, chat.wanStatus.value)
    }

    /** El número de seguridad es simétrico: ambos contactos ven el mismo (anti-MITM). */
    @Test
    fun `safety number matches on both sides`() = runTest {
        val contacts = FakeContacts(listOf(contact))
        val chat = ChatService(FakeSignaling(), cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        // Mi PeerID = FakeKeyExchange.localPeerId(); el del contacto = contact.peerId.
        val mine = chat.safetyNumber(contact)
        val theirs = SafetyNumber.compute(contact.peerId, "12D3KooWSelf")
        assertEquals(theirs, mine)
    }

    /**
     * El modo de protección que se le enseña al usuario sigue las mismas reglas que el envío
     * (A-07 de la auditoría interna del 11 oct 2026): sin versión anunciada, clave fija.
     */
    @Test
    fun `el modo de proteccion visible sigue a la version del contacto`() = runTest {
        val chat = ChatService(FakeSignaling(), cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        assertEquals(ChatService.Protection.STATIC, chat.protectionOf(contact.copy(peerProtocol = 0)))
        assertEquals(ChatService.Protection.RATCHET, chat.protectionOf(contact.copy(peerProtocol = 2)))
        assertEquals(ChatService.Protection.RATCHET_PADDED, chat.protectionOf(contact.copy(peerProtocol = 3)))
        assertEquals(
            "sin secreto compartido no hay ratchet",
            ChatService.Protection.STATIC,
            chat.protectionOf(contact.copy(peerProtocol = 3, sharedSecret = null)),
        )
    }

    /** Verificar persiste el flag; re-añadir el mismo PeerID conserva la verificación. */
    @Test
    fun `verifying persists and re-adding same peerId keeps it`() = runTest {
        val contacts = FakeContacts(listOf(contact))
        val chat = ChatService(FakeSignaling(), cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.setVerified(contact, true)
        assertTrue(contacts.findById(contact.id)!!.verified)

        // Re-alta (p. ej. renombrar) del MISMO PeerID no borra la verificación.
        chat.addContact("Bob renombrado", contact.peerId)
        assertTrue(contacts.findById(contact.id)!!.verified)
    }

    /**
     * Añadirse a uno mismo se rechaza: pegar el PeerID propio en vez del del contacto es un
     * error real (23 jul 2026) y creaba un "contacto" con el que nunca llega nada.
     */
    @Test
    fun `addContact rejects your own peerId`() = runTest {
        val contacts = FakeContacts(emptyList())
        val chat = ChatService(FakeSignaling(), cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val rejected = runCatching { chat.addContact("Yo mismo", chat.myPeerId()) }
        assertTrue(rejected.exceptionOrNull() is IllegalArgumentException)
        assertNull(contacts.findById(chat.myPeerId()))

        // Un PeerID ajeno sí se da de alta.
        chat.addContact("Jimena", "12D3KooWJimena")
        assertEquals("Jimena", contacts.findById("12D3KooWJimena")!!.displayName)
    }

    private val validAddr = "/dns4/krypta.neto.chat/tcp/443/wss/p2p/12D3KooWNode"

    @Test
    fun `bootstrap validation accepts real multiaddrs and rejects garbage`() {
        assertTrue(isValidBootstrapAddr(validAddr))
        assertTrue(isValidBootstrapAddr("/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWNode"))
        assertFalse(isValidBootstrapAddr("krypta.neto.chat"))          // no empieza por /
        assertFalse(isValidBootstrapAddr("/dns4/x/tcp/443/wss"))       // sin /p2p/
        assertFalse(isValidBootstrapAddr("/dns4/x/tcp/443/wss/p2p/"))  // /p2p/ vacío
        assertFalse(isValidBootstrapAddr(""))
    }

    @Test
    fun `normalizeBootstrapList acepta varios nodos y rechaza la lista si alguno es basura`() {
        // Un solo nodo: idéntico al comportamiento previo.
        assertEquals(validAddr, normalizeBootstrapList(validAddr))
        // Varios nodos: recorta, descarta líneas vacías y conserva el orden (failover).
        assertEquals(
            "$validAddr\n/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWDos",
            normalizeBootstrapList("  $validAddr  \n\n/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWDos\n"),
        )
        // Una línea inválida invalida la lista entera (no se persiste a medias).
        assertNull(normalizeBootstrapList("$validAddr\nbasura"))
        assertNull(normalizeBootstrapList("   \n  "))
    }

    @Test
    fun `setBootstrap accepts a multi-node list and persists it normalized`() = runTest {
        val signaling = FakeSignaling()
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val second = "/ip4/9.9.9.9/tcp/4001/p2p/12D3KooWSegundo"
        val result = chat.setBootstrap(" $validAddr \n$second\n")
        testScheduler.runCurrent()

        assertEquals(BootstrapResult.OK, result)
        assertEquals("$validAddr\n$second", signaling.lastSetBootstrap)
    }

    @Test
    fun `setBootstrap rejects invalid addr without persisting or starting WAN`() = runTest {
        val signaling = FakeSignaling()
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val result = chat.setBootstrap("esto-no-es-un-multiaddr")
        testScheduler.runCurrent()

        assertEquals(BootstrapResult.INVALID, result)
        assertNull(signaling.lastSetBootstrap)        // no se persistió
        assertNull(signaling.connectedBootstrap)      // no arrancó el WAN
        assertEquals(WanStatus.DISABLED, chat.wanStatus.value)
    }

    /** kickWan() (p. ej. cambio de red) adelanta el ciclo WAN sin esperar los 30 s. */
    /** E-4 de docs/AUDITORIA-2026-12-18.md: en claro, ilegible o bien, el Diagnóstico lo dice. */
    @Test
    fun `el arranque dice como esta guardada la identidad`() = runTest {
        suspend fun linea(storage: () -> chat.neto.krypta.core.IdentityStorage): String {
            val keys = FakeKeyExchange().apply { this.storage = storage }
            val chat = ChatService(FakeSignaling(), cipher, FakeMessages(), FakeContacts(emptyList()), keys, RendezvousService(), FakeFileStore(), backgroundScope, testSessions(keys))
            chat.start()
            return chat.log.value.single { "identidad: " in it }
        }
        val bien = linea { chat.neto.krypta.core.IdentityStorage(wrapped = true) }
        assertTrue(bien, "cifrada" in bien && "⚠" !in bien)
        val enClaro = linea { chat.neto.krypta.core.IdentityStorage(wrapped = false, failure = "KeyStoreException") }
        assertTrue(enClaro, "⚠" in enClaro && "SIN cifrar" in enClaro && "KeyStoreException" in enClaro)
        val ilegible = linea { error("no se puede abrir") }
        assertTrue(ilegible, "⚠" in ilegible && "no se puede abrir" in ilegible)
    }

    @Test
    fun `kickWan runs the next WAN cycle immediately`() = runTest {
        val signaling = FakeSignaling()
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.setBootstrap(validAddr)
        testScheduler.runCurrent()
        assertEquals(1, signaling.connectCalls) // primer ciclo

        chat.kickWan()
        testScheduler.runCurrent() // sin avanzar el reloj virtual
        assertEquals(2, signaling.connectCalls) // el kick adelantó el ciclo

        testScheduler.advanceTimeBy(30_001)
        testScheduler.runCurrent()
        assertEquals(3, signaling.connectCalls) // y el ritmo normal sigue intacto
    }

    /**
     * D-2 de docs/AUDITORIA-2026-12-14.md: el gancho de cada vuelta corre aunque la red esté
     * colgada (es lo que resiembra el latido), y si resiembra queda en el Diagnóstico.
     */
    @Test
    fun `el gancho de ciclo corre en cada vuelta del bucle WAN aunque la red falle`() = runTest {
        val signaling = FakeSignaling().apply { failOnConnect = true }
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        var vueltas = 0
        chat.setWanCycleHook { vueltas++; vueltas == 1 }

        chat.setBootstrap(validAddr)
        testScheduler.runCurrent()
        assertEquals(1, vueltas)
        assertTrue(chat.log.value.joinToString("\n"), chat.log.value.any { "latido: estaba vencido" in it })

        testScheduler.advanceTimeBy(30_001)
        testScheduler.runCurrent()
        assertEquals(2, vueltas)
        assertEquals("solo se anota cuando resiembra", 1, chat.log.value.count { "latido: estaba vencido" in it })
    }

    /** Un gancho que lanza no tumba el bucle. */
    @Test
    fun `un gancho de ciclo que falla no para el bucle WAN`() = runTest {
        val signaling = FakeSignaling()
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.setWanCycleHook { error("AlarmManager no disponible") }

        chat.setBootstrap(validAddr)
        testScheduler.runCurrent()
        assertEquals(1, signaling.connectCalls)
        testScheduler.advanceTimeBy(30_001)
        testScheduler.runCurrent()
        assertEquals(2, signaling.connectCalls)
    }

    /** Con el wake conectado el bucle se relaja (3 min); sin él, sigue ágil (30 s). */
    @Test
    fun `wan loop relaxes its interval when wake is connected`() = runTest {
        val signaling = FakeSignaling().apply { wakeUp = true }
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.setBootstrap(validAddr)
        testScheduler.runCurrent()
        assertEquals(1, signaling.connectCalls) // primer ciclo

        // A los 30 s NO hay nuevo ciclo (el intervalo relajado es 3 min).
        testScheduler.advanceTimeBy(31_000)
        testScheduler.runCurrent()
        assertEquals(1, signaling.connectCalls)

        // Pasados 3 min sí corre el siguiente ciclo.
        testScheduler.advanceTimeBy(150_000)
        testScheduler.runCurrent()
        assertEquals(2, signaling.connectCalls)
    }

    /** El aviso de wake del nodo dispara una retirada inmediata del buzón. */
    @Test
    fun `wake event triggers an immediate mailbox fetch`() = runTest {
        val signaling = FakeSignaling()
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        testScheduler.runCurrent() // el colector de eventos queda suscrito

        signaling.events.emit(SignalingEvent.WakeReceived)
        testScheduler.runCurrent()

        assertEquals(1, signaling.fetchCalls)
        assertTrue(chat.wanStatus.value == WanStatus.DISABLED) // el wake no toca el estado WAN
    }

    /** Configurar la WAN también suscribe el stream de wake; desactivarla lo corta. */
    @Test
    fun `wan start and stop toggle the wake subscription`() = runTest {
        val signaling = FakeSignaling()
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.setBootstrap(validAddr)
        testScheduler.runCurrent()
        assertTrue(signaling.wakeRunning)

        chat.setBootstrap("")
        testScheduler.runCurrent()
        assertFalse(signaling.wakeRunning)
    }

    /** Regresión gap 1: vaciar el campo debe detener el bucle WAN en vivo, no solo al reiniciar. */
    @Test
    fun `clearing bootstrap stops the WAN loop live`() = runTest {
        val signaling = FakeSignaling()
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        assertEquals(BootstrapResult.OK, chat.setBootstrap(validAddr))
        testScheduler.runCurrent()
        assertEquals(WanStatus.CONNECTED, chat.wanStatus.value)

        assertEquals(BootstrapResult.CLEARED, chat.setBootstrap(""))
        testScheduler.runCurrent()
        assertEquals(WanStatus.DISABLED, chat.wanStatus.value)
        assertEquals("", signaling.lastSetBootstrap)  // persistió "solo LAN"
    }

    // --- Ack-tras-persistir del buzón (v2, 5 jul) -------------------------------------

    /** El procesador del buzón confirma (true) solo lo persistido: un fallo de Room → false. */
    @Test
    fun `mailbox processor acks after persist and rejects on storage failure`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val processor: suspend (String, ByteArray, String, Long) -> Boolean =
            { p, c, i, t -> signaling.registeredMailboxProcessor!!(p, c, i, t, "") } // registrado en el init

        val ciphertext = cipher.encrypt(secret, MessageEnvelope.encodeText("mid-7", "hola".toByteArray()))
        assertTrue(processor(contact.peerId, ciphertext, "env-1", 111L))
        assertEquals(1, messages.saved.size)

        // Room falla → false (sin ack): el nodo reentregará el sobre.
        messages.failOnSave = true
        val other = cipher.encrypt(secret, MessageEnvelope.encodeText("mid-8", "otro".toByteArray()))
        assertFalse(processor(contact.peerId, other, "env-2", 222L))
        assertEquals(1, messages.saved.size)

        // Reentrega tras recuperarse: persiste una sola vez.
        messages.failOnSave = false
        assertTrue(processor(contact.peerId, other, "env-2", 222L))
        assertEquals(2, messages.saved.size)
    }

    // --- Aviso garantizado del entrante (13 ago) --------------------------------------

    /**
     * Regresión del "llegó el mensaje pero no sonó nada": el aviso se dispara con el gancho
     * directo, **sin ningún suscriptor de `incoming`** — que es la situación real cuando el
     * OEM mata el proceso y lo revive solo la alarma del latido (el servicio en primer plano,
     * único coleccionador, no existe y el SharedFlow sin replay descartaba la emisión).
     */
    @Test
    fun `incoming notifier fires without any subscriber to the incoming flow`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val avisados = mutableListOf<Pair<String, String>>()
        chat.setIncomingNotifier { c, m -> avisados.add(c.id to m.id) }
        val processor: suspend (String, ByteArray, String, Long) -> Boolean =
            { p, c, i, t -> signaling.registeredMailboxProcessor!!(p, c, i, t, "") }

        // Texto por buzón, archivo troceado por buzón y llamada perdida: los tres avisan.
        val texto = cipher.encrypt(secret, MessageEnvelope.encodeText("mid-1", "hola".toByteArray()))
        assertTrue(processor(contact.peerId, texto, "env-1", 111L))
        assertTrue(processor(contact.peerId, cipher.encrypt(secret, MessageEnvelope.encodeFileMeta("f1", "n.txt", "text/plain", 4L, 1)), "env-2", 222L))
        assertTrue(processor(contact.peerId, cipher.encrypt(secret, MessageEnvelope.encodeFileChunk("f1", 0, "hola".toByteArray())), "env-3", 333L))
        chat.recordMissedCall(contact, "call-1")

        assertEquals(listOf("mid-1", "f1"), avisados.take(2).map { it.second })
        assertEquals(3, avisados.size) // + la fila de llamada perdida
        assertTrue(avisados.all { it.first == contact.id })
    }

    /**
     * H-7: una llamada deja **una** fila de perdida y **un** aviso, la registre quien la registre y
     * cuantas veces llegue. Otra llamada del mismo contacto sí deja la suya.
     */
    @Test
    fun `la fila de llamada perdida es una por llamada y no vuelve a avisar`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val avisados = mutableListOf<String>()
        chat.setIncomingNotifier { _, m -> avisados.add(m.id) }

        chat.recordMissedCall(contact, "call-1")
        val fila = messages.saved.single()
        chat.recordMissedCall(contact, "call-1")
        chat.recordMissedCall(contact, "call-1")

        assertEquals(1, messages.saved.size)
        assertEquals("la segunda vez no la reescribe (volvería a no leída)", fila, messages.saved.single())
        assertEquals(1, avisados.size)

        chat.recordMissedCall(contact, "call-2")
        assertEquals(2, messages.saved.size)
        assertEquals(2, avisados.size)
    }

    /** El id no es el `callId` que manda el otro, y depende del contacto. */
    @Test
    fun `el id de la fila de llamada perdida no lo elige el otro extremo`() {
        val id = ChatService.missedCallId("contacto-a", "call-1")
        assertEquals(id, ChatService.missedCallId("contacto-a", "call-1"))
        assertTrue(id != "call-1")
        assertTrue(id != ChatService.missedCallId("contacto-b", "call-1"))
        assertTrue(id != ChatService.missedCallId("contacto-a", "call-2"))
    }

    /**
     * El id de la fila de llamada perdida es el de la especificación §8: SHA-256 de la etiqueta, el
     * contacto y el `callId`, separados por **el byte 0**. El valor esperado se calcula aquí aparte,
     * byte a byte, para que un cambio en cómo se escribe el separador en el código fuente no pueda
     * alterar el id sin que se note (el 15 sep 2026 se coló un NUL literal en ese fuente; se cambió
     * por su escape sin tocar el valor).
     */
    @Test
    fun `el id de la fila de llamada perdida es el de la especificacion`() {
        val esperado = java.security.MessageDigest.getInstance("SHA-256").run {
            update("krypta-missed-call-v1".toByteArray(Charsets.UTF_8))
            update(0.toByte())
            update("contacto-a".toByteArray(Charsets.UTF_8))
            update(0.toByte())
            update("call-1".toByteArray(Charsets.UTF_8))
            digest().joinToString("") { "%02x".format(it) }
        }
        assertEquals(esperado, ChatService.missedCallId("contacto-a", "call-1"))
    }

    /** Un aviso que revienta no debe impedir el ack: el mensaje ya está persistido. */
    @Test
    fun `a failing notifier does not block the mailbox ack`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.setIncomingNotifier { _, _ -> error("NotificationManager murió") }

        val texto = cipher.encrypt(secret, MessageEnvelope.encodeText("mid-9", "hola".toByteArray()))
        assertTrue(signaling.registeredMailboxProcessor!!(contact.peerId, texto, "env-9", 1L, ""))
        assertEquals(1, messages.saved.size)
    }

    /**
     * Regresión del latido: en un proceso revivido solo por la alarma nadie llamó a `start()`,
     * así que `pollOnce` se iba de vacío (sin bootstrap en memoria, y sin host nativo) — el
     * salvavidas de entrega no hacía nada justo en su escenario. Ahora arranca y usa el
     * bootstrap **persistido**.
     */
    @Test
    fun `pollOnce starts the host and falls back to the saved bootstrap`() = runTest {
        val signaling = FakeSignaling()
        signaling.bootstrapAddr = validAddr // pref guardada, pero start() nunca se llamó
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.pollOnce()

        assertEquals(validAddr, signaling.connectedBootstrap)
        assertTrue(signaling.fetchCalls > 0)
    }

    /**
     * Regresión del 2 sep 2026 (medida en vivo): `pollOnce` hacía `connectDht` y **luego**
     * `fetchMailbox`, ambos sin plazo. Un nodo que acepta el TCP y no completa el handshake
     * dejaba el latido colgado en el primer paso, así que **nunca** retiraba el buzón: la red
     * de seguridad fallaba justo en el escenario para el que existe. Ahora el buzón se retira
     * pase lo que pase con el DHT.
     */
    @Test
    fun `pollOnce still fetches the mailbox when the DHT dial hangs`() = runTest {
        val signaling = FakeSignaling().apply {
            bootstrapAddr = validAddr
            hangOnConnect = true
        }
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.pollOnce()

        assertTrue("debería intentar el DHT", signaling.connectCalls > 0)
        assertTrue("el buzón debe retirarse aunque el DHT cuelgue", signaling.fetchCalls > 0)
    }

    /** Lo mismo cuando el dial falla rápido en vez de colgarse. */
    @Test
    fun `pollOnce still fetches the mailbox when the DHT dial fails`() = runTest {
        val signaling = FakeSignaling().apply {
            bootstrapAddr = validAddr
            failOnConnect = true
        }
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.pollOnce()

        assertTrue("el buzón debe retirarse aunque falle el DHT", signaling.fetchCalls > 0)
    }

    /**
     * Regresión del 18 oct 2026, en vivo: el latido y el ciclo WAN retiraban el buzón **a la vez**
     * y cada uno bajaba el mismo lote (152 sobres, un PDF de 6,5 MB) por datos móviles, mientras
     * el latido agotaba su plazo esperando. Ahora la segunda retirada espera a la primera.
     */
    @Test
    fun `two mailbox fetches never run at the same time`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val signaling = FakeSignaling().apply {
            bootstrapAddr = validAddr
            fetchGate = gate
        }
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val first = launch { chat.pollOnce() }
        val second = launch { chat.pollOnce() }
        testScheduler.runCurrent()
        assertEquals("la segunda no empieza mientras la primera sigue", 1, signaling.fetchesInFlight)

        gate.complete(Unit)
        first.join()
        second.join()

        assertEquals(1, signaling.maxFetchesInFlight)
        assertTrue("la segunda sí retira después, por lo que llegó entretanto", signaling.fetchCalls >= 2)
    }

    /**
     * La burbuja de un archivo que llega por el buzón lleva la hora del sobre que lo completa, como
     * un texto, y no la de cuando se abrió la app (18 oct 2026: una nota de voz grabada a las 07:16
     * salía a las 08:05, detrás de mensajes posteriores).
     */
    @Test
    fun `a file from the mailbox keeps the time it was deposited`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val processor = signaling.registeredMailboxProcessor!!
        val deposited = System.currentTimeMillis() - 49 * 60_000L

        val meta = cipher.encrypt(secret, MessageEnvelope.encodeFileMeta("f1", "nota.m4a", "audio/mp4", 4L, 1))
        val chunk = cipher.encrypt(secret, MessageEnvelope.encodeFileChunk("f1", 0, "hola".toByteArray()))
        assertTrue(processor(contact.peerId, meta, "env-meta", deposited - 1_000L, ""))
        assertTrue(processor(contact.peerId, chunk, "env-k0", deposited, ""))

        assertEquals(deposited, messages.saved.single().timestamp)
    }

    /** Un archivo por la vía directa (sin hora de depósito) sigue llevando la de llegada. */
    @Test
    fun `a file without a deposit time takes the arrival time`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val before = System.currentTimeMillis()

        chat.onReceived(contact.peerId, cipher.encrypt(secret, MessageEnvelope.encodeFileMeta("f1", "n.txt", "text/plain", 4L, 1)))
        chat.onReceived(contact.peerId, cipher.encrypt(secret, MessageEnvelope.encodeFileChunk("f1", 0, "hola".toByteArray())))

        assertTrue(messages.saved.single().timestamp >= before)
    }

    /** La fila de llamada perdida lleva la hora de la llamada, acotada a [hace 7 días, ahora]. */
    @Test
    fun `missed call row takes the call time within bounds`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val now = System.currentTimeMillis()

        chat.recordMissedCall(contact, "a-tiempo", at = now - 48 * 60_000L)
        chat.recordMissedCall(contact, "del-futuro", at = now + 3_600_000L)
        chat.recordMissedCall(contact, "de-hace-un-mes", at = now - 30L * 24 * 3_600_000L)
        val after = System.currentTimeMillis()

        val (aTiempo, futuro, viejo) = messages.saved.map { it.timestamp }
        assertEquals(now - 48 * 60_000L, aTiempo)
        assertTrue("no puede quedar en el futuro", futuro in now..after)
        assertTrue(
            "no más atrás de lo que guarda el buzón",
            viejo >= now - ChatService.MISSED_CALL_MAX_AGE_MS && viejo <= after - ChatService.MISSED_CALL_MAX_AGE_MS,
        )
    }

    /** Un trozo que no se pudo persistir no se confirma; su reentrega completa el archivo. */
    @Test
    fun `file chunk that fails to stage is redelivered and completes the file`() = runTest {
        val senderSig = FakeSignaling()
        val sender = ChatService(senderSig, cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val rxSig = FakeSignaling()
        val rxMessages = FakeMessages()
        val rxFileStore = FakeFileStore()
        ChatService(rxSig, cipher, rxMessages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), rxFileStore, backgroundScope, testSessions(FakeKeyExchange()))
        val processor: suspend (String, ByteArray, String, Long) -> Boolean =
            { p, c, i, t -> rxSig.registeredMailboxProcessor!!(p, c, i, t, "") }

        // 60 KiB → meta + 2 trozos, todos por buzón (como con el receptor offline).
        val fileBytes = ByteArray(60 * 1024) { (it % 251).toByte() }
        sender.sendFile(contact, "doc.pdf", "application/pdf", fileBytes)
        val envs = senderSig.sentAll
        assertEquals(3, envs.size)

        assertTrue(processor(contact.peerId, envs[0], "env-meta", 1L)) // meta
        assertTrue(processor(contact.peerId, envs[1], "env-k0", 2L)) // trozo 0

        // El trozo 1 no se puede persistir (proceso moribundo / disco): NO se confirma…
        rxFileStore.failOnChunk = true
        assertFalse(processor(contact.peerId, envs[2], "env-k1", 3L))
        assertEquals(0, rxMessages.saved.size) // el archivo no se dio por recibido

        // …y como quedó en el buzón, la reentrega lo completa (antes: pérdida silenciosa).
        rxFileStore.failOnChunk = false
        assertTrue(processor(contact.peerId, envs[2], "env-k1", 3L))
        assertArrayEquals(fileBytes, rxFileStore.assembled)
        assertEquals(1, rxMessages.saved.size)
        assertEquals(MessageStatus.DELIVERED, rxMessages.saved.single().status)
    }

    /**
     * D-5 de docs/AUDITORIA-2026-12-14.md: un archivo que ya tenemos no se reescribe. Pasa
     * cuando el emisor lo reenvía entero porque se perdieron los acuses: antes volvía a
     * DELIVERED (no leído), cambiaba de hora y avisaba otra vez.
     */
    @Test
    fun `un archivo reenviado que ya tenemos no se reescribe ni avisa otra vez`() = runTest {
        val senderSig = FakeSignaling()
        val sender = ChatService(senderSig, cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val rxSig = FakeSignaling()
        val rxMessages = FakeMessages()
        val rxFileStore = FakeFileStore()
        val rx = ChatService(rxSig, cipher, rxMessages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), rxFileStore, backgroundScope, testSessions(FakeKeyExchange()))
        val avisados = mutableListOf<String>()
        rx.setIncomingNotifier { _, m -> avisados.add(m.id) }
        val processor: suspend (String, ByteArray, String, Long) -> Boolean =
            { p, c, i, t -> rxSig.registeredMailboxProcessor!!(p, c, i, t, "") }

        sender.sendFile(contact, "doc.pdf", "application/pdf", ByteArray(60 * 1024) { 7 })
        val envs = senderSig.sentAll.toList()
        envs.forEachIndexed { i, e -> assertTrue(processor(contact.peerId, e, "env-$i", 100L + i)) }
        val recibido = rxMessages.saved.single()
        assertEquals(listOf(recibido.id), avisados)
        // Lo lee.
        rx.markConversationRead(contact)
        assertEquals(MessageStatus.READ, rxMessages.saved.single().status)

        // El emisor lo reenvía entero (mismo fileId, sobres nuevos en el buzón).
        envs.forEachIndexed { i, e ->
            val nuevo = cipher.encrypt(secret, cipher.decrypt(secret, e)) // los mismos bytes los pararía la huella
            assertTrue("se acusa", processor(contact.peerId, nuevo, "env-bis-$i", 900L + i))
        }

        val fila = rxMessages.saved.single()
        assertEquals("sigue leído", MessageStatus.READ, fila.status)
        assertEquals("no cambia de hora", recibido.timestamp, fila.timestamp)
        assertEquals("no avisa otra vez", listOf(recibido.id), avisados)
    }

    /** Vaciar un chat borra sus mensajes y pide borrar los archivos locales; el contacto queda. */
    @Test
    fun `clearConversation deletes messages and local files but keeps the contact`() = runTest {
        val messages = FakeMessages()
        val contacts = FakeContacts(listOf(contact))
        val fileStore = FakeFileStore()
        val chat = ChatService(FakeSignaling(), cipher, messages, contacts, FakeKeyExchange(), RendezvousService(), fileStore, backgroundScope, testSessions(FakeKeyExchange()))

        chat.send(contact, "un texto".toByteArray())
        val voiceNote = chat.sendFile(
            contact, "nota.m4a", "audio/mp4",
            ByteArray(1024) { 5 }, localPath = "/data/krypta_files/sent/nota.m4a",
        )
        assertEquals(2, messages.saved.size)

        chat.clearConversation(contact)

        assertTrue(messages.saved.isEmpty())
        // El archivo pidió su borrado local (staging/ensamblado + copia propia).
        assertEquals(listOf(voiceNote.id to "/data/krypta_files/sent/nota.m4a"), fileStore.deleted)
        // El contacto sobrevive (solo se vació el chat).
        assertEquals(contact, contacts.store[contact.id])
    }

    /** Eliminar un contacto borra también su conversación; el bucle WAN deja de anunciarlo. */
    @Test
    fun `deleteContact removes the contact and its conversation`() = runTest {
        val messages = FakeMessages()
        val contacts = FakeContacts(listOf(contact))
        val chat = ChatService(FakeSignaling(), cipher, messages, contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.send(contact, "adiós".toByteArray())
        chat.deleteContact(contact)

        assertTrue(messages.saved.isEmpty())
        assertTrue(contacts.store.isEmpty()) // announceAndFind ya no lo verá (relee de Room)
    }

    /** E-5: borrar un contacto lo saca también de la memoria, y con la fila ya borrada. */
    @Test
    fun `borrar un contacto olvida su secreto cuando ya no esta en la base`() = runTest {
        val contacts = FakeContacts(listOf(contact))
        val olvidados = mutableListOf<Pair<String, Boolean>>()
        val keys = FakeKeyExchange().apply { onForget = { olvidados += it to contacts.store.isEmpty() } }
        val chat = ChatService(FakeSignaling(), cipher, FakeMessages(), contacts, keys, RendezvousService(), FakeFileStore(), backgroundScope, testSessions(keys))

        chat.deleteContact(contact)

        assertEquals(listOf(contact.peerId to true), olvidados)
    }

    // --- Reengache de sesiones desincronizadas (DISENO-ratchet §1.9) ------------------------

    /** Un sobre con cabecera de ratchet que no se puede abrir por ninguna vía. */
    private fun sobreIlegible() = ByteArray(Ratchet.HEADER_BYTES + 24) { i ->
        if (i == 0) Ratchet.WIRE_VERSION else (i * 13 + 7).toByte()
    }

    /**
     * Scope para los tests del reengache, que se envía **lanzado** (el camino del buzón es
     * síncrono y no se puede bloquear con una llamada de red). `Unconfined` ejecuta el `launch`
     * en el acto y de forma determinista.
     *
     * Por qué no `backgroundScope` + `advanceUntilIdle()`, que sería lo natural: se midió y
     * **no ejecuta** el cuerpo del `launch` en este montaje. Costó tres hipótesis equivocadas
     * antes de comprobarlo en vez de razonarlo, así que queda escrito aquí.
     */
    private fun scopeInmediato() = CoroutineScope(Dispatchers.Unconfined)

    /**
     * La premisa de los tres tests de abajo: el sobre sintético tiene que **parecer** ratchet,
     * porque si no `onReceived` se va por la rama v1 y no hay reengache que probar. Se afirma
     * aparte para que un fallo diga *esto* en vez de "no salió el reengache".
     */
    @Test
    fun `el sobre sintetico parece un sobre de ratchet`() {
        val bytes = sobreIlegible()
        assertTrue(
            "size=${bytes.size} byte0=${bytes[0]} (esperado > ${Ratchet.HEADER_BYTES} y ${Ratchet.WIRE_VERSION})",
            Ratchet.looksLikeRatchet(bytes),
        )
    }

    /**
     * Cuando alguien reinstala, su linaje nuevo es mayor y **el nuestro se descarta**: sus
     * mensajes dejan de ser legibles para él hasta que escriba. Aquí somos el que lo sabe
     * —acabamos de fallar al abrir su sobre—, así que le mandamos algo para que adopte nuestro
     * linaje en vez de esperar a que el usuario escriba y perder mensajes por el camino.
     */
    @Test
    fun `un sobre de ratchet que no abre provoca un reengache`() = runTest {
        conRatchet {
            val signaling = FakeSignaling()
            val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(listOf(contactoV2)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), scopeInmediato(), testSessions(FakeKeyExchange()))

            assertNull(chat.onReceived(contactoV2.peerId, sobreIlegible()))

            // El log va en el mensaje a propósito: distingue "reengache enviado" de "no salió",
            // que es justo lo que no se puede adivinar desde un `expected 1 but was 0`.
            assertEquals("debería salir un reengache · log=${chat.log.value}", 1, signaling.sentAll.size)
        }
    }

    /**
     * Y **uno solo**: cualquiera de tus contactos podría mandar basura a propósito, y sin tope
     * eso nos haría emitir un mensaje por cada una.
     */
    @Test
    fun `el reengache no se repite con cada fallo`() = runTest {
        conRatchet {
            val signaling = FakeSignaling()
            val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(listOf(contactoV2)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), scopeInmediato(), testSessions(FakeKeyExchange()))

            repeat(5) { chat.onReceived(contactoV2.peerId, sobreIlegible()) }

            assertEquals(
                "cinco fallos seguidos, un solo reengache · log=${chat.log.value}",
                1,
                signaling.sentAll.size,
            )
        }
    }

    /**
     * Este test decía lo contrario hasta el 14 sep 2026 («sin ratchet no hay linajes que
     * desincronizar: no hay nada que reenganchar»), y ese era justo el punto ciego del hallazgo
     * H-1 de `docs/REVISION-protocolo-2026-09-14.md`: un contacto que aquí consta como v1 **y nos
     * escribe por ratchet** es uno cuya versión perdimos (lo borramos y lo volvimos a añadir,
     * importamos un `.krbk`). Callarse dejaba sus mensajes perdiéndose para siempre. Ahora se le
     * manda nuestro anuncio **por la clave estática** —sin sesión es lo único que abre— diciendo
     * qué tenemos apuntado de él, para que nos repita el suyo. Y sigue siendo uno solo por mucho
     * que insista, porque cualquiera de tus contactos podría mandar basura a propósito.
     */
    @Test
    fun `un contacto que consta como v1 y escribe por ratchet recibe un anuncio por la clave estatica`() = runTest {
        conRatchet {
            val signaling = FakeSignaling()
            val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), scopeInmediato(), testSessions(FakeKeyExchange()))

            repeat(3) { chat.onReceived(contact.peerId, sobreIlegible()) }

            assertEquals("uno solo, por mucho que insista · log=${chat.log.value}", 1, signaling.sentAll.size)
            // Se abre con la clave estática: si fuera por ratchet, esto lanzaría.
            val hello = MessageEnvelope.decode(cipher.decrypt(secret, signaling.sentAll.single()))
                as MessageEnvelope.Decoded.Hello
            assertEquals(ChatService.PROTOCOL_VERSION, hello.protocol)
            assertEquals("le decimos lo que tenemos apuntado de él", 0, hello.knows)
        }
    }

    // --- Filtro de quién puede abrirnos conexión (fuga de IP, security-model §5.1) ----------

    /**
     * La lista que se le pasa al transporte lleva los contactos **y los nodos**. Los nodos son
     * imprescindibles: el relay y AutoNAT necesitan poder hablarnos de vuelta, y si se
     * quedaran fuera la app se quedaría sin red.
     */
    @Test
    fun `the allowed-peer list carries contacts and infra nodes`() = runTest {
        val signaling = FakeSignaling()
        signaling.bootstrapAddr = "/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWNodo"
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.announceAndFind()

        val ultima = signaling.allowedPeers.last().lines()
        assertTrue("falta el contacto: $ultima", ultima.contains(contact.peerId))
        assertTrue("falta el nodo: $ultima", ultima.contains("12D3KooWNodo"))
    }

    /**
     * Un bloqueado no entra en la lista: además de no recibir nada, deja de poder sacarnos la
     * IP (que es lo que consigue quien logra abrirnos una conexión).
     */
    @Test
    fun `a blocked contact is left out of the allowed-peer list`() = runTest {
        val signaling = FakeSignaling()
        signaling.bootstrapAddr = "/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWNodo"
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(listOf(contact.copy(blocked = true))), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.refreshAllowedPeers()

        val ultima = signaling.allowedPeers.last().lines()
        assertFalse("el bloqueado no debería estar: $ultima", ultima.contains(contact.peerId))
        assertTrue("el nodo sí debería estar: $ultima", ultima.contains("12D3KooWNodo"))
    }

    /**
     * Bloquear mientras el ciclo WAN está fijando la lista: la última que llega al transporte tiene
     * que ser la nueva. Si el ciclo acabara después con la que leyó antes, el bloqueado volvería a
     * poder conectarse hasta el ciclo siguiente (E-15).
     */
    @Test
    fun `blocking during a WAN cycle is not undone by the list that cycle had read`() = runTest {
        val signaling = FakeSignaling()
        signaling.bootstrapAddr = "/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWNodo"
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        signaling.allowedGate = gate
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val ciclo = launch { chat.announceAndFind() }
        testScheduler.runCurrent()
        val bloqueo = launch { chat.setBlocked(contact, true) }
        testScheduler.runCurrent()
        gate.complete(Unit)
        ciclo.join()
        bloqueo.join()

        val ultima = signaling.allowedPeers.last().lines()
        assertFalse("el bloqueado vuelve a estar: $ultima", contact.peerId in ultima)
    }

    /**
     * Desde E-15, salir de la lista **cierra la conexión**. Un fallo al leer los contactos no puede
     * pasar por «no hay contactos»: cortaría las conexiones de todos, llamada en curso incluida.
     */
    @Test
    fun `a failed contact read keeps the previous allowed-peer list`() = runTest {
        val signaling = FakeSignaling()
        signaling.bootstrapAddr = "/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWNodo"
        val contacts = FakeContacts(listOf(contact))
        val chat = ChatService(signaling, cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.refreshAllowedPeers()

        contacts.failOnObserve = true
        chat.refreshAllowedPeers()
        chat.announceAndFind()

        assertTrue(contact.peerId in signaling.allowedPeers.last().lines())
    }

    /** El PeerID sale del multiaddr, también con `/p2p-circuit` detrás (direcciones de relay). */
    @Test
    fun `bootstrapPeerIds extracts one id per node, circuit form included`() = runTest {
        val chat = ChatService(FakeSignaling(), cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val ids = chat.bootstrapPeerIds(
            "/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWUno\n" +
                "  \n" +
                "/dns4/nodo.example/tcp/443/wss/p2p/12D3KooWDos\n" +
                "/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWUno/p2p-circuit\n" +
                "esto-no-es-un-multiaddr",
        )

        assertEquals(listOf("12D3KooWUno", "12D3KooWDos"), ids)
    }

    // --- Bloqueo de contacto ---------------------------------------------------------------

    private val blockedContact = contact.copy(blocked = true)

    /**
     * Lo que llega de un bloqueado se descarta: ni se persiste, ni avisa, ni sale por el flujo
     * de señales de llamada. Y `onReceived` devuelve null **sin lanzar**, que es lo que ack'ea
     * el sobre en el buzón: si lanzara, el nodo se lo reentregaría en cada ciclo para siempre.
     */
    @Test
    fun `incoming from a blocked contact is dropped, not persisted and not notified`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        val contacts = FakeContacts(listOf(blockedContact))
        val chat = ChatService(signaling, cipher, messages, contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        var notified = 0
        chat.setIncomingNotifier { _, _ -> notified++ }

        val text = cipher.encrypt(secret, MessageEnvelope.encodeText("m1", "hola".toByteArray()))
        assertNull(chat.onReceived(contact.peerId, text, mailboxId = "env-1", ts = 1L))
        val invite = cipher.encrypt(secret, MessageEnvelope.encodeCall("invite", "call-1", 1L))
        assertNull(chat.onReceived(contact.peerId, invite, mailboxId = "env-2", ts = 2L))

        assertTrue(messages.saved.isEmpty())
        assertEquals(0, notified)
        // El procesador del buzón lo da por procesado → el nodo borra el sobre en vez de
        // reentregarlo (si no, un bloqueado llenaría el cupo del destinatario indefinidamente).
        val processor: suspend (String, ByteArray, String, Long) -> Boolean =
            { p, c, i, t -> signaling.registeredMailboxProcessor!!(p, c, i, t, "") }
        assertTrue(processor(contact.peerId, text, "env-3", 3L))
    }

    /** Desbloquear devuelve el camino normal: lo siguiente que llega sí se guarda. */
    @Test
    fun `unblocking restores delivery`() = runTest {
        val messages = FakeMessages()
        val contacts = FakeContacts(listOf(blockedContact))
        val chat = ChatService(FakeSignaling(), cipher, messages, contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.setBlocked(blockedContact, false)
        assertFalse(contacts.store.getValue(contact.id).blocked)

        val text = cipher.encrypt(secret, MessageEnvelope.encodeText("m1", "hola".toByteArray()))
        assertEquals(MessageStatus.DELIVERED, chat.onReceived(contact.peerId, text)!!.status)
    }

    /** A un bloqueado no se le envía nada por ningún camino (mensaje, archivo o llamada). */
    @Test
    fun `nothing is sent to a blocked contact`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(blockedContact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        for (send in listOf<suspend () -> Unit>(
            { chat.send(blockedContact, "hola".toByteArray()) },
            { chat.sendImage(blockedContact, ByteArray(16)) },
            { chat.sendFile(blockedContact, "f.bin", "application/octet-stream", ByteArray(16)) },
            { chat.sendCallSignal(blockedContact, "invite", "call-1") },
            // Tocar una burbuja FALLIDA de antes del bloqueo tampoco puede reenviarla.
            { chat.retry(blockedContact, "cualquier-id") },
        )) {
            runCatching { send() }.let { assertTrue("debería rechazarse", it.isFailure) }
        }
        assertTrue(signaling.sentAll.isEmpty())
        assertTrue(signaling.mailboxDeposits.isEmpty())
        assertTrue(messages.saved.isEmpty()) // ni siquiera queda una burbuja propia FAILED
    }

    /**
     * Abrir el chat de un bloqueado limpia el badge local pero **no** manda acuse de lectura:
     * un ✓✓ le diría que sigues ahí leyéndole, que es justo la señal que no debe recibir.
     */
    @Test
    fun `reading a blocked conversation clears the badge without sending a receipt`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val text = cipher.encrypt(secret, MessageEnvelope.encodeText("m1", "hola".toByteArray()))
        chat.onReceived(contact.peerId, text)

        chat.markConversationRead(blockedContact)

        assertEquals(MessageStatus.READ, messages.saved.single().status) // solo vista local
        assertTrue(signaling.sentAll.isEmpty())
        assertTrue(signaling.mailboxDeposits.isEmpty())
    }

    /** El bloqueado sale del rendezvous: se deja de anunciar el punto de cita compartido. */
    @Test
    fun `a blocked contact is not announced in the rendezvous`() = runTest {
        val other = Contact(
            id = "c2", displayName = "Ana", peerId = "12D3KooWAna",
            publicKey = ByteArray(0), sharedSecret = ByteArray(32) { 9 },
        )
        val signaling = FakeSignaling()
        val rendezvous = RendezvousService()
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(listOf(blockedContact, other)), FakeKeyExchange(), rendezvous, FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        // Sin fijar la hora: cerca de la medianoche UTC se anuncian dos claves por contacto. La ventana
        // se toma antes y después por si cambia justo en medio.
        val antes = rendezvous.rendezvousWindow(other.sharedSecret!!)
        chat.announceAndFind()
        val deAna = antes + rendezvous.rendezvousWindow(other.sharedSecret!!)

        assertTrue("al no bloqueado sí se le anuncia", signaling.announced.isNotEmpty())
        assertTrue(
            "solo se anuncian claves del contacto no bloqueado",
            signaling.announced.all { a -> deAna.any { it.contentEquals(a) } },
        )
    }

    // --- Reconciliación de envíos fallidos (Fase 4 del plan; hallazgo A-7) ---

    @Test
    fun `retryFailed reenvia los FALLIDOS cuando vuelve la conexion`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        // Un envío que falla por las dos vías queda FAILED (antes se quedaba así para siempre).
        signaling.failOnSend = true
        signaling.failOnMailbox = true
        val failed = chat.send(contact, "no salió".toByteArray())
        assertEquals(MessageStatus.FAILED, failed.status)

        // Vuelve la conexión: el ciclo WAN reintenta solo.
        signaling.failOnSend = false
        signaling.failOnMailbox = false
        chat.retryFailed()

        assertEquals(MessageStatus.SENT, messages.findById(failed.id)!!.status)
        // Desde la v8 el sobre se guarda en claro, así que reintentar **vuelve a cifrarlo**:
        // los bytes de la red no son los mismos, pero el sobre —y sobre todo su id, que es
        // por donde el receptor deduplica— sí. Eso es lo que impide que salga duplicado.
        val reenviado = MessageEnvelope.decode(cipher.decrypt(secret, signaling.sentCiphertext!!))
        assertEquals(failed.id, (reenviado as MessageEnvelope.Decoded.Text).id)
        assertArrayEquals("no salió".toByteArray(), reenviado.body)
    }

    @Test
    fun `retryFailed no resucita un fallo antiguo`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val viejo = Message(
            id = "hace-semanas",
            conversationId = contact.id,
            senderId = "self",
            payload = MessageEnvelope.encodeText("hace-semanas", "viejo".toByteArray()),
            timestamp = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000,
            status = MessageStatus.FAILED,
        )
        messages.save(viejo)

        chat.retryFailed()

        assertTrue("un mensaje de hace un mes no debe salir solo", signaling.sentAll.isEmpty())
        assertEquals(MessageStatus.FAILED, messages.findById(viejo.id)!!.status)
    }

    @Test
    fun `retryFailed no reenvia nada a un contacto bloqueado`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        val contacts = FakeContacts(listOf(contact))
        val chat = ChatService(signaling, cipher, messages, contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        signaling.failOnSend = true
        signaling.failOnMailbox = true
        val failed = chat.send(contact, "no salió".toByteArray())
        signaling.failOnSend = false
        signaling.failOnMailbox = false

        chat.setBlocked(contact, true)
        chat.retryFailed()

        assertEquals(MessageStatus.FAILED, messages.findById(failed.id)!!.status)
        assertTrue("a un bloqueado no se le manda nada", signaling.sentAll.isEmpty())
    }

    // --- Mensajes que se quedaban en «enviando…» para siempre (23 dic 2026) ---

    private fun servicio(signaling: FakeSignaling, messages: FakeMessages, scope: CoroutineScope, contacts: FakeContacts = FakeContacts(listOf(contact))) =
        ChatService(signaling, cipher, messages, contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), scope, testSessions(FakeKeyExchange()))

    private fun propio(id: String, status: MessageStatus, haceMs: Long = 60_000L) = Message(
        id = id, conversationId = contact.id, senderId = "self",
        payload = MessageEnvelope.encodeText(id, "hola".toByteArray()),
        timestamp = System.currentTimeMillis() - haceMs, status = status,
    )

    /**
     * Un directo sin ruta bloquea 30 s, lo mismo que duraba el paso de reintentos: el plazo vencía
     * durante el envío, el mensaje no llegaba al buzón y se quedaba en PENDING, que nadie miraba.
     */
    @Test
    fun `un reintento cuyo directo tarda llega al buzon y no se queda enviando`() = runTest {
        val signaling = FakeSignaling().apply { duringSend = { blockLikeTheBridge(30_000L) } }
        val messages = FakeMessages().apply { save(propio("m1", MessageStatus.FAILED)) }
        val chat = servicio(signaling, messages, backgroundScope)
        chat.setBootstrap(validAddr)
        kotlinx.coroutines.delay(100_000L)

        assertEquals("log=${chat.log.value}", MessageStatus.SENT, messages.findById("m1")!!.status)
        assertEquals("log=${chat.log.value}", 1, signaling.mailboxDeposits.count { idDe(it.second) == "m1" })
        chat.setBootstrap("")
    }

    private fun idDe(wire: ByteArray): String? =
        (MessageEnvelope.decode(cipher.decrypt(secret, wire)) as? MessageEnvelope.Decoded.Text)?.id

    /** El proceso murió entre guardar el mensaje y enviarlo: al volver, sale solo. */
    @Test
    fun `un mensaje a medias de un proceso anterior se reenvia al conectar`() = runTest {
        val signaling = FakeSignaling().apply { bootstrapAddr = validAddr }
        val messages = FakeMessages().apply { save(propio("m1", MessageStatus.PENDING)) }
        val chat = servicio(signaling, messages, backgroundScope)
        chat.start()
        kotlinx.coroutines.delay(10_000L)

        assertEquals("log=${chat.log.value}", MessageStatus.SENT, messages.findById("m1")!!.status)
        chat.setBootstrap("")
    }

    /** Sin conexión, o si es viejo, no se reenvía solo, pero el usuario puede tocarlo. */
    @Test
    fun `sin conexion o si es antiguo un mensaje a medias pasa a no enviado`() = runTest {
        val sinRed = FakeSignaling().apply { bootstrapAddr = validAddr; failOnConnect = true }
        val m1 = FakeMessages().apply { save(propio("m1", MessageStatus.PENDING)) }
        val chat1 = servicio(sinRed, m1, backgroundScope)
        chat1.start()
        kotlinx.coroutines.delay(10_000L)
        assertEquals("log=${chat1.log.value}", MessageStatus.FAILED, m1.findById("m1")!!.status)
        chat1.setBootstrap("")

        // Con la WAN apagada no hay ciclos: lo recoge el arranque.
        val soloLan = FakeMessages().apply { save(propio("m2", MessageStatus.PENDING)) }
        servicio(FakeSignaling(), soloLan, backgroundScope).start()
        kotlinx.coroutines.delay(1_000L)
        assertEquals(MessageStatus.FAILED, soloLan.findById("m2")!!.status)

        val conRed = FakeSignaling().apply { bootstrapAddr = validAddr }
        val viejo = FakeMessages().apply { save(propio("m3", MessageStatus.PENDING, haceMs = 3L * 24 * 60 * 60 * 1000)) }
        val chat3 = servicio(conRed, viejo, backgroundScope)
        chat3.start()
        kotlinx.coroutines.delay(10_000L)
        assertEquals("log=${chat3.log.value}", MessageStatus.FAILED, viejo.findById("m3")!!.status)
        assertTrue("un mensaje de hace tres días no sale solo", conRed.sentAll.none { idDe(it) == "m3" })
        chat3.setBootstrap("")
    }

    /** La pantalla que enviaba se cierra (su `viewModelScope` se cancela) con el envío en marcha. */
    @Test
    fun `un envio cancelado por quien lo pidio se recupera en el ciclo siguiente`() = runTest {
        val signaling = FakeSignaling().apply { duringSend = { blockLikeTheBridge(30_000L) } }
        val messages = FakeMessages()
        val chat = servicio(signaling, messages, backgroundScope)
        val pantalla = launch { chat.send(contact, "hola".toByteArray()) }
        kotlinx.coroutines.delay(1_000L)
        pantalla.cancel()
        pantalla.join()
        val id = messages.saved.single().id
        assertEquals("la cancelación lo dejó a medias", MessageStatus.PENDING, messages.findById(id)!!.status)

        // Sin conexión no sale, pero deja de estar «enviando…» y se puede tocar.
        signaling.duringSend = null
        signaling.failOnConnect = true
        chat.setBootstrap(validAddr)
        kotlinx.coroutines.delay(10_000L)
        assertEquals("log=${chat.log.value}", MessageStatus.FAILED, messages.findById(id)!!.status)
        assertTrue(signaling.sentAll.isEmpty())

        signaling.failOnConnect = false
        kotlinx.coroutines.delay(ChatService.REDISCOVER_MS)
        assertEquals("log=${chat.log.value}", MessageStatus.SENT, messages.findById(id)!!.status)
        chat.setBootstrap("")
    }

    /** Lo que se está enviando ahora también está en PENDING: ni se da por fallido ni sale dos veces. */
    @Test
    fun `un envio en marcha no se toma por un mensaje a medias`() = runTest {
        val signaling = FakeSignaling().apply { duringSend = { kotlinx.coroutines.delay(20_000L) } }
        val messages = FakeMessages()
        val chat = servicio(signaling, messages, backgroundScope)
        val texto = launch { chat.send(contact, "hola".toByteArray()) }
        val archivo = launch { chat.sendFile(contact, "a.bin", "application/octet-stream", ByteArray(1024)) }
        kotlinx.coroutines.delay(1_000L)
        assertEquals(2, messages.saved.size)

        chat.retryFailed()
        assertTrue("log=${chat.log.value}", messages.saved.all { it.status == MessageStatus.PENDING })

        texto.join()
        archivo.join()
        assertTrue(messages.saved.all { it.status == MessageStatus.SENT })
        assertEquals("un texto, una meta y un trozo", 3, signaling.sentAll.size)
    }

    /** Dos pasadas a la vez, o una pasada y un toque del usuario, no envían el mismo mensaje dos veces. */
    @Test
    fun `dos reintentos a la vez no envian el mensaje dos veces`() = runTest {
        val signaling = FakeSignaling().apply { duringSend = { kotlinx.coroutines.delay(20_000L) } }
        val messages = FakeMessages().apply { save(propio("m1", MessageStatus.FAILED)) }
        val chat = servicio(signaling, messages, backgroundScope)
        val pasada = launch { chat.retryFailed() }
        kotlinx.coroutines.delay(1_000L)
        val toque = launch { chat.retry(contact, "m1") }
        val otra = launch { chat.retryFailed() }
        listOf(pasada, toque, otra).forEach { it.join() }

        assertEquals("log=${chat.log.value}", 1, signaling.sentAll.size)
        assertEquals(MessageStatus.SENT, messages.findById("m1")!!.status)
    }

    /** Un mensaje que no se puede cifrar no deja sin reintento a los que van detrás. */
    @Test
    fun `un mensaje que falla al preparar no bloquea a los demas ni se queda enviando`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages().apply {
            save(propio("m1", MessageStatus.FAILED, haceMs = 120_000L))
            save(propio("malo", MessageStatus.FAILED, haceMs = 60_000L)) // el más reciente va primero
        }
        val contacts = FakeContacts(listOf(contact))
        val cifradorRoto = object : chat.neto.krypta.core.MessageCipher by cipher {
            override fun encrypt(sharedSecret: ByteArray, plaintext: ByteArray): ByteArray {
                if ((MessageEnvelope.decode(plaintext) as? MessageEnvelope.Decoded.Text)?.id == "malo") error("no se puede cifrar")
                return cipher.encrypt(sharedSecret, plaintext)
            }
        }
        val chat = ChatService(signaling, cifradorRoto, messages, contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.retryFailed()

        assertEquals("log=${chat.log.value}", MessageStatus.SENT, messages.findById("m1")!!.status)
        assertEquals(MessageStatus.FAILED, messages.findById("malo")!!.status)
    }

    // --- fase 6: el envío con ratchet, encendido contacto a contacto ---

    /**
     * Ejecuta [body] con el envío por ratchet encendido y **deja el interruptor como estaba**.
     * Restaurarlo a `false` a pelo era un error latente: cuando el valor de producción pasó a
     * `true` (10 sep 2026), este helper lo habría apagado para el resto de la suite.
     */
    private inline fun conRatchet(body: () -> Unit) {
        val antes = ChatService.RATCHET_SEND
        ChatService.RATCHET_SEND = true
        try { body() } finally { ChatService.RATCHET_SEND = antes }
    }

    /** El contacto de enfrente, que ya anunció que sabe recibir v2. */
    private val contactoV2 get() = contact.copy(peerProtocol = ChatService.PROTOCOL_VERSION)

    private fun parte(
        me: String,
        peer: Contact,
        signaling: FakeSignaling = FakeSignaling(),
        messages: FakeMessages = FakeMessages(),
        fileStore: FakeFileStore = FakeFileStore(),
        contacts: FakeContacts = FakeContacts(listOf(peer)),
        scope: kotlinx.coroutines.CoroutineScope,
    ) = ChatService(
        signaling, cipher, messages, contacts, FakeKeyExchange(me), RendezvousService(),
        fileStore, scope, testSessions(FakeKeyExchange(me)),
    )

    @Test
    fun `a quien ha anunciado v2 se le escribe con ratchet, y al resto no`() = runTest {
        conRatchet {
            val conRatchetSignaling = FakeSignaling()
            val chatV2 = parte("12D3KooWSelf", contactoV2, conRatchetSignaling, scope = backgroundScope)
            kotlinx.coroutines.runBlocking { chatV2.send(contactoV2, "para el nuevo".toByteArray()) }
            assertTrue(
                "un contacto que anunció v2 debe recibir un sobre de ratchet",
                Ratchet.looksLikeRatchet(conRatchetSignaling.sentCiphertext!!),
            )

            // El mismo build, un contacto que no ha anunciado nada: sigue en v1.
            val v1Signaling = FakeSignaling()
            val chatV1 = parte("12D3KooWSelf", contact, v1Signaling, scope = backgroundScope)
            kotlinx.coroutines.runBlocking { chatV1.send(contact, "para el de siempre".toByteArray()) }
            val env = MessageEnvelope.decode(cipher.decrypt(secret, v1Signaling.sentCiphertext!!))
            assertEquals("para el de siempre", String((env as MessageEnvelope.Decoded.Text).body))
        }
    }

    /** Ida y vuelta completa entre dos clientes, cada uno con su propio estado de ratchet. */
    @Test
    fun `dos clientes conversan por ratchet de extremo a extremo`() = runTest {
        conRatchet {
            val contactoDeA = contact.copy(peerProtocol = 2) // para A, el otro es Bob
            // Ojo al id: "self" es el marcador de emisor propio en Room, así que un contacto
            // con ese id haría indistinguibles las dos mitades de la conversación.
            val contactoDeB = Contact(
                id = "contacto-a", displayName = "Yo", peerId = "12D3KooWSelf",
                publicKey = ByteArray(0), sharedSecret = secret, peerProtocol = 2,
            )
            val sigA = FakeSignaling()
            val sigB = FakeSignaling()
            val msgsB = FakeMessages()
            val a = parte("12D3KooWSelf", contactoDeA, sigA, scope = backgroundScope)
            val b = parte("12D3KooWBob", contactoDeB, sigB, messages = msgsB, scope = backgroundScope)

            kotlinx.coroutines.runBlocking {
                repeat(3) { i ->
                    val enviado = a.send(contactoDeA, "mensaje $i".toByteArray())
                    val recibido = b.onReceived("12D3KooWSelf", sigA.sentCiphertext!!)!!
                    assertEquals(enviado.id, recibido.id)
                    assertEquals(
                        "mensaje $i",
                        (b.content(contactoDeB, recibido) as MessageContent.Text).text,
                    )
                    // Y de vuelta, que es lo que hace girar la época.
                    val vuelta = b.send(contactoDeB, "respuesta $i".toByteArray())
                    val enA = a.onReceived("12D3KooWBob", sigB.sentCiphertext!!)!!
                    assertEquals(vuelta.id, enA.id)
                }
            }
            // B acaba con las dos mitades de la conversación: 3 recibidos y 3 enviados.
            assertEquals(3, msgsB.saved.count { it.senderId == contactoDeB.id })
            assertEquals(3, msgsB.saved.count { it.senderId == "self" })
            assertTrue("nada se guarda ya cifrado con la clave estática", msgsB.saved.none { it.encrypted })
        }
    }

    /** Un archivo troceado (ráfaga de sobres) entre dos extremos con ratchet. */
    @Test
    fun `un archivo troceado viaja completo por ratchet`() = runTest {
        conRatchet {
            val contactoDeA = contact.copy(peerProtocol = 2)
            // Ojo al id: "self" es el marcador de emisor propio en Room, así que un contacto
            // con ese id haría indistinguibles las dos mitades de la conversación.
            val contactoDeB = Contact(
                id = "contacto-a", displayName = "Yo", peerId = "12D3KooWSelf",
                publicKey = ByteArray(0), sharedSecret = secret, peerProtocol = 2,
            )
            val sigA = FakeSignaling()
            val fsB = FakeFileStore()
            val a = parte("12D3KooWSelf", contactoDeA, sigA, scope = backgroundScope)
            val b = parte("12D3KooWBob", contactoDeB, FakeSignaling(), fileStore = fsB, scope = backgroundScope)

            val bytes = ByteArray(120_000) { (it % 251).toByte() }
            kotlinx.coroutines.runBlocking {
                a.send(contactoDeA, "voy a mandarte algo".toByteArray())
                sigA.sentAll.clear()
                a.sendFile(contactoDeA, "cosa.bin", "application/octet-stream", bytes)
                // Todo lo que salió (meta + trozos) entra por el camino v2 del receptor.
                for (wire in sigA.sentAll.toList()) {
                    assertTrue("cada sobre debe ir con ratchet", Ratchet.looksLikeRatchet(wire))
                    b.onReceived("12D3KooWSelf", wire)
                }
            }
            assertArrayEquals("el archivo debe llegar idéntico", bytes, fsB.assembled)
        }
    }

    /**
     * D-3 de docs/AUDITORIA-2026-12-14.md: por ratchet, el último trozo se procesa **dentro** de
     * la transacción. Si la fila del archivo no se puede guardar, la transacción vuelve atrás,
     * el sobre no se confirma y el staging sigue ahí: la reentrega completa el archivo. Antes el
     * staging se borraba al ensamblar, la reentrega devolvía null, el sobre se confirmaba y el
     * archivo no volvía nunca.
     */
    @Test
    fun `un archivo cuya fila no se pudo guardar se completa al reentregarse, por ratchet`() = runTest {
        conRatchet {
            val contactoDeA = contact.copy(peerProtocol = 2)
            val contactoDeB = Contact(
                id = "contacto-a", displayName = "Yo", peerId = "12D3KooWSelf",
                publicKey = ByteArray(0), sharedSecret = secret, peerProtocol = 2,
            )
            val sigA = FakeSignaling()
            val sigB = FakeSignaling()
            val msgsB = FakeMessages()
            val fsB = FakeFileStore()
            val a = parte("12D3KooWSelf", contactoDeA, sigA, scope = backgroundScope)
            parte("12D3KooWBob", contactoDeB, sigB, messages = msgsB, fileStore = fsB, scope = backgroundScope)
            val buzon: suspend (ByteArray, String) -> Boolean =
                { c, id -> sigB.registeredMailboxProcessor!!("12D3KooWSelf", c, id, 1L, "") }

            val bytes = ByteArray(60 * 1024) { (it % 251).toByte() }
            kotlinx.coroutines.runBlocking {
                a.sendFile(contactoDeA, "doc.pdf", "application/pdf", bytes)
                val envs = sigA.sentAll.toList()
                assertEquals(3, envs.size) // meta + 2 trozos
                assertTrue(envs.all { Ratchet.looksLikeRatchet(it) })
                assertTrue(buzon(envs[0], "env-meta"))
                assertTrue(buzon(envs[1], "env-k0"))

                // El último trozo ensambla el archivo, pero la fila no se puede guardar.
                msgsB.failOnSave = true
                assertFalse("sin fila no se confirma", buzon(envs[2], "env-k1"))
                assertTrue(msgsB.saved.none { it.senderId == contactoDeB.id })
                assertTrue("sin confirmar, el staging no se suelta", fsB.commits.isEmpty())

                // Reentrega: el mismo archivo, ya con su fila, y solo entonces se suelta el staging.
                msgsB.failOnSave = false
                assertTrue(buzon(envs[2], "env-k1"))
            }
            assertArrayEquals(bytes, fsB.assembled)
            assertEquals(1, msgsB.saved.count { it.senderId == contactoDeB.id })
            assertEquals(1, fsB.commits.size)
        }
    }

    /**
     * El estado del ratchet se guarda **antes** de que los bytes salgan. Si se guardara después
     * y el envío fallara, el siguiente mensaje reutilizaría la misma clave —y el mismo nonce de
     * AES-GCM—, que es la forma clásica de romper del todo un cifrado autenticado.
     */
    @Test
    fun `un envio que falla deja el ratchet avanzado y no repite clave`() = runTest {
        conRatchet {
            val signaling = FakeSignaling().apply { failOnSend = true; failOnMailbox = true }
            val store = FakeRatchetStore()
            val sessions = testSessions(FakeKeyExchange("12D3KooWSelf"), store)
            val chat = ChatService(
                signaling, cipher, FakeMessages(), FakeContacts(listOf(contactoV2)),
                FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, sessions,
            )

            kotlinx.coroutines.runBlocking {
                val fallido = chat.send(contactoV2, "no sale".toByteArray())
                assertEquals(MessageStatus.FAILED, fallido.status)
                assertTrue("el estado debe estar guardado aunque el envío fallara", store.sessions.isNotEmpty())
                val primerEstado = store.sessions.getValue(contactoV2.id).toList()

                signaling.failOnSend = false
                signaling.failOnMailbox = false
                chat.send(contactoV2, "este sí".toByteArray())
                assertNotEquals(
                    "el segundo mensaje no puede salir del mismo estado que el primero",
                    primerEstado,
                    store.sessions.getValue(contactoV2.id).toList(),
                )
            }
        }
    }

    @Test
    fun `eliminar un contacto olvida su sesion de ratchet`() = runTest {
        conRatchet {
            val store = FakeRatchetStore()
            val sessions = testSessions(FakeKeyExchange("12D3KooWSelf"), store)
            val contacts = FakeContacts(listOf(contactoV2))
            val chat = ChatService(
                FakeSignaling(), cipher, FakeMessages(), contacts, FakeKeyExchange(),
                RendezvousService(), FakeFileStore(), backgroundScope, sessions,
            )

            kotlinx.coroutines.runBlocking {
                chat.send(contactoV2, "hola".toByteArray())
                assertTrue(store.sessions.isNotEmpty())
                chat.deleteContact(contactoV2)
                assertTrue("la sesión se va con el contacto", store.sessions.isEmpty())
            }
        }
    }

    // --- v2 del transporte: recepción por ratchet y anuncio de capacidad (fase 5) ---

    /** El ratchet del "otro extremo", para fabricar sobres v2 como los fabricaría su móvil. */
    private fun emisorRatchet(): Pair<Ratchet, RatchetState> {
        val ratchet = Ratchet(JdkCurve25519())
        // Los PeerID van cruzados respecto al receptor: el sentido de cada cadena sale de
        // ordenarlos, así que invertirlos sería exactamente el error que rompería la sesión.
        return ratchet to ratchet.initial(secret, contact.peerId, "12D3KooWSelf", lineage = 1_000L)
    }

    @Test
    fun `un sobre de ratchet entrante se abre y se persiste`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val (ratchet, estado) = emisorRatchet()
        val sobre = MessageEnvelope.encodeText("rtc-1", "por ratchet".toByteArray())
        val wire = ratchet.encrypt(estado, sobre).ciphertext
        assertTrue("debe parecer un sobre v2", Ratchet.looksLikeRatchet(wire))

        val recibido = chat.onReceived(contact.peerId, wire)!!

        assertEquals("rtc-1", recibido.id)
        assertEquals("por ratchet", (chat.content(contact, recibido) as MessageContent.Text).text)
        assertFalse("se guarda el sobre en claro", messages.findById("rtc-1")!!.encrypted)
    }

    /**
     * La reentrega del buzón de un sobre v2 ya procesado **no puede parecer basura**: su clave
     * está gastada. Se reconoce por huella y se descarta, que es además lo que lo ack'ea en el
     * nodo en vez de dejarlo volviendo cada ciclo.
     */
    @Test
    fun `una reentrega de un sobre de ratchet se descarta sin duplicar`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val (ratchet, estado) = emisorRatchet()
        val wire = ratchet.encrypt(estado, MessageEnvelope.encodeText("rtc-2", "una vez".toByteArray())).ciphertext

        assertNotNull(chat.onReceived(contact.peerId, wire, mailboxId = "env-1"))
        assertNull("la reentrega no debe crear otra burbuja", chat.onReceived(contact.peerId, wire, mailboxId = "env-1"))
        assertEquals(1, messages.saved.size)
    }

    @Test
    fun `un anuncio de capacidad apunta la version del contacto y no crea burbuja`() = runTest {
        val messages = FakeMessages()
        val contacts = FakeContacts(listOf(contact))
        val chat = ChatService(FakeSignaling(), cipher, messages, contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val anuncio = cipher.encrypt(secret, MessageEnvelope.encodeHello(2))
        val resultado = chat.onReceived(contact.peerId, anuncio)

        assertNull("un anuncio no es un mensaje", resultado)
        assertTrue("no debe crear burbuja", messages.saved.isEmpty())
        assertEquals(2, contacts.findById(contact.id)!!.peerProtocol)
    }

    @Test
    fun `la capacidad no se anuncia en cada ciclo`() = runTest {
        val signaling = FakeSignaling()
        val contacts = FakeContacts(listOf(contact))
        val chat = ChatService(signaling, cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.announceCapabilities()
        chat.announceCapabilities()

        assertEquals("no debe repetirse en cada ciclo", 1, signaling.sentAll.size)
        val env = MessageEnvelope.decode(cipher.decrypt(secret, signaling.sentAll.single()))
        assertEquals(ChatService.PROTOCOL_VERSION, (env as MessageEnvelope.Decoded.Hello).protocol)
        assertEquals(ChatService.PROTOCOL_VERSION, contacts.findById(contact.id)!!.announcedProtocol)
    }

    /** Si no salió por ninguna vía, no se da por anunciado: se reintenta en el próximo ciclo. */
    @Test
    fun `un anuncio que no sale se reintenta`() = runTest {
        val signaling = FakeSignaling().apply { failOnSend = true; failOnMailbox = true }
        val contacts = FakeContacts(listOf(contact))
        val chat = ChatService(signaling, cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.announceCapabilities()
        assertEquals(0, contacts.findById(contact.id)!!.announcedProtocol)

        signaling.failOnSend = false
        signaling.failOnMailbox = false
        chat.announceCapabilities()
        assertEquals(ChatService.PROTOCOL_VERSION, contacts.findById(contact.id)!!.announcedProtocol)
    }

    @Test
    fun `a un contacto bloqueado no se le anuncia nada`() = runTest {
        val signaling = FakeSignaling()
        val contacts = FakeContacts(listOf(contact.copy(blocked = true)))
        val chat = ChatService(signaling, cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.announceCapabilities()

        assertTrue(signaling.sentAll.isEmpty())
        assertEquals(0, contacts.findById(contact.id)!!.announcedProtocol)
    }

    /**
     * **Uno de cada 256 mensajes v1 largos empieza por el byte de versión del ratchet**: el
     * sobre v1 es `nonce(12) ‖ ct+tag` y el nonce es aleatorio. No es un caso rebuscado, es el
     * ~0,4% de todo lo que pase de los 86 bytes — o sea, fotos, trozos de archivo y cualquier
     * texto de más de un par de líneas. (Lo más corto que eso nunca se confunde, porque
     * `looksLikeRatchet` exige además el tamaño mínimo de una cabecera; el test lo descubrió
     * solo, fallando con un mensaje corto que no había forma de disfrazar.)
     *
     * La cabecera es una pista para decidir en qué orden intentarlo; quien decide es el AEAD, y
     * si v2 no abre hay que caer a v1 en vez de perder el mensaje.
     */
    @Test
    fun `un mensaje v1 que parece de ratchet se entrega igual`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        // Se cifra hasta que el nonce empiece por 0x02, que es lo que pasa solo por azar.
        val texto = "hola de la vieja escuela, " + "y algo más de longitud para pasar de 86 bytes ".repeat(3)
        val sobre = MessageEnvelope.encodeText("v1-disfrazado", texto.toByteArray())
        var wire = cipher.encrypt(secret, sobre)
        var intentos = 0
        while (!Ratchet.looksLikeRatchet(wire) && intentos++ < 10_000) {
            wire = cipher.encrypt(secret, sobre)
        }
        assertTrue("no se pudo fabricar el caso en 10.000 intentos", Ratchet.looksLikeRatchet(wire))

        val recibido = chat.onReceived(contact.peerId, wire)!!

        assertEquals("v1-disfrazado", recibido.id)
        assertEquals(texto, (chat.content(contact, recibido) as MessageContent.Text).text)
    }

    /**
     * Lo que no se puede abrir por ninguna vía se descarta con una línea de diagnóstico. Antes
     * se persistía el ciphertext como "texto legado" y salía una burbuja de basura.
     */
    @Test
    fun `un mensaje ilegible no crea una burbuja de basura`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val basura = ByteArray(64) { it.toByte() }
        assertNull(chat.onReceived(contact.peerId, basura, mailboxId = "env-basura"))
        assertTrue(messages.saved.isEmpty())
    }

    // --- v8: el historial deja de guardarse cifrado con la clave estática ---

    /**
     * Una fila anterior a la v8 guarda su ciphertext y **se sigue leyendo igual**. Es la
     * condición para que la conversión pueda ir en segundo plano sin que el usuario vea nada
     * raro mientras tanto (y para que una fila que no se pueda convertir nunca desaparezca).
     */
    @Test
    fun `un mensaje de antes de la v8 se lee sin convertirlo`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val viejo = Message(
            id = "v7-1",
            conversationId = contact.id,
            senderId = contact.id,
            payload = cipher.encrypt(secret, MessageEnvelope.encodeText("v7-1", "del pasado".toByteArray())),
            timestamp = 1,
            status = MessageStatus.DELIVERED,
            encrypted = true,
        )
        messages.save(viejo)

        val contenido = chat.content(contact, viejo)
        assertEquals("del pasado", (contenido as MessageContent.Text).text)
    }

    @Test
    fun `unsealHistory convierte el historial y lo deja legible`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        repeat(3) { i ->
            messages.save(
                Message(
                    id = "v7-$i",
                    conversationId = contact.id,
                    senderId = contact.id,
                    payload = cipher.encrypt(secret, MessageEnvelope.encodeText("v7-$i", "hola $i".toByteArray())),
                    timestamp = i.toLong(),
                    status = MessageStatus.DELIVERED,
                    encrypted = true,
                ),
            )
        }

        chat.unsealHistory()

        assertTrue("no debe quedar nada cifrado con la clave estática", messages.saved.none { it.encrypted })
        repeat(3) { i ->
            val m = messages.findById("v7-$i")!!
            // Y el contenido es el mismo, ahora legible sin descifrar.
            assertEquals("hola $i", (chat.content(contact, m) as MessageContent.Text).text)
            val env = MessageEnvelope.decode(m.payload)
            assertEquals("v7-$i", (env as MessageEnvelope.Decoded.Text).id)
        }
    }

    /**
     * Regresión del bucle infinito: una fila que no se puede abrir (corrupta, o de un contacto
     * que ya no está) **no puede bloquear el resto del historial**. Sin el desplazamiento, la
     * consulta devolvería siempre la misma fila y el resto no se convertiría jamás.
     */
    @Test
    fun `unsealHistory salta lo que no puede abrir y sigue con el resto`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        fun legado(id: String, payload: ByteArray) = Message(
            id = id, conversationId = contact.id, senderId = contact.id,
            payload = payload, timestamp = 1, status = MessageStatus.DELIVERED, encrypted = true,
        )
        messages.save(legado("ok-1", cipher.encrypt(secret, MessageEnvelope.encodeText("ok-1", "uno".toByteArray()))))
        messages.save(legado("corrupto", "esto no descifra".toByteArray()))
        messages.save(legado("ok-2", cipher.encrypt(secret, MessageEnvelope.encodeText("ok-2", "dos".toByteArray()))))

        chat.unsealHistory(batch = 1)

        assertFalse(messages.findById("ok-1")!!.encrypted)
        assertFalse("el de después del corrupto también se convierte", messages.findById("ok-2")!!.encrypted)
        assertTrue("el ilegible se queda como estaba, no se destruye", messages.findById("corrupto")!!.encrypted)
    }

    /** Una fila anterior a la v8 se reenvía tal cual: sus bytes ya son los de la red. */
    @Test
    fun `reintentar un mensaje de antes de la v8 reenvia su ciphertext`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val original = cipher.encrypt(secret, MessageEnvelope.encodeText("v7-fallido", "reintento".toByteArray()))
        messages.save(
            Message(
                id = "v7-fallido", conversationId = contact.id, senderId = "self",
                payload = original, timestamp = System.currentTimeMillis(),
                status = MessageStatus.FAILED, encrypted = true,
            ),
        )

        chat.retry(contact, "v7-fallido")

        assertArrayEquals(original, signaling.sentCiphertext)
    }

    // --- El id lo elige el emisor: no debe poder pisar otra conversación (hallazgo A-9) ---

    @Test
    fun `un entrante no puede sobrescribir el mensaje de otra conversacion`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val ajeno = Message(
            id = "id-en-disputa",
            conversationId = "otra-conversacion",
            senderId = "otra-conversacion",
            payload = "intacto".toByteArray(),
            timestamp = 1,
            status = MessageStatus.DELIVERED,
        )
        messages.save(ajeno)

        val forjado = cipher.encrypt(secret, MessageEnvelope.encodeText("id-en-disputa", "pisado".toByteArray()))
        val result = chat.onReceived(contact.peerId, forjado)

        assertNull("no debe persistirse encima de un mensaje ajeno", result)
        assertEquals(ajeno, messages.findById("id-en-disputa"))
    }

    @Test
    fun `un acuse de lectura solo marca mensajes de quien lo envia`() = runTest {
        val messages = FakeMessages()
        val chat = ChatService(FakeSignaling(), cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val paraOtro = Message(
            id = "m-de-otro-chat",
            conversationId = "otra-conversacion",
            senderId = "self",
            payload = ByteArray(1),
            timestamp = 1,
            status = MessageStatus.SENT,
        )
        messages.save(paraOtro)

        val acuse = cipher.encrypt(secret, MessageEnvelope.encodeRead(listOf("m-de-otro-chat")))
        chat.onReceived(contact.peerId, acuse)

        assertEquals(
            "nadie puede marcar como leído lo que se envió a otro contacto",
            MessageStatus.SENT,
            messages.findById("m-de-otro-chat")!!.status,
        )
    }

    // --- Ventana de solape del rendezvous (hallazgo A-8) ---

    @Test
    fun `el rendezvous se anuncia con la ventana de solape del dia`() = runTest {
        val signaling = FakeSignaling()
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.announceAndFind()

        // Sin fijar la hora: se comprueba la propiedad, no el instante — se anuncia la clave
        // de hoy y, como mucho, una de las contiguas (la ventana de solape).
        val rdv = RendezvousService()
        val hoy = java.time.LocalDate.now(java.time.ZoneOffset.UTC)
        val admisibles = listOf(hoy.minusDays(1), hoy, hoy.plusDays(1))
            .map { rdv.rendezvousFor(secret, it) }
        assertTrue("1 o 2 claves, nunca más", signaling.announced.size in 1..2)
        assertTrue(
            "la clave del día siempre se anuncia",
            signaling.announced.any { it.contentEquals(rdv.rendezvousFor(secret, hoy)) },
        )
        assertTrue(
            "no debe anunciarse ninguna clave fuera de la ventana",
            signaling.announced.all { a -> admisibles.any { it.contentEquals(a) } },
        )
    }

    // --- Buzón ciego: recepción por etiqueta (docs/DISENO-buzon-ciego.md) ---

    private fun etiquetaDe(c: Contact, chat: ChatService): String =
        MailboxLabel.toHex(
            MailboxLabel.outbox(c.sharedSecret!!, myPeerId = c.peerId, theirPeerId = chat.myPeerId()),
        )

    @Test
    fun `la retirada pide las etiquetas de recepcion de cada contacto`() = runTest {
        val signaling = FakeSignaling()
        signaling.bootstrapAddr = "/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWNodo"
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.pollOnce() // arranca y retira el buzón

        val pedidas = signaling.fetchedLabels.lines().filter { it.isNotBlank() }
        assertEquals("dos etiquetas por contacto: la semana en curso y la anterior", 2, pedidas.size)
        assertTrue("son las de recepción de ese contacto", pedidas.contains(etiquetaDe(contact, chat)))
    }

    @Test
    fun `un sobre ciego se atribuye al contacto por su etiqueta`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        signaling.bootstrapAddr = "/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWNodo"
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.pollOnce() // construye el índice de etiquetas

        val ciphertext = cipher.encrypt(secret, MessageEnvelope.encodeText("mid-ciego", "hola a ciegas".toByteArray()))
        // Sin remitente: en v2 el nodo no lo manda. Quien identifica al contacto es la etiqueta.
        val ok = signaling.registeredMailboxProcessor!!("", ciphertext, "env-c", 1L, etiquetaDe(contact, chat))

        assertTrue("debía confirmarse tras persistir", ok)
        val guardado = messages.saved.single()
        assertEquals(contact.id, guardado.conversationId)
        assertEquals("el mensaje es del contacto, no propio", contact.id, guardado.senderId)
        assertEquals("hola a ciegas", String(chat.decrypt(contact, guardado)))
    }

    /**
     * **Limitación conocida, fijada a propósito** (H-5 de `docs/REVISION-protocolo-2026-09-14.md`,
     * W-3 de la especificación). La autenticación del remitente es la del secreto compartido `S`,
     * y `S` sale igual de la privada de cualquiera de los dos extremos. Quien robe **tu** identidad
     * —por ejemplo, tu `.krbk` con su frase— calcula el mismo `S` que cada uno de tus contactos
     * **sin tener la privada de ninguno**, y puede escribirte como cualquiera de ellos: suplantación
     * ante el compromiso de la propia clave (KCI). Krypta no promete resistirla (15 sep 2026).
     *
     * Lo que fija el test es **por qué vía entra y por cuál no**:
     *
     * - **buzón ciego**: el sobre no lleva remitente y lo atribuye la etiqueta, que también sale de
     *   `S`. Entra como del contacto;
     * - **buzón por PeerID, con un nodo honrado**: el nodo pone de remitente la identidad del stream,
     *   que es la robada, o sea tu propio PeerID. No es un contacto y no entra;
     * - **pero con un nodo que miente** sobre el remitente también entra: esa negativa depende de
     *   que el nodo sea honrado.
     *
     * Por stream directo no hace falta probarlo: el remitente lo autentica libp2p con la clave del
     * contacto, que el ladrón no tiene. Si algún cambio lo cierra (firmar los sobres con la
     * identidad), este test tiene que cambiar con él.
     */
    @Test
    fun `con tu identidad robada te pueden escribir como cualquier contacto por el buzon ciego`() = runTest {
        val curva = JdkCurve25519()
        val yo = curva.generateKeyPair() // este móvil, la víctima
        val bob = curva.generateKeyPair() // el contacto al que se suplanta
        val sDeMiMovil = curva.agree(yo.privateKey, bob.publicKey)
        // El ladrón tiene mi privada y la pública de Bob, que es su PeerID. La de Bob no le hace falta.
        val robada = yo.privateKey.copyOf()
        val sDelLadron = curva.agree(robada, bob.publicKey)
        assertArrayEquals(
            "sin la privada de Bob, el ladrón calcula el mismo S que Bob",
            curva.agree(bob.privateKey, yo.publicKey),
            sDelLadron,
        )

        val bobContacto = contact.copy(sharedSecret = sDeMiMovil)
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        signaling.bootstrapAddr = "/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWNodo"
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(bobContacto)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.pollOnce() // construye el índice de etiquetas
        val procesar = signaling.registeredMailboxProcessor!!

        // Todo lo que sigue lo fabrica el ladrón con S y los dos PeerID, nada más.
        fun comoBob(id: String, texto: String) =
            cipher.encrypt(sDelLadron, MessageEnvelope.encodeText(id, texto.toByteArray()))
        val etiqueta = MailboxLabel.toHex(
            MailboxLabel.outbox(sDelLadron, myPeerId = bobContacto.peerId, theirPeerId = chat.myPeerId()),
        )

        // 1. Buzón ciego: entra como de Bob.
        assertTrue(procesar("", comoBob("kci-ciego", "soy Bob"), "env-1", 1L, etiqueta))
        val suplantado = messages.saved.single()
        assertEquals("el buzón ciego lo atribuye a Bob", bobContacto.id, suplantado.senderId)
        assertEquals("soy Bob", String(chat.decrypt(bobContacto, suplantado)))

        // 2. Buzón por PeerID con un nodo honrado: el remitente es la identidad robada, la mía.
        procesar(chat.myPeerId(), comoBob("kci-peerid", "soy Bob otra vez"), "env-2", 2L, "")
        assertEquals("por PeerID y con un nodo honrado no entra", 1, messages.saved.size)

        // 3. Un nodo que miente sobre el remitente sí lo cuela.
        assertTrue(procesar(bobContacto.peerId, comoBob("kci-nodo", "soy Bob, dice el nodo"), "env-3", 3L, ""))
        assertEquals(2, messages.saved.size)
        assertEquals("con un nodo que miente, también entra", bobContacto.id, messages.saved.last().senderId)
    }

    /**
     * E-16 de docs/AUDITORIA-2026-12-18.md. La etiqueta la conocen los dos miembros de la pareja, así
     * que un bloqueado puede dejar un sobre bajo la suya y preguntar al nodo si sigue ahí. Si se
     * retirara, su desaparición le diría cuándo estás en línea. Ni se pide ni se escucha.
     */
    @Test
    fun `las etiquetas de un bloqueado ni se piden ni se escuchan`() = runTest {
        val signaling = FakeSignaling()
        signaling.bootstrapAddr = "/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWNodo"
        val otra = contact.copy(id = "c2", peerId = "12D3KooWCarla", sharedSecret = ByteArray(32) { 9 })
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(listOf(blockedContact, otra)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.pollOnce()
        testScheduler.runCurrent()

        for (labels in listOf(signaling.fetchedLabels, signaling.wakeLabels)) {
            val pedidas = labels.lines().filter { it.isNotBlank() }
            assertFalse("la del bloqueado no", etiquetaDe(blockedContact, chat) in pedidas)
            assertTrue("la de los demás sí", etiquetaDe(otra, chat) in pedidas)
        }
    }

    /**
     * El mismo caso con una retirada ya en marcha al bloquear: el nodo entrega un sobre cuya etiqueta
     * se pidió antes. No se guarda, y **no se confirma**: confirmarlo lo borraría del nodo.
     */
    @Test
    fun `un sobre ciego de un recien bloqueado se queda en el nodo y llega al desbloquear`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        signaling.bootstrapAddr = "/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWNodo"
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.pollOnce()
        val sobre = cipher.encrypt(secret, MessageEnvelope.encodeText("mid-b", "¿estás?".toByteArray()))
        val etiqueta = etiquetaDe(contact, chat)

        chat.setBlocked(contact, true)
        assertFalse("no se confirma", signaling.registeredMailboxProcessor!!("", sobre, "env-b", 1L, etiqueta))
        assertTrue("ni se guarda", messages.saved.isEmpty())

        // Al desbloquear, el ciclo WAN se adelanta y vuelve a pedir su etiqueta.
        testScheduler.runCurrent()
        signaling.fetchedLabels = ""
        chat.setBlocked(contact.copy(blocked = true), false)
        testScheduler.runCurrent()
        assertTrue("se vuelve a pedir sin esperar al ciclo", etiqueta in signaling.fetchedLabels.lines())
        assertTrue(signaling.registeredMailboxProcessor!!("", sobre, "env-b", 1L, etiqueta))
        assertEquals("mid-b", messages.saved.single().id)
    }

    @Test
    fun `una etiqueta desconocida no se confirma, para no destruir el sobre`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        signaling.bootstrapAddr = "/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWNodo"
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.pollOnce()

        val ajena = "f".repeat(64)
        val ok = signaling.registeredMailboxProcessor!!("", ByteArray(64), "env-x", 1L, ajena)

        // Confirmar lo borraría del nodo. Si la etiqueta no se resuelve —índice desfasado por
        // la rotación de semana, contacto recién añadido— más vale que vuelva en el próximo
        // ciclo que perderlo para siempre.
        assertFalse("no debe confirmarse lo que no se ha sabido atribuir", ok)
        assertTrue(messages.saved.isEmpty())
    }

    /**
     * A ciegas solo a quien ha anunciado que retira por etiquetas; al resto por PeerID.
     * Depositar a ciegas donde el otro aún no mira perdería el mensaje (caducaría en el nodo).
     */
    @Test
    fun `el deposito ciego se decide por contacto, segun lo que haya anunciado`() = runTest {
        val v1 = FakeSignaling().apply { failOnSend = true } // fuerza la caída al buzón
        parte("12D3KooWSelf", contact, v1, scope = backgroundScope).send(contact, "por buzón".toByteArray())
        assertEquals("sin anuncio, por PeerID", "", v1.depositLabels.single())

        val v2 = FakeSignaling().apply { failOnSend = true }
        parte("12D3KooWSelf", contactoV2, v2, scope = backgroundScope).send(contactoV2, "a ciegas".toByteArray())
        assertEquals(
            "quien anunció v2 ya retira por etiquetas: se le deposita bajo la suya",
            MailboxLabel.toHex(MailboxLabel.outbox(secret, "12D3KooWSelf", contact.peerId)),
            v2.depositLabels.single(),
        )

        // El interruptor global sigue mandando: apagarlo devuelve todos los depósitos a v1.
        val antes = ChatService.BLIND_DEPOSIT
        ChatService.BLIND_DEPOSIT = false
        try {
            val apagado = FakeSignaling().apply { failOnSend = true }
            parte("12D3KooWSelf", contactoV2, apagado, scope = backgroundScope).send(contactoV2, "v1".toByteArray())
            assertEquals("", apagado.depositLabels.single())
        } finally {
            ChatService.BLIND_DEPOSIT = antes
        }
    }

    /**
     * Dos extremos recién añadidos hacen el intercambio de anuncios de capacidad y después el
     * usuario de A escribe. Devuelve la cabecera de ese primer mensaje y los dos servicios.
     *
     * [relojDeA] adelanta o atrasa el reloj de A al crear su sesión: los linajes son la hora
     * local de cada móvil, y **de eso depende en qué época sale el primer mensaje** (ver los
     * dos tests de abajo). Se siembra el estado en el almacén de A en vez de tocar el reloj
     * del sistema, que es lo que `RatchetSessions.stateFor` haría con `now`.
     */
    private fun primerMensajeTrasAnadirse(
        scope: kotlinx.coroutines.CoroutineScope,
        relojDeA: Long,
    ): Triple<Ratchet.Header, Pair<ChatService, ChatService>, Pair<FakeSignaling, FakeSignaling>> {
        val contactoDeB = Contact(
            id = "contacto-a", displayName = "Yo", peerId = "12D3KooWSelf",
            publicKey = ByteArray(0), sharedSecret = secret,
        )
        val sigA = FakeSignaling()
        val sigB = FakeSignaling()
        val contactsA = FakeContacts(listOf(contact))
        val contactsB = FakeContacts(listOf(contactoDeB))
        val storeA = FakeRatchetStore().apply {
            sessions[contact.id] = Ratchet(JdkCurve25519())
                .initial(secret, "12D3KooWSelf", contact.peerId, lineage = System.currentTimeMillis() + relojDeA)
                .encode()
        }
        val a = ChatService(
            sigA, cipher, FakeMessages(), contactsA, FakeKeyExchange("12D3KooWSelf"), RendezvousService(),
            FakeFileStore(), scope, testSessions(FakeKeyExchange("12D3KooWSelf"), storeA),
        )
        val b = parte("12D3KooWBob", contactoDeB, sigB, contacts = contactsB, scope = scope)

        return kotlinx.coroutines.runBlocking {
            // 1. A anuncia; como no sabe qué habla B, va por el camino estático.
            a.announceCapabilities()
            // Abriéndolo, no mirando el primer byte: es de un nonce al azar y una de cada 256 veces
            // coincide con el del ratchet.
            cipher.decrypt(secret, sigA.sentCiphertext!!)
            assertNull(b.onReceived("12D3KooWSelf", sigA.sentCiphertext!!))
            // 2. B ya sabe que A habla v3: su anuncio va por el ratchet (época 0, con propuesta).
            b.announceCapabilities()
            assertEquals(0, Ratchet.Header.decode(sigB.sentCiphertext!!)!!.epoch)
            assertNull(a.onReceived("12D3KooWBob", sigB.sentCiphertext!!))
            // 3. El usuario de A escribe.
            val contactoActual = contactsA.findById(contact.id)!!
            assertEquals(ChatService.PROTOCOL_VERSION, contactoActual.peerProtocol)
            a.send(contactoActual, "hola".toByteArray())
            val recibido = b.onReceived("12D3KooWSelf", sigA.sentCiphertext!!)!!
            assertEquals("hola", (b.content(contactsB.findById(contactoDeB.id)!!, recibido) as MessageContent.Text).text)
            Triple(Ratchet.Header.decode(sigA.sentCiphertext!!)!!, a to b, sigA to sigB)
        }
    }

    /**
     * La época 0 se deriva del secreto compartido y no tiene secreto hacia adelante. Este test
     * fija **dónde acaba** esa exposición al añadir un contacto, que no es donde se pensaba:
     * el intercambio de anuncios de capacidad no basta. Cada lado crea su sesión por su cuenta
     * con su hora local como linaje; en el caso normal el receptor la crea **después** y su
     * linaje es mayor, así que abre el anuncio de B por `openOld` (la época 0 de cualquier
     * linaje es derivable) sin adoptar el linaje menor —y no puede, ver `RatchetTest`—, y **el
     * primer mensaje del usuario sale en la época 0**. Solo la primera respuesta de B saca a
     * los dos. Es el coste que documenta `DISENO-ratchet.md` §1.8.4; si algún cambio lo
     * alargara (que la respuesta de B tampoco avanzara), este test lo diría.
     */
    @Test
    fun `al anadirse, el primer mensaje del usuario va en epoca 0 y la primera respuesta saca a los dos`() = runTest {
        conRatchet {
            val (primero, servicios, señales) = primerMensajeTrasAnadirse(backgroundScope, relojDeA = +60_000L)
            val (a, b) = servicios
            val (sigA, sigB) = señales
            assertEquals("el primer mensaje del usuario no tiene secreto hacia adelante", 0, primero.epoch)

            kotlinx.coroutines.runBlocking {
                // B adopta el linaje de A (mayor) y su respuesta ya lleva material efímero;
                // con ella A también sale de la época 0. Desde aquí, todo tiene PFS.
                b.send(contact.copy(id = "contacto-a", peerId = "12D3KooWSelf", peerProtocol = 3), "qué tal".toByteArray())
                val respuesta = Ratchet.Header.decode(sigB.sentCiphertext!!)!!
                assertEquals(primero.lineage, respuesta.lineage)
                assertEquals("la primera respuesta ya va en época 1", 1, respuesta.epoch)
                assertNotNull(a.onReceived("12D3KooWBob", sigB.sentCiphertext!!))
                a.send(contactoV2, "bien".toByteArray())
                assertEquals(2, Ratchet.Header.decode(sigA.sentCiphertext!!)!!.epoch)
            }
        }
    }

    /**
     * El otro caso, que también ocurre: si el reloj de A va **por detrás** del de B, el anuncio
     * de B trae un linaje mayor, A lo adopta y consume la propuesta, y el primer mensaje del
     * usuario ya sale en la época 1. O sea que hoy el secreto hacia adelante del primer
     * mensaje **depende de los relojes**, no de nada que controle el protocolo. Documentado en
     * `DISENO-ratchet.md` §1.8.4 junto con lo que haría falta para que fuera siempre así.
     */
    @Test
    fun `si el reloj de A va por detras, el primer mensaje del usuario ya sale en epoca 1`() = runTest {
        conRatchet {
            val (primero, _, _) = primerMensajeTrasAnadirse(backgroundScope, relojDeA = -60_000L)
            assertEquals(1, primero.epoch)
        }
    }

    // --- Revisión del protocolo (14 sep 2026): lo que cada lado sabe de la versión del otro ---
    // Hallazgos H-1, H-2, H-3 y H-6 de docs/REVISION-protocolo-2026-09-14.md.

    /** Entrega a [to] lo que [from] haya enviado desde la última vez, como haría la red. */
    private class Cable(
        private val from: FakeSignaling,
        private val fromPeerId: String,
        private val to: ChatService,
    ) {
        private var entregados = 0

        /** Da por entregado lo que ya salió (se lo quedó otro destinatario, p. ej. el móvil viejo). */
        fun saltarLoEnviado() {
            entregados = from.sentAll.size
        }

        suspend fun entregar(): Int {
            val pendientes = from.sentAll.drop(entregados)
            entregados += pendientes.size
            for (wire in pendientes) to.onReceived(fromPeerId, wire)
            return pendientes.size
        }
    }

    /** Entrega en los dos sentidos hasta que ninguno tenga nada más que decir. */
    private suspend fun bombear(vararg cables: Cable) {
        repeat(10) {
            var movidos = 0
            for (c in cables) movidos += c.entregar()
            if (movidos == 0) return
        }
    }

    /**
     * Dos extremos con una conversación por ratchet ya establecida, fuera de la época 0. Los
     * linajes se siembran en el pasado para que el que nazca después (al borrar y volver a
     * añadir, al importar) sea estrictamente mayor, como pasa en la vida real.
     */
    private inner class Pareja {
        val secreto = ByteArray(32) { 7 } // el que deriva FakeKeyExchange: lo usa addContact
        private val ahora = System.currentTimeMillis()
        val bobDeAna = Contact(
            id = "12D3KooWBob", displayName = "Bob", peerId = "12D3KooWBob", publicKey = ByteArray(0),
            sharedSecret = secreto,
            peerProtocol = ChatService.PROTOCOL_VERSION, announcedProtocol = ChatService.PROTOCOL_VERSION,
        )
        val anaDeBob = Contact(
            id = "12D3KooWSelf", displayName = "Ana", peerId = "12D3KooWSelf", publicKey = ByteArray(0),
            sharedSecret = secreto,
            peerProtocol = ChatService.PROTOCOL_VERSION, announcedProtocol = ChatService.PROTOCOL_VERSION,
        )
        val sigAna = FakeSignaling()
        val sigBob = FakeSignaling()
        val contactosAna = FakeContacts(listOf(bobDeAna))
        val contactosBob = FakeContacts(listOf(anaDeBob))
        val mensajesBob = FakeMessages()
        val mensajesAna = FakeMessages()
        val storeAna = FakeRatchetStore().apply {
            sessions[bobDeAna.id] = Ratchet(JdkCurve25519())
                .initial(secreto, anaDeBob.peerId, bobDeAna.peerId, lineage = ahora - 7_200_000L).encode()
        }
        val storeBob = FakeRatchetStore().apply {
            sessions[anaDeBob.id] = Ratchet(JdkCurve25519())
                .initial(secreto, bobDeAna.peerId, anaDeBob.peerId, lineage = ahora - 3_600_000L).encode()
        }
        val ana = ChatService(
            sigAna, cipher, mensajesAna, contactosAna, FakeKeyExchange(anaDeBob.peerId), RendezvousService(),
            FakeFileStore(), scopeInmediato(), testSessions(FakeKeyExchange(anaDeBob.peerId), storeAna),
        )
        val bob = ChatService(
            sigBob, cipher, mensajesBob, contactosBob, FakeKeyExchange(bobDeAna.peerId), RendezvousService(),
            FakeFileStore(), scopeInmediato(), testSessions(FakeKeyExchange(bobDeAna.peerId), storeBob),
        )
        val anaHaciaBob = Cable(sigAna, anaDeBob.peerId, bob)
        val bobHaciaAna = Cable(sigBob, bobDeAna.peerId, ana)

        suspend fun bobVistoPorAna() = contactosAna.findById(bobDeAna.id)!!
        suspend fun anaVistaPorBob() = contactosBob.findById(anaDeBob.id)!!

        /** Tres mensajes de ida y vuelta: la sesión sale de la época 0 y los dos se reconocen. */
        suspend fun conversar() {
            ana.send(bobVistoPorAna(), "hola".toByteArray()); bombear(anaHaciaBob, bobHaciaAna)
            bob.send(anaVistaPorBob(), "qué tal".toByteArray()); bombear(anaHaciaBob, bobHaciaAna)
            ana.send(bobVistoPorAna(), "bien".toByteArray()); bombear(anaHaciaBob, bobHaciaAna)
            assertTrue(
                "la sesión debía haber salido de la época 0",
                Ratchet.Header.decode(sigAna.sentCiphertext!!)!!.epoch >= 1,
            )
        }

        fun textosDeBob(): List<String> = mensajesBob.saved
            .filter { it.senderId == anaDeBob.id }
            .mapNotNull { (MessageEnvelope.decode(it.payload) as? MessageEnvelope.Decoded.Text)?.let { t -> String(t.body) } }

        fun logs() = "log Bob=${bob.log.value} · log Ana=${ana.log.value}"

        fun avisosDeReinicio(mensajes: FakeMessages) = mensajes.saved.count {
            (MessageEnvelope.decode(it.payload) as? MessageEnvelope.Decoded.Text)
                ?.let { t -> String(t.body) == ChatService.SESSION_RESTART_TEXT } == true
        }
    }

    // --- Rediseño del linaje (11 oct 2026, DISENO-ratchet §1.13): tope, relevo y aviso ----------

    /**
     * **W-6, arreglada con el relevo (R2).** Bob pierde el estado y su sesión nueva nace con un
     * linaje **menor** que el vigente (el reloj atrasado). Antes, lo que Ana le escribía se perdía
     * para siempre: va en una época > 0 de un linaje que Bob ya no tiene, y Ana no adoptaba el menor
     * de Bob. Ahora Bob ve que Ana escribe en un linaje mayor que no abre, se pone por encima, y Ana
     * lo adopta. Se pierde el mensaje que lo dispara, no los siguientes. Y a Ana le sale el aviso.
     */
    @Test
    fun `w6 perder el estado con el reloj atrasado se arregla solo con un relevo`() = runTest {
        conRatchet {
            val p = Pareja()
            kotlinx.coroutines.runBlocking {
                p.conversar()
                val vigente = RatchetState.decode(p.storeBob.sessions.getValue(p.anaDeBob.id)).lineage
                p.storeBob.sessions[p.anaDeBob.id] = Ratchet(JdkCurve25519())
                    .initial(p.secreto, p.bobDeAna.peerId, p.anaDeBob.peerId, lineage = vigente - 60_000L)
                    .encode()

                p.ana.send(p.bobVistoPorAna(), "este se pierde".toByteArray()); bombear(p.anaHaciaBob, p.bobHaciaAna)
                p.ana.send(p.bobVistoPorAna(), "este ya llega".toByteArray()); bombear(p.anaHaciaBob, p.bobHaciaAna)

                assertTrue("lo siguiente tiene que llegar\n${p.logs()}", "este ya llega" in p.textosDeBob())
                val nuevo = RatchetState.decode(p.storeBob.sessions.getValue(p.anaDeBob.id)).lineage
                assertTrue("Bob tiene que acabar por encima del linaje de Ana", nuevo > vigente)
                assertEquals("a Ana le sale el aviso de sesión reiniciada", 1, p.avisosDeReinicio(p.mensajesAna))
            }
        }
    }

    /**
     * **W-4 deja de ser «sin vuelta atrás».** Quien tiene S mete a Bob en un linaje forjado (dentro
     * del tope). Bob lo adopta y le sale el aviso (R3); lo que escribe va a una sesión del atacante,
     * que Ana no abre. Ana ve un linaje mayor que no abre y hace un relevo; Bob lo adopta y vuelve
     * a hablar con ella. Para mantener el secuestro el atacante tendría que volver a intervenir.
     */
    @Test
    fun `un linaje forjado ya no es para siempre el relevo devuelve la sesion a quien es`() = runTest {
        conRatchet {
            val p = Pareja()
            kotlinx.coroutines.runBlocking {
                p.conversar()
                val ratchet = Ratchet(JdkCurve25519())
                val forjadoLinaje = System.currentTimeMillis() + 5 * 60 * 1000L
                var mallory = ratchet.initial(p.secreto, p.anaDeBob.peerId, p.bobDeAna.peerId, lineage = forjadoLinaje)
                val forjado = ratchet.encrypt(mallory, MessageEnvelope.encodeText("m1", "soy Ana".toByteArray()))
                mallory = forjado.state
                p.bob.onReceived(p.anaDeBob.peerId, forjado.ciphertext)
                assertEquals(
                    "Bob adopta el linaje forjado (W-4 sigue mientras el atacante esté activo)",
                    forjadoLinaje, RatchetState.decode(p.storeBob.sessions.getValue(p.anaDeBob.id)).lineage,
                )
                assertEquals("y le sale el aviso", 1, p.avisosDeReinicio(p.mensajesBob))
                p.bobHaciaAna.saltarLoEnviado()

                // Bob escribe: va a la sesión del atacante. Ana no la abre y hace el relevo.
                p.bob.send(p.anaVistaPorBob(), "esto lo lee el atacante".toByteArray())
                bombear(p.anaHaciaBob, p.bobHaciaAna)
                val trasRelevo = RatchetState.decode(p.storeBob.sessions.getValue(p.anaDeBob.id)).lineage
                assertTrue("Bob tiene que haber dejado el linaje forjado\n${p.logs()}", trasRelevo > forjadoLinaje)

                p.bob.send(p.anaVistaPorBob(), "de vuelta con Ana".toByteArray())
                val wire = p.sigBob.sentCiphertext!!
                bombear(p.anaHaciaBob, p.bobHaciaAna)
                assertTrue(
                    "el atacante, sin volver a intervenir, ya no lee a Bob",
                    runCatching { ratchet.decrypt(mallory, p.secreto, wire) }.isFailure,
                )
            }
        }
    }

    /**
     * Con un contacto que aún va por v3 **no hay relevo**: tras perder el estado, un segundo relevo
     * podía caer en el mismo linaje que uno anterior, y en v3 la época 0 repetiría clave y nonce
     * (lo encontró `RatchetPropertyTest`, semilla 504). Con él quedan el tope y el aviso.
     */
    @Test
    fun `con un contacto v3 no hay relevo`() = runTest {
        conRatchet {
            val v3 = contact.copy(peerProtocol = 3)
            val store = FakeRatchetStore()
            val chat = ChatService(
                FakeSignaling(), cipher, FakeMessages(), FakeContacts(listOf(v3)), FakeKeyExchange(), RendezvousService(),
                FakeFileStore(), scopeInmediato(), testSessions(FakeKeyExchange(), store),
            )
            kotlinx.coroutines.runBlocking {
                chat.send(v3, "hola".toByteArray())
                val antes = RatchetState.decode(store.sessions.getValue(v3.id)).lineage
                val basura = Ratchet.Header(
                    lineage = antes + 60_000L, epoch = 3, n = 0, pn = 0,
                    curPub = ByteArray(32) { 1 }, nextPub = ByteArray(32) { 2 },
                ).encode() + ByteArray(48) { 9 }
                chat.onReceived(v3.peerId, basura)
                assertEquals(antes, RatchetState.decode(store.sessions.getValue(v3.id)).lineage)
            }
        }
    }

    /**
     * El coste de R2, fijado: una cabecera **sin autenticar** con un linaje mayor provoca un relevo
     * (aquí la fabrica alguien sin claves). Lo acotan dos cosas, y es lo que se comprueba: como mucho
     * uno cada 5 minutos por contacto, y nunca por encima del tope. No lee nada.
     */
    @Test
    fun `una cabecera falsa provoca como mucho un relevo y nunca por encima del tope`() = runTest {
        conRatchet {
            val p = Pareja()
            kotlinx.coroutines.runBlocking {
                p.conversar()
                fun basura(linaje: Long): ByteArray {
                    val h = Ratchet.Header(
                        lineage = linaje, epoch = 3, n = 0, pn = 0,
                        curPub = ByteArray(32) { 1 }, nextPub = ByteArray(32) { 2 },
                    ).encode()
                    return h + ByteArray(48) { 9 }
                }
                val ahora = System.currentTimeMillis()
                p.bob.onReceived(p.anaDeBob.peerId, basura(ahora + 60_000L))
                val primero = RatchetState.decode(p.storeBob.sessions.getValue(p.anaDeBob.id)).lineage
                assertEquals("un relevo por encima de la cabecera", ahora + 60_001L, primero)

                p.bob.onReceived(p.anaDeBob.peerId, basura(ahora + 120_000L))
                assertEquals(
                    "el segundo, dentro de los 5 minutos, no hace nada",
                    primero, RatchetState.decode(p.storeBob.sessions.getValue(p.anaDeBob.id)).lineage,
                )
                assertTrue(
                    "por encima del tope no hay relevo",
                    Ratchet.relayLineage(ahora + Ratchet.LINEAGE_MAX_AHEAD_MS + 1, ahora) == null,
                )
            }
        }
    }


    // --- E-7 (23 dic 2026): un relevo no destruye nada de lo que aún puede llegar ---------------

    /** Cabecera inventada por alguien sin claves, con el linaje y la época que quiera. */
    private fun cabeceraFalsa(linaje: Long, epoca: Int): ByteArray =
        Ratchet.Header(
            lineage = linaje, epoch = epoca, n = 0, pn = 0,
            curPub = ByteArray(32) { 1 }, nextPub = ByteArray(32) { 2 },
            flags = Ratchet.FLAG_NEXT_V4 or Ratchet.FLAG_EPOCH_V4,
        ).encode() + ByteArray(48) { 9 }

    private fun Pareja.sesionDeBob() = RatchetState.decode(storeBob.sessions.getValue(anaDeBob.id))
    private fun Pareja.sesionDeAna() = RatchetState.decode(storeAna.sessions.getValue(bobDeAna.id))

    /**
     * El fallo de E-7. Ana va una época por delante (lo normal tras recibir a Bob) y su mensaje está
     * en vuelo. Alguien sin claves le mete a Bob una cabecera con el mismo linaje y esa época: Bob
     * hace un relevo. Antes, el relevo tiraba la privada con la que se abre lo de Ana, y su mensaje
     * se confirmaba en el buzón y se perdía.
     */
    @Test
    fun `una cabecera falsa no hace perder el mensaje que venia de camino`() = runTest {
        conRatchet {
            val p = Pareja()
            kotlinx.coroutines.runBlocking {
                p.conversar()
                p.bob.send(p.anaVistaPorBob(), "¿vienes?".toByteArray()); bombear(p.anaHaciaBob, p.bobHaciaAna)
                val antes = p.sesionDeBob()
                p.ana.send(p.bobVistoPorAna(), "voy".toByteArray())
                val enVuelo = Ratchet.Header.decode(p.sigAna.sentCiphertext!!)!!
                assertEquals("Ana va una por delante", antes.epoch + 1, enVuelo.epoch)

                p.bob.onReceived(p.anaDeBob.peerId, cabeceraFalsa(antes.lineage, antes.epoch + 1))
                assertTrue("hubo relevo", p.sesionDeBob().lineage > antes.lineage)

                bombear(p.anaHaciaBob, p.bobHaciaAna)
                assertTrue("lo de Ana tiene que llegar\n${p.logs()}", "voy" in p.textosDeBob())

                p.bob.send(p.anaVistaPorBob(), "bien".toByteArray()); bombear(p.anaHaciaBob, p.bobHaciaAna)
                p.ana.send(p.bobVistoPorAna(), "ya estoy".toByteArray()); bombear(p.anaHaciaBob, p.bobHaciaAna)
                assertTrue("y la conversación sigue\n${p.logs()}", "ya estoy" in p.textosDeBob())
                assertEquals("los dos en la misma sesión", p.sesionDeBob().lineage, p.sesionDeAna().lineage)
            }
        }
    }

    /**
     * La misma pérdida en el **otro** extremo: Ana adopta el linaje del relevo antes de que le llegue
     * un mensaje anterior de Bob, que iba una época por delante de ella (el directo adelanta al buzón).
     */
    @Test
    fun `adoptar un linaje no hace perder lo que el otro habia escrito antes`() = runTest {
        conRatchet {
            val p = Pareja()
            kotlinx.coroutines.runBlocking {
                p.conversar()
                p.ana.send(p.bobVistoPorAna(), "¿y tú?".toByteArray()); bombear(p.anaHaciaBob, p.bobHaciaAna)
                val antes = p.sesionDeAna()
                p.bob.send(p.anaVistaPorBob(), "llego tarde".toByteArray())
                val rezagado = p.sigBob.sentCiphertext!!
                assertEquals(antes.epoch + 1, Ratchet.Header.decode(rezagado)!!.epoch)
                p.bobHaciaAna.saltarLoEnviado() // sigue en el buzón

                p.bob.onReceived(p.anaDeBob.peerId, cabeceraFalsa(antes.lineage, antes.epoch + 5))
                bombear(p.anaHaciaBob, p.bobHaciaAna)
                assertTrue("Ana adoptó el linaje del relevo", p.sesionDeAna().lineage > antes.lineage)

                p.ana.onReceived(p.bobDeAna.peerId, rezagado)
                val textos = p.mensajesAna.saved.mapNotNull {
                    (MessageEnvelope.decode(it.payload) as? MessageEnvelope.Decoded.Text)?.let { t -> String(t.body) }
                }
                assertTrue("lo de Bob tiene que llegar\n${p.logs()}", "llego tarde" in textos)
            }
        }
    }

    /**
     * Lo contrario de W-6: Bob pierde el estado con el reloj **adelantado** más que el tope. Ana no
     * adopta su linaje (R1) y sigue escribiendo en el viejo, que Bob no puede abrir y que es menor
     * que el suyo, así que no había relevo: lo de Ana se perdía mientras durara el desfase.
     */
    @Test
    fun `perder el estado con el reloj adelantado tambien se arregla solo`() = runTest {
        conRatchet {
            val p = Pareja()
            kotlinx.coroutines.runBlocking {
                p.conversar()
                val desfase = 24 * 3_600_000L
                var paso = 0L
                p.bob.clock = { System.currentTimeMillis() + desfase + paso }
                p.storeBob.sessions[p.anaDeBob.id] = Ratchet(JdkCurve25519())
                    .initial(p.secreto, p.bobDeAna.peerId, p.anaDeBob.peerId, lineage = System.currentTimeMillis() + desfase, v4 = true)
                    .encode()

                repeat(4) {
                    p.ana.send(p.bobVistoPorAna(), "intento $it".toByteArray()); bombear(p.anaHaciaBob, p.bobHaciaAna)
                    paso += 6 * 60_000L
                }
                assertTrue("lo de Ana tiene que acabar llegando\n${p.logs()}", "intento 3" in p.textosDeBob())
                assertEquals("los dos en la misma sesión", p.sesionDeBob().lineage, p.sesionDeAna().lineage)
            }
        }
    }

    /** El anuncio del relevo no sale (sin red). ¿Se queda la pareja atascada los 5 minutos del tope? */
    @Test
    fun `si el anuncio del relevo no sale el siguiente fallo lo repite`() = runTest {
        conRatchet {
            val p = Pareja()
            kotlinx.coroutines.runBlocking {
                p.conversar()
                val vigente = p.sesionDeBob().lineage
                p.storeBob.sessions[p.anaDeBob.id] = Ratchet(JdkCurve25519())
                    .initial(p.secreto, p.bobDeAna.peerId, p.anaDeBob.peerId, lineage = vigente - 60_000L, v4 = true)
                    .encode()

                p.sigBob.failOnSend = true; p.sigBob.failOnMailbox = true
                p.ana.send(p.bobVistoPorAna(), "uno".toByteArray()); bombear(p.anaHaciaBob, p.bobHaciaAna)
                p.sigBob.failOnSend = false; p.sigBob.failOnMailbox = false
                p.ana.send(p.bobVistoPorAna(), "dos".toByteArray()); bombear(p.anaHaciaBob, p.bobHaciaAna)
                p.ana.send(p.bobVistoPorAna(), "tres".toByteArray()); bombear(p.anaHaciaBob, p.bobHaciaAna)
                assertTrue("\n${p.logs()}", "tres" in p.textosDeBob())
            }
        }
    }

    /**
     * R3 tras un relevo. Quien tiene S fuerza primero un relevo con una cabecera falsa, que deja a
     * Bob en la época 0, y luego lo mete en un linaje suyo. Antes no salía ningún aviso: solo se
     * miraba si la sesión **de ese momento** había salido de la época 0.
     */
    @Test
    fun `un secuestro justo despues de un relevo tambien deja aviso`() = runTest {
        conRatchet {
            val p = Pareja()
            kotlinx.coroutines.runBlocking {
                p.conversar()
                val antes = p.sesionDeBob()
                p.bob.onReceived(p.anaDeBob.peerId, cabeceraFalsa(antes.lineage, antes.epoch + 5))
                p.bobHaciaAna.saltarLoEnviado() // el nodo se queda el anuncio
                val trasRelevo = p.avisosDeReinicio(p.mensajesBob)

                val ratchet = Ratchet(JdkCurve25519())
                val mallory = ratchet.initial(
                    p.secreto, p.anaDeBob.peerId, p.bobDeAna.peerId, lineage = System.currentTimeMillis() + 60_000L, v4 = true,
                )
                val forjado = ratchet.encrypt(mallory, MessageEnvelope.encodeText("m1", "soy Ana".toByteArray()), v4 = true)
                p.bob.onReceived(p.anaDeBob.peerId, forjado.ciphertext)
                assertEquals("el secuestro deja su aviso", trasRelevo + 1, p.avisosDeReinicio(p.mensajesBob))
            }
        }
    }

    /**
     * **H-1.** Bob borra a Ana y la vuelve a añadir (o importa un `.krbk`, que desde aquí es lo
     * mismo: contacto sin sesión y sin saber qué versión habla Ana). Ana ya le anunció su versión
     * una vez y no lo repite, así que Bob se queda creyendo que Ana habla v1; Ana le sigue
     * escribiendo por ratchet en una sesión que Bob ya no tiene, y el reengache de Bob no sale
     * porque "no usa ratchet". Resultado antes del arreglo: **todo lo que Ana escribía se
     * descartaba (y se confirmaba en el buzón) para siempre**.
     */
    @Test
    fun `borrar y volver a anadir a un contacto no pierde para siempre lo que te escriba`() = runTest {
        conRatchet {
            val p = Pareja()
            kotlinx.coroutines.runBlocking {
                p.conversar()

                p.bob.deleteContact(p.anaVistaPorBob())
                p.bob.addContact("Ana", p.anaDeBob.peerId)
                p.bob.announceCapabilities()
                bombear(p.anaHaciaBob, p.bobHaciaAna)

                p.ana.send(p.bobVistoPorAna(), "¿me lees?".toByteArray())
                bombear(p.anaHaciaBob, p.bobHaciaAna)
            }
            assertTrue("lo que escribe Ana tiene que llegar · ${p.logs()}", "¿me lees?" in p.textosDeBob())

            // Y Bob vuelve al ratchet con ella, en vez de quedarse en la clave estática.
            kotlinx.coroutines.runBlocking { p.bob.send(p.anaVistaPorBob(), "sí".toByteArray()) }
            assertTrue(
                "Bob debe volver a escribirle por ratchet · ${p.logs()}",
                Ratchet.looksLikeRatchet(p.sigBob.sentCiphertext!!),
            )
        }
    }

    /**
     * **E-12.** La época 0 se rederiva de S, y S es la misma al borrar y volver a añadir a alguien.
     * Quien haya guardado un sobre de esa época (el nodo, o quien mire la red) no puede volver a
     * entregarlo después: lo único que lo impide es la huella, así que tiene que sobrevivir al borrado.
     */
    @Test
    fun `un sobre de la epoca 0 no se puede reproducir tras borrar y volver a anadir al contacto`() = runTest {
        conRatchet {
            val p = Pareja()
            kotlinx.coroutines.runBlocking {
                p.conversar()
                val capturado = p.sigAna.sentAll.first()
                assertTrue("el primero va en la época 0", Ratchet.isEpochZero(capturado))
                assertTrue("y llegó una vez", "hola" in p.textosDeBob())

                p.bob.deleteContact(p.anaVistaPorBob())
                p.bob.addContact("Ana", p.anaDeBob.peerId)
                assertTrue("borrar vacía el chat", p.textosDeBob().isEmpty())

                p.bob.onReceived(p.anaDeBob.peerId, capturado)
            }
            assertEquals("un mensaje borrado no vuelve · ${p.logs()}", emptyList<String>(), p.textosDeBob())
        }
    }

    /**
     * **H-1, el otro camino**: Bob estrena móvil e importa su `.krbk`. La identidad es la misma,
     * pero el contacto llega sin la versión de Ana y sin sesión —el respaldo no lleva ninguna de
     * las dos—, que para el protocolo es exactamente borrar y volver a añadir. Es el punto 5 de
     * `PRUEBAS-PENDIENTES` §16, que con el código anterior habría fallado en el móvil.
     */
    @Test
    fun `tras importar un krbk en un movil nuevo lo que te escriben vuelve a llegar`() = runTest {
        conRatchet {
            val p = Pareja()
            val contactosNuevos = FakeContacts(listOf(p.anaDeBob.copy(peerProtocol = 0, announcedProtocol = 0)))
            val mensajesNuevos = FakeMessages()
            val sigNuevo = FakeSignaling()
            val bobNuevo = ChatService(
                sigNuevo, cipher, mensajesNuevos, contactosNuevos, FakeKeyExchange(p.bobDeAna.peerId),
                RendezvousService(), FakeFileStore(), scopeInmediato(),
                testSessions(FakeKeyExchange(p.bobDeAna.peerId)),
            )
            val anaHaciaNuevo = Cable(p.sigAna, p.anaDeBob.peerId, bobNuevo)
            val nuevoHaciaAna = Cable(sigNuevo, p.bobDeAna.peerId, p.ana)
            kotlinx.coroutines.runBlocking {
                p.conversar()
                anaHaciaNuevo.saltarLoEnviado() // eso se lo quedó el móvil viejo
                bobNuevo.announceCapabilities()
                bombear(anaHaciaNuevo, nuevoHaciaAna)
                p.ana.send(p.bobVistoPorAna(), "¿estrenas móvil?".toByteArray())
                bombear(anaHaciaNuevo, nuevoHaciaAna)
            }
            val textos = mensajesNuevos.saved.filter { it.senderId == p.anaDeBob.id }
                .mapNotNull { (MessageEnvelope.decode(it.payload) as? MessageEnvelope.Decoded.Text)?.let { t -> String(t.body) } }
            assertTrue(
                "lo que escribe Ana tiene que llegar al móvil nuevo · log nuevo=${bobNuevo.log.value} · log Ana=${p.ana.log.value}",
                "¿estrenas móvil?" in textos,
            )
        }
    }

    /**
     * Quien nos tiene apuntados por debajo de lo que ya le anunciamos lo ha perdido: se le repite
     * **por la clave estática** (sin sesión es lo único que abre), con lo que tenemos apuntado de
     * él, y **una sola vez** aunque insista — cualquiera de tus contactos podría provocarlo.
     */
    @Test
    fun `a quien nos tiene atrasados se le repite el anuncio por la clave estatica y una sola vez`() = runTest {
        conRatchet {
            val signaling = FakeSignaling()
            val yaAnunciado = contactoV2.copy(announcedProtocol = ChatService.PROTOCOL_VERSION)
            val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(listOf(yaAnunciado)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), scopeInmediato(), testSessions(FakeKeyExchange()))
            val nosTieneAtrasados = cipher.encrypt(secret, MessageEnvelope.encodeHello(ChatService.PROTOCOL_VERSION, knows = 0))

            repeat(3) { chat.onReceived(yaAnunciado.peerId, nosTieneAtrasados) }

            assertEquals("una sola respuesta · log=${chat.log.value}", 1, signaling.sentAll.size)
            val respuesta = MessageEnvelope.decode(cipher.decrypt(secret, signaling.sentAll.single()))
                as MessageEnvelope.Decoded.Hello
            assertEquals(ChatService.PROTOCOL_VERSION, respuesta.protocol)
            assertEquals("con lo que tenemos apuntado de él", ChatService.PROTOCOL_VERSION, respuesta.knows)
        }
    }

    /** Si aún no le hemos anunciado nada, no hay que repetir: el anuncio del ciclo WAN ya va a salir. */
    @Test
    fun `sin anuncio previo no se responde a quien nos tiene atrasados`() = runTest {
        conRatchet {
            val signaling = FakeSignaling()
            val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(listOf(contactoV2)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), scopeInmediato(), testSessions(FakeKeyExchange()))

            chat.onReceived(contactoV2.peerId, cipher.encrypt(secret, MessageEnvelope.encodeHello(ChatService.PROTOCOL_VERSION, knows = 0)))

            assertTrue("log=${chat.log.value}", signaling.sentAll.isEmpty())
        }
    }

    /**
     * Al enterarnos de que un contacto habla ratchet se le escribe algo **por ratchet**: si había
     * perdido la sesión, adopta nuestro linaje antes de escribirnos y no pierde lo primero que mande.
     */
    @Test
    fun `al saber que un contacto habla ratchet se le manda un primer sobre por ratchet`() = runTest {
        conRatchet {
            val signaling = FakeSignaling()
            val contacts = FakeContacts(listOf(contact))
            val chat = ChatService(signaling, cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), scopeInmediato(), testSessions(FakeKeyExchange()))

            chat.onReceived(contact.peerId, cipher.encrypt(secret, MessageEnvelope.encodeHello(ChatService.PROTOCOL_VERSION, knows = ChatService.PROTOCOL_VERSION)))

            assertEquals(ChatService.PROTOCOL_VERSION, contacts.findById(contact.id)!!.peerProtocol)
            assertEquals("log=${chat.log.value}", 1, signaling.sentAll.size)
            assertTrue("tiene que ir por ratchet", Ratchet.looksLikeRatchet(signaling.sentAll.single()))
        }
    }

    /**
     * **H-3.** Un anuncio con una versión menor que la apuntada no la baja. Si la bajara, quien
     * tenga el secreto compartido podría devolver la conversación a la clave estática con un solo
     * sobre y leer en pasivo todo lo que viniera después, sin romper nada que se notara.
     */
    @Test
    fun `un anuncio con una version menor no rebaja la del contacto`() = runTest {
        conRatchet {
            val signaling = FakeSignaling()
            val contacts = FakeContacts(listOf(contactoV2))
            val chat = ChatService(signaling, cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), scopeInmediato(), testSessions(FakeKeyExchange()))

            chat.onReceived(contactoV2.peerId, cipher.encrypt(secret, MessageEnvelope.encodeHello(1)))

            assertEquals(ChatService.PROTOCOL_VERSION, contacts.findById(contactoV2.id)!!.peerProtocol)
            chat.send(contacts.findById(contactoV2.id)!!, "sigo por ratchet".toByteArray())
            assertTrue(
                "debe seguir escribiéndole por ratchet · log=${chat.log.value}",
                Ratchet.looksLikeRatchet(signaling.sentCiphertext!!),
            )
        }
    }

    /**
     * **H-2.** Verificar o bloquear desde la copia que tenía la pantalla —leída antes de que llegara
     * el anuncio del contacto— lo devolvía a v1 para siempre. Lo impide el contrato del repositorio
     * (en Room, el SQL que prueba `ContactUpsertSqlTest`); esto fija el caso real en el dominio.
     */
    @Test
    fun `verificar desde una copia vieja del contacto no lo devuelve a la clave estatica`() = runTest {
        val contacts = FakeContacts(listOf(contact))
        val chat = ChatService(FakeSignaling(), cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val copiaDeLaPantalla = contacts.findById(contact.id)!!

        chat.onReceived(contact.peerId, cipher.encrypt(secret, MessageEnvelope.encodeHello(ChatService.PROTOCOL_VERSION)))
        chat.setVerified(copiaDeLaPantalla, true)
        chat.setBlocked(copiaDeLaPantalla.copy(verified = true), false)

        val guardado = contacts.findById(contact.id)!!
        assertTrue("lo que se quería guardar se guarda", guardado.verified)
        assertEquals("y lo que anunció no se pierde", ChatService.PROTOCOL_VERSION, guardado.peerProtocol)
    }

    /**
     * Al ratchet se le cree lo que demuestra: un sobre v2 que **abre** prueba que el contacto lo
     * habla, y uno relleno, que habla la v3. Cura a quien ya se quedó en v1 por H-2 antes del
     * arreglo: en cuanto escriba, vuelve a constar su versión.
     */
    @Test
    fun `un sobre de ratchet que abre sube la version apuntada del contacto`() = runTest {
        val contacts = FakeContacts(listOf(contact))
        val chat = ChatService(FakeSignaling(), cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val (ratchet, estado) = emisorRatchet()

        val sinRelleno = ratchet.encrypt(estado, MessageEnvelope.encodeText("r-1", "hola".toByteArray()))
        assertNotNull(chat.onReceived(contact.peerId, sinRelleno.ciphertext))
        assertEquals(ChatService.RATCHET_MIN_PROTOCOL, contacts.findById(contact.id)!!.peerProtocol)

        val relleno = ratchet.encrypt(sinRelleno.state, MessageEnvelope.encodeText("r-2", "otra".toByteArray()), pad = true)
        assertNotNull(chat.onReceived(contact.peerId, relleno.ciphertext))
        assertEquals(ChatService.PADDING_MIN_PROTOCOL, contacts.findById(contact.id)!!.peerProtocol)
    }

    /** **H-6.** Volver a dar de alta (p. ej. renombrar) a un contacto bloqueado no lo desbloquea. */
    @Test
    fun `volver a anadir a un contacto bloqueado no lo desbloquea ni olvida su version`() = runTest {
        val bloqueado = contact.copy(
            id = contact.peerId, blocked = true,
            peerProtocol = ChatService.PROTOCOL_VERSION, announcedProtocol = ChatService.PROTOCOL_VERSION,
        )
        val contacts = FakeContacts(listOf(bloqueado))
        val chat = ChatService(FakeSignaling(), cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.addContact("Bob renombrado", contact.peerId)

        val guardado = contacts.findById(contact.peerId)!!
        assertEquals("Bob renombrado", guardado.displayName)
        assertTrue("sigue bloqueado", guardado.blocked)
        assertEquals(ChatService.PROTOCOL_VERSION, guardado.peerProtocol)
        assertEquals("no hace falta volver a anunciarse", ChatService.PROTOCOL_VERSION, guardado.announcedProtocol)
    }

    // --- Ack-tras-persistir también por ratchet (O-1, auditoría del 12 oct 2026) ------------

    /**
     * El camino del ratchet **no puede confirmar al nodo lo que no se guardó**. Hasta el 12 oct
     * 2026 el `runCatching` de `openRatchet` envolvía también la persistencia: un fallo de Room
     * caía a `openLegacy`, que no abre un sobre de ratchet, devolvía null y el buzón lo daba por
     * procesado — el nodo lo borraba y el mensaje se perdía. Los tests de arriba solo cubrían v1.
     */
    @Test
    fun `por ratchet un fallo al guardar no se confirma y la reentrega lo guarda`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val processor: suspend (String, ByteArray, String, Long) -> Boolean =
            { p, c, i, t -> signaling.registeredMailboxProcessor!!(p, c, i, t, "") }
        val (ratchet, estado) = emisorRatchet()
        val wire = ratchet.encrypt(estado, MessageEnvelope.encodeText("rtc-p", "hola".toByteArray())).ciphertext

        messages.failOnSave = true
        assertFalse("con Room fallando no se confirma", processor(contact.peerId, wire, "env-p", 1L))
        assertTrue(messages.saved.isEmpty())
        assertTrue("un fallo al guardar no es un linaje desincronizado: nada de reengaches", signaling.sentAll.isEmpty())

        messages.failOnSave = false
        assertTrue(processor(contact.peerId, wire, "env-p", 1L))
        assertEquals("rtc-p", messages.saved.single().id)
    }

    /** Lo mismo con un trozo de archivo por ratchet: si no se pudo poner en staging, vuelve. */
    @Test
    fun `por ratchet un trozo que no se pudo guardar vuelve y completa el archivo`() = runTest {
        conRatchet {
            val contactoDeA = contact.copy(peerProtocol = 2)
            val contactoDeB = Contact(
                id = "contacto-a", displayName = "Yo", peerId = "12D3KooWSelf",
                publicKey = ByteArray(0), sharedSecret = secret, peerProtocol = 2,
            )
            val sigA = FakeSignaling()
            val sigB = FakeSignaling()
            val fsB = FakeFileStore()
            val msgsB = FakeMessages()
            val a = parte("12D3KooWSelf", contactoDeA, sigA, scope = backgroundScope)
            parte("12D3KooWBob", contactoDeB, sigB, messages = msgsB, fileStore = fsB, scope = backgroundScope)
            val processor: suspend (String, ByteArray, String, Long) -> Boolean =
                { p, c, i, t -> sigB.registeredMailboxProcessor!!(p, c, i, t, "") }

            val bytes = ByteArray(60 * 1024) { (it % 251).toByte() }
            kotlinx.coroutines.runBlocking {
                a.sendFile(contactoDeA, "doc.pdf", "application/pdf", bytes)
                val envs = sigA.sentAll.toList()
                assertEquals(3, envs.size)
                assertTrue(processor("12D3KooWSelf", envs[0], "e0", 1L))
                assertTrue(processor("12D3KooWSelf", envs[1], "e1", 2L))
                fsB.failOnChunk = true
                assertFalse("el trozo sin guardar no se confirma", processor("12D3KooWSelf", envs[2], "e2", 3L))
                fsB.failOnChunk = false
                assertTrue(processor("12D3KooWSelf", envs[2], "e2", 3L))
            }
            assertArrayEquals(bytes, fsB.assembled)
            assertEquals(1, msgsB.saved.size)
        }
    }

    // --- Escrituras de un solo campo (O-3, auditoría del 12 oct 2026) -----------------------

    /**
     * El anuncio de capacidades guardaba **su copia entera** del contacto después de enviar. Si
     * mientras salía el usuario verificaba o bloqueaba al contacto —el caso natural: acabas de
     * añadirlo y lo verificas por QR con la otra persona delante—, la copia vieja lo deshacía.
     */
    @Test
    fun `verificar o bloquear mientras sale el anuncio de capacidades no se pierde`() = runTest {
        val signaling = FakeSignaling()
        val contacts = FakeContacts(listOf(contact))
        val chat = ChatService(signaling, cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        signaling.duringSend = {
            signaling.duringSend = null
            chat.setVerified(contact, true)
            chat.setBlocked(contact, true)
        }

        chat.announceCapabilities()

        val guardado = contacts.findById(contact.id)!!
        assertTrue("la verificación hecha durante el anuncio debe quedar", guardado.verified)
        assertTrue("el bloqueo hecho durante el anuncio debe quedar", guardado.blocked)
        assertEquals(ChatService.PROTOCOL_VERSION, guardado.announcedProtocol)
    }

    /** Y al revés: verificar desde una copia vieja no deshace el anuncio ya apuntado. */
    @Test
    fun `verificar desde una copia vieja no borra lo anunciado`() = runTest {
        val contacts = FakeContacts(listOf(contact))
        val chat = ChatService(FakeSignaling(), cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val copiaVieja = contacts.findById(contact.id)!!
        chat.announceCapabilities()

        chat.setVerified(copiaVieja, true)

        assertEquals(ChatService.PROTOCOL_VERSION, contacts.findById(contact.id)!!.announcedProtocol)
    }


    // --- El anuncio se repite hasta que el contacto lo confirma (E-13, 23 dic 2026) ----------

    private val hora = 60 * 60 * 1000L

    /** Una pareja que se acaba de añadir: ninguno sabe nada del otro, y el reloj es el del test. */
    private inner class ParejaNueva {
        val p = Pareja()
        var ahora = System.currentTimeMillis()

        init {
            p.contactosAna.store[p.bobDeAna.id] = p.bobDeAna.copy(peerProtocol = 0, announcedProtocol = 0)
            p.contactosBob.store[p.anaDeBob.id] = p.anaDeBob.copy(peerProtocol = 0, announcedProtocol = 0)
            p.storeAna.sessions.clear()
            p.storeBob.sessions.clear()
            p.ana.clock = { ahora }
            p.bob.clock = { ahora }
        }

        suspend fun ciclo() { p.ana.announceCapabilities(); p.bob.announceCapabilities() }
        suspend fun entregar() = bombear(p.anaHaciaBob, p.bobHaciaAna)
        /** Lo que haría un nodo que tira los sobres con el tamaño de un anuncio. */
        fun tirar() { p.anaHaciaBob.saltarLoEnviado(); p.bobHaciaAna.saltarLoEnviado() }
        fun versiones() = p.contactosAna.store.values.single().peerProtocol to p.contactosBob.store.values.single().peerProtocol
        fun confirmadas() =
            p.contactosAna.store.values.single().confirmedProtocol to p.contactosBob.store.values.single().confirmedProtocol
        fun enviados() = p.sigAna.sentAll.size + p.sigBob.sentAll.size
    }

    private val alDia = ChatService.PROTOCOL_VERSION to ChatService.PROTOCOL_VERSION

    /**
     * El fallo de E-13: los dos primeros anuncios se pierden. Antes ninguno volvía a anunciarse y la
     * pareja se quedaba en la clave estática para siempre, aunque después hablara directamente.
     */
    @Test
    fun `un anuncio perdido no congela a la pareja en la clave estatica`() = runTest {
        conRatchet {
            val n = ParejaNueva()
            kotlinx.coroutines.runBlocking {
                n.ciclo(); n.tirar()
                n.p.ana.send(n.p.bobVistoPorAna(), "por v1".toByteArray()); n.entregar()
                assertEquals("mientras no llegue ninguno, siguen en v1", 0 to 0, n.versiones())

                n.ahora += 2 * hora
                n.ciclo(); n.entregar()
                assertEquals("con uno que llegue basta · ${n.p.logs()}", alDia, n.versiones())
                assertEquals(alDia, n.confirmadas())

                n.p.ana.send(n.p.bobVistoPorAna(), "por ratchet".toByteArray())
                assertTrue(Ratchet.looksLikeRatchet(n.p.sigAna.sentCiphertext!!))
                n.entregar()
            }
            assertTrue(n.p.logs(), "por ratchet" in n.p.textosDeBob())
        }
    }

    /** La supresión dura lo que dura el ataque más, como mucho, la espera máxima (P9). */
    @Test
    fun `tras una semana de supresion se arregla en un dia`() = runTest {
        conRatchet {
            val n = ParejaNueva()
            kotlinx.coroutines.runBlocking {
                repeat(7 * 24) { n.ciclo(); n.tirar(); n.ahora += hora }
                val intentos = n.p.sigAna.sentAll.size
                assertTrue("en una semana, pocos: $intentos", intentos in 8..12)

                var horas = 0
                while (n.versiones() != alDia && horas < 100) { n.ahora += hora; horas++; n.ciclo(); n.entregar() }
                assertTrue("tardó $horas h", horas <= 24)
            }
        }
    }

    /** Confirmados los dos, nadie vuelve a decir nada: la respuesta a un anuncio no pide respuesta. */
    @Test
    fun `una vez confirmado no se repite ni se contestan sin fin`() = runTest {
        conRatchet {
            val n = ParejaNueva()
            kotlinx.coroutines.runBlocking {
                n.ciclo(); n.entregar()
                assertEquals(alDia, n.confirmadas())
                val antes = n.enviados()
                assertTrue("el arranque son unos pocos sobres: $antes", antes <= 6)
                repeat(30) { n.ahora += 24 * hora; n.ciclo(); n.entregar() }
                assertEquals("un mes sin nada nuevo que decir", antes, n.enviados())
            }
        }
    }

    /**
     * Una actualización: los dos ya se conocían y ya se habían anunciado, pero nadie lo tiene por
     * confirmado (la base v11 arranca en 0). Con un anuncio y su respuesta quedan los dos.
     */
    @Test
    fun `una pareja que ya hablaba v4 se confirma con un anuncio y una respuesta`() = runTest {
        conRatchet {
            val p = Pareja()
            kotlinx.coroutines.runBlocking {
                p.ana.announceCapabilities()
                bombear(p.anaHaciaBob, p.bobHaciaAna)
                p.bob.announceCapabilities()
                bombear(p.anaHaciaBob, p.bobHaciaAna)
            }
            assertEquals(ChatService.PROTOCOL_VERSION, p.contactosAna.store.values.single().confirmedProtocol)
            assertEquals(ChatService.PROTOCOL_VERSION, p.contactosBob.store.values.single().confirmedProtocol)
            assertEquals("uno de Ana · ${p.logs()}", 1, p.sigAna.sentAll.size)
            assertEquals("y la respuesta de Bob, que ya no necesita anunciarse", 1, p.sigBob.sentAll.size)
        }
    }

    /**
     * Con los clientes de antes (hasta la 1.8), que no contestan a quien lo pide: basta con que
     * escriban por un ratchet v4, porque solo lo hacen con quien les consta que lo entiende.
     */
    @Test
    fun `un sobre de ratchet v4 confirma el anuncio`() = runTest {
        conRatchet {
            val p = Pareja()
            kotlinx.coroutines.runBlocking {
                assertEquals(0, p.contactosBob.store.values.single().confirmedProtocol)
                p.conversar()
                p.bobHaciaAna.saltarLoEnviado()
                val antes = p.sigBob.sentAll.size
                assertEquals(ChatService.PROTOCOL_VERSION, p.contactosBob.store.values.single().confirmedProtocol)
                p.bob.announceCapabilities()
                assertEquals("no hay nada que anunciar", antes, p.sigBob.sentAll.size)
            }
        }
    }

    /** Uno de v3 solo demuestra v3: a quien actualice después hay que seguir anunciándole la v4. */
    @Test
    fun `un sobre relleno sin bits v4 no confirma la v4`() = runTest {
        val contacts = FakeContacts(listOf(contact))
        val chat = ChatService(FakeSignaling(), cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val (ratchet, estado) = emisorRatchet()
        chat.onReceived(contact.peerId, ratchet.encrypt(estado, MessageEnvelope.encodeText("r-1", "a".toByteArray()), pad = true).ciphertext)
        assertEquals(ChatService.PADDING_MIN_PROTOCOL, contacts.findById(contact.id)!!.confirmedProtocol)
    }

    /**
     * El contacto nos pierde (borra y vuelve a añadir) y la respuesta que se le manda también se
     * pierde: lo confirmado baja y el anuncio vuelve a repetirse, aunque él ya no diga nada más.
     */
    @Test
    fun `si el contacto nos pierde se le vuelve a anunciar hasta que lo confirme`() = runTest {
        conRatchet {
            var ahora = System.currentTimeMillis()
            val signaling = FakeSignaling()
            val confirmado = contactoV2.copy(
                announcedProtocol = ChatService.PROTOCOL_VERSION, confirmedProtocol = ChatService.PROTOCOL_VERSION,
                announcedAt = ahora - 1000 * hora, announceAttempts = 1,
            )
            val contacts = FakeContacts(listOf(confirmado))
            val chat = ChatService(signaling, cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), scopeInmediato(), testSessions(FakeKeyExchange()))
            chat.clock = { ahora }

            chat.onReceived(contact.peerId, cipher.encrypt(secret, MessageEnvelope.encodeHello(ChatService.PROTOCOL_VERSION, knows = 0)))
            assertEquals("la respuesta en el acto", 1, signaling.sentAll.size)
            assertEquals(0, contacts.findById(contact.id)!!.confirmedProtocol)

            chat.announceCapabilities()
            assertEquals("que cuenta como el primer intento", 1, signaling.sentAll.size)
            ahora += hora
            chat.announceCapabilities()
            assertEquals(2, signaling.sentAll.size)
        }
    }

    /** Quien pide confirmación la recibe, sin que la respuesta la pida a su vez y con tope de ritmo. */
    @Test
    fun `a quien pide confirmacion se le contesta sin pedirsela y con tope`() = runTest {
        conRatchet {
            val signaling = FakeSignaling()
            // Un contacto que ya consta en v4 y que no ha perdido nada: antes no se le contestaba.
            val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(listOf(contactoV2)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), scopeInmediato(), testSessions(FakeKeyExchange()))
            val pide = MessageEnvelope.encodeHello(ChatService.PROTOCOL_VERSION, knows = 0, asks = true)

            repeat(3) { chat.onReceived(contact.peerId, cipher.encrypt(secret, pide)) }

            assertEquals("log=${chat.log.value}", 1, signaling.sentAll.size)
            val respuesta = MessageEnvelope.decode(cipher.decrypt(secret, signaling.sentAll.single())) as MessageEnvelope.Decoded.Hello
            assertEquals(ChatService.PROTOCOL_VERSION, respuesta.knows)
            assertFalse("la respuesta no pide respuesta", respuesta.asks)
        }
    }

    /** Un reloj que se atrasa no deja el próximo anuncio para dentro de un año. */
    @Test
    fun `un reloj que se atrasa no congela el anuncio`() = runTest {
        var ahora = System.currentTimeMillis()
        val signaling = FakeSignaling()
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.clock = { ahora + 365 * 24 * hora }
        chat.announceCapabilities()
        chat.clock = { ahora }
        chat.announceCapabilities()
        chat.announceCapabilities()
        assertEquals(2, signaling.sentAll.size)
    }

    /**
     * Un directo sin ruta puede bloquear 30 s. El paso del ciclo WAN tenía 8, así que se cortaba
     * antes de llegar al buzón: a ese contacto no le salía ningún anuncio, y a los de detrás tampoco.
     */
    @Test
    fun `un directo que tarda no impide que el anuncio llegue al buzon`() = runTest {
        val signaling = FakeSignaling().apply {
            duringSend = { blockLikeTheBridge(30_000L) }
        }
        val otro = contact.copy(id = "otro", peerId = "12D3KooWOtro")
        val contacts = FakeContacts(listOf(contact, otro))
        val chat = ChatService(signaling, cipher, FakeMessages(), contacts, FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.start()
        chat.setBootstrap("/ip4/203.0.113.7/tcp/4001/p2p/12D3KooWBootstrapDePrueba")
        kotlinx.coroutines.delay(100_000L)

        assertEquals("log=${chat.log.value}", setOf(contact.peerId, otro.peerId), signaling.mailboxDeposits.map { it.first }.toSet())
        assertEquals("uno por contacto, no uno por ciclo", 2, signaling.mailboxDeposits.size)
        chat.setBootstrap("")
    }

    // --- Acuses de lectura acotados (O-2, auditoría del 12 oct 2026) ------------------------

    private fun recibidos(messages: FakeMessages, n: Int, desde: Int = 0) {
        for (k in desde until desde + n) {
            messages.saved.add(
                Message(
                    id = "in-$k", conversationId = contact.id, senderId = contact.id,
                    payload = MessageEnvelope.encodeText("in-$k", "h".toByteArray()),
                    timestamp = k.toLong(), status = MessageStatus.DELIVERED,
                ),
            )
        }
    }

    /** Ids que viajan en los acuses que salieron por [signaling] (v1: se abren con la clave estática). */
    private fun idsAcusados(signaling: FakeSignaling): List<String> =
        signaling.sentAll.flatMap { wire ->
            (MessageEnvelope.decode(cipher.decrypt(secret, wire)) as MessageEnvelope.Decoded.Read).ids
        }

    /**
     * El acuse llevaba **todos** los ids recibidos del historial, menos los de una caché de 500
     * que moría con el proceso: con 2.000 mensajes eran 74 KB al abrir el chat (más que el blob
     * máximo del buzón), 55 KB con cada mensaje nuevo y otra vez 74 KB tras cada reinicio. Y su
     * tamaño le decía al nodo cuántos mensajes llevaba la conversación.
     */
    @Test
    fun `el acuse solo cita lo no leido, en lotes, y no se repite tras reiniciar`() = runTest {
        val messages = FakeMessages()
        recibidos(messages, 2000)
        val signaling = FakeSignaling()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.markConversationRead(contact)
        assertEquals("se acusa cada no leído una vez", 2000, idsAcusados(signaling).toSet().size)
        assertTrue(
            "ningún acuse cerca del tope del buzón",
            signaling.sentAll.all { it.size <= 4 * 1024 },
        )

        signaling.sentAll.clear()
        chat.markConversationRead(contact)
        assertTrue("una segunda llamada sin nada nuevo no manda nada", signaling.sentAll.isEmpty())

        // Proceso nuevo sobre la misma base: lo leído ya no se vuelve a acusar.
        val sig2 = FakeSignaling()
        val chat2 = ChatService(sig2, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        recibidos(messages, 1, desde = 5000)
        chat2.markConversationRead(contact)
        assertEquals(listOf("in-5000"), idsAcusados(sig2))
    }

    /** Un acuse que no sale por ninguna vía no se pierde: sale con el siguiente. */
    @Test
    fun `un acuse que no salio se manda con el siguiente`() = runTest {
        val messages = FakeMessages()
        recibidos(messages, 3)
        val signaling = FakeSignaling().apply { failOnSend = true; failOnMailbox = true }
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.markConversationRead(contact)
        assertEquals("el badge se limpia aunque el acuse falle", 0, messages.saved.count { it.status == MessageStatus.DELIVERED })

        signaling.failOnSend = false
        recibidos(messages, 1, desde = 3)
        chat.markConversationRead(contact)
        assertEquals(setOf("in-0", "in-1", "in-2", "in-3"), idsAcusados(signaling).toSet())
    }

    /**
     * Cerrar la app a mitad del envío cancela a quien pidió el acuse (`viewModelScope`), pero el
     * proceso sigue vivo. Los mensajes ya constan como leídos: si el acuse muere con la pantalla,
     * nadie los vuelve a citar y el otro no ve nunca el ✓✓. El directo bloquea como el puente (no
     * obedece a la cancelación) y falla sin ruta: lo que se perdía era el depósito que iba detrás.
     */
    @Test
    fun `cerrar la app a mitad de un acuse no lo pierde`() = runTest {
        val messages = FakeMessages()
        recibidos(messages, 3)
        val puente = kotlinx.coroutines.CompletableDeferred<Unit>()
        val signaling = FakeSignaling().apply {
            failOnSend = true
            duringSend = { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { puente.await() } }
        }
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val pantalla = launch { chat.markConversationRead(contact) }
        testScheduler.runCurrent()
        pantalla.cancel()
        testScheduler.runCurrent()
        puente.complete(Unit)
        testScheduler.runCurrent()

        val acusados = signaling.mailboxDeposits.flatMap { (_, wire) ->
            (MessageEnvelope.decode(cipher.decrypt(secret, wire)) as MessageEnvelope.Decoded.Read).ids
        }
        assertEquals(listOf("in-0", "in-1", "in-2"), acusados)
    }

    /**
     * Lo mismo si la app se cierra **mientras se marcan**: la base ya los tiene como leídos, y la
     * cancelación se llevaba la lista de ids antes de que nadie la guardara.
     */
    @Test
    fun `cerrar la app mientras se marcan como leidos no pierde el acuse`() = runTest {
        val messages = FakeMessages()
        recibidos(messages, 3)
        val base = kotlinx.coroutines.CompletableDeferred<Unit>()
        messages.afterMarkRead = { base.await() }
        val signaling = FakeSignaling()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val pantalla = launch { chat.markConversationRead(contact) }
        testScheduler.runCurrent()
        assertEquals("ya marcados", 0, messages.saved.count { it.status == MessageStatus.DELIVERED })
        pantalla.cancel()
        testScheduler.runCurrent()
        base.complete(Unit)
        testScheduler.runCurrent()

        assertEquals(listOf("in-0", "in-1", "in-2"), idsAcusados(signaling))
    }

    // --- El latido cabe en los plazos del sistema (O-5, auditoría del 12 oct 2026) ---------

    /**
     * Con la red colgada en los dos pasos, `pollOnce` sumaba hasta 105 s; un receptor de
     * broadcast tiene ~60 s y el wake lock del latido era de 25 s. Ahora termina dentro de
     * [ChatService.POLL_BUDGET_MS] pase lo que pase.
     */
    @Test
    fun `el latido termina dentro de su presupuesto aunque todo cuelgue`() = runTest {
        val signaling = FakeSignaling().apply {
            bootstrapAddr = validAddr
            hangOnConnect = true
            hangOnFetch = true
        }
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        val inicio = testScheduler.currentTime
        chat.pollOnce()
        val duro = testScheduler.currentTime - inicio

        assertTrue("el latido tardó ${duro} ms\n${chat.log.value.joinToString("\n")}", duro <= ChatService.POLL_BUDGET_MS)
        assertTrue("aun así lo intentó todo", signaling.connectCalls > 0 && signaling.fetchCalls > 0)
        assertTrue(ChatService.POLL_BUDGET_MS < 60_000L)
        // El puente vuelve antes de que venza el paso (D-1): el paso ve el error de Go, no un
        // plazo vencido que en realidad no cortó nada.
        assertFalse(chat.log.value.joinToString("\n"), chat.log.value.any { "sin respuesta" in it })
    }

    /**
     * D-1 de docs/AUDITORIA-2026-12-14.md: cada paso pasa al puente un plazo menor que el suyo,
     * en el latido y en el ciclo WAN. Es el único plazo que se cumple de verdad.
     */
    @Test
    fun `el puente recibe un plazo menor que el del paso`() = runTest {
        val signaling = FakeSignaling().apply { bootstrapAddr = validAddr }
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        // El latido arranca también el bucle WAN y los dos corren a la vez: se miran los plazos de ambos.
        chat.pollOnce()
        testScheduler.runCurrent()
        val (latido, ciclo) = signaling.connectTimeouts.sorted().also { assertEquals("$it", 2, it.size) }
        assertTrue("$latido", latido in 1 until ChatService.POLL_CONNECT_BUDGET_MS)
        assertTrue("$ciclo", ciclo in ChatService.POLL_CONNECT_BUDGET_MS until ChatService.CONNECT_BUDGET_MS)
        val (retiraLatido, retiraCiclo) = signaling.fetchTimeouts.sorted().also { assertEquals("$it", 2, it.size) }
        assertTrue("$retiraLatido", retiraLatido in 1 until ChatService.POLL_MAILBOX_BUDGET_MS)
        assertTrue("$retiraCiclo", retiraCiclo in ChatService.POLL_MAILBOX_BUDGET_MS until ChatService.MAILBOX_BUDGET_MS)
        chat.setBootstrap("")
    }

    /** Con el puente colgado en la conexión y en el buzón, un ciclo WAN termina en su plazo. */
    @Test
    fun `un ciclo WAN con el puente colgado termina dentro de su plazo`() = runTest {
        val signaling = FakeSignaling().apply {
            hangOnConnect = true
            hangOnFetch = true
        }
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))

        chat.setBootstrap(validAddr)
        testScheduler.advanceTimeBy(ChatService.CONNECT_BUDGET_MS + ChatService.MAILBOX_BUDGET_MS)
        testScheduler.runCurrent()
        assertEquals("el ciclo llegó al buzón y lo terminó", 1, signaling.fetchCalls)
        assertFalse(chat.log.value.joinToString("\n"), chat.log.value.any { "abortado por tiempo" in it || "sin respuesta" in it })
    }

    // --- Acuse de la entrega directa (O-7, auditoría del 12 oct 2026) -----------------------

    /**
     * Lo que devuelve el procesador de los directos es el acuse que se contesta al emisor por
     * `/krypta/msg/1.1.0`: `false` si no se pudo guardar, y entonces el emisor lo deja en el
     * buzón. Antes los directos iban a un Flow asíncrono y el emisor los daba por entregados al
     * escribirlos, pasara lo que pasara después.
     */
    @Test
    fun `un directo que no se pudo guardar no se acusa, y uno guardado si`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        val directo = signaling.registeredDirectProcessor!!

        messages.failOnSave = true
        val wire = cipher.encrypt(secret, MessageEnvelope.encodeText("d-1", "hola".toByteArray()))
        assertFalse("sin guardar no se acusa", directo(contact.peerId, wire))

        messages.failOnSave = false
        assertTrue(directo(contact.peerId, wire))
        assertEquals("d-1", messages.saved.single().id)

        // Un desconocido no se guarda, pero se acusa: no hay nada que reintentar.
        assertTrue(directo("12D3KooWExtrano", wire))
    }

    /**
     * Con acuse, un directo que se guardó pero cuyo acuse se perdió vuelve por el buzón. Ese
     * duplicado no puede volver a marcar el mensaje como no leído ni volver a sonar.
     */
    @Test
    fun `un mensaje repetido no vuelve a sonar ni a quedar sin leer`() = runTest {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        var avisos = 0
        chat.setIncomingNotifier { _, _ -> avisos++ }
        val sobre = MessageEnvelope.encodeText("d-2", "hola".toByteArray())

        assertTrue(signaling.registeredDirectProcessor!!(contact.peerId, cipher.encrypt(secret, sobre)))
        chat.markConversationRead(contact)
        // El mismo mensaje, cifrado otra vez (otro nonce), por el buzón.
        assertTrue(signaling.registeredMailboxProcessor!!(contact.peerId, cipher.encrypt(secret, sobre), "env-d2", 5L, ""))

        assertEquals(1, avisos)
        assertEquals(MessageStatus.READ, messages.findById("d-2")!!.status)
    }

    /**
     * E-11 de docs/AUDITORIA-2026-12-18.md: la fila no se reescribía, pero el contenido sí. Un
     * contacto podía cambiar por dentro un archivo ya recibido, o usar el id de otro mensaje y dejar
     * en disco un archivo sin fila, que nadie borra.
     */
    @Test
    fun `un archivo con un id que ya existe no toca el disco`() = runTest {
        kotlinx.coroutines.runBlocking {
            val r = Receptor()
            suspend fun manda(id: String, texto: String) {
                assertTrue(r.buzon(cipher.encrypt(secret, MessageEnvelope.encodeFileMeta(id, "a.txt", "text/plain", texto.length.toLong(), 1))))
                assertTrue(r.buzon(cipher.encrypt(secret, MessageEnvelope.encodeFileChunk(id, 0, texto.toByteArray()))))
            }
            manda("f1", "original")
            manda("f1", "cambiado")
            assertArrayEquals(r.rastro(), "original".toByteArray(), r.files.assembled)

            assertTrue(r.buzon(cipher.encrypt(secret, MessageEnvelope.encodeText("t1", "hola".toByteArray()))))
            manda("t1", "sin fila")
            assertArrayEquals(r.rastro(), "original".toByteArray(), r.files.assembled)
            assertEquals(r.rastro(), listOf("f1", "t1"), r.messages.saved.map { it.id })
        }
    }

    // --- Atomicidad de la recepción y del borrado (E-10, docs/AUDITORIA-2026-12-18.md) --------

    /** Un receptor con todo a la vista. Las sesiones miran los mismos contactos, como en la app. */
    private inner class Receptor(peer: Contact = contactoV2, scope: CoroutineScope = scopeInmediato()) {
        val signaling = FakeSignaling()
        val messages = FakeMessages()
        val contacts = FakeContacts(listOf(peer))
        val store = FakeRatchetStore()
        val files = FakeFileStore()
        val chat = ChatService(
            signaling, cipher, messages, contacts, FakeKeyExchange(), RendezvousService(), files, scope,
            testSessions(FakeKeyExchange(), store, contacts),
        )
        val señales = mutableListOf<MessageEnvelope.Decoded.Call>()
        init { scopeInmediato().launch { chat.callSignals.collect { señales += it.second } } }

        suspend fun buzon(wire: ByteArray) = signaling.registeredMailboxProcessor!!(contact.peerId, wire, "env", 1L, "")
        fun nadaDe(id: String) = messages.saved.none { it.conversationId == id } && store.sessions[id] == null
        fun rastro() = "mensajes=${messages.saved.map { it.id }} sesiones=${store.sessions.keys} log=${chat.log.value}"
    }

    private fun porRatchet(sobre: ByteArray): ByteArray {
        val (ratchet, estado) = emisorRatchet()
        return ratchet.encrypt(estado, sobre, v4 = true).ciphertext
    }

    /** La señal salía aunque el sobre no se hubiera guardado, y otra vez al reentregarse. */
    @Test
    fun `una senal de llamada sale una vez y solo si se confirmo lo recibido`() = runTest {
        kotlinx.coroutines.runBlocking {
            val r = Receptor()
            val wire = porRatchet(MessageEnvelope.encodeCall("invite", "llamada", 5L))
            r.store.failNextSave = true
            assertFalse("sin confirmar no se acusa", r.buzon(wire))
            assertTrue("ni suena", r.señales.isEmpty())
            assertTrue(r.buzon(wire))
            assertEquals(listOf("llamada"), r.señales.map { it.callId })
        }
    }

    /** La respuesta a un anuncio salía aunque el anuncio no se guardara, y gastaba el tope de 5 min. */
    @Test
    fun `la respuesta a un anuncio espera a que se confirme`() = runTest {
        conRatchet {
            kotlinx.coroutines.runBlocking {
                val r = Receptor()
                val wire = porRatchet(MessageEnvelope.encodeHello(ChatService.PROTOCOL_VERSION, knows = ChatService.PROTOCOL_VERSION, asks = true))
                r.store.failNextSave = true
                assertFalse(r.buzon(wire))
                assertTrue("no se contesta a lo que no se guardó", r.signaling.sentAll.isEmpty())
                assertTrue(r.buzon(wire))
                assertEquals("y se contesta una vez", 1, r.signaling.sentAll.size)
            }
        }
    }

    /**
     * Lo que se apunta al abrir un sobre iba después de confirmar: si fallaba, el buzón lo reentregaba,
     * salía como duplicado y no se volvía a apuntar nunca.
     */
    @Test
    fun `lo que demuestra un sobre se apunta con el o el sobre vuelve`() = runTest {
        kotlinx.coroutines.runBlocking {
            val r = Receptor()
            val wire = porRatchet(MessageEnvelope.encodeText("t1", "hola".toByteArray()))
            r.contacts.failNextRaise = true
            assertFalse(r.buzon(wire))
            assertTrue(r.buzon(wire))
            assertEquals(ChatService.PROTOCOL_VERSION, r.contacts.store.getValue(contact.id).confirmedProtocol)
        }
    }

    /** El aviso de sesión reiniciada (R3) es lo único que deja ver un secuestro: no se puede perder. */
    @Test
    fun `el aviso de sesion reiniciada no se pierde si falla al guardarse`() = runTest {
        conRatchet {
            val p = Pareja()
            kotlinx.coroutines.runBlocking {
                p.conversar()
                val ratchet = Ratchet(JdkCurve25519())
                val otra = ratchet.initial(
                    p.secreto, p.anaDeBob.peerId, p.bobDeAna.peerId, lineage = System.currentTimeMillis() + 60_000L, v4 = true,
                )
                val wire = ratchet.encrypt(otra, MessageEnvelope.encodeText("m1", "soy Ana".toByteArray()), v4 = true).ciphertext
                p.mensajesBob.failOnceIf = { it.id != "m1" }
                val buzon = p.sigBob.registeredMailboxProcessor!!
                assertFalse("sin el aviso no se confirma", buzon(p.anaDeBob.peerId, wire, "e", 1L, ""))
                assertTrue(buzon(p.anaDeBob.peerId, wire, "e", 1L, ""))
                assertEquals(1, p.avisosDeReinicio(p.mensajesBob))
            }
        }
    }

    /** El usuario borra al contacto cuando ya se sabe de quién es el sobre, y antes de guardarlo. */
    @Test
    fun `lo que llega de un contacto recien borrado no deja nada`() = runTest {
        kotlinx.coroutines.runBlocking {
            for (wire in listOf(
                porRatchet(MessageEnvelope.encodeText("t1", "tarde".toByteArray())),
                cipher.encrypt(secret, MessageEnvelope.encodeText("t2", "tarde, v1".toByteArray())),
            )) {
                val r = Receptor()
                r.contacts.afterResolve = { r.chat.deleteContact(contactoV2) }
                r.signaling.registeredDirectProcessor!!(contact.peerId, wire)
                assertTrue(r.rastro(), r.nadaDe(contact.id))
            }
        }
    }

    /** Lo mismo con los dos a la vez: el sobre se está guardando mientras se borra. */
    @Test
    fun `borrar un contacto mientras se guarda lo suyo no deja nada`() = runTest {
        kotlinx.coroutines.runBlocking {
            val r = Receptor()
            val wire = porRatchet(MessageEnvelope.encodeText("t1", "a la vez".toByteArray()))
            var borrado: kotlinx.coroutines.Job? = null
            r.store.duringSeen = {
                borrado = launch { r.chat.deleteContact(contactoV2) }
                repeat(20) { kotlinx.coroutines.yield() }
            }
            r.buzon(wire)
            borrado!!.join()
            assertTrue(r.rastro(), r.nadaDe(contact.id))
            assertTrue(r.contacts.store.isEmpty())
        }
    }

    /** Un envío con la copia de antes de borrar dejaba la fila y una sesión con el PeerID del borrado. */
    @Test
    fun `enviar a un contacto recien borrado no deja nada`() = runTest {
        conRatchet {
            kotlinx.coroutines.runBlocking {
                for (peer in listOf(contactoV2, contact)) {
                    val r = Receptor(peer)
                    r.chat.deleteContact(peer)
                    assertTrue(runCatching { r.chat.send(peer, "tarde".toByteArray()) }.isFailure)
                    assertTrue(runCatching { r.chat.sendFile(peer, "a.pdf", "application/pdf", ByteArray(10)) }.isFailure)
                    r.chat.recordMissedCall(peer, "llamada")
                    assertTrue(r.rastro(), r.nadaDe(peer.id))
                    assertTrue("nada sale hacia él", r.signaling.sentAll.isEmpty())
                    assertEquals("ni la copia del archivo se queda", r.files.saved.keys.toList(), r.files.deleted.map { it.second })
                }
            }
        }
    }

    /** Vaciar el chat mientras llega un archivo borraba su fila y dejaba el archivo en disco. */
    @Test
    fun `vaciar el chat mientras llega algo no borra la fila sin borrar el archivo`() = runTest {
        kotlinx.coroutines.runBlocking {
            val r = Receptor()
            var llegada: kotlinx.coroutines.Job? = null
            r.messages.afterRead = {
                llegada = launch {
                    r.buzon(cipher.encrypt(secret, MessageEnvelope.encodeFileMeta("f1", "a.pdf", "application/pdf", 3, 1)))
                    r.buzon(cipher.encrypt(secret, MessageEnvelope.encodeFileChunk("f1", 0, byteArrayOf(1, 2, 3))))
                }
                repeat(20) { kotlinx.coroutines.yield() }
            }
            r.chat.clearConversation(contactoV2)
            llegada!!.join()
            val fila = r.messages.saved.any { it.id == "f1" }
            val borrado = r.files.deleted.any { it.first == "f1" }
            assertTrue("o está entero o no está: fila=$fila borrado=$borrado", fila != borrado)
        }
    }

    // --- Sobres v1 y tamaños (E-14, docs/AUDITORIA-2026-12-18.md) ------------------------------

    /**
     * La clave estática es la misma siempre, así que un sobre v1 guardado se abre otra vez. Lo único que
     * lo paraba era el id del mensaje en el historial, y vaciar el chat lo borra.
     */
    @Test
    fun `un sobre v1 no se puede reproducir tras vaciar el chat ni tras borrar al contacto`() = runTest {
        kotlinx.coroutines.runBlocking {
            val r = Receptor(contact)
            val texto = cipher.encrypt(secret, MessageEnvelope.encodeText("t1", "hola".toByteArray()))
            val meta = cipher.encrypt(secret, MessageEnvelope.encodeFileMeta("f1", "a.txt", "text/plain", 3, 1))
            val trozo = cipher.encrypt(secret, MessageEnvelope.encodeFileChunk("f1", 0, byteArrayOf(1, 2, 3)))
            for (wire in listOf(texto, meta, trozo)) assertTrue(r.buzon(wire))
            assertEquals(r.rastro(), listOf("t1", "f1"), r.messages.saved.map { it.id })

            r.chat.clearConversation(contact)
            for (wire in listOf(texto, meta, trozo)) assertTrue("se confirma, para que no vuelva", r.buzon(wire))
            assertEquals("tras vaciar", emptyList<String>(), r.messages.saved.map { it.id })

            r.chat.deleteContact(contact)
            r.contacts.upsert(contact)
            for (wire in listOf(texto, meta, trozo)) r.buzon(wire)
            assertEquals("tras borrar y volver a añadir", emptyList<String>(), r.messages.saved.map { it.id })
        }
    }

    /** La huella va con el mensaje: si no se guardó, no se apunta, y la reentrega lo trae. */
    @Test
    fun `por v1 un fallo al guardar no deja huella y la reentrega lo guarda`() = runTest {
        kotlinx.coroutines.runBlocking {
            val r = Receptor(contact)
            val wire = cipher.encrypt(secret, MessageEnvelope.encodeText("t1", "hola".toByteArray()))
            r.messages.failOnSave = true
            assertFalse(r.buzon(wire))
            assertTrue("sin huella", r.store.seen.isEmpty())
            r.messages.failOnSave = false
            assertTrue(r.buzon(wire))
            assertEquals(listOf("t1"), r.messages.saved.map { it.id })
        }
    }

    /** Un anuncio v1 grabado servía para sacarnos un eco cada cinco minutos, para siempre. */
    @Test
    fun `un anuncio v1 repetido se contesta una sola vez`() = runTest {
        conRatchet {
            kotlinx.coroutines.runBlocking {
                var ahora = System.currentTimeMillis()
                val r = Receptor()
                r.chat.clock = { ahora }
                val anuncio = cipher.encrypt(
                    secret, MessageEnvelope.encodeHello(ChatService.PROTOCOL_VERSION, knows = 0, asks = true),
                )
                repeat(5) {
                    assertTrue(r.buzon(anuncio))
                    ahora += 2 * ChatService.REHOOK_MIN_INTERVAL_MS
                }
                assertEquals(r.rastro(), 1, r.signaling.sentAll.size)
            }
        }
    }

    /**
     * Por v1 no hay relleno, y un anuncio medía 33 B: un nodo podía tirar justo esos y mantener a la
     * pareja en v1 (P9). Ahora mide lo que un acuse de lectura corto, que es lo más corriente.
     */
    @Test
    fun `por v1 un anuncio mide lo mismo que un acuse de lectura`() = runTest {
        val messages = FakeMessages()
        val signaling = FakeSignaling()
        val chat = ChatService(signaling, cipher, messages, FakeContacts(listOf(contact)), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.announceCapabilities()
        val anuncio = signaling.sentAll.single().size
        for (n in 1..4) {
            signaling.sentAll.clear()
            repeat(n) {
                val id = java.util.UUID.randomUUID().toString()
                messages.saved.add(
                    Message(id, contact.id, contact.id, MessageEnvelope.encodeText(id, "h".toByteArray()), 1L, MessageStatus.DELIVERED),
                )
            }
            chat.markConversationRead(contact)
            assertEquals("acuse de $n", anuncio, signaling.sentAll.single().size)
        }
    }

    /** El receptor descarta un archivo de 0 B, así que decir «enviado» era mentira. */
    @Test
    fun `un archivo vacio no se da por enviado`() = runTest {
        kotlinx.coroutines.runBlocking {
            val r = Receptor(contact)
            val error = runCatching { r.chat.sendFile(contact, "nada.txt", "text/plain", ByteArray(0)) }.exceptionOrNull()
            assertTrue("$error", error is IllegalArgumentException)
            assertTrue(r.messages.saved.isEmpty())
            assertTrue(r.signaling.sentAll.isEmpty())
        }
    }

    // --- Concurrencia de la WAN (E-18, docs/AUDITORIA-2026-12-18.md) -------------------------

    /**
     * Un aviso retira el buzón fuera del colector de eventos. Dentro, una retirada (hasta 45 s)
     * paraba todo lo que viene detrás, y con 64 avisos en cola también las llamadas entrantes,
     * que salen del mismo flujo del nodo.
     */
    @Test
    fun `una retirada en marcha no para los demas eventos ni se repite por cada aviso`() = runTest {
        val puerta = kotlinx.coroutines.CompletableDeferred<Unit>()
        val signaling = FakeSignaling().apply { fetchGate = puerta }
        val chat = servicio(signaling, FakeMessages(), backgroundScope)
        testScheduler.runCurrent()

        val eventos = backgroundScope.launch {
            signaling.events.emit(SignalingEvent.WakeReceived)
            repeat(20) { signaling.events.emit(SignalingEvent.WakeReceived) }
            signaling.events.emit(SignalingEvent.PeerFound("peer-lucia"))
        }
        testScheduler.runCurrent()
        assertTrue("los eventos esperan a la retirada", eventos.isCompleted)
        assertEquals(setOf("peer-lucia"), chat.onlinePeers.value)
        assertEquals(1, signaling.fetchCalls)

        // Los 20 que llegaron mientras tanto piden una retirada más, no veinte.
        puerta.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(2, signaling.fetchCalls)
    }

    /** Apagar la WAN gana aunque el encendido del wake esté a medias (cruza a Go y no se cancela). */
    @Test
    fun `apagar la WAN corta el wake aunque se estuviera encendiendo`() = runTest {
        val signaling = FakeSignaling().apply { startWakeDelayMs = 1_000L }
        val chat = servicio(signaling, FakeMessages(), backgroundScope)
        chat.setBootstrap(validAddr)
        testScheduler.runCurrent()
        chat.setBootstrap("")
        kotlinx.coroutines.delay(10_000L)
        assertFalse("con la WAN apagada el wake sigue abierto", signaling.wakeRunning)

        // Y al revés: encender justo después de apagar lo deja encendido, sin esperar a otro ciclo.
        chat.setBootstrap(validAddr)
        chat.setBootstrap("")
        chat.setBootstrap(validAddr)
        kotlinx.coroutines.delay(5_000L)
        assertTrue("con la WAN encendida no hay wake", signaling.wakeRunning)
        chat.setBootstrap("")
    }

    /**
     * Con unos pocos contactos anunciados que ya no contestan, la búsqueda agota el plazo del paso.
     * El ciclo siguiente sigue por donde se quedó: empezando siempre por los mismos, los de detrás
     * no se anunciaban nunca y no había conexión directa con ellos.
     */
    @Test
    fun `los contactos del final de la lista tambien se anuncian aunque la busqueda sea lenta`() = runTest {
        val signaling = FakeSignaling().apply {
            duringFind = { runCatching { blockLikeTheBridge(20_000L) } }
            wakeUp = true
        }
        val todos = (1..8).map { contact.copy(id = "c$it", peerId = "peer-$it", sharedSecret = ByteArray(32) { b -> (b + it).toByte() }) }
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(todos), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.setBootstrap(validAddr)
        kotlinx.coroutines.delay(4 * (ChatService.WAKE_IDLE_MS + ChatService.RENDEZVOUS_BUDGET_MS))
        val anunciados = todos.filter { c ->
            RendezvousService().rendezvousWindow(c.sharedSecret!!).any { k -> signaling.announced.any { it.contentEquals(k) } }
        }
        assertEquals("log=${chat.log.value}", todos.map { it.id }, anunciados.map { it.id })
        chat.setBootstrap("")
    }

    /**
     * El nodo solo avisa de las primeras 1024 etiquetas. Los depósitos van siempre bajo la de la
     * semana en curso, así que esas van delante: caben 1024 contactos en vez de unos 500 al azar.
     */
    @Test
    fun `las etiquetas de la semana en curso van delante`() = runTest {
        val signaling = FakeSignaling()
        val todos = (1..40).map { contact.copy(id = "c$it", peerId = "peer-$it", sharedSecret = ByteArray(32) { b -> (b + it).toByte() }) }
        val chat = ChatService(signaling, cipher, FakeMessages(), FakeContacts(todos), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.setBootstrap(validAddr)
        testScheduler.runCurrent()
        val yo = FakeKeyExchange().localPeerId()
        val deEstaSemana = todos.map { MailboxLabel.toHex(MailboxLabel.inbox(it.sharedSecret!!, yo, it.peerId).first()) }
        assertEquals(80, signaling.wakeLabels.lines().size)
        assertEquals(deEstaSemana.toSet(), signaling.wakeLabels.lines().take(40).toSet())
        chat.setBootstrap("")
    }

    /**
     * El latido corta `start()` a los 10 s. Si el host tardaba más, el arranque moría a medias, constaba
     * como hecho y el bucle WAN no se encendía nunca en ese proceso, ni al abrir la app.
     */
    @Test
    fun `un latido que corta el arranque no deja la WAN apagada`() = runTest {
        val base = FakeSignaling().apply { bootstrapAddr = validAddr }
        val signaling = object : ISignalingService by base {
            override suspend fun start() { runCatching { blockLikeTheBridge(12_000L) } }
        }
        // Como Room: una consulta no empieza si quien la pide ya está cancelado.
        val messages = object : MessageRepository by FakeMessages() {
            override suspend fun findByStatus(status: MessageStatus, limit: Int): List<Message> {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                return emptyList()
            }
        }
        val chat = ChatService(signaling, cipher, messages, FakeContacts(emptyList()), FakeKeyExchange(), RendezvousService(), FakeFileStore(), backgroundScope, testSessions(FakeKeyExchange()))
        chat.pollOnce()
        chat.start()
        testScheduler.runCurrent()
        assertEquals("log=${chat.log.value}", WanStatus.CONNECTED, chat.wanStatus.value)
        chat.setBootstrap("")
    }

    /**
     * Sin host nativo todo lo que usa la red lanza (contrato de `ISignalingService.start`). Antes no
     * hacía nada y volvía bien: «conectado» sin red, y el mensaje como enviado sin haber salido.
     */
    @Test
    fun `sin host no dice conectado ni enviado, y al crearse se recupera solo`() = runTest {
        val signaling = FakeSignaling().apply {
            bootstrapAddr = validAddr
            failOnStart = true
            failOnConnect = true
            failOnSend = true
            failOnMailbox = true
        }
        val messages = FakeMessages()
        val chat = servicio(signaling, messages, backgroundScope)
        chat.start()
        testScheduler.runCurrent()
        assertEquals("log=${chat.log.value}", WanStatus.ERROR, chat.wanStatus.value)
        val sent = chat.send(contact, "hola".toByteArray())
        assertEquals(MessageStatus.FAILED, sent.status)

        // Nadie vuelve a llamar a `start()`: lo recupera el ciclo siguiente.
        signaling.failOnConnect = false
        signaling.failOnSend = false
        signaling.failOnMailbox = false
        testScheduler.advanceTimeBy(Budgets.REDISCOVER_MS + 1)
        testScheduler.runCurrent()
        assertEquals("log=${chat.log.value}", WanStatus.CONNECTED, chat.wanStatus.value)
        assertEquals("log=${chat.log.value}", MessageStatus.SENT, messages.findById(sent.id)?.status)
        chat.setBootstrap("")
    }

    /** D-1 en los tres pasos que faltaban: el puente recibe un plazo, y menor que el del paso. */
    @Test
    fun `la reserva y el rendezvous tambien pasan su plazo al puente`() = runTest {
        val signaling = FakeSignaling()
        val chat = servicio(signaling, FakeMessages(), backgroundScope)
        chat.setBootstrap(validAddr)
        testScheduler.runCurrent()
        assertTrue("${signaling.lastReserveTimeoutMs}", signaling.lastReserveTimeoutMs in 1 until ChatService.RELAY_BUDGET_MS)
        assertTrue("${signaling.lastAnnounceTimeoutMs}", signaling.lastAnnounceTimeoutMs in 1..Budgets.ANNOUNCE_MS)
        assertTrue("${signaling.lastFindTimeoutMs}", signaling.lastFindTimeoutMs in 1..Budgets.FIND_MS)
        chat.setBootstrap("")

        // Con poco tiempo por delante, lo que queda; y sin tiempo, ni se llama.
        signaling.announced.clear()
        chat.announceAndFind(budgetMs = 5_000L)
        assertTrue("${signaling.lastFindTimeoutMs}", signaling.lastFindTimeoutMs in 1..4_000L)
        signaling.announced.clear()
        chat.announceAndFind(budgetMs = 1_500L)
        assertTrue(signaling.announced.isEmpty())
    }
}

/**
 * Bloquea como una llamada al puente nativo (D-1 de docs/AUDITORIA-2026-12-14.md): no obedece a
 * la cancelación, porque un `withTimeoutOrNull` de Kotlin no corta una llamada JNI, y vuelve con
 * el error de Go cuando vence el plazo que recibió. Corre en el reloj virtual de `runTest` (por
 * eso no es `Thread.sleep`), y así se mide cuánto dura de verdad la llamada. Con plazo 0 (quien
 * llama no pasó ninguno) se cuelga 10 min: el test falla por tiempo en vez de no acabar nunca.
 */
internal suspend fun blockLikeTheBridge(timeoutMs: Long): Nothing {
    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
        kotlinx.coroutines.delay(if (timeoutMs > 0) timeoutMs else 600_000L)
    }
    error("context deadline exceeded")
}

