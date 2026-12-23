package chat.neto.krypta.p2p

import chat.neto.krypta.core.AudioEngine
import chat.neto.krypta.core.CallStream
import chat.neto.krypta.core.CipherSession
import chat.neto.krypta.core.ISignalingService
import chat.neto.krypta.core.MessageCipher
import chat.neto.krypta.core.VideoFrame
import chat.neto.krypta.core.model.Contact
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Fase de la llamada actual (una sola llamada a la vez, MVP). */
enum class CallPhase {
    /** Sin llamada. */
    IDLE,
    /** Saliente: invite enviado, esperando respuesta (suena en el otro lado). */
    CALLING,
    /** Entrante: invite recibido, timbrando aquí. */
    RINGING,
    /** Aceptada: abriendo/validando el stream de medios. */
    CONNECTING,
    /** En llamada (audio fluyendo). */
    ACTIVE,
    /** Terminada; [CallState.endReason] dice por qué. Vuelve sola a IDLE en unos segundos. */
    ENDED,
}

data class CallState(
    val phase: CallPhase = CallPhase.IDLE,
    val contact: Contact? = null,
    val callId: String = "",
    val outgoing: Boolean = false,
    /** Unix millis del paso a ACTIVE (para el cronómetro de la UI). */
    val startedAt: Long = 0L,
    val endReason: String? = null,
    /** Fase 7c: estamos enviando nuestra cámara. */
    val videoSending: Boolean = false,
    /** Fase 7c: el otro lado está enviando vídeo (hay frames remotos que pintar). */
    val videoReceiving: Boolean = false,
)

/**
 * Orquesta las llamadas de voz (Fase 7b, Opción A): señalización por sobres E2EE `C`
 * (vía [ChatService], directo → buzón), medios por un stream libp2p `/krypta/call/1.0.0`
 * (directo por DCUtR o relayed), y cada frame de audio cifrado con una **clave por llamada**.
 * El que llama abre el stream tras el accept y manda un "hello" cifrado; el receptor lo valida
 * (autentica la llamada) antes de arrancar el audio.
 *
 * **La clave de la llamada se negocia** (fase 7 del ratchet): cada lado sortea 32 bytes y los
 * manda dentro del sobre `C` —el invite lleva la mitad de quien llama, el accept la del que
 * contesta— y la clave sale de las dos, `HKDF(k_llamante ‖ k_contestador)`. Antes se derivaba
 * de `HKDF(secreto_estático, callId)`, o sea que **quien robara la identidad podía descifrar
 * cualquier llamada que hubiera grabado**, pasada o futura. Ahora hace falta además el sobre
 * de señalización de esa llamada concreta; y en cuanto el envío por ratchet esté encendido,
 * ese sobre tiene secreto hacia adelante y la llamada lo hereda entero, sin tocar el
 * streaming ni un byte.
 *
 * Con un contacto que aún no lo entiende se sigue por el camino antiguo (ver
 * `ChatService.sendCallSignal`): una llamada que suena vale más que una llamada perfecta que
 * el otro no puede recibir.
 */
@Singleton
class CallService @Inject constructor(
    private val chat: ChatService,
    private val signaling: ISignalingService,
    private val cipher: MessageCipher,
    private val audio: AudioEngine,
    private val scope: CoroutineScope,
) : CallClient {
    private val _state = MutableStateFlow(CallState())
    override val state: StateFlow<CallState> = _state.asStateFlow()

    private val mutex = Mutex()

    /** Cifrado de los medios de la llamada en curso. Se cambia y se cierra con [useKeyLocked]. */
    private var callKey: CipherSession? = null

    /** Mitad de clave propia de la llamada en curso (la que se manda en el invite/accept). */
    private var localHalf: ByteArray? = null

    /** Mitad del otro extremo, si la mandó. Null = contacto antiguo, sin negociación. */
    private var remoteHalf: ByteArray? = null

    /**
     * ¿Salió nuestra mitad en el invite? Solo entonces puede negociarse la clave al llegar el
     * accept. Sin esto, un llamante que tuviera al otro apuntado como antiguo (no le manda su
     * mitad) y recibiera la del contestador derivaba una clave con una mitad que el otro nunca
     * vio: cada extremo con una clave distinta y la llamada muda (11 oct 2026).
     */
    private var sentHalf = false

    private val random = java.security.SecureRandom()
    private var stream: CallStream? = null
    private var txFrames: Channel<ByteArray>? = null
    private var mediaJobs: List<Job> = emptyList()
    private var timeoutJob: Job? = null
    private var resetJob: Job? = null

    // Vídeo (7c): streams independientes del audio (uno por sentido, cada lado abre el suyo).
    private var videoOut: CallStream? = null
    private var videoIn: CallStream? = null
    @Volatile
    private var videoTx: VideoTx? = null
    private var videoJobs: List<Job> = emptyList()

    // Frames de vídeo remotos ya descifrados (H.264 tal como salió del encoder del otro
    // lado). DROP_OLDEST: si el decodificador no da abasto se pierden frames viejos y la
    // imagen se recompone en el siguiente keyframe.
    private val _remoteVideo = MutableSharedFlow<ByteArray>(
        extraBufferCapacity = 60,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    /** Frames de vídeo del otro extremo (H.264), para el decodificador de la app. */
    override val remoteVideoFrames: kotlinx.coroutines.flow.Flow<ByteArray> = _remoteVideo

    init {
        scope.launch {
            chat.callSignals.collect { (contact, sig) ->
                runCatching { onSignal(contact, sig) }
            }
        }
        scope.launch {
            signaling.incomingCallStreams.collect { (peerId, s) ->
                // El hello puede tardar (red): cada stream entrante en su propia corrutina.
                launch { runCatching { onIncomingStream(peerId, s) } }
            }
        }
        scope.launch {
            signaling.incomingVideoStreams.collect { (peerId, s) ->
                launch { runCatching { onIncomingVideo(peerId, s) } }
            }
        }
    }

    /** Inicia una llamada saliente a [contact]. No-op si ya hay una en curso. */
    override suspend fun startCall(contact: Contact) {
        val secret = contact.sharedSecret ?: return
        val callId = UUID.randomUUID().toString()
        val half = mutex.withLock {
            if (!idle()) return
            // Clave de respaldo por si el otro extremo no negocia (contacto antiguo). Si
            // negocia, el accept la sustituye antes de que se abra el stream.
            useKeyLocked(deriveCallKey(secret, callId))
            val mine = ByteArray(HALF_BYTES).also(random::nextBytes)
            localHalf = mine
            remoteHalf = null
            // La misma condición con la que `ChatService.sendCallSignal` decide si la mitad viaja.
            sentHalf = negotiates(contact)
            _state.value = CallState(CallPhase.CALLING, contact, callId, outgoing = true)
            armTimeout(RING_TIMEOUT_MS) {
                endCall("sin respuesta", sendHangup = true) { it.callId == callId && it.phase == CallPhase.CALLING }
            }
            mine
        }
        chat.diagnose("📞 llamando a ${contact.displayName}…")
        runCatching { chat.sendCallSignal(contact, KIND_INVITE, callId, half) }
            .onFailure { endCall("sin conexión", sendHangup = false) { it.callId == callId } }
    }

    /** Acepta la llamada entrante (fase RINGING). El que llama abrirá el stream. */
    override suspend fun accept() {
        val (st, half, negocia) = mutex.withLock {
            val s = _state.value
            if (s.phase != CallPhase.RINGING) return
            _state.value = s.copy(phase = CallPhase.CONNECTING)
            armConnectTimeout(s.callId)
            Triple(s, localHalf, remoteHalf != null)
        }
        // Nuestra mitad va si el invite traía la suya, tenga apuntado lo que tenga de él: que la
        // mandara demuestra que negocia. Antes se decidía por la versión apuntada, y si este lado
        // aún lo tenía como antiguo calculaba la clave negociada pero no mandaba su mitad, y el
        // llamante se quedaba con la estática (11 oct 2026).
        runCatching {
            chat.sendCallSignal(st.contact!!, KIND_ACCEPT, st.callId, half, peerNegotiates = negocia)
        }
            .onFailure { endCall("sin conexión", sendHangup = false) { it.callId == st.callId } }
    }

    /** Rechaza la llamada entrante (RINGING). Vuelve directo a IDLE (fue decisión propia). */
    override suspend fun reject() {
        val st = mutex.withLock {
            val s = _state.value
            if (s.phase != CallPhase.RINGING) return
            teardownLocked()
            _state.value = CallState()
            s
        }
        runCatching { chat.sendCallSignal(st.contact!!, KIND_REJECT, st.callId) }
    }

    /** Cuelga (cancela la saliente, o termina la activa). */
    override suspend fun hangup() {
        val reason = if (_state.value.phase == CallPhase.CALLING) "cancelada" else "finalizada"
        endCall(reason, sendHangup = true)
    }

    /** Silencia/activa el micro. */
    override fun setMuted(muted: Boolean) {
        runCatching { audio.setMuted(muted) }
    }

    /** Altavoz manos-libres on/off. */
    override fun setSpeakerphone(on: Boolean) {
        runCatching { audio.setSpeakerphone(on) }
    }

    // --- Señalización entrante -----------------------------------------------------------

    /**
     * Atiende una señal. Corre dentro del **único colector** de señales, así que aquí no se espera
     * a la red: abrir el stream o mandar otra señal va lanzado. Si no, mientras tanto no se atiende
     * ni un `hangup` (E-20).
     */
    private suspend fun onSignal(contact: Contact, sig: MessageEnvelope.Decoded.Call) {
        when (sig.kind) {
            KIND_INVITE -> onInvite(contact, sig)
            KIND_ACCEPT -> {
                var sinMitad = false
                val clave = mutex.withLock {
                    val s = _state.value
                    (s.phase == CallPhase.CALLING && s.isCall(contact, sig.callId))
                        .also {
                            if (it && sentHalf) {
                                // La otra mitad llega aquí, **antes** de abrir el stream: el
                                // primer byte de medios ya va con la clave negociada.
                                remoteHalf = sig.key
                                val negociada = negotiatedKey(
                                    contact.sharedSecret, s.callId,
                                    caller = localHalf, callee = sig.key,
                                )
                                // Mandamos la nuestra y no vuelve la suya: no se cae a la clave
                                // estática en silencio (auditoría interna del 11 oct 2026, A-09).
                                // Un contestador honrado que la recibe siempre devuelve la suya.
                                if (negociada == null) sinMitad = true else useKeyLocked(negociada)
                            }
                            // Si no mandamos mitad, la clave es la estática aunque llegue una.
                            if (it && !sinMitad) {
                                _state.value = s.copy(phase = CallPhase.CONNECTING)
                                // El contestador ya tenía este plazo; quien llama, no.
                                armConnectTimeout(s.callId)
                            }
                        }
                        .let { if (it) callKey else null }
                }
                if (sinMitad) {
                    chat.diagnose("📞 ${contact.displayName} aceptó sin mitad de clave: llamada cortada")
                    endCall("no se pudo negociar la clave", sendHangup = true) { it.isCall(contact, sig.callId) }
                    return
                }
                if (clave != null) scope.launch { connectAsCaller(contact, sig.callId, clave) }
            }
            // Contestan a quien llama: del llamante hacia aquí no significan nada, y aceptarlos le
            // dejaría hacer sonar el teléfono sin que quedase la perdida.
            KIND_REJECT -> endCall("rechazada", sendHangup = false) { it.outgoing && it.isCall(contact, sig.callId) }
            KIND_BUSY -> endCall("ocupado", sendHangup = false) { it.outgoing && it.isCall(contact, sig.callId) }
            KIND_HANGUP -> {
                val perdida = mutex.withLock {
                    val s = _state.value
                    if (!s.isCall(contact, sig.callId)) return
                    // Colgó antes de que contestáramos → para nosotros es una perdida.
                    (s.phase == CallPhase.RINGING).also {
                        if (it) {
                            teardownLocked()
                            _state.value = CallState()
                        }
                    }
                }
                if (perdida) {
                    runCatching { chat.recordMissedCall(contact, sig.callId) }
                } else {
                    endCall("finalizada", sendHangup = false) { it.isCall(contact, sig.callId) }
                }
            }
        }
    }

    private suspend fun onInvite(contact: Contact, sig: MessageEnvelope.Decoded.Call) {
        val secret = contact.sharedSecret ?: return
        val now = System.currentTimeMillis()
        // Un invite se atiende UNA vez por llamada (H-7). Por la clave estática no hay
        // deduplicación de sobres, así que un nodo que guarde un invite del buzón podía
        // devolverlo y hacer sonar otra vez una llamada ya rechazada, mandar otro "busy", o
        // sumar una fila de "llamada perdida" por cada entrega.
        if (alreadySeen(contact.id, sig.callId, now)) {
            chat.diagnose("📞 invite repetido de ${contact.displayName}: ignorado")
            return
        }
        // Un invite rancio (llegó por buzón mucho después) ya no debe timbrar: fila de
        // "llamada perdida" y listo. **No se apunta** en la memoria: no puede timbrar ni ahora ni
        // más tarde, y ocupando sitio echaría a uno reciente que sí puede (E-19). Pero la memoria se
        // mira antes: si no, uno que se rechazó y vuelve ya rancio dejaría una perdida falsa.
        if (now - sig.ts > INVITE_FRESH_MS) {
            runCatching { chat.recordMissedCall(contact, sig.callId, at = sig.ts) }
            return
        }
        remember(contact.id, sig.callId, now)
        // Límite hacia el futuro. Antes no había ninguno, y un invite con la fecha adelantada
        // seguía «fresco» tanto tiempo como el adelanto: es lo que acota cuánto tiene que durar
        // la memoria de arriba. Es holgado a propósito, porque un reloj algo desajustado no puede
        // costar la llamada; pasado el límite queda como perdida, no desaparece en silencio.
        if (sig.ts - now > INVITE_FUTURE_MS) {
            chat.diagnose(
                "📞 invite de ${contact.displayName} con el reloj ${(sig.ts - now) / 60_000} min " +
                    "adelantado: no timbra",
            )
            runCatching { chat.recordMissedCall(contact, sig.callId) }
            return
        }
        // Consta que negocia y el invite no trae su mitad. Antes caía a la clave estática en
        // silencio (A-09 de la auditoría interna del 11 oct 2026); ahora no timbra y queda como
        // perdida. El caso honrado es que el otro nos tenga apuntados como antiguos, así que se le
        // repite el anuncio para que la próxima llamada sí negocie.
        if (sig.key == null && negotiates(contact)) {
            chat.diagnose("📞 invite de ${contact.displayName} sin mitad de clave: no timbra")
            runCatching { chat.recordMissedCall(contact, sig.callId) }
            chat.reannounceForCall(contact)
            return
        }
        val busy = mutex.withLock {
            if (!idle()) {
                _state.value.callId != sig.callId // otra llamada distinta → ocupado
            } else {
                remoteHalf = sig.key
                localHalf = ByteArray(HALF_BYTES).also(random::nextBytes)
                // Si el otro negoció, la clave sale ya de las dos mitades: quien contesta las
                // tiene ambas desde este momento (la suya la acaba de sortear).
                useKeyLocked(
                    if (sig.key != null) {
                        negotiatedKey(secret, sig.callId, caller = sig.key, callee = localHalf)
                    } else {
                        deriveCallKey(secret, sig.callId)
                    },
                )
                _state.value = CallState(CallPhase.RINGING, contact, sig.callId, outgoing = false)
                armTimeout(RING_TIMEOUT_MS) { onRingingTimeout(sig.callId) }
                chat.diagnose("📞 llamada entrante de ${contact.displayName}")
                false
            }
        }
        if (busy) launchSignal(contact, KIND_BUSY, sig.callId)
    }

    // --- Medios ---------------------------------------------------------------------------

    /** Lado que llama: tras el accept, abre el stream y manda el hello cifrado. */
    private suspend fun connectAsCaller(contact: Contact, callId: String, key: CipherSession) {
        runCatching {
            openWithHello(key, helloPayload(callId)) { signaling.openCallStream(contact, OPEN_STREAM_MS) }
        }.onSuccess { startMedia(it, callId) }
            .onFailure { endCall("no se pudo conectar", sendHangup = true) { it.callId == callId } }
    }

    /** Abre un stream de medios y manda el hello; si el hello no sale, no deja el stream abierto. */
    private suspend fun openWithHello(key: CipherSession, hello: ByteArray, open: suspend () -> CallStream): CallStream {
        val s = open()
        try {
            s.sendFrame(key.encrypt(hello))
        } catch (e: Throwable) {
            runCatching { s.close() }
            throw e
        }
        return s
    }

    /** Espera el hello con plazo (lo cumple el puente) y dice si es el de esta llamada. */
    private suspend fun helloIsValid(s: CallStream, key: CipherSession, expected: ByteArray): Boolean {
        val hello = s.receiveFrame(HELLO_TIMEOUT_MS) ?: return false
        return runCatching { key.decrypt(hello).contentEquals(expected) }.getOrDefault(false)
    }

    /** Lado que recibe: valida que el stream entrante trae el hello de la llamada aceptada. */
    private suspend fun onIncomingStream(peerId: String, s: CallStream) {
        val (st, key) = mutex.withLock { _state.value to callKey }
        if (st.phase != CallPhase.CONNECTING || st.outgoing || st.contact?.peerId != peerId || key == null) {
            s.close()
            return
        }
        if (!helloIsValid(s, key, helloPayload(st.callId))) {
            s.close()
            return
        }
        startMedia(s, st.callId)
    }

    /**
     * Arranca los bombeos TX/RX y el motor de audio; pasa a ACTIVE. [callId] es la llamada para la
     * que se abrió [s]: abrir tarda, y mientras tanto puede haber acabado esa y empezado otra.
     */
    private suspend fun startMedia(s: CallStream, callId: String) {
        val audioOn = mutex.withLock {
            val st = _state.value
            val key = callKey
            if (st.phase != CallPhase.CONNECTING || st.callId != callId || key == null) return@withLock null
            stream = s
            timeoutJob?.cancel()
            // El hilo de captura encola sin bloquear (DROP_OLDEST bajo congestión: mejor
            // perder un frame viejo que acumular latencia); un solo TX preserva el orden.
            val tx = Channel<ByteArray>(64, BufferOverflow.DROP_OLDEST)
            txFrames = tx
            mediaJobs = listOf(
                scope.launch {
                    for (frame in tx) {
                        val sent = runCatching { s.sendFrame(key.encrypt(frame)) }
                        if (sent.isFailure) break
                    }
                },
                scope.launch {
                    while (true) {
                        val frame = s.receiveFrame() ?: break
                        runCatching { audio.onRemoteFrame(key.decrypt(frame)) }
                    }
                    // El otro lado cerró, o se cortó el nuestro al no poder escribir.
                    endCall("finalizada", sendHangup = false) { it.callId == callId }
                },
            )
            _state.value = st.copy(phase = CallPhase.ACTIVE, startedAt = System.currentTimeMillis())
            // Con el mutex tomado, como `audio.stop()` en [teardownLocked]: arrancándolo después,
            // un colgar en ese hueco paraba el motor antes de arrancarlo y el micro se quedaba
            // encendido sin llamada (E-20).
            runCatching { audio.start { frame -> tx.trySend(frame) } }
        }
        if (audioOn == null) {
            s.close()
            return
        }
        chat.diagnose("📞 en llamada")
        audioOn.onFailure { endCall("error de audio", sendHangup = true) { it.callId == callId } }
    }

    // --- Vídeo (Fase 7c) --------------------------------------------------------------------

    /**
     * Enciende el envío de cámara durante una llamada ACTIVE: abre el stream de vídeo hacia
     * el contacto, manda el hello cifrado y arranca el bombeo TX. El motor de cámara de la
     * app alimenta con [sendVideoFrame]. Best-effort: si falla, la llamada de voz sigue.
     * Devuelve true si el vídeo quedó activo.
     */
    override suspend fun startVideo(): Boolean {
        val (contact, key, callId) = mutex.withLock {
            val s = _state.value
            val k = callKey
            if (s.phase != CallPhase.ACTIVE || s.videoSending || s.contact == null || k == null) return false
            Triple(s.contact, k, s.callId)
        }
        val opened = runCatching {
            openWithHello(key, videoHelloPayload(callId)) { signaling.openVideoStream(contact, OPEN_STREAM_MS) }
        }.getOrElse {
            chat.diagnose("🎥 no se pudo abrir el vídeo: ${(it.message ?: "$it").take(60)}")
            return false
        }
        mutex.withLock {
            val s = _state.value
            // La llamada murió mientras abríamos (y puede haber ya otra), o el vídeo ya se encendió.
            if (s.phase != CallPhase.ACTIVE || s.callId != callId || videoOut != null) {
                scope.launch { runCatching { opened.close() } }
                return s.callId == callId && s.videoSending
            }
            videoOut = opened
            val tx = VideoTx()
            videoTx = tx
            videoJobs = videoJobs + scope.launch {
                for (frame in tx.frames) {
                    val sent = runCatching { opened.sendFrame(key.encrypt(frame)) }
                    tx.inFlight.decrementAndGet()
                    if (sent.isFailure) break
                }
                // El stream murió (o se cerró en stopVideo): reflejarlo en el estado.
                mutex.withLock {
                    if (videoOut === opened) {
                        videoOut = null
                        videoTx = null
                        _state.update { st -> st.copy(videoSending = false) }
                    }
                }
            }
            _state.update { st -> st.copy(videoSending = true) }
        }
        chat.diagnose("🎥 vídeo activado")
        return true
    }

    /** Apaga el envío de cámara (la recepción del otro lado no se toca). */
    override suspend fun stopVideo() {
        val out = mutex.withLock {
            val o = videoOut
            videoOut = null
            videoTx?.frames?.close(); videoTx = null
            _state.update { st -> st.copy(videoSending = false) }
            o
        }
        out?.let { runCatching { it.close() } }
        if (out != null) chat.diagnose("🎥 vídeo apagado")
    }

    /** Cola de salida de **un** encendido de cámara, con su propia cuenta. */
    private class VideoTx {
        // Frames en vuelo (encolados y aún no escritos al stream). Si crece, la red no da
        // abasto: el vídeo debe ceder ANTES de ahogar el túnel — visto en vivo (6 jul): con la
        // cola larga, la voz (que comparte la conexión relayed) se congelaba también.
        val inFlight = java.util.concurrent.atomic.AtomicInteger(0)

        /** Descartando el resto de un grupo roto, hasta el próximo keyframe. */
        @Volatile
        var awaitKey = false

        // Lo que `DROP_OLDEST` tira también deja de estar en vuelo. Sin descontarlo, un atasco
        // dejaba la cuenta alta para siempre y ya no volvía a salir ningún delta (E-20).
        val frames = Channel<ByteArray>(60, BufferOverflow.DROP_OLDEST) { inFlight.decrementAndGet() }
    }

    /**
     * Encola un frame de vídeo del encoder local (lo cifra y envía el bombeo TX), con
     * descarte **por grupos** bajo congestión: un frame delta depende del último keyframe,
     * así que tirar uno suelto pixelaría la imagen — si la cola pasa del umbral se descarta
     * todo hasta el próximo keyframe ([VideoFrame.KEY]), que refresca la imagen entera.
     * La rotación y el config ([VideoFrame.CONFIG]) nunca se descartan.
     */
    override fun sendVideoFrame(frame: ByteArray) {
        val tx = videoTx ?: return
        val type = frame.firstOrNull()
        val isData = type == VideoFrame.KEY || type == VideoFrame.DELTA
        if (isData) {
            val isKey = type == VideoFrame.KEY
            if (!isKey && tx.awaitKey) return // descartando el resto del grupo roto
            if (!isKey && tx.inFlight.get() >= VIDEO_CONGESTION_FRAMES) {
                tx.awaitKey = true // congestión: corta aquí, retoma en el próximo keyframe
                return
            }
            if (isKey) tx.awaitKey = false
        }
        tx.inFlight.incrementAndGet()
        if (!tx.frames.trySend(frame).isSuccess) tx.inFlight.decrementAndGet()
    }

    /** Stream de vídeo entrante: solo se acepta el de la llamada activa, con hello válido. */
    private suspend fun onIncomingVideo(peerId: String, s: CallStream) {
        val (st, key) = mutex.withLock { _state.value to callKey }
        if (!st.connected() || st.contact?.peerId != peerId || key == null) {
            s.close()
            return
        }
        if (!helloIsValid(s, key, videoHelloPayload(st.callId))) {
            s.close()
            return
        }
        var previous: CallStream? = null
        val adopted = mutex.withLock {
            // Esperar el hello lleva su tiempo: la llamada puede haber acabado entre medias.
            val cur = _state.value
            if (!cur.connected() || cur.callId != st.callId) return@withLock false
            previous = videoIn
            videoIn = s
            _state.value = cur.copy(videoReceiving = true)
            videoJobs = videoJobs + scope.launch {
                while (true) {
                    val frame = s.receiveFrame() ?: break
                    runCatching { _remoteVideo.tryEmit(key.decrypt(frame)) }
                }
                mutex.withLock {
                    if (videoIn === s) {
                        videoIn = null
                        _state.update { now -> now.copy(videoReceiving = false) }
                    }
                }
            }
            true
        }
        if (!adopted) {
            s.close()
            return
        }
        previous?.let { runCatching { it.close() } } // reemplazo (p. ej. re-encendido)
        chat.diagnose("🎥 vídeo entrante de ${st.contact.displayName}")
    }

    // --- Fin de llamada --------------------------------------------------------------------

    /**
     * Termina la llamada en curso si cumple [only], que se mira con el mutex tomado: quien cuelga
     * por algo que pasó en **una** llamada (un plazo, un stream, una señal) no puede acabar con la
     * siguiente.
     */
    private suspend fun endCall(reason: String, sendHangup: Boolean, only: (CallState) -> Boolean = { true }) {
        val st = mutex.withLock {
            val s = _state.value
            if (idle() || !only(s)) return
            teardownLocked()
            _state.value = s.copy(
                phase = CallPhase.ENDED, endReason = reason,
                videoSending = false, videoReceiving = false,
            )
            s
        }
        chat.diagnose("📞 llamada terminada: $reason")
        if (sendHangup) st.contact?.let { launchSignal(it, KIND_HANGUP, st.callId) }
        scheduleReset()
    }

    /** Suelta stream/audio/vídeo/jobs. Llamar con [mutex] tomado. */
    private fun teardownLocked() {
        timeoutJob?.cancel(); timeoutJob = null
        mediaJobs.forEach { it.cancel() }; mediaJobs = emptyList()
        txFrames?.close(); txFrames = null
        stream?.let { s -> scope.launch { runCatching { s.close() } } }
        stream = null
        videoJobs.forEach { it.cancel() }; videoJobs = emptyList()
        videoTx?.frames?.close(); videoTx = null
        videoOut?.let { s -> scope.launch { runCatching { s.close() } } }
        videoOut = null
        videoIn?.let { s -> scope.launch { runCatching { s.close() } } }
        videoIn = null
        runCatching { audio.stop() }
        useKeyLocked(null)
        localHalf = null
        remoteHalf = null
        sentHalf = false
    }

    /**
     * Cambia la clave de la llamada por [raw], o la suelta con null. La anterior se cierra: lo que aún
     * estuviera cifrando con ella falla. [raw] se borra porque es recién derivada y no la tiene nadie
     * más; las mitades no, que pueden estar saliendo en una señal. Llamar con [mutex] tomado.
     */
    private fun useKeyLocked(raw: ByteArray?) {
        callKey?.close()
        callKey = raw?.let(cipher::session)
        raw?.fill(0)
    }

    /** ¿Ese contacto entiende la negociación de clave? Misma regla que `sendCallSignal`. */
    private fun negotiates(contact: Contact): Boolean =
        contact.peerProtocol >= Protocol.RATCHET_MIN_PROTOCOL

    /** Manda una señal sin esperarla: enviar puede tardar decenas de segundos sin red. */
    private fun launchSignal(contact: Contact, kind: String, callId: String) {
        scope.launch { runCatching { chat.sendCallSignal(contact, kind, callId) } }
    }

    /** Nadie contestó aquí: registrar perdida y volver a IDLE sin pantalla de "finalizada". */
    private suspend fun onRingingTimeout(callId: String) {
        val st = mutex.withLock {
            val s = _state.value
            if (s.phase != CallPhase.RINGING || s.callId != callId) return
            teardownLocked()
            _state.value = CallState()
            s
        }
        st.contact?.let { runCatching { chat.recordMissedCall(it, st.callId) } }
    }

    private fun scheduleReset() {
        resetJob?.cancel()
        resetJob = scope.launch {
            delay(ENDED_LINGER_MS)
            mutex.withLock { if (_state.value.phase == CallPhase.ENDED) _state.value = CallState() }
        }
    }

    // --- Utilidades -------------------------------------------------------------------------

    private fun idle(): Boolean =
        _state.value.phase == CallPhase.IDLE || _state.value.phase == CallPhase.ENDED

    /** ¿Es la llamada [callId] con [contact]? El `callId` solo no basta: la señal es de alguien. */
    private fun CallState.isCall(contact: Contact, callId: String): Boolean =
        this.callId == callId && this.contact?.id == contact.id

    private fun CallState.connected(): Boolean = phase == CallPhase.ACTIVE || phase == CallPhase.CONNECTING

    /**
     * `(contacto, callId)` de los invites ya atendidos, con la hora a la que llegaron (H-7).
     * Solo hace falta para `invite`: `accept`, `reject`, `busy` y `hangup` ya se ignoran fuera
     * de la llamada en curso con ese contacto, cuyo `callId` es aleatorio. Y solo se apuntan los
     * que aún pueden timbrar: los rancios no entran (E-19).
     *
     * Vive en memoria y no sobrevive a un reinicio, y basta: un invite con fecha `ts` solo puede
     * timbrar mientras `now ∈ [ts − INVITE_FUTURE_MS, ts + INVITE_FRESH_MS]`, un intervalo de
     * [INVITE_MEMORY_MS], así que recordarlo ese tiempo desde que se ve cubre toda su vida útil.
     * Lo que sí puede volver días después, la fila de llamada perdida, es idempotente en la base
     * (`ChatService.recordMissedCall`).
     */
    private val seenInvites = LinkedHashMap<String, Long>()

    // Sin cerrojo: las dos solo se llaman desde `onInvite`, que corre en el único colector.
    private fun alreadySeen(contactId: String, callId: String, now: Long): Boolean {
        val horizon = now - INVITE_MEMORY_MS
        seenInvites.entries.removeIf { it.value < horizon }
        return inviteKey(contactId, callId) in seenInvites
    }

    private fun remember(contactId: String, callId: String, now: Long) {
        seenInvites[inviteKey(contactId, callId)] = now
        while (seenInvites.size > SEEN_INVITES_MAX) seenInvites.remove(seenInvites.keys.first())
    }

    private fun inviteKey(contactId: String, callId: String): String = contactId + Char(0) + callId

    /**
     * La acción va en **otra** corrutina: desmontar la llamada cancela [timeoutJob], y si la acción
     * corriera en ella se cancelaría a sí misma. Era así hasta el 23 dic 2026, y al agotarse el
     * timbre ni salía el `hangup` ni se guardaba la llamada perdida. Como ya no se cancela con el
     * temporizador, la acción tiene que comprobar que sigue siendo su llamada.
     */
    private fun armTimeout(ms: Long, action: suspend () -> Unit) {
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(ms)
            scope.launch { runCatching { action() } }
        }
    }

    private fun armConnectTimeout(callId: String) = armTimeout(CONNECT_TIMEOUT_MS) {
        endCall("no se pudo conectar", sendHangup = true) { it.callId == callId && it.phase == CallPhase.CONNECTING }
    }

    /** Camino antiguo: la clave es función del secreto estático, así que no tiene PFS. */
    private fun deriveCallKey(sharedSecret: ByteArray, callId: String): ByteArray =
        Hkdf.derive(sharedSecret, CALL_KEY_SALT, callId.toByteArray(Charsets.UTF_8), 32)

    /**
     * Clave negociada de la llamada: `HKDF(k_llamante ‖ k_contestador, salt = secreto)`. Null
     * si falta alguna mitad (contacto que no negocia) → se usa el camino antiguo.
     *
     * El orden es siempre llamante-primero, que ambos extremos conocen sin hablarlo. Y el
     * secreto compartido va de sal para que la clave siga atada a **esa pareja**: sin él, dos
     * mitades interceptadas bastarían.
     */
    private fun negotiatedKey(
        sharedSecret: ByteArray?,
        callId: String,
        caller: ByteArray?,
        callee: ByteArray?,
    ): ByteArray? {
        if (sharedSecret == null || caller == null || callee == null) return null
        if (caller.size != HALF_BYTES || callee.size != HALF_BYTES) return null
        return Hkdf.derive(
            ikm = caller + callee,
            salt = sharedSecret,
            info = "krypta-call-key-v2:$callId".toByteArray(Charsets.UTF_8),
            length = 32,
        )
    }

    private fun helloPayload(callId: String): ByteArray =
        "HELLO:$callId".toByteArray(Charsets.UTF_8)

    /** Hello del canal de vídeo: distinto del de audio para que no sean intercambiables. */
    private fun videoHelloPayload(callId: String): ByteArray =
        "VHELLO:$callId".toByteArray(Charsets.UTF_8)

    // `internal` (no `private`): el test que fija que la clave ya NO sale del secreto estático
    // tiene que usar la sal de verdad. Escribiéndola a mano, la aserción pasa por el motivo
    // equivocado — ninguna clave inventada abre nada.
    internal companion object {
        /** Bytes que aporta cada lado a la clave de la llamada. */
        const val HALF_BYTES = 32

        const val KIND_INVITE = "invite"
        const val KIND_ACCEPT = "accept"
        const val KIND_REJECT = "reject"
        const val KIND_HANGUP = "hangup"
        const val KIND_BUSY = "busy"

        /** Cuánto suena una llamada (ambos lados) antes de "sin respuesta"/perdida. */
        const val RING_TIMEOUT_MS = 45_000L
        /** Un invite más viejo que esto (p. ej. del buzón) ya no timbra: perdida. */
        const val INVITE_FRESH_MS = 45_000L
        /**
         * Cuánto puede ir adelantado el reloj de quien llama. Más allá, el invite no timbra y
         * queda como perdida. Holgado: los móviles sincronizan la hora, pero no todos.
         */
        const val INVITE_FUTURE_MS = 10 * 60_000L
        /** Lo que dura la ventana en la que un mismo invite podría timbrar (ver `seenInvites`). */
        const val INVITE_MEMORY_MS = INVITE_FRESH_MS + INVITE_FUTURE_MS
        /**
         * Tope de invites recordados. Echar uno fuera exige cientos de invites auténticos
         * distintos y frescos a la vez; la red sola no los tiene.
         */
        const val SEEN_INVITES_MAX = 256
        /** Tras aceptar, cuánto esperar el stream de medios. */
        const val CONNECT_TIMEOUT_MS = 20_000L
        /** Lo que recibe el puente para abrir un stream: vence antes que [CONNECT_TIMEOUT_MS]. */
        val OPEN_STREAM_MS = Budgets.bridgeTimeout(CONNECT_TIMEOUT_MS)
        /** Espera del hello en un stream entrante. La cumple el puente, no Kotlin. */
        const val HELLO_TIMEOUT_MS = 10_000L
        /** Cuánto se muestra la pantalla "terminada" antes de volver a IDLE. */
        const val ENDED_LINGER_MS = 3_000L

        /**
         * Frames de vídeo en vuelo a partir de los cuales hay congestión y el vídeo cede
         * (descarta hasta el próximo keyframe). ~1 s a 12 fps.
         */
        const val VIDEO_CONGESTION_FRAMES = 12

        val CALL_KEY_SALT = "krypta-call-v1".toByteArray(Charsets.UTF_8)
    }
}
