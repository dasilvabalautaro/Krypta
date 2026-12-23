package chat.neto.krypta.core

import chat.neto.krypta.core.model.Contact
import kotlinx.coroutines.flow.Flow

/**
 * Abstracción de la capa de señalización P2P descentralizada que reemplaza al
 * descubrimiento mDNS (solo LAN) de la spec v1.0. La implementación concreta vive en
 * el módulo :p2p-signaling y se inyecta vía Hilt.
 */
interface ISignalingService {
    /** Eventos entrantes (peers encontrados, mensajes recibidos, errores). */
    val events: Flow<SignalingEvent>

    /**
     * Crea el host de red. Lanza si no se puede, y entonces no hace falta volver a llamar: lo intenta
     * de nuevo cada llamada que lo necesita.
     *
     * **Sin host, todo lo que usa la red lanza; nada vuelve como si hubiera ido bien.** Quien envía da
     * por enviado lo que no lanza, así que un «no hice nada» silencioso es un mensaje perdido.
     */
    suspend fun start()

    suspend fun stop()

    /**
     * Fija con quién puede haber conexión, en los dos sentidos: los PeerID de los contactos y de
     * los nodos, separados por saltos de línea. Quien no esté **pierde la que tuviera abierta**
     * (E-15 de docs/AUDITORIA-2026-12-18.md). Una cadena vacía deja el filtro abierto.
     *
     * No es una comodidad: sin esto, cualquiera que conociera nuestro PeerID nos marcaba por
     * la dirección de relay —que el propio nodo le entrega— y libp2p, ante una conexión
     * entrante por relay, iniciaba el hole punching por su cuenta y le mandaba nuestras
     * direcciones públicas. El descarte de PeerID desconocido de `onReceived` no llegaba a
     * tiempo porque está una capa por encima. Ver `docs/security-model.md` §5.1.
     *
     * **Sin cuerpo por defecto, a propósito** (O-11 de docs/AUDITORIA-2026-10-12.md): con la
     * lista vacía el filtro queda abierto, así que una implementación nueva que olvidara
     * sobrescribir esto compilaría y desactivaría la protección sin avisar. Los dobles de test
     * ponen el cuerpo vacío ellos mismos.
     */
    suspend fun setAllowedPeers(peers: String)

    /** Estado del filtro de conexiones, para el diagnóstico. Vacío si no aplica. */
    suspend fun allowedPeersStatus(): String = ""

    /**
     * ¿Descubrimiento en la red local (mDNS) activado? Por defecto **no**: anunciarse en la
     * WiFi delata el PeerID a quien comparta la red, y el descubrimiento real es WAN.
     */
    suspend fun lanDiscovery(): Boolean = false

    /** Activa o desactiva el descubrimiento en la red local. */
    suspend fun setLanDiscovery(enabled: Boolean) {}

    /**
     * Publica el punto de encuentro diario derivado por HKDF para ser descubierto. [timeoutMs]
     * acota la llamada en la capa que bloquea, como en [fetchMailbox]; 0 = el plazo por defecto.
     */
    suspend fun announce(rendezvous: ByteArray, timeoutMs: Long = 0)

    /** Busca peers anunciados bajo [rendezvous] (los conecta); devuelve sus PeerID. Plazo, ídem. */
    suspend fun findPeers(rendezvous: ByteArray, timeoutMs: Long = 0): List<String>

    /** Envía un blob cifrado a un contacto (stream directo u offline vía buzón). */
    suspend fun send(contact: Contact, ciphertext: ByteArray)

    /**
     * Deposita el blob cifrado en el buzón store-and-forward del nodo para entrega
     * offline (el contacto lo retirará al conectarse). El nodo solo ve ciphertext.
     *
     * [label] es la dirección **ciega** del buzón (ver `MailboxLabel`): con ella el nodo
     * guarda bajo una etiqueta derivada del secreto de la pareja y no llega a saber para
     * quién es el mensaje. Vacía = camino antiguo, direccionado por PeerID.
     */
    suspend fun sendOffline(contact: Contact, ciphertext: ByteArray, label: String = "")

    /**
     * Retira los mensajes pendientes del buzón propio; cada uno se entrega EN EL SITIO al
     * procesador de [setMailboxProcessor] y solo los confirmados se ack'ean (borran) en el
     * nodo — los demás se reentregan en el próximo fetch. Devuelve cuántos se confirmaron.
     *
     * [timeoutMs] es el plazo de la llamada entera y lo hace cumplir **la capa que bloquea**
     * (Go), porque un `withTimeoutOrNull` no corta una llamada nativa (D-1 de
     * docs/AUDITORIA-2026-12-14.md). Los sobres se procesan hasta el plazo y lo demás se queda
     * en el nodo. 0 = el plazo por defecto del puente.
     */
    suspend fun fetchMailbox(labels: String = "", timeoutMs: Long = 0): Int

    /**
     * Registra el procesador síncrono de los mensajes que llegan por **stream directo**: recibe
     * (PeerID remitente, ciphertext) y devuelve `true` si quedó persistido (o se descartó a
     * propósito), `false` si no. Es el acuse que se contesta al emisor (`/krypta/msg/1.1.0`): con
     * `false`, o sin acuse, el emisor lo deja en el buzón. Antes el camino directo no tenía acuse
     * y un fallo al guardar perdía el mensaje sin que nadie lo supiera (O-7 de
     * docs/AUDITORIA-2026-10-12.md).
     */
    fun setDirectProcessor(processor: suspend (fromPeerId: String, ciphertext: ByteArray) -> Boolean)

    /**
     * Registra el procesador síncrono de sobres del buzón: recibe (PeerID remitente,
     * ciphertext, id de sobre para dedup, hora del depósito) y devuelve `true` solo si el
     * mensaje quedó persistido — la garantía **ack-tras-persistir**: un fallo o una muerte
     * del proceso a mitad de proceso ya no pierde el sobre (el nodo lo reentrega).
     */
    fun setMailboxProcessor(
        processor: suspend (
            fromPeerId: String,
            ciphertext: ByteArray,
            envelopeId: String,
            timestamp: Long,
            label: String,
        ) -> Boolean,
    )

    /**
     * Mantiene el stream ligero de wake al nodo: cada aviso de buzón (o reconexión) se
     * emite como [SignalingEvent.WakeReceived]. Idempotente.
     */
    suspend fun startWake(labels: String = "")

    /** Corta el stream de wake (p. ej. al desactivar la WAN). */
    suspend fun stopWake()

    /** ¿El stream de wake está abierto? Si sí, el bucle WAN puede espaciarse (batería). */
    suspend fun wakeConnected(): Boolean

    // --- WAN: unión a la DHT vía un nodo bootstrap (Fase 1) ---

    /** Multiaddr del nodo bootstrap configurado, o null si solo se usa LAN/mDNS. */
    suspend fun bootstrap(): String?

    /** Persiste el multiaddr del nodo bootstrap para futuras conexiones. */
    suspend fun setBootstrap(addr: String)

    /**
     * Se une a la DHT a través del nodo [bootstrap] (modo client). [timeoutMs] acota la
     * llamada en la capa que bloquea, como en [fetchMailbox]; 0 = el plazo por defecto.
     */
    suspend fun connectDht(bootstrap: String, timeoutMs: Long = 0)

    /** Multiaddrs propias de escucha/anunciadas (incluye `/p2p-circuit` si hay reserva de relay). */
    suspend fun selfAddrs(): List<String>

    /**
     * Fuerza/renueva la reserva de Circuit Relay v2 en los nodos configurados, y desde ahí se anuncia
     * la dirección por ellos. Devuelve el estado de cada uno. Plazo, como en [announce].
     */
    suspend fun reserveRelay(timeoutMs: Long = 0): String

    /**
     * Sonda de latencia contra el nodo bootstrap (gate de llamadas, Fase 7a): [count]
     * pings libp2p cada [intervalMs] ms → "n=… min=… p50=… p95=… max=…". Lanza si falla.
     */
    suspend fun pingProbe(count: Int, intervalMs: Int): String

    // --- Llamadas (Fase 7b) ---

    /**
     * Streams de llamada entrantes: (PeerID autenticado del otro extremo, stream). El
     * consumidor (CallService) valida el "hello" E2EE antes de aceptar la llamada.
     */
    val incomingCallStreams: Flow<Pair<String, CallStream>>

    /** Abre el stream de llamada hacia [contact] (directo o relayed). Lanza si no hay ruta. */
    suspend fun openCallStream(contact: Contact, timeoutMs: Long = 0): CallStream

    /**
     * Streams de **vídeo** entrantes (Fase 7c): canal aparte del audio (`/krypta/video/…`,
     * frames hasta 1 MiB) — si el vídeo se cae, la voz no se ve afectada. Mismo contrato
     * [CallStream]; el consumidor valida el hello E2EE de la llamada activa.
     */
    val incomingVideoStreams: Flow<Pair<String, CallStream>>

    /** Abre el stream de vídeo hacia [contact] (directo o relayed). Lanza si no hay ruta. */
    suspend fun openVideoStream(contact: Contact, timeoutMs: Long = 0): CallStream
}

sealed interface SignalingEvent {
    data class PeerFound(val contactId: String) : SignalingEvent

    /**
     * Mensaje entrante por stream directo **sin procesador registrado** (no debería pasar: lo
     * registra `ChatService` al construirse). Con procesador, los directos van a
     * [ISignalingService.setDirectProcessor] y los del buzón a
     * [ISignalingService.setMailboxProcessor], los dos síncronos (ack-tras-persistir).
     */
    data class MessageReceived(
        val fromContactId: String,
        val ciphertext: ByteArray,
    ) : SignalingEvent

    /** El nodo avisa de que hay correo en el buzón (o el stream de wake se reconectó). */
    data object WakeReceived : SignalingEvent

    data class Failure(val cause: Throwable) : SignalingEvent
}
