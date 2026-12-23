package chat.neto.krypta.p2p

import chat.neto.krypta.core.Curve25519
import javax.inject.Inject
import javax.inject.Singleton
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * El ratchet no pudo abrir un mensaje (cabecera ilegible, época perdida, clave gastada).
 * [notAuthentic]: había clave para él y el AEAD no validó, que no es lo mismo que no tenerla.
 */
class RatchetException(message: String, val notAuthentic: Boolean = false) : Exception(message)

/**
 * Secreto hacia adelante para el contenido: doble ratchet **por épocas**, donde una época es el
 * *par* de claves públicas efímeras vigentes y la transición es simétrica y determinista. El
 * diseño completo, y por qué no es el doble ratchet de Signal tal cual, está en
 * [docs/DISENO-ratchet.md] (§1 el mecanismo, §2 la desviación).
 *
 * En corto:
 *
 * - **Época 0** derivable del secreto compartido de la pareja: cualquiera de los dos puede
 *   escribir primero sin ronda previa y sin carrera. No tiene PFS, igual que el primer mensaje
 *   de una sesión de Signal; lo que importa es salir de ella, y se sale sola (un acuse de
 *   lectura ya es un mensaje).
 * - **Época e ≥ 1**: `RK(e) = HKDF(X25519(mi_priv(e), su_pub(e)), salt = RK(e-1))`. Cada mensaje
 *   lleva mi propuesta para `e+1`; se pasa a `e+1` **en cuanto se tienen las dos públicas**, que
 *   es una condición que ambos evalúan sobre los mismos datos.
 * - **Cadena simétrica** por mensaje (HMAC), clave de mensaje de un solo uso, y nonce derivado
 *   de ella en vez de sorteado.
 * - La privada de una época se **borra en cuanto se ha derivado su raíz**: ahí está el secreto
 *   hacia adelante. Lo que queda en disco no abre lo que ya pasó.
 *
 * No guarda estado propio: ver [RatchetState] sobre por qué es una función pura.
 */
@Singleton
class Ratchet @Inject constructor(private val curve: Curve25519) {

    /** Ciphertext listo para la red y el estado que hay que guardar **con** él. */
    class Sealed(val state: RatchetState, val ciphertext: ByteArray)

    /** Texto en claro y el estado que hay que guardar **con** el mensaje ya persistido. */
    class Opened(val state: RatchetState, val plaintext: ByteArray)

    /**
     * Sesión recién nacida: época 0 del linaje [lineage], derivable a los dos lados del
     * [sharedSecret]. Se usa al añadir un contacto y también como recuperación cuando el estado
     * se pierde o no se puede leer — por eso una conversación nunca queda rota del todo.
     */
    fun initial(
        sharedSecret: ByteArray,
        myPeerId: String,
        theirPeerId: String,
        lineage: Long = System.currentTimeMillis(),
        v4: Boolean = false,
    ): RatchetState {
        val sendDir = directionOf(sender = myPeerId, recipient = theirPeerId)
        return epochZero(sharedSecret, lineage, sendDir, past = emptyList(), skipped = emptyList(), v4 = v4)
    }

    /**
     * Cifra [plaintext]; devuelve el ciphertext (cabecera ‖ AEAD) y el estado avanzado.
     *
     * Con [pad] el texto en claro va **relleno por tramos** (ver [Padding]) y la cabecera lo
     * marca. Es un parámetro y no una decisión de aquí porque depende del contacto: solo se le
     * rellena a quien haya anunciado que sabe quitarlo (ver `Protocol.PADDING_MIN_PROTOCOL`).
     */
    fun encrypt(
        state: RatchetState,
        plaintext: ByteArray,
        pad: Boolean = false,
        v4: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): Sealed {
        var st = maybeAdvance(expire(state, now), v4, now)
        // Sesión nacida antes de saber que el otro es v4: si aún no ha enviado nada en la época 0,
        // su cadena de envío se ata ya a su propuesta (W-16). Con algo enviado no se puede: el
        // otro ya derivó la cadena sin atar.
        if (v4 && st.epoch == 0 && st.sendN == 0 && !st.epochV4) {
            st = st.copy(sendChain = chainKeyZeroV4(st.rootKey, st.sendDir, st.nextPub), epochV4 = true)
        }
        val header = Header(
            lineage = st.lineage,
            epoch = st.epoch,
            n = st.sendN,
            pn = st.sendPN,
            curPub = st.myCurPub,
            nextPub = st.nextPub,
            flags = (if (pad) FLAG_PADDED else 0) or
                (if (st.nextV4) FLAG_NEXT_V4 else 0) or
                (if (st.epochV4) FLAG_EPOCH_V4 else 0),
        ).encode()
        val mk = messageKey(st.sendChain)
        val body = seal(mk, header, if (pad) Padding.pad(plaintext) else plaintext)
        return Sealed(
            st.copy(sendChain = nextChainKey(st.sendChain), sendN = st.sendN + 1),
            header + body,
        )
    }

    /**
     * Descifra [wire]. Lanza [RatchetException] si no se puede abrir — y en ese caso **el estado
     * no cambia**, porque el que devuelve es el único que el llamante guarda. Eso es lo que hace
     * que una cabecera forjada (linaje altísimo, época futura) no pueda mover nada: sin el
     * secreto compartido no hay forma de que el AEAD valide.
     */
    fun decrypt(
        state: RatchetState,
        sharedSecret: ByteArray,
        wire: ByteArray,
        v4: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): Opened {
        val header = Header.decode(wire) ?: throw RatchetException("cabecera de ratchet ilegible")
        val body = wire.copyOfRange(HEADER_BYTES, wire.size)
        val aad = wire.copyOfRange(0, HEADER_BYTES)

        var st = expire(state, now)
        // Lo primero, las sesiones aparcadas (E-7): el otro puede haber escrito en la época siguiente
        // de una que dejamos. Antes que adoptar, porque su linaje puede ser mayor que el nuestro (tras
        // un relevo hacia abajo) y adoptarlo sería empezarlo de cero, con otra propuesta.
        for (parked in st.suspended) {
            if (parked.lineage != header.lineage || header.epoch != parked.epoch + 1) continue
            try {
                return openSuspended(st, parked, header, aad, body, v4, now)
            } catch (_: RatchetException) {
                // No era de esa: puede haber otra con el mismo linaje, o ser de la vigente.
            }
        }
        // Linaje mayor = el otro perdió su estado y ha vuelto a empezar. Se adopta.
        // Un linaje MENOR no se adopta nunca, ni siquiera sobre una sesión que aún no ha cifrado
        // nada (12 sep 2026): «esta sesión no ha usado su linaje» no es «esta identidad nunca usó
        // el linaje del otro» — tras una reinstalación no hay forma de distinguirlo, y adoptar
        // uno viejo reutilizaría ternas (linaje, época, N) ya gastadas antes de perder el estado.
        // Lo encontró la prueba de propiedades (semilla 102). El precio es que, al añadirse dos
        // contactos, quien recibe primero se queda en su linaje y su primer mensaje sale en la
        // época 0 hasta que el otro responde (ver §1.8.4 del diseño).
        // R1 (11 oct 2026, `docs/DISENO-ratchet.md` §1.13): solo hasta «ahora + tope». Un linaje
        // más alto lo forjó quien tiene S (W-4) o viene de un reloj muy adelantado; su época 0 se
        // sigue abriendo abajo (`openOld`), pero no se adopta. Antes, uno de `Long.MAX_VALUE`
        // dejaba la sesión en manos del atacante para siempre: ningún reloj lo supera.
        if (header.lineage > st.lineage && adoptable(header.lineage, now)) {
            st = reset(st, sharedSecret, header.lineage, v4, now)
        }
        // Va una época por delante: su pública de esa época viene en la cabecera, y mi privada
        // para ella es la propuesta que aún no he consumido. Como mucho puede ir una, porque
        // para avanzar necesita una propuesta mía que solo hago al entrar en la época anterior.
        if (header.lineage == st.lineage && header.epoch == st.epoch + 1) {
            // Su `FLAG_EPOCH_V4` dice qué KDF eligió para esa época: el v4 solo si las dos
            // propuestas lo eran, y la mía la conozco. Si el bit mintiera, el AEAD no validaría.
            st = advance(st, header.curPub, peerPubV4 = header.epochV4, v4 = v4, now = now)
        }

        if (header.lineage != st.lineage || header.epoch != st.epoch) {
            return openOld(st, sharedSecret, header, aad, body)
        }

        if (st.epoch == 0) {
            // Época 0 v4: la cadena del otro va atada a su propuesta (W-16). Se ata con el primer
            // sobre que lo diga; uno de otra propuesta en el mismo linaje es otra sesión del otro
            // (la colisión de W-16 vista desde aquí) y se abre aparte, sin tocar el estado.
            val wanted = if (header.epochV4) header.nextPub else null
            if (!sameBound(st.recvBound, wanted)) {
                if (st.recvBound == null && st.recvN == 0 && wanted != null) {
                    st = st.copy(recvChain = chainKeyZeroV4(st.rootKey, 1 - st.sendDir, wanted), recvBound = wanted)
                } else {
                    return openDetachedZero(st, header, aad, body, wanted)
                }
            }
        }

        return openLive(st, header, aad, body, v4, now)
    }

    /** Abre un sobre de la época y el linaje vigentes de [st]. */
    private fun openLive(st: RatchetState, header: Header, aad: ByteArray, body: ByteArray, v4: Boolean, now: Long): Opened {
        val (advanced, mk) = takeReceiveKey(st, header)
        val plaintext = unpad(header, open(mk, aad, body))
        // Solo después de que el AEAD haya validado se apunta su propuesta y se avanza.
        return Opened(
            maybeAdvance(advanced.copy(peerNextPub = header.nextPub, peerNextV4 = header.nextV4), v4, now),
            plaintext,
        )
    }

    // --- épocas -------------------------------------------------------------------------

    /** Con las dos públicas de la época siguiente, se pasa a ella. Si no, el estado tal cual. */
    private fun maybeAdvance(st: RatchetState, v4: Boolean, now: Long): RatchetState =
        st.peerNextPub?.let { advance(st, it, peerPubV4 = st.peerNextV4, v4 = v4, now = now) } ?: st

    /**
     * Entra en la época `epoch + 1` con la pública [peerPub] del otro. La privada propia se
     * consume aquí y **no se guarda**: es lo único que impide reconstruir esta época mañana.
     */
    private fun advance(st: RatchetState, peerPub: ByteArray, peerPubV4: Boolean, v4: Boolean, now: Long): RatchetState {
        val epoch = st.epoch + 1
        // v4 solo si las dos propuestas que forman la época lo son: los dos lados evalúan lo mismo.
        val epochV4 = st.nextV4 && peerPubV4
        val keys = epochKeys(epoch, st.rootKey, st.nextPriv, peerPub, epochV4, st.sendDir)
        val fresh = curve.generateKeyPair()
        return st.copy(
            epoch = epoch,
            rootKey = keys.root,
            sendChain = keys.sendChain,
            sendN = 0,
            sendPN = st.sendN,
            recvChain = keys.recvChain,
            recvN = 0,
            myCurPub = st.nextPub,
            nextPriv = fresh.privateKey,
            nextPub = fresh.publicKey,
            peerNextPub = null,
            past = retire(st, now),
            nextV4 = v4,
            epochV4 = epochV4,
            peerNextV4 = false,
            recvBound = null,
            established = true,
        )
    }

    private class EpochKeys(val root: ByteArray, val sendChain: ByteArray, val recvChain: ByteArray)

    /** Raíz y cadenas de la época [epoch], de la raíz anterior y el acuerdo entre las dos propuestas. */
    private fun epochKeys(
        epoch: Int,
        previousRoot: ByteArray,
        myPriv: ByteArray,
        peerPub: ByteArray,
        epochV4: Boolean,
        sendDir: Int,
    ): EpochKeys {
        val dh = runCatching { curve.agree(myPriv, peerPub) }
            .getOrElse { throw RatchetException("clave pública de época inválida: ${it.message}") }
        // Punto de orden bajo: el acuerdo sale todo ceros y la época entera sería pública.
        if (dh.all { it == ZERO_BYTE }) throw RatchetException("clave pública de época degenerada")
        if (!epochV4) {
            val root = Hkdf.derive(ikm = dh, salt = previousRoot, info = info("root:$epoch"), length = KEY_BYTES)
            return EpochKeys(root, chainKey(root, epoch, sendDir), chainKey(root, epoch, 1 - sendDir))
        }
        // W-15: raíz y cadenas como salidas independientes de un solo HKDF. HKDF-Expand
        // encadena sus bloques con la PRK, que no se guarda, así que la raíz no lleva a ellas.
        val out = Hkdf.derive(ikm = dh, salt = previousRoot, info = info("root4:$epoch"), length = 3 * KEY_BYTES)
        val c0 = out.copyOfRange(KEY_BYTES, 2 * KEY_BYTES)
        val c1 = out.copyOfRange(2 * KEY_BYTES, 3 * KEY_BYTES)
        return EpochKeys(
            root = out.copyOfRange(0, KEY_BYTES),
            sendChain = if (sendDir == 0) c0 else c1,
            recvChain = if (sendDir == 0) c1 else c0,
        )
    }

    // --- sesiones aparcadas (E-7) -------------------------------------------------------

    /**
     * Aparca la sesión vigente de [st] al dejar su linaje. Si no se ha escrito nada en esta época, el
     * otro no tiene nuestra propuesta, no puede haber pasado a la siguiente y no hay nada que guardar.
     */
    private fun suspendCurrent(st: RatchetState, now: Long): List<RatchetState.SuspendedSession> =
        if (st.sendN == 0) st.suspended
        else (
            st.suspended + RatchetState.SuspendedSession(
                st.lineage, st.epoch, st.rootKey, st.nextPriv, st.nextPub, st.nextV4, st.sendN, at = now,
            )
        ).takeLast(MAX_SUSPENDED)

    /**
     * Tira lo caducado: sesiones aparcadas y cadenas retiradas de época ≥ 1. Lo fechado en el futuro (el
     * reloj iba adelantado, o la cadena se guardó antes del formato 4) se vuelve a fechar ahora: esperar
     * a esa fecha lo guardaría mucho más de lo debido. Las cadenas de la época 0 no caducan: salen de S,
     * así que tirarlas no protege nada.
     */
    private fun expire(st: RatchetState, now: Long): RatchetState {
        fun stale(at: Long) = at > now || now - at >= LATE_TTL_MS
        if (st.suspended.none { stale(it.at) } && st.past.none { it.epoch != 0 && stale(it.at) }) return st
        return st.copy(
            suspended = st.suspended
                .map { if (it.at > now) it.copy(at = now) else it }
                .filter { now - it.at < LATE_TTL_MS },
            past = st.past
                .map { if (it.epoch != 0 && it.at > now) it.copy(at = now) else it }
                .filter { it.epoch == 0 || now - it.at < LATE_TTL_MS },
        )
    }

    /**
     * Abre un sobre de la época siguiente de la sesión aparcada [parked], que se gasta. Si su linaje es
     * **mayor** que el vigente, el otro sí la adoptó (bajamos porque no contestaba, ver [relayTarget])
     * y se vuelve a ella: gana siempre el mayor. No repite claves, porque en esa época no hemos escrito.
     */
    private fun openSuspended(
        st: RatchetState,
        parked: RatchetState.SuspendedSession,
        header: Header,
        aad: ByteArray,
        body: ByteArray,
        v4: Boolean,
        now: Long,
    ): Opened {
        val epoch = parked.epoch + 1
        val epochV4 = parked.nextV4 && header.epochV4
        val keys = epochKeys(epoch, parked.rootKey, parked.nextPriv, header.curPub, epochV4, st.sendDir)
        val rest = st.copy(suspended = st.suspended.filterNot { it === parked })
        if (parked.lineage <= st.lineage) {
            return openFromChain(rest, RatchetState.PastChain(parked.lineage, epoch, keys.recvChain, 0, at = now), header, aad, body)
        }
        val fresh = curve.generateKeyPair()
        val resumed = rest.copy(
            lineage = parked.lineage,
            epoch = epoch,
            rootKey = keys.root,
            sendChain = keys.sendChain,
            sendN = 0,
            sendPN = parked.sendN,
            recvChain = keys.recvChain,
            recvN = 0,
            myCurPub = parked.nextPub,
            nextPriv = fresh.privateKey,
            nextPub = fresh.publicKey,
            peerNextPub = null,
            past = retire(st, now),
            nextV4 = v4,
            epochV4 = epochV4,
            peerNextV4 = false,
            recvBound = null,
            suspended = suspendCurrent(rest, now),
            established = true,
        )
        return openLive(resumed, header, aad, body, v4, now)
    }

    /** Vuelve a la época 0 de otro linaje, conservando lo que pueda seguir en vuelo. */
    private fun reset(st: RatchetState, sharedSecret: ByteArray, lineage: Long, v4: Boolean, now: Long): RatchetState =
        epochZero(
            sharedSecret,
            lineage,
            st.sendDir,
            past = retire(st, now),
            skipped = st.skipped,
            v4 = v4,
        ).copy(suspended = suspendCurrent(st, now), established = st.established)

    /**
     * Sesión nueva en el linaje [lineage], conservando lo que pueda seguir en vuelo, como al adoptar
     * uno mayor. Es el **relevo** (R2, `docs/DISENO-ratchet.md` §1.13): el otro escribe en un linaje
     * que no abrimos, y la forma de que vuelva a leernos es ponernos por encima de él. La cabecera que
     * lo provoca no está autenticada, así que lo anterior queda aparcado y se sigue abriendo (E-7).
     */
    fun restart(
        state: RatchetState,
        sharedSecret: ByteArray,
        lineage: Long,
        v4: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): RatchetState = reset(state, sharedSecret, lineage, v4, now)

    /**
     * R2: linaje al que relevar porque [wire] **no se ha podido abrir**, o null si no toca. Tres casos,
     * todos con una cabecera de época ≥ 1 (la 0 es derivable de S: si no abre, es basura):
     *
     * 1. El otro va por delante ([peerIsAhead]): por encima de él.
     * 2. Mismo linaje y **misma** época, y el AEAD no valida: es una sesión hermana, con otras
     *    propuestas. Ninguno ve al otro por delante y sin esto no salían nunca. Una clave gastada no
     *    cuenta: eso es un duplicado.
     * 3. El otro sigue en un linaje **menor** y a nuestra sesión no ha contestado nadie en
     *    [UNANSWERED_MS]: o no le llega, o no la adopta porque nuestro reloj iba adelantado y pasa de
     *    su tope (R1). Se **baja** a uno por encima del suyo, que ese sí lo adopta. Si acaba adoptando
     *    la de arriba, [openSuspended] nos devuelve a ella.
     *
     * Solo para contactos v4: el 1 y el 3 pueden repetir un linaje propio, y en v3 eso repite clave y
     * nonce en la época 0. Quien llama lo comprueba.
     */
    fun relayTarget(state: RatchetState, sharedSecret: ByteArray, wire: ByteArray, now: Long): Long? {
        val header = Header.decode(wire) ?: return null
        if (header.epoch < 1) return null
        return when {
            peerIsAhead(header.lineage, header.epoch, state) -> relayLineage(header.lineage, now)
            header.lineage == state.lineage && header.epoch == state.epoch ->
                if (isNotAuthentic(state, sharedSecret, wire, now)) relayLineage(header.lineage, now) else null
            header.lineage < state.lineage && unanswered(state, now) ->
                (header.lineage + 1).takeIf { it < state.lineage && adoptable(it, now) }
            else -> null
        }
    }

    private fun isNotAuthentic(state: RatchetState, sharedSecret: ByteArray, wire: ByteArray, now: Long): Boolean =
        try {
            decrypt(state, sharedSecret, wire, v4 = true, now = now)
            false
        } catch (e: RatchetException) {
            e.notAuthentic
        }

    /** Nadie ha escrito en esta sesión, y ya ha habido tiempo (o su linaje pasa de lo que nadie adoptaría). */
    private fun unanswered(st: RatchetState, now: Long): Boolean =
        st.epoch == 0 && st.recvN == 0 && (!adoptable(st.lineage, now) || now - st.lineage >= UNANSWERED_MS)

    /** La propuesta a la que está atada la recepción actual (solo existe en la época 0 v4). */
    private fun boundOf(st: RatchetState): ByteArray? = if (st.epoch == 0) st.recvBound else null

    private fun sameBound(a: ByteArray?, b: ByteArray?): Boolean =
        if (a == null) b == null else b != null && a.contentEquals(b)

    private fun epochZero(
        sharedSecret: ByteArray,
        lineage: Long,
        sendDir: Int,
        past: List<RatchetState.PastChain>,
        skipped: List<RatchetState.SkippedKey>,
        v4: Boolean,
    ): RatchetState {
        // El linaje entra en la derivación: si no, dos linajes distintos compartirían las claves
        // de la época 0 y sus contadores N chocarían — la misma clave dos veces.
        val root = Hkdf.derive(
            ikm = sharedSecret, salt = ByteArray(0),
            info = info("root:0:$lineage"), length = KEY_BYTES,
        )
        val fresh = curve.generateKeyPair()
        return RatchetState(
            lineage = lineage,
            epoch = 0,
            sendDir = sendDir,
            rootKey = root,
            // v4: atada a mi propuesta, que es nueva en cada sesión (W-16). La de recepción no se
            // puede atar aún: depende de la propuesta del otro, que llega con su primer sobre.
            sendChain = if (v4) chainKeyZeroV4(root, sendDir, fresh.publicKey) else chainKey(root, 0, sendDir),
            sendN = 0,
            sendPN = 0,
            recvChain = chainKey(root, 0, 1 - sendDir),
            recvN = 0,
            myCurPub = ByteArray(KEY_BYTES),
            nextPriv = fresh.privateKey,
            nextPub = fresh.publicKey,
            peerNextPub = null,
            past = past,
            skipped = skipped,
            nextV4 = v4,
            epochV4 = v4,
        )
    }

    /** Las cadenas retiradas de [st], con la de recepción de la época que se deja. */
    private fun retire(st: RatchetState, now: Long): List<RatchetState.PastChain> =
        capPast(st.past + RatchetState.PastChain(st.lineage, st.epoch, st.recvChain, st.recvN, boundOf(st), at = now))

    /**
     * Las últimas [MAX_PAST_CHAINS] de época ≥ 1 y, **aparte**, las últimas [MAX_PAST_ZERO] de la época 0.
     * Las de la época 0 se rederivan de S y cada relevo deja una: con un cupo común, unas pocas cabeceras
     * falsas expulsaban las que no se pueden recuperar (E-7, y parte de E-8).
     */
    private fun capPast(past: List<RatchetState.PastChain>): List<RatchetState.PastChain> {
        val (zero, later) = past.partition { it.epoch == 0 }
        if (zero.size <= MAX_PAST_ZERO && later.size <= MAX_PAST_CHAINS) return past
        return zero.takeLast(MAX_PAST_ZERO) + later.takeLast(MAX_PAST_CHAINS)
    }

    /** Las claves saltadas, con el mismo reparto y por lo mismo: [MAX_SKIPPED_KEYS] de cada clase. */
    private fun capSkipped(skipped: List<RatchetState.SkippedKey>): List<RatchetState.SkippedKey> {
        if (skipped.size <= MAX_SKIPPED_KEYS) return skipped
        val (zero, later) = skipped.partition { it.epoch == 0 }
        return zero.takeLast(MAX_SKIPPED_KEYS) + later.takeLast(MAX_SKIPPED_KEYS)
    }

    // --- claves de mensaje --------------------------------------------------------------

    /** Clave del mensaje `header.n` de la cadena actual, guardando las que queden por medio. */
    private fun takeReceiveKey(st: RatchetState, header: Header): Pair<RatchetState, ByteArray> {
        if (header.n < st.recvN) return takeSkipped(st, st.lineage, st.epoch, header.n, boundOf(st))
        val gap = header.n - st.recvN
        if (gap > MAX_SKIP) throw RatchetException("hueco de $gap mensajes: por encima del tope")
        var chain = st.recvChain
        val skipped = st.skipped.toMutableList()
        for (n in st.recvN until header.n) {
            skipped += RatchetState.SkippedKey(st.lineage, st.epoch, n, messageKey(chain), boundOf(st))
            chain = nextChainKey(chain)
        }
        val mk = messageKey(chain)
        return st.copy(
            recvChain = nextChainKey(chain),
            recvN = header.n + 1,
            skipped = capSkipped(skipped),
        ) to mk
    }

    /** Mensaje que llega tarde: de una época retirada, o de un linaje que ya no es el nuestro. */
    private fun openOld(
        st: RatchetState,
        sharedSecret: ByteArray,
        header: Header,
        aad: ByteArray,
        body: ByteArray,
    ): Opened {
        // En la época 0 v4 la cadena va atada a la propuesta del emisor: hay que buscar la suya.
        val wanted = if (header.epoch == 0 && header.epochV4) header.nextPub else null
        if (findSkipped(st, header.lineage, header.epoch, header.n, wanted) != null) {
            val (dropped, mk) = takeSkipped(st, header.lineage, header.epoch, header.n, wanted)
            return Opened(dropped, unpad(header, open(mk, aad, body)))
        }

        val chain = st.past.firstOrNull {
            it.lineage == header.lineage && it.epoch == header.epoch && (header.epoch != 0 || sameBound(it.bound, wanted))
        }
        // La época 0 de cualquier linaje es derivable del secreto compartido, así que un mensaje
        // de un linaje anterior (el otro aún no ha adoptado el nuestro) siempre se puede abrir.
        // Más allá de la 0 no: para llegar ahí el otro necesitó una propuesta nuestra, o sea que
        // el linaje sería el mismo.
        val resolved = chain ?: if (header.epoch == 0) {
            val root = Hkdf.derive(
                ikm = sharedSecret, salt = ByteArray(0),
                info = info("root:0:${header.lineage}"), length = KEY_BYTES,
            )
            val ck = if (wanted != null) chainKeyZeroV4(root, 1 - st.sendDir, wanted) else chainKey(root, 0, 1 - st.sendDir)
            RatchetState.PastChain(header.lineage, 0, ck, 0, wanted, at = 0) // la 0 no caduca
        } else {
            throw RatchetException("época ${header.epoch} del linaje ${header.lineage} ya no está")
        }
        return openFromChain(st, resolved, header, aad, body)
    }

    /** Abre un sobre con la cadena retirada [resolved] y la guarda avanzada en `past`. */
    private fun openFromChain(
        st: RatchetState,
        resolved: RatchetState.PastChain,
        header: Header,
        aad: ByteArray,
        body: ByteArray,
    ): Opened {
        if (header.n < resolved.n) throw RatchetException("clave del mensaje ${header.n} ya gastada")
        val gap = header.n - resolved.n
        if (gap > MAX_SKIP) throw RatchetException("hueco de $gap mensajes: por encima del tope")
        var ck = resolved.chainKey
        val skippedKeys = st.skipped.toMutableList()
        for (n in resolved.n until header.n) {
            skippedKeys += RatchetState.SkippedKey(header.lineage, header.epoch, n, messageKey(ck), resolved.bound)
            ck = nextChainKey(ck)
        }
        val mk = messageKey(ck)
        val plaintext = unpad(header, open(mk, aad, body))
        val updated = RatchetState.PastChain(header.lineage, header.epoch, nextChainKey(ck), header.n + 1, resolved.bound, resolved.at)
        return Opened(
            st.copy(
                past = capPast(
                    st.past.filterNot { it.lineage == resolved.lineage && it.epoch == resolved.epoch && sameBound(it.bound, resolved.bound) } + updated,
                ),
                skipped = capSkipped(skippedKeys),
            ),
            plaintext,
        )
    }

    /**
     * Sobre de la época 0 del linaje vigente pero de **otra** sesión del emisor (otra propuesta, o
     * sin atar cuando la nuestra ya lo está): solo pasa si el otro repitió un linaje (W-16). Se abre
     * derivando su cadena desde el principio y **sin tocar el estado**; reproducirlo no lo vuelve a
     * abrir porque las huellas de la época 0 no se podan (base v10).
     */
    private fun openDetachedZero(
        st: RatchetState,
        header: Header,
        aad: ByteArray,
        body: ByteArray,
        bound: ByteArray?,
    ): Opened {
        if (header.n > MAX_SKIP) throw RatchetException("hueco de ${header.n} mensajes: por encima del tope")
        var ck = if (bound != null) chainKeyZeroV4(st.rootKey, 1 - st.sendDir, bound) else chainKey(st.rootKey, 0, 1 - st.sendDir)
        repeat(header.n) { ck = nextChainKey(ck) }
        return Opened(st, unpad(header, open(messageKey(ck), aad, body)))
    }

    /**
     * La clave saltada de ese mensaje. En la época 0, la de **su** propuesta. Si no hay, sirve una sin
     * propuesta: las guardadas antes del formato 3 no la llevan.
     */
    private fun findSkipped(st: RatchetState, lineage: Long, epoch: Int, n: Int, bound: ByteArray?): RatchetState.SkippedKey? {
        val same = st.skipped.filter { it.lineage == lineage && it.epoch == epoch && it.n == n }
        return same.firstOrNull { epoch != 0 || sameBound(it.bound, bound) } ?: same.firstOrNull { it.bound == null }
    }

    private fun takeSkipped(st: RatchetState, lineage: Long, epoch: Int, n: Int, bound: ByteArray?): Pair<RatchetState, ByteArray> {
        val hit = findSkipped(st, lineage, epoch, n, bound)
            ?: throw RatchetException("clave del mensaje $n (época $epoch) ya gastada")
        return st.copy(skipped = st.skipped.filterNot { it === hit }) to hit.messageKey
    }

    // --- primitivas ---------------------------------------------------------------------

    /**
     * Quita el relleno si la cabecera dice que lo lleva.
     *
     * El bit vive **dentro del AAD**, así que para cuando se llega aquí el propio AEAD ya ha
     * garantizado que lo puso quien cifró: nadie puede encenderlo ni apagarlo por el camino
     * (encenderlo haría que se comiera el final del mensaje; apagarlo, que se entregara el
     * relleno como si fuera contenido). Los bits que esta versión no conoce se ignoran a
     * propósito, para que una futura pueda usarlos sin romper a esta.
     */
    private fun unpad(header: Header, plaintext: ByteArray): ByteArray =
        if (header.padded) Padding.strip(plaintext) else plaintext

    private fun seal(messageKey: ByteArray, aad: ByteArray, plaintext: ByteArray): ByteArray {
        val (key, nonce) = keyAndNonce(messageKey)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD(aad)
        }
        return cipher.doFinal(plaintext)
    }

    private fun open(messageKey: ByteArray, aad: ByteArray, body: ByteArray): ByteArray {
        val (key, nonce) = keyAndNonce(messageKey)
        return runCatching {
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
                updateAAD(aad)
            }.doFinal(body)
        }.getOrElse { throw RatchetException("el mensaje no autentica: ${it.message}", notAuthentic = true) }
    }

    private fun keyAndNonce(messageKey: ByteArray): Pair<ByteArray, ByteArray> {
        val out = Hkdf.derive(
            ikm = messageKey, salt = ByteArray(0),
            info = info("msg"), length = KEY_BYTES + NONCE_BYTES,
        )
        return out.copyOfRange(0, KEY_BYTES) to out.copyOfRange(KEY_BYTES, out.size)
    }

    private fun chainKey(root: ByteArray, epoch: Int, dir: Int): ByteArray =
        Hkdf.derive(ikm = root, salt = ByteArray(0), info = info("chain:$epoch:$dir"), length = KEY_BYTES)

    /** Cadena de la época 0 en v4: atada a la propuesta efímera [proposal] de quien escribe en [dir]. */
    private fun chainKeyZeroV4(root: ByteArray, dir: Int, proposal: ByteArray): ByteArray =
        Hkdf.derive(ikm = root, salt = ByteArray(0), info = info("chain4:0:$dir:") + proposal, length = KEY_BYTES)

    private fun messageKey(chainKey: ByteArray): ByteArray = hmac(chainKey, MESSAGE_KEY_SEED)

    private fun nextChainKey(chainKey: ByteArray): ByteArray = hmac(chainKey, CHAIN_KEY_SEED)

    private fun hmac(key: ByteArray, seed: Byte): ByteArray =
        Mac.getInstance(HMAC_SHA256).apply { init(SecretKeySpec(key, HMAC_SHA256)) }.doFinal(byteArrayOf(seed))

    private fun info(suffix: String): ByteArray = "$INFO_PREFIX$suffix".toByteArray(Charsets.UTF_8)

    /**
     * Cabecera en claro que precede al ciphertext, y que va **autenticada como AAD**: tocarla
     * rompe el AEAD. Lleva la pública de la época actual *además* de la propuesta para la
     * siguiente, y esos 32 bytes de más son deliberados: sin ellos, un lado que no hubiera
     * recibido ningún mensaje de la época anterior no podría alcanzar la época del otro.
     */
    internal class Header(
        val lineage: Long,
        val epoch: Int,
        val n: Int,
        val pn: Int,
        val curPub: ByteArray,
        val nextPub: ByteArray,
        val flags: Int = 0,
    ) {
        /** ¿El texto en claro va relleno por tramos? (bit 0 de los flags, ver [Padding]). */
        val padded: Boolean get() = flags and FLAG_PADDED != 0

        /** ¿La `next_pub` de este sobre es una propuesta v4? (bit 1). */
        val nextV4: Boolean get() = flags and FLAG_NEXT_V4 != 0

        /** ¿La época de este sobre usa derivaciones v4? (bit 2). */
        val epochV4: Boolean get() = flags and FLAG_EPOCH_V4 != 0

        fun encode(): ByteArray {
            val out = ByteArray(HEADER_BYTES)
            out[0] = WIRE_VERSION
            out[1] = flags.toByte()
            putLong(out, 2, lineage)
            putInt(out, 10, epoch)
            putInt(out, 14, n)
            putInt(out, 18, pn)
            curPub.copyInto(out, 22)
            nextPub.copyInto(out, 54)
            return out
        }

        companion object {
            fun decode(wire: ByteArray): Header? {
                if (wire.size <= HEADER_BYTES || wire[0] != WIRE_VERSION) return null
                val epoch = getInt(wire, 10)
                val n = getInt(wire, 14)
                val pn = getInt(wire, 18)
                // Negativos = cabecera corrupta o maliciosa; los contadores no dan la vuelta.
                if (epoch < 0 || n < 0 || pn < 0) return null
                return Header(
                    lineage = getLong(wire, 2),
                    epoch = epoch,
                    n = n,
                    pn = pn,
                    curPub = wire.copyOfRange(22, 54),
                    nextPub = wire.copyOfRange(54, 86),
                    flags = wire[1].toInt() and 0xFF,
                )
            }

            private fun putInt(b: ByteArray, at: Int, v: Int) {
                b[at] = (v ushr 24).toByte(); b[at + 1] = (v ushr 16).toByte()
                b[at + 2] = (v ushr 8).toByte(); b[at + 3] = v.toByte()
            }

            private fun putLong(b: ByteArray, at: Int, v: Long) {
                putInt(b, at, (v ushr 32).toInt()); putInt(b, at + 4, v.toInt())
            }

            private fun getInt(b: ByteArray, at: Int): Int =
                ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
                    ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)

            private fun getLong(b: ByteArray, at: Int): Long =
                (getInt(b, at).toLong() and 0xFFFFFFFFL shl 32) or (getInt(b, at + 4).toLong() and 0xFFFFFFFFL)
        }
    }

    companion object {
        /** Sentido canónico de un envío, que ambos extremos calculan igual (como `MailboxLabel`). */
        fun directionOf(sender: String, recipient: String): Int = if (sender < recipient) 0 else 1

        /**
         * ¿Estos bytes **parecen** un sobre de ratchet? Es solo una pista para decidir en qué
         * orden intentar v2 y v1: un ciphertext v1 son bytes arbitrarios y podría empezar igual.
         * Quien decide de verdad es el AEAD.
         */
        fun looksLikeRatchet(bytes: ByteArray): Boolean =
            bytes.size > HEADER_BYTES && bytes[0] == WIRE_VERSION

        /**
         * Tope de R1: cuánto puede ir por delante de nuestro reloj un linaje que se adopta. Basta
         * para el desfase de relojes con hora automática, y acota lo que dura un secuestro por
         * linaje forjado una vez el atacante deja de intervenir (ver [relayLineage]).
         */
        const val LINEAGE_MAX_AHEAD_MS = 10 * 60 * 1000L

        /** R1: ¿un linaje [lineage] cabe en el tope a la hora [now]? */
        fun adoptable(lineage: Long, now: Long): Boolean = lineage <= now + LINEAGE_MAX_AHEAD_MS

        /**
         * R2: linaje de un relevo por encima de [headerLineage], o null si no cabe en el tope. Es el
         * máximo de la hora y la cabecera más uno: así lo adopta quien escribe en [headerLineage],
         * aunque nuestro reloj vaya atrasado (W-6). Si el atacante puso su linaje justo en el tope,
         * no cabe y hay que esperar a que el reloj avance: como mucho [LINEAGE_MAX_AHEAD_MS].
         */
        fun relayLineage(headerLineage: Long, now: Long): Long? {
            if (headerLineage == Long.MAX_VALUE) return null
            val candidate = maxOf(now, headerLineage + 1)
            return candidate.takeIf { adoptable(it, now) }
        }

        /**
         * R2: ¿una cabecera que no abre dice que el otro está en una sesión que no tenemos? O un
         * linaje mayor, o el nuestro en una época posterior a la nuestra. El segundo caso es una
         * sesión **hermana** con el mismo linaje: un sobre legítimo de nuestra época siguiente abre,
         * y los atrasados traen una época menor, así que solo queda esa explicación. Sin él, dos
         * sesiones con el mismo linaje se atascaban para siempre (`RatchetPropertyTest`, 506).
         */
        fun peerIsAhead(claimedLineage: Long, claimedEpoch: Int, current: RatchetState): Boolean =
            claimedLineage > current.lineage || (claimedLineage == current.lineage && claimedEpoch > current.epoch)

        /** ¿Es un sobre de la época 0 (de cualquier linaje)? Lo lee de la cabecera. */
        fun isEpochZero(wire: ByteArray): Boolean = Header.decode(wire)?.epoch == 0

        /** Versión del sobre de transporte: 1 era `nonce(12) ‖ ct+tag` sin cabecera. */
        const val WIRE_VERSION: Byte = 0x02

        /** `versión(1) ‖ flags(1) ‖ linaje(8) ‖ época(4) ‖ N(4) ‖ PN(4) ‖ pub(32) ‖ siguiente(32)`. */
        const val HEADER_BYTES = 86

        /**
         * Bit 0 de los flags: el texto en claro va **relleno por tramos** (ver [Padding]).
         *
         * Va en la cabecera y no en el texto cifrado porque hay que saberlo **antes** de
         * interpretar lo que salga del AEAD; y como la cabecera entera es el AAD, el bit está
         * autenticado sin costar un byte más.
         */
        const val FLAG_PADDED = 0x01

        /**
         * Bits 1 y 2 (protocolo v4, [docs/DISENO-ratchet.md] §1.12): la propuesta de este sobre es
         * v4, y la época de este sobre usa derivaciones v4. Van en el AAD, como el del relleno, así
         * que nadie sin la clave puede cambiarlos. **Nunca se ponen hacia un cliente v3**: los
         * ignoraría al recibir y derivaría con el KDF viejo.
         */
        const val FLAG_NEXT_V4 = 0x02
        const val FLAG_EPOCH_V4 = 0x04

        /** Tope de claves derivadas de golpe para cubrir un hueco (anti-abuso, §1.5). */
        const val MAX_SKIP = 1000

        /** Tope de claves saltadas guardadas: estas de época ≥ 1, y otras tantas de la 0. */
        const val MAX_SKIPPED_KEYS = 2000

        /**
         * Cadenas de recepción retiradas de época ≥ 1 que se conservan, durante [LATE_TTL_MS]. La época
         * avanza con cada mensaje recibido, así que 256 son unas 128 idas y vueltas. Hasta el 23 dic 2026
         * eran 3, y un sobre que esperara en el buzón mientras se hablaba por directo se perdía a la
         * segunda (E-8). Cada una ocupa 64 bytes del estado, que se reescribe con cada mensaje: 16 KB.
         *
         * No reabren nada de lo ya recibido (la cadena va por delante), solo lo que no llegó.
         */
        const val MAX_PAST_CHAINS = 256

        /** Las de la época 0, con cupo propio. Pocas: se rederivan de S. */
        const val MAX_PAST_ZERO = 3

        /** Sesiones aparcadas que se conservan (E-7). */
        const val MAX_SUSPENDED = 8

        /**
         * Cuánto se guarda lo que solo sirve para abrir lo que llega tarde (sesiones aparcadas y cadenas
         * retiradas): los 7 días que un sobre vive en el buzón, y uno más.
         */
        const val LATE_TTL_MS = 8 * 24 * 60 * 60 * 1000L

        /** Sin que nadie escriba en nuestra sesión, cuánto se espera antes de bajar al linaje del otro. */
        const val UNANSWERED_MS = 5 * 60 * 1000L

        private const val INFO_PREFIX = "krypta-rtc-"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val HMAC_SHA256 = "HmacSHA256"
        private const val KEY_BYTES = 32
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128

        /** Lo que añade el tag de GCM a cada sobre. */
        internal const val TAG_BYTES = TAG_BITS / 8
        private const val ZERO_BYTE: Byte = 0
        private const val MESSAGE_KEY_SEED: Byte = 0x01
        private const val CHAIN_KEY_SEED: Byte = 0x02
    }
}
