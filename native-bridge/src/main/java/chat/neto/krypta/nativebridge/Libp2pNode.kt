package chat.neto.krypta.nativebridge

import android.content.Context
import android.net.wifi.WifiManager
import chat.neto.krypta.bridge.Bridge
import chat.neto.krypta.bridge.MailboxHandler
import chat.neto.krypta.bridge.MessageHandler
import chat.neto.krypta.bridge.Node
import chat.neto.krypta.bridge.PeerHandler
import chat.neto.krypta.bridge.WakeHandler
import chat.neto.krypta.core.IdentityStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Wrapper Kotlin sobre el nodo go-libp2p empaquetado con gomobile (krypta-p2p.aar): arranque
 * y parada del host, identidad persistente, DHT + rendezvous, relay v2, buzón, wake y streams
 * de llamada/vídeo. Todo lo que cruza a Go pasa por aquí, y los eventos vuelven como [events].
 */
@Singleton
class Libp2pNode @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    // Canal SIN límite: una ráfaga de trozos de archivo (un fetch de buzón entrega decenas
    // de sobres seguidos) desbordaba el SharedFlow(64) y tryEmit DESCARTABA eventos en
    // silencio — trozos perdidos e irrecuperables. Con Channel.UNLIMITED nada se descarta.
    private val _events = Channel<NodeEvent>(Channel.UNLIMITED)
    val events: Flow<NodeEvent> = _events.receiveAsFlow()

    /**
     * Almacén de la identidad: la envuelve con una clave del Android Keystore (no exportable)
     * y migra sola la copia en claro que dejaron versiones anteriores. Ver [IdentityStore],
     * que es donde vive la lógica —y sus tests— sin depender de Android.
     */
    private val identityStore: IdentityStore by lazy {
        IdentityStore(
            prefs = DurableIdentityPrefs(
                context.getSharedPreferences("krypta_identity", Context.MODE_PRIVATE),
            ),
            // Si el Keystore no está disponible en este móvil, IdentityStore sigue con el
            // almacenamiento privado: quedarse sin identidad sería mucho peor.
            wrapper = runCatching { KeystoreKeyWrapper() }.getOrNull(),
            generate = { Bridge.generateIdentity() },
            log = { android.util.Log.i("KryptaIdentity", it) },
        )
    }

    // Identidad libp2p persistente: estable entre arranques para que el PeerID y los
    // secretos compartidos derivados de él no cambien.
    private val identity: ByteArray by lazy { identityStore.load() }

    private val settings get() =
        context.getSharedPreferences("krypta_settings", Context.MODE_PRIVATE)

    /**
     * Multiaddr del nodo bootstrap WAN. Por defecto el nodo de infraestructura de Krypta
     * ([DEFAULT_BOOTSTRAP]), de modo que la app se une a la WAN sola en el primer arranque
     * sin que el usuario pegue nada. Un valor vacío guardado (`""`) significa "solo LAN/mDNS"
     * y se respeta — solo la *ausencia* de la pref cae al default.
     */
    fun savedBootstrap(): String? = settings.getString("bootstrap", DEFAULT_BOOTSTRAP)

    fun setBootstrap(addr: String) {
        settings.edit().putString("bootstrap", addr).apply()
    }

    /**
     * ¿Descubrimiento en la red local (mDNS) activado? **Por defecto NO** (10 sep 2026).
     *
     * Antes se arrancaba siempre, y eso anuncia el PeerID y la dirección local a **toda** la
     * WiFi: en un café o una oficina, cualquiera que conozca tu PeerID sabe que estás ahí, y el
     * resto ve un identificador estable. Como el descubrimiento real de Krypta es WAN (DHT +
     * rendezvous) y esto es un atajo de pruebas en LAN, sale de serie apagado y se enciende a
     * mano cuando hace falta. Ver `docs/security-model.md` §5.1.
     */
    fun lanDiscoveryEnabled(): Boolean = settings.getBoolean("lan_discovery", false)

    fun setLanDiscovery(enabled: Boolean) {
        settings.edit().putBoolean("lan_discovery", enabled).apply()
    }

    /** PeerID de este dispositivo (derivado de la identidad persistente). */
    fun localPeerId(): String = Bridge.peerIDForIdentity(identity)

    /** Cómo está guardada la identidad: envuelta por el Keystore o, si este falló, en claro. */
    fun identityStorage(): IdentityStorage {
        identity // sin abrirla antes no hay nada guardado que mirar en un móvil recién estrenado
        return identityStore.storage()
    }

    /** Secreto compartido (ECDH X25519) con [peerId], a partir de nuestra identidad. */
    fun sharedSecretWith(peerId: String): ByteArray = Bridge.sharedSecretFor(identity, peerId)

    // --- Respaldo de identidad ---------------------------------------------------

    /** Bytes de la identidad Ed25519 (¡material sensible!) para el respaldo cifrado. */
    fun exportIdentityBytes(): ByteArray = identity.copyOf()

    /** Secreto ECDH con [peerId] usando una identidad EXPLÍCITA (p. ej. recién importada). */
    fun sharedSecretFor(identityBytes: ByteArray, peerId: String): ByteArray =
        Bridge.sharedSecretFor(identityBytes, peerId)

    /**
     * Valida y persiste una identidad importada; devuelve su PeerID. La identidad en uso
     * es un `lazy` y el host ya puede estar corriendo con la anterior, así que el cambio
     * es efectivo **al reiniciar el proceso** — el llamador debe forzar/indicar el reinicio.
     */
    fun importIdentityBytes(bytes: ByteArray): String {
        val peerId = Bridge.peerIDForIdentity(bytes) // lanza si no es una identidad válida
        identityStore.save(bytes)
        return peerId
    }

    // --- Fase 0: pipeline gomobile -> AAR -> JNI ---------------------------------
    // Llamadas reales al AAR de Go (krypta-p2p.aar). Cargan libgojni.so y prueban que
    // el bridge nativo funciona en el dispositivo antes de meter go-libp2p.

    /** Saludo desde el lado Go. Prueba la llamada JNI. */
    fun nativePing(): String = Bridge.ping()

    /**
     * **Commit del que se compiló el puente nativo**: 40 hexadecimales, con "-modificado" si el
     * módulo Go tenía cambios sin confirmar, o "desconocido" si el AAR no salió de `build-aar.sh`.
     * Es lo que liga el binario que se ejecuta con su código fuente.
     */
    fun nativeVersion(): String = Bridge.version()

    /** Suma cruzando la frontera JNI (Go int -> Java long). */
    fun nativeSum(a: Long, b: Long): Long = Bridge.sum(a, b)

    // --- Host go-libp2p real -----------------------------------------------------

    /** El host, que puede no existir todavía o no haber podido crearse. Ver [HostHolder]. */
    private val host = HostHolder(create = ::createHost, applyPeers = Node::setAllowedPeers)

    /**
     * Procesador SÍNCRONO de los mensajes que llegan por stream directo (lo registra la capa de
     * señalización), como [mailboxProcessor]: debe persistir y devolver `true`, o `false` si no
     * pudo. Lo que devuelva es el acuse que el bridge contesta al emisor por `/krypta/msg/1.1.0`;
     * con `false` el emisor lo deja en el buzón (O-7 de docs/AUDITORIA-2026-10-12.md).
     */
    @Volatile
    var directProcessor: ((from: String, data: ByteArray) -> Boolean)? = null

    // Llega en un hilo de Go con el stream abierto: procesar aquí (bloqueando) es lo que permite
    // contestar el acuse después de guardar. Sin procesador registrado se cae al Flow de
    // eventos, como antes, y se da por guardado (no hay a quién preguntar).
    private val messageHandler = MessageHandler { from, data ->
        directProcessor?.let { runCatching { it(from, data) }.getOrDefault(false) }
            ?: run {
                _events.trySend(NodeEvent.StreamData(from, data))
                true
            }
    }

    // Notifica conexiones de peers (p. ej. descubiertos por mDNS en LAN).
    private val peerHandler = PeerHandler { peerId ->
        _events.trySend(NodeEvent.Connected(peerId))
    }

    /**
     * Procesador SÍNCRONO de los sobres retirados del buzón (lo registra la capa de
     * señalización). Debe persistir el mensaje y devolver `true`; solo entonces el bridge
     * Go ack'ea el sobre y el nodo lo borra — si devuelve `false` (o lanza), el sobre se
     * reentrega en el próximo fetch y el cliente deduplica por `id`. Así un trozo de
     * archivo nunca se pierde entre el fetch y su persistencia.
     */
    @Volatile
    var mailboxProcessor: ((id: String, from: String, label: String, ts: Long, data: ByteArray) -> Boolean)? = null

    // El callback llega en un hilo de Go durante MailboxFetch; procesar aquí (bloqueando)
    // es lo que retrasa el ack hasta que la capa de dominio persistió. Sin procesador
    // registrado no se confirma nada (el buzón lo reentrega cuando ya haya quien persista).
    private val mailboxHandler = MailboxHandler { id, from, label, ts, data ->
        mailboxProcessor?.let { runCatching { it(id, from, label, ts, data) }.getOrDefault(false) } ?: false
    }

    // Aviso de buzón: el nodo señala que hay correo (o el stream de wake se reconectó).
    private val wakeHandler = WakeHandler {
        _events.trySend(NodeEvent.WakePing)
    }

    private var multicastLock: WifiManager.MulticastLock? = null

    /**
     * Crea y arranca el host libp2p (identidad persistente, transportes TCP + QUIC + relay).
     * El nodo bootstrap guardado se pasa como **relay estático**: el host se anuncia con una
     * dirección `/p2p-circuit` por él, para ser alcanzable tras NAT/CGNAT (+ DCUtR para intentar
     * conexión directa).
     */
    private fun createHost(allowedPeers: String?): Node =
        Bridge.newNodeWithIdentity(identity, savedBootstrap().orEmpty()).also {
            // Lo primero: hasta que hay lista, el filtro está abierto.
            allowedPeers?.let(it::setAllowedPeers)
            it.setMessageHandler(messageHandler)
            it.setPeerHandler(peerHandler)
            it.setMailboxHandler(mailboxHandler)
            // Streams de llamada entrantes → NodeEvent (los valida CallService con el hello).
            it.setCallHandler { s ->
                _events.trySend(NodeEvent.IncomingCall(s.remotePeer(), GoCallStream(s)))
            }
            // Streams de vídeo entrantes (Fase 7c): canal aparte del audio.
            it.setVideoHandler { s ->
                _events.trySend(NodeEvent.IncomingVideo(s.remotePeer(), GoVideoStream(s)))
            }
            // mDNS es solo un atajo de pruebas en LAN, **apagado de serie** desde el 10 sep 2026:
            // anunciarse en la WiFi delata el PeerID a cualquiera que comparta la red. Si falla
            // (p. ej. en datos móviles, sin interfaz multicast) NO debe impedir el host. Va aquí y no
            // en [start] porque el host puede crearlo cualquiera que lo necesite.
            if (lanDiscoveryEnabled()) runCatching { joinMdns(it) }
        }

    /**
     * Crea el host si no lo hay. Lanza si no se puede; no hace falta reintentarlo, porque cada
     * llamada que lo necesite lo vuelve a intentar. Idempotente.
     */
    suspend fun start() = withContext(Dispatchers.IO) {
        host.get()
        Unit
    }

    /**
     * Activa el descubrimiento en LAN por mDNS (SOLO para pruebas en la misma WiFi). El
     * descubrimiento real de Krypta es WAN por DHT + rendezvous; esto es un atajo de test.
     */
    suspend fun startMdns() = withContext(Dispatchers.IO) { joinMdns(host.get()) }

    /** Requiere un MulticastLock o Android ignora el multicast de mDNS. */
    private fun joinMdns(node: Node) {
        if (multicastLock == null) {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock("krypta-mdns").apply {
                setReferenceCounted(false)
                runCatching { acquire() }
            }
        }
        node.startMdns("krypta-lan")
    }

    /**
     * Deja de anunciarse en la red local y **suelta el `MulticastLock`**, que si no se queda
     * tomado mientras viva el proceso (consumo de radio para nada).
     */
    suspend fun stopMdns() = withContext(Dispatchers.IO) {
        runCatching { host.current?.stopMdns() }
        multicastLock?.let { runCatching { it.release() } }
        multicastLock = null
        Unit
    }

    /** Envía un blob a [peerId] abriendo un stream libp2p (lo descubre/conecta antes). */
    suspend fun sendMessage(peerId: String, data: ByteArray) = withContext(Dispatchers.IO) {
        host.get().sendMessage(peerId, data, SEND_TIMEOUT_MS)
        Unit
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        host.take()?.close()
        multicastLock?.let { runCatching { it.release() } }
        multicastLock = null
    }

    /** PeerID del host activo, o cadena vacía si no se ha arrancado. */
    fun peerId(): String = host.current?.peerID().orEmpty()

    /** Multiaddrs de escucha del host activo (diagnóstico). */
    fun listenAddrs(): String = host.current?.listenAddrs().orEmpty()

    /**
     * Inicializa la DHT Kademlia y conecta a los bootstrap dados (multiaddrs separados por
     * salto de línea). En el móvil [server] = false (modo client).
     */
    /**
     * Con quién puede haber conexión (uno por línea): contactos + nodos. Vacío = abierto. Vale
     * también para las salidas, y a quien ya no esté se le cierra la que tuviera (E-15).
     * El filtro vive en Go (`gater.go`) y corta en `InterceptSecured`, o sea en cuanto el
     * handshake revela el PeerID y **antes** de que exista conexión: así un extraño no llega a
     * identify ni provoca el hole punching que le entregaría nuestra IP (security-model §5.1).
     */
    suspend fun setAllowedPeers(peers: String) = withContext(Dispatchers.IO) {
        host.setAllowedPeers(peers)
    }

    /**
     * Estado del filtro para el panel de Diagnóstico: `permitidos=N entrantes=N rechazadas=N`.
     * `permitidos=0` significa **filtro abierto**, que es precisamente lo que hay que poder ver
     * sin adivinar (el 10 sep 2026 se perdió un rato con esa duda).
     */
    suspend fun gaterStats(): String = withContext(Dispatchers.IO) {
        host.current?.gaterStats().orEmpty()
    }

    suspend fun startDht(bootstrap: String, server: Boolean = false, timeoutMs: Long = 0) = withContext(Dispatchers.IO) {
        host.get().startDHT(bootstrap, server, timeoutMs)
        Unit
    }

    /** Reserva explícita de Circuit Relay v2 en [addrs]; el estado de cada uno. Plazo, en Go. */
    suspend fun reserveRelay(addrs: String, timeoutMs: Long = 0): String = withContext(Dispatchers.IO) {
        host.get().reserveRelay(addrs, timeoutMs)
    }

    /**
     * Sonda de latencia (Fase 7a, llamadas): mide el RTT contra el nodo bootstrap con el
     * ping estándar de libp2p ([count] pings cada [intervalMs] ms) y devuelve
     * "n=… min=… p50=… p95=… max=…". Lanza si el nodo no es alcanzable.
     */
    suspend fun pingProbe(count: Int = 50, intervalMs: Int = 20): String = withContext(Dispatchers.IO) {
        host.get()
            .pingProbe(savedBootstrap().orEmpty(), count.toLong(), intervalMs.toLong())
    }

    /**
     * Mantiene el stream ligero de wake al nodo bootstrap (con reconexión automática en
     * Go). Cada aviso —o reconexión— emite [NodeEvent.WakePing]. Idempotente.
     */
    /**
     * Mantiene el stream de aviso. Con [labels] se suscribe **por etiquetas** (v2), que es lo
     * único que despierta ante un depósito ciego: el nodo ya no sabe a qué PeerID avisar. Si el
     * conjunto de etiquetas cambia (rotan cada semana, o se añade un contacto), el puente
     * rehace la suscripción.
     */
    suspend fun startWake(labels: String = "") = withContext(Dispatchers.IO) {
        host.get().startWake(savedBootstrap().orEmpty(), labels, wakeHandler)
        Unit
    }

    /** Corta el stream de wake (p. ej. al desactivar la WAN). */
    suspend fun stopWake() = withContext(Dispatchers.IO) {
        host.current?.stopWake()
        Unit
    }

    /**
     * ¿Está el stream de wake abierto ahora mismo? Si lo está, los depósitos llegan al
     * instante y el bucle WAN puede espaciarse (ahorro de batería). False durante el backoff
     * de reconexión o si el wake no corre.
     */
    suspend fun wakeOnline(): Boolean = withContext(Dispatchers.IO) {
        host.current?.wakeOnline() ?: false
    }

    /**
     * Deposita [data] (ciphertext) en el buzón del nodo bootstrap para entrega offline
     * a [to]. Lanza si el nodo no es alcanzable o rechaza el depósito (cuota/tamaño).
     */
    /**
     * Deposita [data] en el buzón para [to]. Con [label] no vacía se usa el **depósito ciego**
     * (el nodo guarda bajo esa etiqueta y no llega a saber para quién es); el puente cae al
     * camino de siempre solo contra los nodos que aún no entiendan v2.
     */
    suspend fun mailboxPut(to: String, data: ByteArray, label: String = "") = withContext(Dispatchers.IO) {
        host.get()
            .mailboxPut(savedBootstrap().orEmpty(), to, label, data, MAILBOX_PUT_TIMEOUT_MS)
    }

    /**
     * Retira los mensajes pendientes del buzón propio; cada uno se entrega en el sitio al
     * [mailboxProcessor] y solo los que este confirma se ack'ean (borran) en el nodo.
     * Devuelve cuántos se confirmaron.
     */
    /**
     * Retira el buzón. [labels] (una etiqueta por línea) añade la retirada **a ciegas**; el
     * puente consulta además el buzón v1 por el PeerID propio, porque durante la transición un
     * contacto sin actualizar sigue depositando por ahí.
     */
    suspend fun mailboxFetch(labels: String = "", timeoutMs: Long = 0): Long = withContext(Dispatchers.IO) {
        host.get().mailboxFetch(savedBootstrap().orEmpty(), labels, timeoutMs)
    }

    /** Anuncia este nodo bajo el rendezvous diario (bytes HKDF) en la DHT. */
    suspend fun advertise(rendezvous: ByteArray, timeoutMs: Long = 0) = withContext(Dispatchers.IO) {
        host.get().advertise(rendezvous.toHex(), timeoutMs)
        Unit
    }

    /** Busca peers anunciados bajo el rendezvous; devuelve sus PeerID. */
    suspend fun findPeers(rendezvous: ByteArray, timeoutMs: Long = 0): List<String> =
        withContext(Dispatchers.IO) {
            val res = host.get().findPeers(rendezvous.toHex(), timeoutMs)
            if (res.isEmpty()) emptyList() else res.split("\n").distinct()
        }

    private fun ByteArray.toHex(): String =
        joinToString("") { b -> "%02x".format(b) }

    // --- Llamadas (Fase 7b): streams full-duplex /krypta/call/1.0.0 -------------------

    /**
     * Abre un stream de llamada hacia [peerId] (directo por DCUtR o relayed). Los frames
     * van con framing uint16 en Go; aquí solo se envuelve como [chat.neto.krypta.core.CallStream].
     */
    suspend fun openCallStream(peerId: String, timeoutMs: Long = 0): chat.neto.krypta.core.CallStream =
        withContext(Dispatchers.IO) {
            GoCallStream(host.get().openCallStream(peerId, timeoutMs))
        }

    /** Abre un stream de vídeo (Fase 7c) hacia [peerId]; framing uint32 (frames ≤ 1 MiB). */
    suspend fun openVideoStream(peerId: String, timeoutMs: Long = 0): chat.neto.krypta.core.CallStream =
        withContext(Dispatchers.IO) {
            GoVideoStream(host.get().openVideoStream(peerId, timeoutMs))
        }

    /** Adapta el CallStream del AAR (lecturas bloqueantes JNI) a la interfaz de dominio. */
    private class GoCallStream(
        private val s: chat.neto.krypta.bridge.CallStream,
    ) : chat.neto.krypta.core.CallStream {
        override suspend fun sendFrame(frame: ByteArray) = withContext(Dispatchers.IO) {
            s.writeFrame(frame)
        }

        override suspend fun receiveFrame(timeoutMs: Long): ByteArray? = withContext(Dispatchers.IO) {
            // El error (EOF/reset/plazo vencido) señala el fin del stream → null; el que llama
            // cuelga. El plazo lo cumple Go: esta llamada bloquea el hilo y no se cancela.
            runCatching { s.readFrame(timeoutMs) }.getOrNull()
        }

        override suspend fun close() {
            withContext(Dispatchers.IO) { runCatching { s.close() } }
            Unit
        }
    }

    /** Ídem para el stream de vídeo del AAR (misma interfaz de dominio, framing uint32). */
    private class GoVideoStream(
        private val s: chat.neto.krypta.bridge.VideoStream,
    ) : chat.neto.krypta.core.CallStream {
        override suspend fun sendFrame(frame: ByteArray) = withContext(Dispatchers.IO) {
            s.writeFrame(frame)
        }

        override suspend fun receiveFrame(timeoutMs: Long): ByteArray? = withContext(Dispatchers.IO) {
            runCatching { s.readFrame(timeoutMs) }.getOrNull()
        }

        override suspend fun close() {
            withContext(Dispatchers.IO) { runCatching { s.close() } }
            Unit
        }
    }

    companion object {
        /**
         * Plazo, **en Go**, de un envío directo (dial + escritura + acuse). Un plazo de Kotlin
         * no corta una llamada al puente (D-1 de docs/AUDITORIA-2026-12-14.md): quien llama
         * puede pasarse como mucho esto de su propio plazo.
         */
        const val SEND_TIMEOUT_MS = 30_000L

        /** Plazo, en Go, de un depósito en el buzón, repartido entre los nodos que falten. */
        const val MAILBOX_PUT_TIMEOUT_MS = 30_000L

        /**
         * Nodos bootstrap WAN por defecto (uno por línea), en orden de preferencia —
         * `MailboxPut` deposita en el primero vivo, así que quien esté primero aquí es el
         * primario. Primero el **VPS de São Paulo** (Vultr, 31 jul 2026): IP pública dedicada,
         * TCP directo, región cercana a Latinoamérica para el relay de voz/vídeo. Después el
         * **VPS de respaldo en Dallas** (InterServer, 10 sep 2026): otro proveedor, otro país y
         * otra región, para que la caída de un proveedor o de un centro de datos no deje sin
         * buzón, wake ni relay a todo el parque — validado con las sondas de
         * `check-nodes.sh` (buzón, wake, relay con topes, ida y vuelta, depósito ciego) antes de
         * entrar aquí.
         *
         * Hasta el 10 sep 2026 el respaldo eran **dos nodos domésticos** tras Cloudflare Tunnel
         * (`wss` sobre el 443): el Mac Catalina (`krypta.neto.chat`) y el PC Windows
         * (`krypta2.neto.chat`). Salieron porque una máquina de uso diario guardando `node.key`
         * y el buzón es mucha superficie de ataque, y porque Cloudflare veía la IP, los tiempos
         * y el volumen de cada usuario. Los móviles con la versión anterior los siguen usando
         * hasta actualizar, así que **no hay que apagarlos antes** de que el parque se renueve.
         *
         * Cada nodo va **dos veces**: por TCP directo al 4001 y por `wss` sobre el 443 (Caddy
         * delante del `ws` local, con certificado de Let's Encrypt y DNS en nube gris — no pasa
         * por Cloudflare). El 443 es para redes que solo dejan salir por ahí (WiFi de hotel,
         * empresa, universidad): al salir los nodos domésticos, que eran los únicos con `wss`,
         * esos usuarios se habían quedado sin ningún nodo. No son nodos nuevos: el bridge
         * agrupa las líneas por PeerID (`parseAddrInfos`), así que buzón, wake y relay siguen
         * viendo dos nodos, y el orden de preferencia lo marca la primera aparición de cada
         * PeerID — por eso las dos líneas TCP van primero.
         *
         * Es infraestructura compartida (igual para todos los usuarios) y pública, no identidad
         * de nadie. El bridge retira/escucha de TODOS los nodos (`MailboxFetch`, `StartWake`),
         * así que la caída de cualquiera no corta la entrega. Si cambia el PeerID de un nodo
         * (p. ej. se pierde su `node.key`) o su IP, actualiza esta constante (o, para la vía
         * `wss`, basta con cambiar el registro DNS).
         */
        const val DEFAULT_BOOTSTRAP =
            "/ip4/216.128.169.83/tcp/4001/p2p/12D3KooWBwcbXveKDSf4LrH9DYnwMDAyagkzh2uPYZyWkeoVMuk5\n" +
                "/ip4/163.245.192.235/tcp/4001/p2p/12D3KooWQf7ZM3kXxc76XEN3Aj8gxhYorSKViPEGF4zepQuMQVCM\n" +
                "/dns4/krypta-sp.neto.chat/tcp/443/wss/p2p/12D3KooWBwcbXveKDSf4LrH9DYnwMDAyagkzh2uPYZyWkeoVMuk5\n" +
                "/dns4/krypta-dal.neto.chat/tcp/443/wss/p2p/12D3KooWQf7ZM3kXxc76XEN3Aj8gxhYorSKViPEGF4zepQuMQVCM"
    }
}

sealed interface NodeEvent {
    data class Connected(val peerId: String) : NodeEvent
    data class StreamData(val peerId: String, val bytes: ByteArray) : NodeEvent

    /** Aviso de buzón del nodo (o reconexión del stream de wake): retirar ahora. */
    data object WakePing : NodeEvent

    /** Stream de llamada entrante: [peerId] autenticado + el stream ya envuelto. */
    data class IncomingCall(val peerId: String, val stream: chat.neto.krypta.core.CallStream) : NodeEvent

    /** Stream de vídeo entrante (Fase 7c): [peerId] autenticado + el stream ya envuelto. */
    data class IncomingVideo(val peerId: String, val stream: chat.neto.krypta.core.CallStream) : NodeEvent
}
