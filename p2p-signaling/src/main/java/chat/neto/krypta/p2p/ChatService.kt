package chat.neto.krypta.p2p

import chat.neto.krypta.core.FileStore
import chat.neto.krypta.core.ISignalingService
import chat.neto.krypta.core.IdentityStorage
import chat.neto.krypta.core.KeyExchange
import chat.neto.krypta.core.MessageCipher
import chat.neto.krypta.core.SignalingEvent
import chat.neto.krypta.core.model.Contact
import chat.neto.krypta.core.model.DecodedMessage
import chat.neto.krypta.core.model.Message
import chat.neto.krypta.core.model.MessageContent
import chat.neto.krypta.core.model.MessageStatus
import chat.neto.krypta.core.repository.ContactRepository
import chat.neto.krypta.core.repository.MessageRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.EmptyCoroutineContext
import javax.inject.Inject
import javax.inject.Singleton

/** Estado de la conexión WAN (a la DHT vía el nodo bootstrap). */
enum class WanStatus { DISABLED, CONNECTING, CONNECTED, ERROR }

/** Resultado de [ChatService.setBootstrap], para dar feedback inmediato en la UI. */
enum class BootstrapResult { OK, CLEARED, INVALID }

/**
 * Validación *ligera* de un multiaddr de bootstrap: debe empezar por `/` y contener un
 * componente `/p2p/<PeerID>` no vacío (p. ej. `/dns4/krypta.neto.chat/tcp/443/wss/p2p/12D3KooW…`
 * o `/ip4/1.2.3.4/tcp/4001/p2p/12D3KooW…`). No valida el PeerID ni resuelve el host —de eso se
 * encarga `connectDht` al conectar—; solo evita persistir basura obvia y dar feedback inmediato.
 */
fun isValidBootstrapAddr(addr: String): Boolean {
    val a = addr.trim()
    return a.startsWith("/") && a.substringAfter("/p2p/", "").isNotBlank()
}

/**
 * Normaliza una lista de bootstraps (uno por línea): recorta cada línea y descarta las
 * vacías. Devuelve null si alguna línea no vacía es inválida ([isValidBootstrapAddr]).
 * Multi-nodo: el bridge conecta la DHT y reserva relay en TODOS, deposita el buzón en el
 * primero vivo y lo retira de TODOS — un nodo caído deja de ser un punto único de fallo.
 */
fun normalizeBootstrapList(raw: String): String? {
    val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.isEmpty() || lines.any { !isValidBootstrapAddr(it) }) return null
    return lines.joinToString("\n")
}

/**
 * Orquesta la mensajería de extremo a extremo cerrando el lazo de dominio:
 * cifra (E2EE) → persiste (Room) → envía por la capa de señalización; y a la inversa,
 * recibe → resuelve el contacto por PeerID → persiste. Desde la v8 de la base un `Message`
 * guarda el **sobre en claro** y lo que protege el historial es el cifrado de la base; ver
 * [Message] y `docs/DISENO-ratchet.md` §4 sobre por qué el secreto hacia adelante lo obliga.
 */
@Singleton
class ChatService @Inject constructor(
    private val signaling: ISignalingService,
    private val cipher: MessageCipher,
    private val messages: MessageRepository,
    private val contacts: ContactRepository,
    private val keyExchange: KeyExchange,
    private val rendezvous: RendezvousService,
    private val fileStore: FileStore,
    private val scope: CoroutineScope,
    private val sessions: RatchetSessions,
    private val cpu: CpuContext,
) : ChatClient {
    /**
     * Sin [CpuContext]: el cifrado corre en el hilo de quien llama. Solo para los tests, que así
     * siguen en su reloj virtual; la app usa el constructor de arriba, con `Dispatchers.Default`.
     */
    internal constructor(
        signaling: ISignalingService,
        cipher: MessageCipher,
        messages: MessageRepository,
        contacts: ContactRepository,
        keyExchange: KeyExchange,
        rendezvous: RendezvousService,
        fileStore: FileStore,
        scope: CoroutineScope,
        sessions: RatchetSessions,
    ) : this(signaling, cipher, messages, contacts, keyExchange, rendezvous, fileStore, scope, sessions, CpuContext(EmptyCoroutineContext))


    // --- Piezas (§5 de docs/AUDITORIA-2026-10-12.md) ---------------------------------------
    // ChatService había llegado a 2.000 líneas con siete responsabilidades. Ahora es el lazo
    // cifrar → persistir → enviar/recibir, y delega lo demás. Se construyen aquí, no se inyectan,
    // para que la API pública y los constructores no cambien.

    /** El reloj de los anuncios de capacidad. Solo lo cambian los tests, para adelantar días. */
    @Volatile
    internal var clock: () -> Long = System::currentTimeMillis

    private val diag = DiagnosticsLog()

    /** Registro de diagnóstico (últimas [LOG_LINES] líneas). */
    override val log: StateFlow<List<String>> = diag.lines

    private fun logLine(msg: String) = diag.line(msg)

    /** Apunta en el Diagnóstico algo que ocurre fuera de este módulo (la guardia de la app). */
    fun note(msg: String) = diag.line(msg)

    private val outbox = Outbox(signaling, cipher, messages, keyExchange, sessions, cpu, diag)
    private val files = FileTransfer(outbox, messages, fileStore, scope, diag)
    private val receipts = ReadReceipts(messages, outbox, scope)
    private val caps = CapabilityNegotiator(contacts, sessions, outbox, scope, diag) { clock() }

    private val wan = WanLoop(
        signaling, scope, diag,
        object : WanSteps {
            override suspend fun inboxLabels() = this@ChatService.inboxLabels()
            override suspend fun fetchMailbox(budgetMs: Long) = this@ChatService.fetchMailbox(budgetMs)
            override suspend fun logRelayStatus() = this@ChatService.logRelayStatus()
            override suspend fun announceAndFind() = this@ChatService.announceAndFind()
            // Los dos, lanzados y sin plazo de paso: un directo sin ruta puede bloquear 30 s, y un
            // plazo que vence mientras tanto se lleva por delante el depósito en el buzón que iba
            // detrás. Al anuncio lo dejaba sin salir (E-13); al mensaje, en «enviando…» para siempre.
            override fun retryFailed(connected: Boolean) {
                scope.launch {
                    runSuspendCatching { if (connected) this@ChatService.retryFailed() else recoverInterrupted() }
                }
            }
            override fun announceCapabilities() {
                scope.launch { runSuspendCatching { caps.announceCapabilities() } }
            }
        },
        onCycle = { wanCycleHook?.invoke() == true },
    )

    @Volatile
    private var wanCycleHook: (() -> Boolean)? = null

    /**
     * Registra un gancho que corre al empezar **cada** vuelta del bucle WAN. La app lo usa para
     * resembrar el latido de `AlarmManager` si se perdió (D-2 de docs/AUDITORIA-2026-12-14.md):
     * así cualquier parte viva del proceso recupera la red de seguridad. Devuelve `true` si
     * resembró, y el bucle lo anota en el Diagnóstico. Un fallo del gancho no toca el ciclo.
     */
    fun setWanCycleHook(hook: () -> Boolean) {
        wanCycleHook = hook
    }

    private val contactOps = ContactService(
        contacts, messages, keyExchange, fileStore, sessions, diag,
        object : ContactHooks {
            override suspend fun refreshAllowedPeers() = this@ChatService.refreshAllowedPeers()
            override fun kickWan() = this@ChatService.kickWan()
            override fun forgetPresence(peerId: String) {
                lastFound.remove(peerId)
                _onlinePeers.update { it - peerId }
            }
            override fun content(contact: Contact, message: Message) = this@ChatService.content(contact, message)
        },
    )

    /** Estado de la conexión a la DHT (WAN). */
    override val wanStatus: StateFlow<WanStatus> = wan.wanStatus

    private val _onlinePeers = MutableStateFlow<Set<String>>(emptySet())

    /** PeerIDs actualmente conectados (p. ej. encontrados por mDNS en LAN). */
    override val onlinePeers: StateFlow<Set<String>> = _onlinePeers.asStateFlow()

    private val _incoming = MutableSharedFlow<Pair<Contact, Message>>(extraBufferCapacity = 64)

    /**
     * Mensajes entrantes ya persistidos (contacto + mensaje). **Observación best-effort**: es
     * un SharedFlow sin replay, así que lo emitido sin suscriptores (o con el búfer lleno) se
     * pierde. Para el **aviso al usuario** no se usa esto sino [setIncomingNotifier], que es
     * un gancho directo y no puede perderse — ver su documentación.
     */
    val incoming: Flow<Pair<Contact, Message>> = _incoming

    @Volatile
    private var incomingNotifier: (suspend (Contact, Message) -> Unit)? = null

    /**
     * Registra el gancho de **aviso de mensaje entrante**, invocado *en el sitio* justo tras
     * persistir cada entrante (mismo patrón que [ISignalingService.setMailboxProcessor]).
     *
     * Existe porque el aviso NO puede depender de que alguien esté coleccionando [incoming]:
     * un `MutableSharedFlow` con `replay = 0` **descarta en silencio** lo emitido sin
     * suscriptores, y eso pasaba de verdad — cuando el OEM mata el proceso y lo revive solo
     * el `HeartbeatReceiver`, el servicio en primer plano (único suscriptor) no existe, el
     * mensaje se retiraba del buzón, se persistía, se confirmaba (borrándolo del nodo) y el
     * aviso se perdía para siempre: "llegó el mensaje pero no sonó nada".
     */
    fun setIncomingNotifier(notifier: suspend (Contact, Message) -> Unit) {
        incomingNotifier = notifier
    }

    /** Publica un entrante ya persistido: flujo de observación + gancho de aviso garantizado. */
    private suspend fun emitIncoming(contact: Contact, message: Message) {
        _incoming.tryEmit(contact to message)
        // El aviso nunca debe tumbar la recepción (y un fallo aquí no debe impedir el ack:
        // el mensaje YA está persistido, que es lo que el buzón confirma).
        runCatching { incomingNotifier?.invoke(contact, message) }
            .onFailure { logLine("aviso no mostrado: ${(it.message ?: "$it").take(60)}") }
    }

    private val _callSignals =
        MutableSharedFlow<Pair<Contact, MessageEnvelope.Decoded.Call>>(extraBufferCapacity = 64)

    /**
     * Señales de llamada entrantes (invite/accept/…), descifradas. Las consume `CallService`,
     * que por eso debe instanciarse al arrancar el proceso (lo hace `KryptaApplication`): sin
     * suscriptor, un `invite` se descarta en silencio y la llamada no suena.
     */
    val callSignals: Flow<Pair<Contact, MessageEnvelope.Decoded.Call>> = _callSignals

    /** Escribe una línea en el panel de diagnóstico desde fuera (p. ej. datos del dispositivo). */
    override fun diagnose(msg: String) = logLine(msg)

    /**
     * Avisos de correo por atender. La retirada va fuera del colector de eventos: dentro lo paraba
     * hasta 45 s, y con la cola llena también a las llamadas entrantes, que salen del mismo flujo del
     * nodo (E-18). CONFLATED: los avisos que llegan durante una retirada (uno por trozo de un archivo)
     * piden una más, no una cada uno.
     */
    private val wakeFetch = Channel<Unit>(Channel.CONFLATED)

    init {
        // Sobres del buzón: se procesan AQUÍ, síncronos, y solo se confirma (ack → borrado
        // en el nodo) lo que persistió sin error; un fallo deja el sobre en el buzón y el
        // nodo lo reentrega (dedup por id). Es la garantía que faltaba para los trozos de
        // archivo: antes se ack'eaba antes de persistir y una muerte del proceso los perdía.
        signaling.setMailboxProcessor { peerId, ciphertext, envelopeId, ts, label ->
            // Un sobre ciego no dice de quién viene: lo dice la etiqueta, que se resuelve
            // contra el índice de contactos. Si no se resuelve NO se confirma —el sobre se
            // queda en el nodo y vuelve— porque confirmarlo lo borraría, y un índice
            // momentáneamente desfasado (rotación de semana, contacto recién añadido) habría
            // destruido un mensaje bueno.
            val contact = runCatching { resolveMailboxContact(peerId, label) }.getOrNull()
            if (label.isNotBlank() && contact == null) {
                logLine("buzón: etiqueta ${label.take(8)}… sin contacto conocido (se deja para el próximo ciclo)")
                return@setMailboxProcessor false
            }
            // Bloqueado mientras la retirada estaba en marcha: tampoco se confirma, para que quien
            // lo dejó no lo vea desaparecer (E-16; ver [inboxLabels]). Por PeerID sí se confirma, en
            // [onReceived]: ahí nadie puede mirar qué hay, y ocuparía el cupo de los demás.
            if (label.isNotBlank() && contact?.blocked == true) return@setMailboxProcessor false
            val result = runCatching { onReceived(peerId, ciphertext, envelopeId, ts, contact) }
            result.onSuccess { msg ->
                if (msg != null) logLine("← mensaje de ${short(contact?.peerId ?: peerId)} (buzón)")
            }.onFailure {
                logLine("buzón: sobre ${envelopeId.take(8)} sin persistir (reintentará): ${(it.message ?: "$it").take(60)}")
            }
            result.isSuccess
        }
        // Mensajes por stream directo: también síncronos, porque lo que devuelve es el acuse que
        // se contesta al emisor (`/krypta/msg/1.1.0`). Con `false` el emisor lo deja en el
        // buzón; antes el camino directo no tenía acuse y un fallo al guardar perdía el mensaje
        // (O-7 de docs/AUDITORIA-2026-10-12.md). Un remitente desconocido o bloqueado devuelve
        // null sin error: se acusa como guardado, porque no hay nada que reintentar.
        signaling.setDirectProcessor { peerId, ciphertext ->
            val result = runCatching { onReceived(peerId, ciphertext) }
            result.onSuccess { msg ->
                if (msg != null) logLine("← mensaje de ${short(peerId)}")
            }.onFailure {
                logLine("⚠ entrante directo sin persistir (el emisor lo dejará en el buzón): ${(it.message ?: "$it").take(60)}")
            }
            result.isSuccess
        }
        scope.launch {
            for (aviso in wakeFetch) runSuspendCatching { fetchMailbox(MAILBOX_BUDGET_MS) }
        }
        scope.launch {
            signaling.events.collect { event ->
                when (event) {
                    is SignalingEvent.MessageReceived -> {
                        // runCatching: un fallo puntual (p. ej. Room) no debe matar el
                        // bucle de eventos entero.
                        val msg = runCatching { onReceived(event.fromContactId, event.ciphertext) }
                            .onFailure { logLine("⚠ entrante no persistido: ${(it.message ?: "$it").take(60)}") }
                            .getOrNull()
                        // msg == null puede ser un acuse de lectura (no visible) o un
                        // remitente desconocido; no lo etiquetamos como mensaje.
                        if (msg != null) {
                            logLine("← mensaje de ${short(event.fromContactId)}")
                        }
                    }
                    is SignalingEvent.PeerFound -> {
                        _onlinePeers.update { it + event.contactId }
                        logLine("● en línea: ${short(event.contactId)}")
                    }
                    // El nodo avisa de correo (o el stream de wake reconectó): retirar ya.
                    is SignalingEvent.WakeReceived -> wakeFetch.trySend(Unit)
                    is SignalingEvent.Failure ->
                        logLine("⚠ ${event.cause.message ?: event.cause}")
                }
            }
        }
    }

    private val starting by lazy { scope.launch { startOnce() } }

    /**
     * Arranca el nodo y el descubrimiento: host + mDNS (LAN, pruebas) y, si hay un nodo
     * bootstrap configurado, lanza el bucle WAN (DHT + rendezvous, auto-reparable).
     * Idempotente: lo llaman el `ChatViewModel` (UI), el `KryptaForegroundService` y el latido; el
     * trabajo se hace una vez y todos esperan a que termine.
     *
     * Corre en el [scope], no en la corrutina de quien llama. El latido le pone un plazo, y si vencía
     * con el arranque a medias (el sistema congela el proceso, por ejemplo) lo cortaba antes de
     * encender la WAN; como ya constaba como hecho, en ese proceso no había bucle WAN nunca más.
     */
    override suspend fun start() = starting.join()

    private suspend fun startOnce() {
        // El arranque del host/mDNS es best-effort: si falla (p. ej. en datos móviles, sin
        // interfaz multicast para mDNS) NO debe impedir el WAN, que es el camino principal de
        // Krypta. El bucle WAN es auto-reparable, así que reintentará `connectDht` si hiciera
        // falta. Por eso el WAN se arranca aunque `signaling.start()` haya lanzado.
        runCatching { signaling.start() }.onFailure { logLine("host/mDNS: ${it.message ?: it}") }
        logIdentityStorage()
        // Cuanto antes, para acortar la ventana en la que el filtro está abierto.
        runCatching { refreshAllowedPeers() }
        // Antes del bucle WAN, para que el primer ciclo ya los reintente; y aquí, porque con la WAN
        // apagada no hay ciclos.
        runSuspendCatching { recoverInterrupted() }
        runCatching { signaling.bootstrap() }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let(wan::start)
        // En segundo plano y sin bloquear el arranque: nada depende de que termine, porque el
        // historial se lee igual mientras esté a medias.
        scope.launch { runCatching { unsealHistory() } }
    }

    /**
     * Dice cómo está guardada la identidad, también cuando está bien: el registro se manda a
     * revisar, y ahí una línea que falta no distingue «envuelta» de «no se miró» (E-4 de
     * docs/AUDITORIA-2026-12-18.md).
     */
    private fun logIdentityStorage() {
        runCatching { keyExchange.identityStorage() }
            .onSuccess {
                logLine(
                    if (it.wrapped) "identidad: cifrada con el almacén de claves del sistema"
                    else "⚠ identidad: guardada SIN cifrar, falló el almacén de claves (${it.failure ?: "sin motivo"})",
                )
            }
            .onFailure { logLine("⚠ identidad: ${it.message ?: it}") }
    }

    /**
     * Convierte el historial que aún se guarda cifrado con la clave estática (`encrypted`) al
     * sobre en claro dentro de la base cifrada. Ver [Message] y `docs/DISENO-ratchet.md` §4.1.
     *
     * Va por lotes y **salta lo que no puede convertir** (un contacto que ya no está, una fila
     * corrupta) avanzando el desplazamiento: si no, un solo mensaje ilegible dejaría el resto
     * del historial sin convertir para siempre. Lo saltado se queda como está —y se sigue
     * leyendo igual— y se vuelve a intentar en el siguiente arranque.
     *
     * Es idempotente y barato cuando no queda nada: una consulta que no devuelve filas.
     */
    internal suspend fun unsealHistory(batch: Int = UNSEAL_BATCH) {
        var offset = 0
        var converted = 0
        while (true) {
            val pending = messages.findEncrypted(batch, offset)
            if (pending.isEmpty()) break
            val abiertos = pending.mapNotNull { m ->
                val contact = contacts.findById(m.conversationId) ?: return@mapNotNull null
                val secret = contact.sharedSecret ?: return@mapNotNull null
                runCatching { cipher.decrypt(secret, m.payload) }.getOrNull()
                    ?.let { m.copy(payload = it, encrypted = false) }
            }
            if (abiertos.isNotEmpty()) messages.saveAll(abiertos)
            converted += abiertos.size
            // Los que no se pudieron abrir siguen siendo `encrypted`, así que la siguiente
            // consulta los devolvería otra vez: hay que dejarlos atrás.
            offset += pending.size - abiertos.size
            if (pending.size < batch) break
        }
        if (converted > 0) logLine("🗄 historial convertido: $converted mensaje(s)")
    }

    override suspend fun bootstrap(): String? = signaling.bootstrap()

    /**
     * Configura el/los nodos bootstrap WAN (uno por línea) y arranca/reanuda el
     * descubrimiento por rendezvous.
     * - Vacío → modo **solo LAN/mDNS**: persiste `""` y **detiene el bucle WAN en vivo**.
     * - Alguna línea inválida ([normalizeBootstrapList]) → se **rechaza** entera: ni se
     *   persiste ni se arranca.
     * - Válido → persiste la lista normalizada y (re)arranca el WAN, que recoge los nodos
     *   nuevos en su próximo ciclo.
     */
    override suspend fun setBootstrap(addr: String): BootstrapResult {
        if (addr.isBlank()) {
            signaling.setBootstrap("")
            wan.stop()
            return BootstrapResult.CLEARED
        }
        val normalized = normalizeBootstrapList(addr)
        if (normalized == null) {
            logLine("bootstrap inválido (esperado /…/p2p/<PeerID>, uno por línea)")
            return BootstrapResult.INVALID
        }
        signaling.setBootstrap(normalized)
        wan.start(normalized)
        return BootstrapResult.OK
    }

    /**
     * Reintenta los mensajes que quedaron **FALLIDOS** (fallaron el envío directo *y* el
     * depósito en el buzón), ahora que hay conexión. Es la "reconciliación al recuperar
     * conexión" que pedía la Fase 4 del plan: hasta ahora un FAILED se quedaba así para
     * siempre y la única salida era que el usuario se diera cuenta y tocara la burbuja.
     *
     * Va al final del ciclo y con tope ([MAX_RETRIES_PER_CYCLE]) a propósito: reintentar no
     * debe competir por el presupuesto con lo que entrega mensajes (el buzón). Reusa
     * [Outbox.transmit] y el mismo id, así que el receptor no lo duplica.
     *
     * El ciclo la **lanza**, sin plazo: con contactos sin ruta una pasada dura minutos. Si la
     * anterior sigue en marcha, esta no hace nada.
     */
    internal suspend fun retryFailed() {
        if (!retrying.tryLock()) return
        try {
            recoverInterrupted()
            retryRecentFailed()
        } finally {
            retrying.unlock()
        }
    }

    private val retrying = Mutex()

    private suspend fun retryRecentFailed() {
        val cutoff = System.currentTimeMillis() - RETRY_MAX_AGE_MS
        val failed = runSuspendCatching { messages.findByStatus(MessageStatus.FAILED, MAX_RETRIES_PER_CYCLE) }
            .getOrDefault(emptyList())
            // Solo lo reciente: reenviar solo un mensaje que falló hace semanas sería una
            // sorpresa desagradable (el usuario ya dio la conversación por cerrada). Lo viejo
            // sigue siendo reintentable a mano tocando la burbuja.
            .filter { it.timestamp >= cutoff }
        if (failed.isEmpty()) return
        var sent = 0
        for (message in failed) {
            // Uno que no se pueda preparar no deja sin reintento a los de detrás.
            runSuspendCatching {
                val contact = contacts.findById(message.conversationId) ?: return@runSuspendCatching
                if (contact.blocked || contact.sharedSecret == null) return@runSuspendCatching
                // Un archivo son muchos envíos: va aparte, en el scope, y solo si tiene copia y no
                // se está enviando ya.
                if (files.resendInBackground(contact, message)) return@runSuspendCatching
                outbox.inFlight.hold(message.id, busy = Unit) {
                    // Releído: la pasada dura, y entretanto el usuario ha podido reintentarlo
                    // tocándolo o vaciar el chat.
                    val current = messages.findById(message.id)
                    if (current?.status == MessageStatus.FAILED &&
                        resend(contact, current).status == MessageStatus.SENT
                    ) sent++
                }
            }.onFailure { logLine("↻ reintento de un mensaje sin hacer: ${(it.message ?: "$it").take(60)}") }
        }
        if (sent > 0) logLine("↻ reenviados $sent de ${failed.size} mensaje(s) pendientes")
    }

    /** Reenvía un mensaje guardado que no es un archivo. Quien llama lo tiene reservado. */
    private suspend fun resend(contact: Contact, message: Message): Message {
        // Cifrar antes de tocar el estado: si falla, la fila sigue en FAILED y se puede tocar.
        val wire = outbox.wireBytes(contact, message)
        messages.updateStatus(message.id, MessageStatus.PENDING)
        return outbox.transmit(contact, message.copy(status = MessageStatus.PENDING), wire)
    }

    /**
     * Pasa a FALLIDO lo que se quedó en `PENDING` sin nadie que lo esté enviando: el proceso murió a
     * mitad, o se canceló a quien lo pidió (la pantalla se cerró). Nada más mira un `PENDING`, y la
     * burbuja solo se puede tocar en FALLIDO, así que esos mensajes se quedaban en «enviando…» para
     * siempre (23 dic 2026). Sin mirar la edad: lo viejo no se reenvía solo, pero se puede tocar.
     *
     * Puede que alguno sí llegara y solo faltara apuntarlo; se reenvía con el mismo id y el receptor
     * lo descarta.
     */
    internal suspend fun recoverInterrupted() {
        var recovered = 0
        for (message in messages.findByStatus(MessageStatus.PENDING, RECOVER_BATCH)) {
            outbox.inFlight.hold(message.id, busy = Unit) {
                // Releído con la reserva en la mano: ha podido terminar desde la consulta.
                if (messages.findById(message.id)?.status == MessageStatus.PENDING) {
                    messages.updateStatus(message.id, MessageStatus.FAILED)
                    recovered++
                }
            }
        }
        if (recovered > 0) logLine("↻ $recovered mensaje(s) se quedaron a medio enviar: pasan a pendientes de reintento")
    }

    /**
     * Un ciclo **puntual y síncrono** (reconecta DHT + retira el buzón), para el "latido" por
     * AlarmManager: en móviles que **suspenden la red en segundo plano** (Transsion/TECNO,
     * etc.) el stream de wake queda dormido; al despertar el sistema el latido descarga el
     * buzón y dispara el aviso. No hace nada si la WAN está desactivada.
     *
     * Arranca antes el host/WAN ([start] es idempotente): si el OEM mató el proceso y lo
     * revivió **solo la alarma**, nadie llamó a `start()`, así que `wan.bootstrapAddr` estaría
     * vacío y el nodo nativo ni existiría — el latido era un no-op justo en el escenario
     * para el que se creó. Tras `start()` se releen los nodos guardados por si acaso.
     */
    suspend fun pollOnce() {
        // Todo bajo [POLL_BUDGET_MS], por debajo de lo que el sistema le da a un receptor de
        // broadcast (~60 s antes de tratarlo como ANR y, en segundo plano, matar el proceso) y
        // del wake lock del latido. Con los plazos del ciclo WAN eran hasta 105 s (O-5 de
        // docs/AUDITORIA-2026-10-12.md): la red de seguridad podía acabar con el proceso que
        // venía a rescatar.
        withTimeoutOrNull(POLL_BUDGET_MS) {
            withTimeoutOrNull(POLL_START_BUDGET_MS) { runSuspendCatching { start() } }
            val bootstrap = wan.bootstrapAddr
                ?: runCatching { signaling.bootstrap() }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: return@withTimeoutOrNull
            // Con plazo, y el buzón se retira **pase lo que pase** con el DHT. Antes eran dos
            // llamadas sin plazo y en este orden, así que un dial colgado dejaba al latido sin
            // llegar nunca a `fetchMailbox()`: la red de seguridad fallaba justo en el escenario
            // para el que existe (medido en vivo el 2 sep 2026).
            //
            // Los plazos que cuentan son los que se pasan al puente: `wan.step` no puede cortar
            // una llamada nativa, solo dejar de esperarla cuando vuelve (D-1).
            wan.step("DHT (latido)", POLL_CONNECT_BUDGET_MS) {
                signaling.connectDht(bootstrap, bridgeTimeout(POLL_CONNECT_BUDGET_MS))
            }
            wan.step("buzón (latido)", POLL_MAILBOX_BUDGET_MS) { fetchMailbox(POLL_MAILBOX_BUDGET_MS) }
        } ?: logLine("latido: sin terminar en ${POLL_BUDGET_MS / 1000}s, se corta")
    }

    /**
     * Renueva la reserva de Circuit Relay v2 cada ciclo (mantiene el slot activo en el nodo de
     * infra, para que reenvíe conexiones hacia nosotros tras NAT). La dirección /p2p-circuit ya
     * la anuncia el propio host (AddrsFactory en Go). Loguea solo al cambiar el estado.
     */
    private suspend fun logRelayStatus() {
        val res = runSuspendCatching { signaling.reserveRelay(bridgeTimeout(RELAY_BUDGET_MS)) }.getOrElse { it.message ?: "error" }
        val state = relayState(res)
        if (state != lastReserveResult) {
            lastReserveResult = state
            logLine("relay: $state")
        }
    }

    @Volatile
    private var lastReserveResult: String? = null

    /**
     * Índice etiqueta(hex) → id de contacto. Se rehace cada vez que se calculan las etiquetas
     * de recepción, o sea en cada ciclo WAN, así que sigue a la rotación semanal y a las altas
     * de contactos sin más ceremonia.
     */
    @Volatile
    private var labelIndex: Map<String, String> = emptyMap()

    /**
     * Etiquetas propias de recepción (una por línea), y de paso refresca [labelIndex].
     *
     * Los **bloqueados** quedan fuera (E-16 de docs/AUDITORIA-2026-12-18.md). Su etiqueta también
     * la conocen ellos, así que podían dejar un sobre y preguntar al nodo si seguía ahí: al
     * retirarlo, su desaparición les decía cuándo estabas en línea. Ahora se queda en el nodo hasta
     * que caduque (7 días), que es lo que pasaría con el móvil apagado; si se les desbloquea antes,
     * llega. No quita sitio a nadie: en v2 el cupo va por etiqueta.
     */
    private suspend fun inboxLabels(): String {
        val me = runCatching { keyExchange.localPeerId() }.getOrNull() ?: return ""
        val all = runCatching { contacts.observeAll().first() }.getOrDefault(emptyList())
            .filter { it.sharedSecret != null && !it.blocked }
        val byContact = all.map { it.id to MailboxLabel.inbox(it.sharedSecret!!, me, it.peerId) }
        // Delante, las de la semana en curso de todos: son las que reciben depósitos, y el nodo solo
        // avisa de las primeras 1024 (E-18). La retirada las pide todas, por lotes.
        val index = LinkedHashMap<String, String>(all.size * 4)
        for (week in 0 until (byContact.maxOfOrNull { it.second.size } ?: 0)) {
            for ((id, labels) in byContact) labels.getOrNull(week)?.let { index[MailboxLabel.toHex(it)] = id }
        }
        labelIndex = index
        return index.keys.joinToString("\n")
    }

    /** Contacto de un sobre del buzón: por etiqueta si es ciego, por PeerID si es del camino viejo. */
    private suspend fun resolveMailboxContact(peerId: String, label: String): Contact? {
        if (label.isBlank()) return contacts.findByPeerId(peerId)
        labelIndex[label]?.let { id -> contacts.findById(id)?.let { return it } }
        // Segundo intento rehaciendo el índice: puede haber rotado la semana o haberse añadido
        // un contacto entre la petición y la respuesta.
        inboxLabels()
        return labelIndex[label]?.let { contacts.findById(it) }
    }

    /** El último contacto que se anunció: el ciclo siguiente sigue por el de detrás. */
    @Volatile
    private var lastAnnounced: String? = null

    /**
     * Anuncia y busca a cada contacto hasta agotar [budgetMs]. Buscar a uno que se anunció hoy y ya no
     * contesta puede costar 20 s, así que con unos pocos el paso no llega al final de la lista. Por
     * eso cada ciclo sigue por donde se quedó el anterior: empezando siempre por los mismos, los de
     * detrás no se anunciaban nunca y no había conexión directa con ellos (E-18).
     *
     * Interno (no privado) para poder ejercitarlo desde los tests del módulo.
     */
    internal suspend fun announceAndFind(budgetMs: Long = RENDEZVOUS_BUDGET_MS) {
        val deadline = monotonicMs() + bridgeTimeout(budgetMs)
        val targets = runSuspendCatching { contacts.observeAll().first() }
            .getOrDefault(emptyList())
            // El bloqueado se cae del rendezvous: se deja de anunciar el punto de cita
            // compartido con él, así que ni siquiera puede localizar a este dispositivo.
            .filter { it.sharedSecret != null && !it.blocked }
        // Antes de buscar, y en cada ciclo WAN: así recoge altas, bajas y bloqueos sin depender de
        // que nadie más se acuerde de llamar. Relee los contactos en vez de usar [targets], que
        // puede haberse quedado viejo si el usuario ha bloqueado a alguien mientras tanto.
        refreshAllowedPeers()
        if (targets.isNotEmpty()) logLine("rendezvous: anunciando a ${targets.size} contacto(s)")
        val first = targets.indexOfFirst { it.id == lastAnnounced } + 1
        val turns = targets.drop(first) + targets.take(first)
        for ((done, contact) in turns.withIndex()) {
            if (deadline - monotonicMs() < MIN_BRIDGE_TIMEOUT_MS) {
                logLine("rendezvous: sin tiempo para ${turns.size - done} contacto(s), van en el próximo ciclo")
                break
            }
            // Lo que se le da al puente: su tope, o lo que quede del paso si es menos (D-1). Con el
            // plazo ya vencido no se pasa 0, que para el puente es «el de por defecto».
            fun left(max: Long) = (deadline - monotonicMs()).coerceIn(1L, max)
            // Ventana de solape al cambiar de día (ver RendezvousService.rendezvousWindow):
            // en el cambio de fecha UTC se anuncian y buscan las dos claves contiguas, para
            // que dos móviles que roten con unos segundos de diferencia sigan encontrándose.
            val keys = rendezvous.rendezvousWindow(contact.sharedSecret!!)
            // Si vence el plazo del paso, se sale del bucle en vez de anotar un error por cada
            // contacto que queda (§5.3 de docs/AUDITORIA-2026-12-14.md).
            runSuspendCatching {
                // Primero anunciar, que es rápido y de lo que depende que el otro nos encuentre.
                for (rdv in keys) signaling.announce(rdv, left(Budgets.ANNOUNCE_MS))
                lastAnnounced = contact.id
                val hit = keys.any { rdv ->
                    signaling.findPeers(rdv, left(Budgets.FIND_MS)).any { it == contact.peerId }
                }
                if (hit != lastFound[contact.peerId]) {
                    lastFound[contact.peerId] = hit
                    logLine(if (hit) "rendezvous: ✓ encontrado ${short(contact.peerId)}" else "rendezvous: aún no encuentro ${short(contact.peerId)}")
                }
            }.onFailure { logLine("rendezvous ${short(contact.peerId)}: ${it.message}") }
        }
    }

    /**
     * PeerID de cada nodo de una lista de bootstrap (uno por línea). Tolera la forma con
     * `/p2p-circuit` detrás, que aparece en las direcciones de relay.
     */
    internal fun bootstrapPeerIds(raw: String): List<String> =
        raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { line ->
                line.substringAfterLast("/p2p/", "").substringBefore("/").ifBlank { null }
            }
            .distinct()
            .toList()

    /**
     * Fija en el transporte con quién puede haber conexión: estos contactos y los nodos. Quien
     * salga de la lista pierde la que tuviera abierta (E-15).
     *
     * Los **bloqueados quedan fuera** a propósito: además de no recibir nada, dejan de poder
     * sacar nuestra IP. Y los nodos entran siempre, porque el relay y AutoNAT necesitan poder
     * hablarnos de vuelta. Ver `docs/security-model.md` §5.1.
     */
    private suspend fun pushAllowedPeers(contactIds: List<String>) {
        val nodes = bootstrapPeerIds(
            wan.bootstrapAddr ?: runCatching { signaling.bootstrap() }.getOrNull().orEmpty(),
        )
        val lista = (contactIds + nodes).distinct()
        runCatching { signaling.setAllowedPeers(lista.joinToString("\n")) }
            .onFailure { logLine("filtro de conexiones: ${it.message}") }
        // Se registra solo cuando cambia, para no llenar el panel: el ciclo WAN pasa por aquí
        // cada 30-180 s. Con 0 el filtro está ABIERTO, y eso hay que verlo, no deducirlo.
        if (lista.size != lastAllowedCount) {
            lastAllowedCount = lista.size
            val estado = runCatching { signaling.allowedPeersStatus() }.getOrDefault("")
            logLine("filtro de conexiones: ${lista.size} permitido(s)${if (estado.isNotBlank()) " · $estado" else ""}")
        }
    }

    @Volatile
    private var lastAllowedCount = -1

    /**
     * ¿Descubrimiento en la red local (mDNS) activado? Apagado de serie: anunciarse en la WiFi
     * delata el PeerID a quien comparta la red (`docs/security-model.md` §5.1), y el
     * descubrimiento real de Krypta es WAN por DHT + rendezvous.
     */
    override suspend fun lanDiscovery(): Boolean = runCatching { signaling.lanDiscovery() }.getOrDefault(false)

    /** Activa o desactiva el mDNS. Surte efecto en el momento, en los dos sentidos. */
    override suspend fun setLanDiscovery(enabled: Boolean) {
        runCatching { signaling.setLanDiscovery(enabled) }
            .onFailure { logLine("descubrimiento LAN: ${it.message}") }
            .onSuccess { logLine(if (enabled) "descubrimiento LAN activado" else "descubrimiento LAN desactivado") }
    }

    /** Recalcula la lista leyendo los contactos (para cuando cambian fuera del ciclo WAN). */
    internal suspend fun refreshAllowedPeers() = allowedPeersLock.withLock {
        val all = runSuspendCatching { contacts.observeAll().first() }.getOrElse {
            // Un fallo al leer no es «no hay contactos»: esa lista cerraría las conexiones de todos.
            // Se queda la anterior, y solo si aún no hay ninguna (filtro abierto) se fija la de nodos.
            logLine("filtro de conexiones: contactos sin leer (${(it.message ?: "$it").take(60)})")
            if (lastAllowedCount >= 0) return@withLock
            emptyList()
        }
        pushAllowedPeers(all.filter { !it.blocked }.map { it.peerId })
    }

    /**
     * Leer los contactos y fijar la lista van juntos: sin esto, un ciclo WAN que hubiera leído antes
     * de un bloqueo podía fijar su lista después, y el bloqueado volvía a poder conectarse.
     */
    private val allowedPeersLock = Mutex()

    // Concurrente: lo escribe el bucle WAN y lo limpian bloquear y borrar desde la UI (O-10).
    private val lastFound = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /**
     * Retira los mensajes pendientes del buzón del nodo (entrega offline). Cada mensaje
     * llega por el mismo flujo de eventos que los directos y se persiste allí; aquí solo
     * se dispara la retirada y se loguea el total.
     */
    /**
     * Una sola retirada a la vez. El latido y el ciclo WAN retiraban en paralelo, y cada uno bajaba
     * el mismo lote entero: el 18 oct 2026, 152 sobres con un PDF de 6,5 MB, dos veces por datos
     * móviles, mientras el latido agotaba sus 20 s esperando. En serie, la segunda solo trae lo que
     * llegó después, porque la primera ya confirmó lo suyo, así que no se pierde nada.
     */
    private val mailboxFetch = Mutex()

    /**
     * Retira el buzón dentro de [budgetMs], contando lo que se espere al cerrojo: el plazo que
     * recibe el puente es el que queda, menos [BRIDGE_MARGIN_MS] para que Go vuelva antes de
     * que venza el plazo de quien llama (D-1 de docs/AUDITORIA-2026-12-14.md). Si otra retirada
     * se ha comido el plazo esperando, esta no se hace: la otra acaba de retirar.
     */
    private suspend fun fetchMailbox(budgetMs: Long) {
        val deadline = monotonicMs() + bridgeTimeout(budgetMs)
        mailboxFetch.withLock {
            val left = deadline - monotonicMs()
            if (left >= MIN_BRIDGE_TIMEOUT_MS) fetchMailboxLocked(left)
        }
    }

    private suspend fun fetchMailboxLocked(timeoutMs: Long) {
        runSuspendCatching { signaling.fetchMailbox(inboxLabels(), timeoutMs) }
            .onSuccess { n ->
                lastMailboxError = null
                if (n > 0) logLine("buzón: $n mensaje(s) recogido(s)")
            }
            .onFailure {
                // Solo al cambiar, para no llenar el diagnóstico en cada ciclo del wanLoop.
                val msg = it.message?.take(80) ?: it.toString()
                if (msg != lastMailboxError) {
                    lastMailboxError = msg
                    logLine("buzón: $msg")
                }
            }
    }

    @Volatile
    private var lastMailboxError: String? = null

    /**
     * Cifra [plaintext] para [contact], lo persiste (PENDING) y lo envía. Si el envío
     * directo falla (peer offline / NAT sin ruta), cae al **buzón** store-and-forward del
     * nodo (entrega offline) → `SENT`. Solo si el buzón también falla queda **FAILED** —
     * nunca se propaga la excepción, para no tumbar la app. Devuelve el estado final.
     */
    override suspend fun send(contact: Contact, plaintext: ByteArray, replyTo: String?): Message {
        outbox.requireNotBlocked(contact)
        // Precondición, no valor: quién cifra y con qué depende ya de [seal].
        requireNotNull(contact.sharedSecret) { "contact ${contact.id} has no shared secret" }
        // El ciphertext cifra un SOBRE que lleva el id del mensaje, para que el receptor
        // pueda acusar su lectura citándolo (marca de leído). Si es una respuesta, ese sobre
        // va envuelto en uno de cita, que solo lleva el id del mensaje citado.
        val msgId = UUID.randomUUID().toString()
        val envelope = MessageEnvelope.wrapReply(replyTo, MessageEnvelope.encodeText(msgId, plaintext))
        return sendNew(contact, msgId, envelope)
    }

    /** Guarda [envelope] como mensaje propio nuevo y lo envía. */
    private suspend fun sendNew(contact: Contact, msgId: String, envelope: ByteArray): Message =
        // Reservado antes de guardarlo: si no, un ciclo WAN podía verlo en PENDING sin dueño.
        outbox.inFlight.holdNew(msgId) {
            val out = outbox.sealAndPersist(contact, envelope) {
                Message(
                    id = msgId,
                    conversationId = contact.id,
                    senderId = SELF,
                    // Se guarda el **sobre en claro**, no lo que va por la red: ver [Message]. Lo
                    // que protege el historial es el cifrado de la base.
                    payload = envelope,
                    timestamp = System.currentTimeMillis(),
                    status = MessageStatus.PENDING,
                )
            }
            outbox.transmit(contact, out.message, out.wire)
        }

    /**
     * Envía una **imagen** (JPEG ya comprimido, ≤ límite del buzón) a [contact]. Igual que
     * [send] pero el sobre es de tipo imagen; viaja por el mismo camino (directo → buzón).
     */
    override suspend fun sendImage(contact: Contact, jpeg: ByteArray, replyTo: String?): Message {
        outbox.requireNotBlocked(contact)
        // Precondición, no valor: quién cifra y con qué depende ya de [seal].
        requireNotNull(contact.sharedSecret) { "contact ${contact.id} has no shared secret" }
        val msgId = UUID.randomUUID().toString()
        val envelope = MessageEnvelope.wrapReply(replyTo, MessageEnvelope.encodeImage(msgId, jpeg))
        return sendNew(contact, msgId, envelope)
    }

    /**
     * Envía una señal de llamada E2EE a [contact] (directo → buzón). [kind] ∈
     * invite/accept/reject/hangup/busy. Lleva timestamp para descartar invites rancios.
     */
    suspend fun sendCallSignal(
        contact: Contact,
        kind: String,
        callId: String,
        key: ByteArray? = null,
        peerNegotiates: Boolean = contact.peerProtocol >= RATCHET_MIN_PROTOCOL,
    ) {
        // La mitad de clave solo viaja hacia quien haya anunciado que la entiende: un cliente
        // anterior parte la cabecera `C` en tres trozos y descartaría la señal entera, con lo
        // que la llamada no llegaría a sonar. Con el resto se sigue por el camino antiguo.
        // [peerNegotiates] lo fuerza quien contesta a un invite que traía mitad: eso ya demuestra
        // que el otro la entiende, conste lo que conste.
        val negociada = key?.takeIf { peerNegotiates }
        outbox.sendRaw(contact, MessageEnvelope.encodeCall(kind, callId, System.currentTimeMillis(), negociada))
    }

    /**
     * Persiste una fila local "📞 Llamada perdida" en el chat de [contact] y la emite, **una sola
     * vez por llamada** (H-7). El id sale de `(contacto, callId)`: un invite rancio que el buzón
     * devuelva días después, o el mismo invite tras colgar mientras sonaba, encuentra la fila hecha
     * y no guarda ni avisa otra vez. Hay que mirar antes de guardar porque `save` es un upsert y la
     * volvería a marcar como no leída. El `callId` lo elige el otro extremo, así que nunca se usa
     * tal cual como id, que es la clave primaria de todos los mensajes (ver [missedCallId]).
     * Límite: vaciar el chat borra la fila y, con ella, esa memoria.
     *
     * [at] es cuándo llamó, si se sabe: la hora del invite. Uno que llega tarde por el buzón la trae
     * de antes, y sin ella la fila salía a la hora de llegada, detrás de lo que el contacto escribió
     * después de llamar (18 oct 2026). Esa hora es la del reloj del otro, así que se acota: nunca en
     * el futuro, y nunca antes de [MISSED_CALL_MAX_AGE_MS].
     */
    suspend fun recordMissedCall(contact: Contact, callId: String, at: Long? = null) {
        contact.sharedSecret ?: return
        val id = missedCallId(contact.id, callId)
        val now = System.currentTimeMillis()
        val message = Message(
            id = id,
            conversationId = contact.id,
            senderId = contact.id,
            payload = MessageEnvelope.encodeText(id, MISSED_CALL_TEXT.toByteArray()),
            timestamp = (at ?: now).coerceIn(now - MISSED_CALL_MAX_AGE_MS, now),
            status = MessageStatus.DELIVERED,
        )
        val nueva = try {
            sessions.persist(contact) { (messages.findById(id) == null).also { if (it) messages.save(message) } }
        } catch (e: ContactGoneException) {
            false
        }
        if (!nueva) return
        emitIncoming(contact, message)
        logLine("📞 llamada perdida de ${short(contact.peerId)}")
    }

    /**
     * Fila «sesión reiniciada» (R3, `docs/DISENO-ratchet.md` §1.13): [contact] nos hizo adoptar otro
     * linaje en una sesión que ya había salido de la época 0. Lo normal es que haya reinstalado o
     * restaurado; si no, alguien con su identidad o la nuestra forzó una sesión (W-4), y esto es lo
     * único que lo deja ver. Una sola fila por linaje, y sin notificación: no es un mensaje suyo.
     * Va en la transacción del sobre que lo provoca: después de ella podía perderse (E-10).
     */
    private suspend fun recordSessionRestart(contact: Contact, lineage: Long) {
        val id = sessionRestartId(contact.id, lineage)
        if (messages.findById(id) != null) return
        messages.save(
            Message(
                id = id,
                conversationId = contact.id,
                senderId = contact.id,
                payload = MessageEnvelope.encodeText(id, SESSION_RESTART_TEXT.toByteArray()),
                timestamp = System.currentTimeMillis(),
                status = MessageStatus.DELIVERED,
            ),
        )
        logLine("🔄 sesión con ${short(contact.peerId)} reiniciada (linaje $lineage)")
    }

    /**
     * Sonda del gate de llamadas (Fase 7a): mide el RTT al nodo bootstrap — ida y vuelta a
     * través de Cloudflare ≈ latencia one-way de un frame de audio relayed entre dos
     * móviles — y escribe el resultado en el diagnóstico. Nunca lanza.
     */
    override suspend fun latencyProbe(count: Int, intervalMs: Int) {
        logLine("📞 midiendo RTT al nodo ($count pings/${intervalMs} ms)…")
        runCatching { signaling.pingProbe(count, intervalMs) }
            .onSuccess { logLine("📞 RTT nodo: $it") }
            .onFailure { logLine("📞 sonda de latencia falló: ${(it.message ?: "$it").take(80)}") }
    }

    /**
     * Reintenta enviar un mensaje **FALLIDO** (o cualquiera por id): lo vuelve a PENDING y
     * repite el camino directo→buzón→FAILED con el **mismo id** (el receptor deduplica por él,
     * así que no se duplica). Desde la v8 el sobre se guarda en claro, así que reintentar
     * **vuelve a cifrarlo**; una fila anterior, que aún guarda su ciphertext, se reenvía tal
     * cual. Devuelve el mensaje con su estado final, o null si no existe.
     */
    override suspend fun retry(contact: Contact, messageId: String): Message? {
        outbox.requireNotBlocked(contact)
        val message = messages.findById(messageId) ?: return null
        // Un archivo no se reintenta reenviando su fila: la fila es el descriptor local.
        files.retry(contact, message)?.let { return it }
        return outbox.inFlight.hold(messageId, busy = message) { // ocupado: ya se está enviando
            logLine("↻ reintentando a ${short(contact.peerId)}")
            resend(contact, message)
        }
    }

    /**
     * Procesa un ciphertext entrante: resuelve el contacto por [peerId], lo abre y ramifica.
     * Un **acuse de lectura** marca nuestros salientes como READ (no crea mensaje visible); un
     * **anuncio de capacidad** apunta qué versión habla el contacto; un **texto** se persiste
     * DELIVERED con el id del sobre (dedup ante reentregas). Devuelve el `Message` persistido,
     * o null si era un acuse, un anuncio, algo ilegible o un remitente desconocido.
     *
     * Acepta **las dos formas**: el sobre de ratchet (v2) y el cifrado con la clave estática
     * (v1). El byte de versión solo decide en qué orden se intentan — quien decide de verdad
     * es el AEAD, porque un ciphertext v1 son bytes arbitrarios y puede empezar igual.
     */
    suspend fun onReceived(
        peerId: String,
        ciphertext: ByteArray,
        mailboxId: String? = null,
        ts: Long? = null,
        resolved: Contact? = null,
    ): Message? {
        // `resolved` llega del buzón ciego, donde el remitente no viaja y quien identifica al
        // contacto es la etiqueta. Por stream directo se sigue resolviendo por PeerID.
        val contact = resolved ?: contacts.findByPeerId(peerId) ?: return null
        // Bloqueado: se descarta **antes de descifrar**, así que no se persiste, no avisa y
        // no llega a CallService (nada de timbre ni de "llamada perdida"). Devolver null es
        // además lo que ack'ea el sobre en el buzón: se borra del nodo en vez de reentregarse
        // en cada ciclo ocupando el cupo del destinatario. El bloqueado no se entera: sus
        // envíos le quedan como enviados, igual que si estuvieras desconectado.
        if (contact.blocked) return null
        if (contact.sharedSecret == null) return null

        // Lo que este sobre provoca fuera de la base (soltar el staging de un archivo, hacer sonar una
        // llamada, contestar a un anuncio) espera a que la transacción que lo guarda haya confirmado
        // (D-3 de docs/AUDITORIA-2026-12-14.md, E-10 de la del 18). Si algo lanza antes, no se llega
        // aquí y la reentrega empieza de cero.
        val afterCommit = mutableListOf<suspend () -> Unit>()
        val message =
            if (Ratchet.looksLikeRatchet(ciphertext)) openRatchet(contact, ciphertext, mailboxId, ts, afterCommit)
            else openLegacy(contact, ciphertext, mailboxId, ts, afterCommit)
        // Un fallo aquí no puede impedir el acuse: lo recibido ya está guardado.
        for (action in afterCommit) {
            runCatching { action() }
                .onFailure { logLine("⚠ tras guardar un sobre: ${(it.message ?: "$it").take(60)}") }
        }
        // El aviso al usuario va FUERA de la transacción del ratchet: dentro alargaría el
        // bloqueo de la base por algo que no tiene nada que ver con persistir.
        message?.let { emitIncoming(contact, it) }
        return message
    }

    /**
     * Camino v2 (ratchet). Persiste **dentro de la misma transacción** que el avance del
     * ratchet (ver [RatchetSessions]); una reentrega ya procesada se reconoce y se descarta en
     * vez de parecer basura, porque su clave ya está gastada.
     *
     * Si no se puede abrir se intenta el camino v1 antes de rendirse: la cabecera es una
     * pista, no una garantía.
     */
    private suspend fun openRatchet(
        contact: Contact,
        ciphertext: ByteArray,
        mailboxId: String?,
        ts: Long?,
        afterCommit: MutableList<suspend () -> Unit>,
    ): Message? {
        // Solo «no se pudo abrir» ([RatchetException], el único error de `Ratchet.decrypt`) cae al
        // camino v1. Cualquier otro —Room al guardar, el staging de un trozo, leer el estado—
        // **se propaga**: así el buzón no confirma y el nodo lo reentrega. Hasta el 12 oct 2026
        // un `runCatching` lo tragaba todo, caía a `openLegacy` (que no abre un sobre de
        // ratchet), devolvía null y el sobre se confirmaba y se perdía (O-1 de
        // docs/AUDITORIA-2026-10-12.md).
        val recibido = try {
            sessions.receive(
                contact, ciphertext, kdf4(contact),
                alongside = { restartedTo ->
                    caps.learnFromRatchet(contact, ciphertext)
                    restartedTo?.let { recordSessionRestart(contact, it) }
                },
            ) { plain -> persistEnvelope(contact, plain, mailboxId, ts, afterCommit) }
        } catch (e: RatchetException) {
            return openLegacy(contact, ciphertext, mailboxId, ts, afterCommit, parecíaRatchet = true)
        }
        return when (recibido) {
            is RatchetSessions.Received.Opened -> recibido.value
            // Ya procesado: devolver null lo ack'ea en el buzón, que es lo correcto — está
            // entregado y su clave, gastada.
            RatchetSessions.Received.Duplicate -> null
        }
    }

    /** Camino v1: clave estática del contacto. */
    private suspend fun openLegacy(
        contact: Contact,
        ciphertext: ByteArray,
        mailboxId: String?,
        ts: Long?,
        afterCommit: MutableList<suspend () -> Unit>,
        parecíaRatchet: Boolean = false,
    ): Message? {
        val plain = runCatching { cipher.decrypt(requireNotNull(contact.sharedSecret), ciphertext) }
            .getOrNull()
        if (plain == null) {
            // No se puede abrir por ninguna vía. Antes se persistía el ciphertext como si fuera
            // texto legado, lo que pintaba una burbuja de basura que no ayuda a nadie.
            logLine(
                "⚠ mensaje ilegible de ${short(contact.peerId)} (descartado, " +
                    "${if (parecíaRatchet) "venía con cabecera de ratchet" else "sin cabecera de ratchet"})",
            )
            // Si venía con cabecera de ratchet, lo más probable es que sus linajes estén
            // desincronizados y el otro esté escribiendo en uno que aquí ya no vale. Nosotros
            // sí lo sabemos: reengancharlo (ver [rehook]).
            if (parecíaRatchet && !caps.relayIfBehind(contact, ciphertext)) caps.rehook(contact)
            return null
        }
        return when (
            val recibido = sessions.receiveStatic(contact, ciphertext) { persistEnvelope(contact, plain, mailboxId, ts, afterCommit) }
        ) {
            is RatchetSessions.Received.Opened -> recibido.value
            RatchetSessions.Received.Duplicate -> null // ya se procesó: se confirma, como en v2
        }
    }

    /**
     * Ramifica por el contenido de un sobre **ya descifrado** y persiste lo que corresponda.
     * No avisa al usuario: eso lo hace [onReceived] al salir, fuera de la transacción.
     *
     * Corre dentro de una transacción, así que aquí solo se escribe en la base: todo lo demás se
     * apunta en [afterCommit], y [onReceived] lo hace cuando ya ha confirmado (D-3, E-10).
     */
    private suspend fun persistEnvelope(
        contact: Contact,
        plain: ByteArray,
        mailboxId: String?,
        ts: Long?,
        afterCommit: MutableList<suspend () -> Unit>,
    ): Message? {
        val envelope = MessageEnvelope.decode(plain)
        // La cita es un envoltorio: se abre aquí para que el resto ramifique por el contenido
        // real. El id citado solo hace falta en lo que crea burbuja (archivo); el texto y la
        // imagen lo llevan en su propio sobre, que es lo que se persiste.
        val replyTo = (envelope as? MessageEnvelope.Decoded.Reply)?.replyTo
        val decoded = (envelope as? MessageEnvelope.Decoded.Reply)?.inner ?: envelope

        when (decoded) {
            is MessageEnvelope.Decoded.Read -> {
                receipts.markOutgoingRead(contact.id, decoded.ids)
                return null
            }
            is MessageEnvelope.Decoded.Hello -> {
                // Nos dice qué versión habla y qué tiene apuntado de nosotros. No crea burbuja.
                caps.onHello(contact, decoded)?.let { responder -> afterCommit += { responder() } }
                return null
            }
            is MessageEnvelope.Decoded.FileMeta -> {
                if (alreadyHave(contact, decoded.fileId, afterCommit)) return null
                val f = fileStore.onMeta(
                    contact.id, decoded.fileId,
                    chat.neto.krypta.core.IncomingFileMeta(
                        decoded.name, decoded.mime, decoded.size, decoded.totalChunks, replyTo,
                    ),
                )
                return f?.let { afterCommit += { fileStore.commit(contact.id, decoded.fileId) }; persistFile(contact, decoded.fileId, it, ts) }
            }
            is MessageEnvelope.Decoded.FileChunk -> {
                if (alreadyHave(contact, decoded.fileId, afterCommit)) return null
                val f = fileStore.onChunk(contact.id, decoded.fileId, decoded.index, decoded.bytes)
                return f?.let { afterCommit += { fileStore.commit(contact.id, decoded.fileId) }; persistFile(contact, decoded.fileId, it, ts) }
            }
            is MessageEnvelope.Decoded.Call -> {
                afterCommit += { _callSignals.tryEmit(contact to decoded) }
                return null
            }
            // Un descriptor es la burbuja **local** de un archivo, nunca algo que viaje: solo lo
            // mandaba el reintento defectuoso de antes del 21 sep 2026, y persistirlo pintaba un
            // archivo que no existe. Además su ruta la elige quien envía, y la UI la usaría para
            // leer del almacén propio. Se descarta (y se confirma, para que no vuelva).
            is MessageEnvelope.Decoded.FileDescriptor -> {
                logLine("⚠ descriptor de archivo de ${short(contact.peerId)} descartado: no trae el archivo")
                return null
            }
            // Sobre de un tipo que esta versión no entiende: ignorar (no crear burbuja) es
            // mejor que persistir algo que no se sabe pintar.
            is MessageEnvelope.Decoded.Unsupported -> return null
            else -> Unit
        }
        val msgId = when (decoded) {
            is MessageEnvelope.Decoded.Text -> decoded.id
            is MessageEnvelope.Decoded.Image -> decoded.id
            else -> null
        } ?: mailboxId ?: UUID.randomUUID().toString()
        // El id lo elige el emisor y es la clave primaria (Room guarda con REPLACE), así que
        // un id que ya existe **no se reescribe nunca**. Cubre tres casos:
        //  - el eco de un mensaje propio (un contacto que apunta a tu propio PeerID): no
        //    sobrescribas tu copia saliente con la versión entrante;
        //  - un id que ya pertenece a OTRA conversación: nadie debe poder pisar, ni por error
        //    ni a propósito, el mensaje de un tercero (auditoría A-9);
        //  - el **mismo** mensaje otra vez: con el acuse de la entrega directa (O-7), uno que
        //    se guardó pero cuyo acuse se perdió vuelve por el buzón. Ya está; reescribirlo lo
        //    volvía a marcar como no leído y volvía a sonar.
        if (messages.findById(msgId) != null) return null
        val message = Message(
            id = msgId,
            conversationId = contact.id,
            senderId = contact.id,
            // El sobre ya descifrado: guardar el ciphertext de la red dejaría de servir en
            // cuanto la clave del mensaje sea de un solo uso (ratchet). Ver [Message].
            payload = plain,
            timestamp = ts ?: System.currentTimeMillis(),
            status = MessageStatus.DELIVERED,
        )
        messages.save(message)
        return message
    }

    /**
     * ¿Hay ya un mensaje con el id de este archivo? Entonces ni se toca el disco. La guarda de
     * [persistFile] protege la **fila**, pero llega tarde para el contenido: los trozos ya se habían
     * vuelto a guardar y a ensamblar, así que un contacto podía cambiar por dentro un archivo que ya
     * había mandado, o dejar en disco uno sin fila, que nadie borra (E-11 de
     * docs/AUDITORIA-2026-12-18.md). De paso se suelta el staging que quedara.
     */
    private suspend fun alreadyHave(
        contact: Contact,
        fileId: String,
        afterCommit: MutableList<suspend () -> Unit>,
    ): Boolean {
        if (messages.findById(fileId) == null) return false
        afterCommit += { fileStore.commit(contact.id, fileId) }
        return true
    }

    /**
     * Persiste un archivo ya reensamblado como Message (descriptor con path). **No avisa**: el
     * aviso lo da [onReceived] con lo que devuelva esta rama, y hacerlo aquí también avisaría
     * dos veces del mismo archivo.
     *
     * [ts] es la hora de depósito del sobre que lo completa, si vino por el buzón: la misma que
     * lleva un texto. Con la de ensamblado, un archivo enviado con la app del otro lado cerrada
     * salía al abrirla, detrás de lo escrito después (18 oct 2026).
     */
    private suspend fun persistFile(
        contact: Contact,
        fileId: String,
        f: chat.neto.krypta.core.AssembledFile,
        ts: Long?,
    ): Message? {
        // La misma guarda que en [persistEnvelope]: un id que ya existe **no se reescribe
        // nunca**, sea el eco de un envío propio, el de otra conversación o este mismo archivo
        // otra vez. Antes, en la misma conversación, se sobrescribía: un archivo que el emisor
        // reenviaba porque se perdieron los acuses volvía a DELIVERED (no leído), cambiaba de
        // hora y avisaba de nuevo (D-5 de docs/AUDITORIA-2026-12-14.md). Devolver null acusa
        // el sobre sin tocar nada.
        if (messages.findById(fileId) != null) return null
        val descriptor = MessageEnvelope.wrapReply(
            f.replyTo,
            MessageEnvelope.encodeFileDescriptor(f.name, f.mime, f.size, f.path),
        )
        val message = Message(
            id = fileId,
            conversationId = contact.id,
            senderId = contact.id,
            payload = descriptor,
            timestamp = ts ?: System.currentTimeMillis(),
            status = MessageStatus.DELIVERED,
        )
        messages.save(message)
        logLine("← archivo de ${short(contact.peerId)}: ${f.name}")
        return message
    }

    /** Qué protección lleva hoy lo que se le envía a un contacto. */
    enum class Protection {
        /** Clave estática (v1): la versión del contacto aún no consta. */
        STATIC,
        /** Ratchet por épocas, sin relleno. */
        RATCHET,
        /** Ratchet por épocas y tamaño relleno por tramos. */
        RATCHET_PADDED,
    }

    /**
     * El modo **efectivo** con [contact], para enseñárselo al usuario. La primera negociación es
     * oportunista: un nodo que tire los anuncios iniciales puede dejar a la pareja en v1, y lo
     * único que lo hace visible es esto (A-07 de la auditoría interna del 11 oct 2026, y P9 de la
     * especificación).
     */
    override fun protectionOf(contact: Contact): Protection = when {
        pads(contact) -> Protection.RATCHET_PADDED
        usesRatchet(contact) -> Protection.RATCHET
        else -> Protection.STATIC
    }

    fun observeConversation(conversationId: String): Flow<List<Message>> =
        messages.observeConversation(conversationId)

    /** Los [limit] más recientes de la conversación: la ventana que pinta el chat (O-9). */
    override fun observeRecent(conversationId: String, limit: Int): Flow<List<Message>> =
        messages.observeRecent(conversationId, limit)

    /** Tamaño de ventana que incluye el mensaje [id] (0 si no es de esa conversación). */
    override suspend fun windowToInclude(conversationId: String, id: String): Int =
        messages.countSince(conversationId, id)

    /** Un mensaje de [conversationId] por id, o null (citas fuera de la ventana cargada). */
    override suspend fun findMessage(conversationId: String, id: String): Message? =
        messages.findById(id)?.takeIf { it.conversationId == conversationId }

    /** Último mensaje por conversación (lista de conversaciones). */
    override fun observeLastMessages(): Flow<List<Message>> = messages.observeLastMessages()

    /** Entrantes sin ver por conversationId (badge de no leídos). */
    override fun observeUnreadCounts(): Flow<Map<String, Int>> = messages.observeUnreadCounts()

    /**
     * Descifra el contenido de [message] para mostrarlo (solo aquí aparece el texto plano).
     * Desenvuelve el sobre y devuelve el cuerpo de texto; si el mensaje es previo al sobre
     * (legado), devuelve el texto descifrado tal cual. Para imágenes usa [content].
     */
    fun decrypt(contact: Contact, message: Message): ByteArray {
        val plain = outbox.envelopeOf(contact, message)
        val decoded = MessageEnvelope.decode(plain)
        return when (val d = (decoded as? MessageEnvelope.Decoded.Reply)?.inner ?: decoded) {
            is MessageEnvelope.Decoded.Text -> d.body
            null -> plain // legado: mensaje anterior al sobre
            else -> ByteArray(0)
        }
    }

    /**
     * Descifra [message] y lo clasifica en [MessageContent] (texto o imagen) para pintarlo.
     * Un sobre legado (sin tipo) se trata como texto. Para saber además a qué mensaje
     * responde, usa [decodeMessage].
     */
    fun content(contact: Contact, message: Message): MessageContent =
        decodeMessage(contact, message).content

    /**
     * Descifra [message] y devuelve su contenido **y la cita**, si es una respuesta. Descifra
     * una sola vez: la UI necesita las dos cosas por mensaje al pintar la conversación.
     */
    override fun decodeMessage(contact: Contact, message: Message): DecodedMessage {
        val plain = outbox.envelopeOf(contact, message)
        val decoded = MessageEnvelope.decode(plain)
        val replyTo = (decoded as? MessageEnvelope.Decoded.Reply)?.replyTo
        val content = when (val d = (decoded as? MessageEnvelope.Decoded.Reply)?.inner ?: decoded) {
            is MessageEnvelope.Decoded.Text -> MessageContent.Text(String(d.body))
            is MessageEnvelope.Decoded.Image -> MessageContent.Image(d.bytes)
            is MessageEnvelope.Decoded.FileDescriptor ->
                MessageContent.File(d.name, d.mime, d.size, d.path)
            is MessageEnvelope.Decoded.Read, is MessageEnvelope.Decoded.Hello ->
                MessageContent.Text("") // no crean burbuja
            is MessageEnvelope.Decoded.FileMeta, is MessageEnvelope.Decoded.FileChunk,
            is MessageEnvelope.Decoded.Call ->
                MessageContent.Text("") // no deberían persistirse como Message
            is MessageEnvelope.Decoded.Unsupported, is MessageEnvelope.Decoded.Reply ->
                MessageContent.Text(UNSUPPORTED_TEXT)
            null -> MessageContent.Text(String(plain)) // legado
        }
        return DecodedMessage(content, replyTo)
    }

    /** Texto para la notificación de [message] (para imágenes/archivos, un rótulo). */
    override fun notificationText(contact: Contact, message: Message): String =
        when (val c = runCatching { content(contact, message) }.getOrNull()) {
            is MessageContent.Image -> "📷 Foto"
            is MessageContent.File -> when {
                c.mime.startsWith("audio/") -> "🎤 Nota de voz"
                // Un GIF viaja por el camino de archivos (para no perder la animación), pero
                // para el usuario no es "un adjunto llamado archivo.gif".
                c.mime in ANIMATED_IMAGE_MIMES -> "🎞 GIF"
                else -> "📎 ${c.name}"
            }
            is MessageContent.Text -> c.text.ifBlank { "Mensaje nuevo" }
            null -> "Mensaje nuevo"
        }

    // --- Delegados: la API de siempre, ahora en sus piezas -----------------------------------

    /**
     * Adelanta el próximo ciclo del bucle WAN (reconexión + rendezvous + buzón) sin esperar
     * los 30 s — p. ej. cuando el sistema notifica un cambio de red (WiFi↔datos). No-op si
     * la WAN está desactivada.
     */
    fun kickWan() = wan.kick()

    /** Ver [CapabilityNegotiator.announceCapabilities]. Interno para los tests del módulo. */
    internal suspend fun announceCapabilities() = caps.announceCapabilities()

    /** Ver [CapabilityNegotiator.reannounceForCall]. */
    fun reannounceForCall(contact: Contact) = caps.reannounceForCall(contact)

    /** Envía un archivo troceado. Ver [FileTransfer.sendFile]. */
    override suspend fun sendFile(
        contact: Contact,
        name: String,
        mime: String,
        bytes: ByteArray,
        localPath: String?,
        replyTo: String?,
    ): Message = files.sendFile(contact, name, mime, bytes, localPath, replyTo)

    /** Acusa la lectura de lo que estaba sin leer. Ver [ReadReceipts.markConversationRead]. */
    override suspend fun markConversationRead(contact: Contact) = receipts.markConversationRead(contact)

    override fun observeContacts(): Flow<List<Contact>> = contactOps.observeContacts()

    /** PeerID de este dispositivo (para compartir con quien te quiera añadir). */
    override fun myPeerId(): String = contactOps.myPeerId()

    override fun identityStorage(): IdentityStorage = keyExchange.identityStorage()

    /** Contacto guardado con ese PeerID, si lo hay (el PeerID es la clave primaria). */
    override suspend fun findContact(peerId: String): Contact? = contactOps.findContact(peerId)

    /** Ver [ContactService.addContact]. */
    override suspend fun addContact(displayName: String, peerId: String): Contact = contactOps.addContact(displayName, peerId)

    /** Número de seguridad anti-MITM con [contact]. Ver [ContactService.safetyNumber]. */
    override fun safetyNumber(contact: Contact): String = contactOps.safetyNumber(contact)

    /** Marca (o desmarca) [contact] como verificado. */
    override suspend fun setVerified(contact: Contact, verified: Boolean) = contactOps.setVerified(contact, verified)

    /** Bloquea (o desbloquea) a [contact]. Ver [ContactService.setBlocked]. */
    override suspend fun setBlocked(contact: Contact, blocked: Boolean) = contactOps.setBlocked(contact, blocked)

    /** Vacía el chat de [contact] solo en este dispositivo. Ver [ContactService.clearConversation]. */
    override suspend fun clearConversation(contact: Contact) = contactOps.clearConversation(contact)

    /** Elimina [contact] y todo su chat. Ver [ContactService.deleteContact]. */
    override suspend fun deleteContact(contact: Contact) = contactOps.deleteContact(contact)

    // `internal` (no `private`): los tests del módulo fijan la versión de protocolo que se
    // anuncia, y una constante de protocolo que nadie comprueba se desincroniza sola.
    internal companion object {
        // --- Alias (§5.4 de docs/AUDITORIA-2026-12-14.md) -------------------------------
        // Los plazos viven en [Budgets], el protocolo en [Protocol], y el resto en la pieza que
        // los usa. Las piezas los importan de allí, no de aquí: así ya no dependen de quien las
        // compone. Estos alias quedan para la UI y los tests.
        const val SELF = Outbox.SELF
        const val LOG_LINES = DiagnosticsLog.LOG_LINES
        const val REDISCOVER_MS = Budgets.REDISCOVER_MS
        const val WAKE_IDLE_MS = Budgets.WAKE_IDLE_MS
        const val CONNECT_BUDGET_MS = Budgets.CONNECT_BUDGET_MS
        const val MAILBOX_BUDGET_MS = Budgets.MAILBOX_BUDGET_MS
        const val RELAY_BUDGET_MS = Budgets.RELAY_BUDGET_MS
        const val RENDEZVOUS_BUDGET_MS = Budgets.RENDEZVOUS_BUDGET_MS
        const val CYCLE_BUDGET_MS = Budgets.CYCLE_BUDGET_MS
        const val POLL_START_BUDGET_MS = Budgets.POLL_START_BUDGET_MS
        const val POLL_CONNECT_BUDGET_MS = Budgets.POLL_CONNECT_BUDGET_MS
        const val POLL_MAILBOX_BUDGET_MS = Budgets.POLL_MAILBOX_BUDGET_MS
        const val POLL_BUDGET_MS = Budgets.POLL_BUDGET_MS
        const val BRIDGE_MARGIN_MS = Budgets.BRIDGE_MARGIN_MS
        const val MIN_BRIDGE_TIMEOUT_MS = Budgets.MIN_BRIDGE_TIMEOUT_MS
        fun bridgeTimeout(budgetMs: Long): Long = Budgets.bridgeTimeout(budgetMs)
        const val RECEIPT_BATCH = ReadReceipts.RECEIPT_BATCH
        const val MAX_PENDING_RECEIPTS = ReadReceipts.MAX_PENDING_RECEIPTS
        const val PROTOCOL_VERSION = Protocol.PROTOCOL_VERSION
        const val RATCHET_MIN_PROTOCOL = Protocol.RATCHET_MIN_PROTOCOL
        const val PADDING_MIN_PROTOCOL = Protocol.PADDING_MIN_PROTOCOL
        const val KDF4_MIN_PROTOCOL = Protocol.KDF4_MIN_PROTOCOL
        const val BLIND_MIN_PROTOCOL = Protocol.BLIND_MIN_PROTOCOL
        const val REHOOK_MIN_INTERVAL_MS = Protocol.REHOOK_MIN_INTERVAL_MS
        var RATCHET_SEND: Boolean
            get() = Protocol.RATCHET_SEND
            set(value) { Protocol.RATCHET_SEND = value }
        var BLIND_DEPOSIT: Boolean
            get() = Protocol.BLIND_DEPOSIT
            set(value) { Protocol.BLIND_DEPOSIT = value }
        const val CHUNK_SIZE = FileTransfer.CHUNK_SIZE
        val PIECE_RETRY_DELAYS_MS: LongArray get() = FileTransfer.PIECE_RETRY_DELAYS_MS

        /** Imágenes animadas: viajan como archivo pero se rotulan/pintan como imagen. */
        val ANIMATED_IMAGE_MIMES = setOf("image/gif", "image/webp")
        // Texto de la fila local de llamada perdida (no viaja por la red).
        const val MISSED_CALL_TEXT = "📞 Llamada perdida"
        // Lo más atrás que puede fecharse una llamada perdida: lo que guarda un sobre el buzón.
        const val MISSED_CALL_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000


        /** Texto de la fila de R3. Va en primera persona del sistema, no del contacto. */
        const val SESSION_RESTART_TEXT =
            "🔄 La sesión con este contacto se ha reiniciado. Si no ha reinstalado ni restaurado " +
                "Krypta, verifica su identidad."

        /** Id de la fila de R3: una por (contacto, linaje), así una reentrega no la repite. */
        fun sessionRestartId(contactId: String, lineage: Long): String =
            MessageDigest.getInstance("SHA-256")
                .digest("krypta-session-restart-v1\u0000$contactId\u0000$lineage".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        /**
         * Id de la fila de llamada perdida de `(contacto, callId)`: el mismo cada vez, y dentro de
         * un hash con el contacto para que un `callId` elegido por el otro no pueda coincidir con
         * el id de ningún otro mensaje, de esta conversación o de otra.
         */
        fun missedCallId(contactId: String, callId: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest("krypta-missed-call-v1\u0000$contactId\u0000$callId".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        // Sobre válido de un tipo que esta versión no conoce (cliente más nuevo).
        const val UNSUPPORTED_TEXT = "[mensaje no compatible con esta versión]"
        private fun monotonicMs(): Long = System.nanoTime() / 1_000_000
        // Reintentos de FALLIDOS por ciclo: suficiente para vaciar una racha corta sin
        // convertir el ciclo en una tormenta de envíos tras una caída larga.
        const val MAX_RETRIES_PER_CYCLE = 10
        /** Mensajes a medias que se recuperan por pasada; si hay más, van en la siguiente. */
        const val RECOVER_BATCH = 50
        /** Mensajes por lote al convertir el historial a sobre en claro (ver `unsealHistory`). */
        const val UNSEAL_BATCH = 200

        // Antigüedad máxima de un FALLIDO para reintentarlo solo (24 h).
        const val RETRY_MAX_AGE_MS = 24L * 60 * 60 * 1000
    }
}

/** `1 conn: tcp` / `2 conns: tcp+ws`, tal como lo escribe `connSummary` en Go. */
private val CONN_SUMMARY = Regex("""\d+ conns?: [a-z+]+""")
private val PRUNED_SUMMARY = Regex("""wss redundantes cerradas: \d+""")

/**
 * Estado estable de la reserva de relay a partir del resumen del puente, que cambia en cada
 * ciclo (lleva la hora de expiración). Se conservan solo las partes que importan y no cambian
 * si todo va bien: cuántas conexiones hay con cada nodo y por qué vía (`1 conn: tcp`), y
 * cuántas WebSocket sobrantes se han cerrado (ver `conn_prune.go`). Así una segunda conexión
 * por Caddy, o una poda, se ve en el diagnóstico sin inundarlo.
 */
internal fun relayState(res: String): String {
    if (!res.startsWith("OK")) return res
    val conns = CONN_SUMMARY.findAll(res).map { it.value }.joinToString(" | ")
    val pruned = PRUNED_SUMMARY.find(res)?.value
    return buildString {
        append("OK (alcanzable por circuit")
        if (conns.isNotEmpty()) append("; ").append(conns)
        append(")")
        if (pruned != null) append(" · ").append(pruned)
    }
}
