package chat.neto.krypta.p2p

import chat.neto.krypta.core.KeyExchange
import chat.neto.krypta.core.model.Contact
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [RatchetSessions]: la persistencia del ratchet y, sobre todo, **su atomicidad**. Lo que se
 * prueba aquí no es la criptografía (eso es `RatchetTest`) sino que nunca pueda quedar guardado
 * el avance del ratchet sin el mensaje que lo provocó — porque entonces la reentrega del buzón
 * sería indescifrable y el mensaje se perdería para siempre.
 */
class RatchetSessionsTest {

    private val alice = "12D3KooWAaaa"
    private val bob = "12D3KooWBbbb"
    private val secret = ByteArray(32) { (it * 3 + 5).toByte() }

    /** Un extremo con su propio almacén, para simular dos móviles en el mismo test. */
    private class Endpoint(me: String, peer: String, secret: ByteArray) {
        val store = FakeRatchetStore()
        val sessions = testSessions(
            keyExchange = object : KeyExchange {
                override fun localPeerId() = me
                override fun sharedSecretWith(peerId: String) = secret
                override fun forget(peerId: String) = Unit
                override fun identityStorage() = chat.neto.krypta.core.IdentityStorage(wrapped = true)
            },
            store = store,
        )
        val contact = Contact(
            id = peer, displayName = peer, peerId = peer,
            publicKey = ByteArray(0), sharedSecret = secret,
        )
    }

    private fun endpoints() = Endpoint(alice, bob, secret) to Endpoint(bob, alice, secret)

    @Test
    fun `el estado sobrevive entre llamadas y la conversacion avanza`() = runTest {
        val (a, b) = endpoints()
        val entregados = mutableListOf<String>()

        repeat(3) { i ->
            val wire = a.sessions.send(a.contact, "hola $i".toByteArray()) { it }
            b.sessions.receive(b.contact, wire) { entregados += String(it) }
            val vuelta = b.sessions.send(b.contact, "eco $i".toByteArray()) { it }
            a.sessions.receive(a.contact, vuelta) { entregados += String(it) }
        }

        assertEquals(listOf("hola 0", "eco 0", "hola 1", "eco 1", "hola 2", "eco 2"), entregados)
        // Y el estado guardado ha ido avanzando de época, no repitiéndose.
        val estado = RatchetState.decode(b.store.sessions.getValue(b.contact.id))
        assertTrue("debería haber salido de la época 0", estado.epoch > 0)
    }

    @Test
    fun `una reentrega del buzon se reconoce en vez de parecer basura`() = runTest {
        val (a, b) = endpoints()
        val wire = a.sessions.send(a.contact, "una vez".toByteArray()) { it }

        val primera = b.sessions.receive(b.contact, wire) { String(it) }
        assertEquals(RatchetSessions.Received.Opened("una vez"), primera)

        var reentregado = false
        val segunda = b.sessions.receive(b.contact, wire) { reentregado = true }
        assertEquals(RatchetSessions.Received.Duplicate, segunda)
        assertTrue("el mensaje duplicado no debe volver a persistirse", !reentregado)
    }

    @Test
    fun `si el guardado del mensaje falla, el ratchet no avanza y el mensaje se puede reintentar`() = runTest {
        val (a, b) = endpoints()
        val wire = a.sessions.send(a.contact, "importante".toByteArray()) { it }

        // Primer intento: el proceso se cae al persistir (disco lleno, muerte del proceso…).
        assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking {
                b.sessions.receive(b.contact, wire) { error("el proceso se muere aquí") }
            }
        }
        // Nada quedó escrito: ni el estado ni la huella del visto.
        assertNull(b.store.sessions[b.contact.id])
        assertTrue(b.store.seen.isEmpty())

        // Y por eso la reentrega del buzón sigue siendo legible. Ese es todo el punto.
        val segunda = b.sessions.receive(b.contact, wire) { String(it) }
        assertEquals(RatchetSessions.Received.Opened("importante"), segunda)
    }

    @Test
    fun `un estado ilegible reengancha la conversacion en vez de romperla`() = runTest {
        val (a, b) = endpoints()
        val wire = a.sessions.send(a.contact, "antes".toByteArray()) { it }
        b.sessions.receive(b.contact, wire) { String(it) }
        val anterior = b.store.sessions.getValue(b.contact.id)

        // Un blob corrupto (o de una versión futura del formato) no puede dejar mudo al contacto.
        b.store.sessions[b.contact.id] = byteArrayOf(0x7F, 0x00, 0x01)
        val despues = b.sessions.send(b.contact, "sigo aquí".toByteArray()) { it }
        assertEquals(
            RatchetSessions.Received.Opened("sigo aquí"),
            a.sessions.receive(a.contact, despues) { String(it) },
        )
        assertNotEquals(anterior.toList(), b.store.sessions.getValue(b.contact.id).toList())
    }

    /**
     * **H-0** de `docs/REVISION-protocolo-2026-09-14.md`. Cargar el estado, cifrar y guardar el
     * avanzado son tres pasos, y **leer el estado suspende** (en Room es una consulta). Si dos
     * operaciones sobre la misma conversación se cruzan en esa ventana —el acuse de lectura al
     * abrir un chat mientras el buzón entrega, dos trozos de archivo, un reengache lanzado—, las
     * dos parten del mismo estado y cifran con **la misma clave de mensaje y el mismo nonce de
     * AES-GCM**, que es la forma clásica de romper del todo un cifrado autenticado.
     */
    @Test
    fun `envios simultaneos a la misma conversacion no repiten clave de mensaje`() = runTest {
        val interno = FakeRatchetStore()
        val lento = object : chat.neto.krypta.core.RatchetStore by interno {
            override suspend fun load(conversationId: String): ByteArray? {
                // Como Room: la consulta ya ha leído cuando la corrutina se reanuda, así que la
                // ventana está entre leer y guardar, que es donde se cuela la otra operación.
                val leido = interno.load(conversationId)
                kotlinx.coroutines.yield()
                return leido
            }
        }
        val sessions = RatchetSessions(
            ratchet = Ratchet(JdkCurve25519()),
            store = lento,
            transactions = RollbackTransactionRunner(interno),
            keyExchange = object : KeyExchange {
                override fun localPeerId() = alice
                override fun sharedSecretWith(peerId: String) = secret
                override fun forget(peerId: String) = Unit
                override fun identityStorage() = chat.neto.krypta.core.IdentityStorage(wrapped = true)
            },
            contacts = EverybodyKnown,
        )
        val contact = Contact(id = bob, displayName = bob, peerId = bob, publicKey = ByteArray(0), sharedSecret = secret)
        // Sesión ya existente: lo que se prueba es el cerrojo, no el arranque.
        sessions.send(contact, "primero".toByteArray()) { it }

        val wires = mutableListOf<ByteArray>()
        kotlinx.coroutines.coroutineScope {
            repeat(8) { i ->
                launch { wires += sessions.send(contact, "simultáneo $i".toByteArray()) { it } }
            }
        }

        val ternas = wires.map { w -> Ratchet.Header.decode(w)!!.let { Triple(it.lineage, it.epoch, it.n) } }
        assertEquals(
            "cada mensaje necesita su propia clave y su propio nonce; salieron: $ternas",
            ternas.size,
            ternas.toSet().size,
        )
    }

    /**
     * La otra cara del mismo cerrojo: una **recepción** que se cruza con un envío puede guardar
     * su estado encima del del envío y **devolver el contador de envío hacia atrás**, con lo que
     * el mensaje siguiente repetiría la clave del que acaba de salir.
     */
    @Test
    fun `una recepcion que se cruza con un envio no hace retroceder el contador`() = runTest {
        val (a, b) = endpoints()
        // B necesita algo que recibir por una cadena ya retirada (no avanza de época al abrirlo):
        // A manda dos, B abre el segundo y avanza; el primero llega tarde, cruzado con un envío.
        val tarde = a.sessions.send(a.contact, "uno".toByteArray()) { it }
        val pronto = a.sessions.send(a.contact, "dos".toByteArray()) { it }
        b.sessions.receive(b.contact, pronto) { }

        val lentoB = object : chat.neto.krypta.core.RatchetStore by b.store {
            override suspend fun load(conversationId: String): ByteArray? {
                val leido = b.store.load(conversationId)
                kotlinx.coroutines.yield()
                return leido
            }
        }
        val sesionesB = RatchetSessions(
            ratchet = Ratchet(JdkCurve25519()),
            store = lentoB,
            transactions = RollbackTransactionRunner(b.store),
            keyExchange = object : KeyExchange {
                override fun localPeerId() = bob
                override fun sharedSecretWith(peerId: String) = secret
                override fun forget(peerId: String) = Unit
                override fun identityStorage() = chat.neto.krypta.core.IdentityStorage(wrapped = true)
            },
            contacts = EverybodyKnown,
        )

        val enviados = mutableListOf<ByteArray>()
        kotlinx.coroutines.coroutineScope {
            launch { enviados += sesionesB.send(b.contact, "cruzado".toByteArray()) { it } }
            launch { sesionesB.receive(b.contact, tarde) { } }
        }
        enviados += sesionesB.send(b.contact, "siguiente".toByteArray()) { it }

        val ternas = enviados.map { w -> Ratchet.Header.decode(w)!!.let { Triple(it.lineage, it.epoch, it.n) } }
        assertEquals("salieron: $ternas", ternas.size, ternas.toSet().size)
    }

    /**
     * Olvidar borra el estado y las huellas, **menos las de la época 0** (E-12): esa época se
     * rederiva de S, que no cambia al volver a añadir al contacto. Lo que queda no dice de quién era.
     */
    @Test
    fun `olvidar la sesion conserva solo las huellas de la epoca 0, sin decir de quien`() = runTest {
        val (a, b) = endpoints()
        val cero = a.sessions.send(a.contact, "época 0".toByteArray()) { it }
        b.sessions.receive(b.contact, cero) { }
        a.sessions.receive(a.contact, b.sessions.send(b.contact, "vuelta".toByteArray()) { it }) { }
        val uno = a.sessions.send(a.contact, "época posterior".toByteArray()) { it }
        b.sessions.receive(b.contact, uno) { }
        assertTrue(!Ratchet.isEpochZero(uno))

        b.sessions.forget(b.contact)

        assertTrue("el estado se va", b.store.sessions.isEmpty())
        assertEquals("solo queda la de la época 0", 1, b.store.seen.size)
        assertTrue("y no nombra al contacto", b.store.seen.none { it.first == b.contact.id })
        assertEquals(
            RatchetSessions.Received.Duplicate,
            b.sessions.receive(b.contact, cero) { error("no debe volver a guardarse") },
        )
    }

    /**
     * P7 con borrados por medio: en secuencias al azar de envíos, entregas desordenadas,
     * repeticiones y olvidos, ningún sobre se guarda dos veces.
     */
    @Test
    fun `ningun sobre se entrega dos veces aunque se borre y se vuelva a anadir al contacto`() = runTest {
        var repetidos = 0
        var olvidos = 0
        for (seed in 0 until 60) {
            val rnd = kotlin.random.Random(seed)
            val (a, b) = endpoints()
            val wires = mutableListOf<Pair<Boolean, ByteArray>>() // (¿lo manda A?, bytes)
            val entregas = mutableMapOf<Int, Int>()
            repeat(80) { paso ->
                val deA = rnd.nextBoolean()
                val quien = if (deA) a else b
                when (rnd.nextInt(10)) {
                    in 0..3 -> wires += deA to quien.sessions.send(quien.contact, "m$paso".toByteArray(), v4 = true) { it }
                    in 4..8 -> if (wires.isNotEmpty()) {
                        val i = rnd.nextInt(wires.size)
                        val destino = if (wires[i].first) b else a
                        if ((entregas[i] ?: 0) > 0) repetidos++
                        try {
                            destino.sessions.receive(destino.contact, wires[i].second, v4 = true) {
                                entregas.merge(i, 1, Int::plus)
                            }
                        } catch (_: RatchetException) {
                            // No abrir es legítimo; abrir dos veces, no.
                        }
                    }
                    else -> { quien.sessions.forget(quien.contact); olvidos++ }
                }
            }
            val dobles = entregas.filterValues { it > 1 }.keys.map { i ->
                Ratchet.Header.decode(wires[i].second)!!.let { "sobre $i (época ${it.epoch})" }
            }
            assertTrue("semilla $seed: entregados más de una vez: $dobles", dobles.isEmpty())
        }
        assertTrue("el sorteo tiene que ejercitar el caso", repetidos > 100 && olvidos > 100)
    }

    /**
     * Las huellas de la época 0 quedan marcadas como permanentes y las de épocas posteriores no
     * (A-05 de la auditoría interna del 11 oct 2026). La poda que las respeta la prueba
     * `RatchetSeenPruneSqlTest` en `:data`.
     */
    @Test
    fun `las huellas de la epoca 0 son permanentes y las demas no`() = runTest {
        val (a, b) = endpoints()
        val primero = a.sessions.send(a.contact, "en la época 0".toByteArray()) { it }
        b.sessions.receive(b.contact, primero) { }
        val vuelta = b.sessions.send(b.contact, "ya en la 1".toByteArray()) { it }
        a.sessions.receive(a.contact, vuelta) { }
        val tercero = a.sessions.send(a.contact, "más allá".toByteArray()) { it }
        b.sessions.receive(b.contact, tercero) { }

        assertTrue(Ratchet.isEpochZero(primero))
        assertTrue(!Ratchet.isEpochZero(tercero))
        assertEquals("solo la del primer mensaje", 1, b.store.permanent.size)
        assertEquals(2, b.store.seen.size)
    }

    /**
     * Dos sesiones **hermanas** (mismo linaje, propuestas distintas) en la **misma** época: A formó la
     * época 1 con la primera sesión de B, B perdió el estado, volvió a caer en ese linaje y la formó
     * con el primer sobre de A. Ninguno ve al otro «por delante», así que sin relevo no salían nunca.
     */
    @Test
    fun `dos hermanas en la misma epoca tambien se desatascan`() = runTest {
        val (a, b) = endpoints()
        val r = Ratchet(JdkCurve25519())
        val linaje = 1_000_000L
        val a0 = r.initial(secret, alice, bob, linaje, v4 = true)
        val b0 = r.initial(secret, bob, alice, linaje, v4 = true)
        val deA = r.encrypt(a0, "de A".toByteArray(), v4 = true)
        val deB = r.encrypt(b0, "de B".toByteArray(), v4 = true)
        a.store.sessions[a.contact.id] = r.decrypt(deA.state, secret, deB.ciphertext, v4 = true).state.encode()
        val b1 = r.initial(secret, bob, alice, linaje, v4 = true)
        b.store.sessions[b.contact.id] = r.decrypt(b1, secret, deA.ciphertext, v4 = true).state.encode()

        var ab = false
        var ba = false
        for (ronda in 0 until 4) {
            ab = intento(a, b, "a$ronda"); ba = intento(b, a, "b$ronda")
            if (ab && ba) break
        }
        assertTrue("las dos sesiones siguen atascadas (A→B=$ab, B→A=$ba)", ab && ba)
    }

    /** Un envío con lo que haría la app: si no abre, relevo. Devuelve si se leyó. */
    private suspend fun intento(de: Endpoint, a: Endpoint, texto: String): Boolean {
        val wire = de.sessions.send(de.contact, texto.toByteArray(), v4 = true) { it }
        return try {
            a.sessions.receive(a.contact, wire, v4 = true) { }
            true
        } catch (_: RatchetException) {
            a.sessions.relay(a.contact, wire, v4 = true)
            false
        }
    }
}
