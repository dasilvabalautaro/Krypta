package chat.neto.krypta.p2p

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * El ratchet por épocas ([docs/DISENO-ratchet.md] §1). Los casos que importan no son el ida y
 * vuelta feliz sino los que rompen a los ratchets: los dos hablan a la vez, el desorden, el
 * cambio de época a mitad de vuelo, el duplicado del buzón y la pérdida de estado.
 */
class RatchetTest {

    private val ratchet = Ratchet(JdkCurve25519())
    private val secret = ByteArray(32) { (it * 7 + 1).toByte() }

    // PeerID reales solo en la forma: lo único que importa es su orden canónico.
    private val alice = "12D3KooWAaaa"
    private val bob = "12D3KooWBbbb"

    private fun sessions(lineage: Long = 1_000L): Pair<RatchetState, RatchetState> =
        ratchet.initial(secret, alice, bob, lineage) to ratchet.initial(secret, bob, alice, lineage)

    @Test
    fun `un mensaje de la epoca 0 va y vuelve`() {
        var (a, b) = sessions()
        val sealed = ratchet.encrypt(a, "hola".toByteArray())
        a = sealed.state
        val opened = ratchet.decrypt(b, secret, sealed.ciphertext)
        b = opened.state
        assertEquals("hola", String(opened.plaintext))
        assertTrue(Ratchet.looksLikeRatchet(sealed.ciphertext))
    }

    @Test
    fun `una ida y vuelta saca la conversacion de la epoca 0`() {
        var (a, b) = sessions()
        // La época 0 es derivable del secreto compartido: no tiene PFS, y por eso importa salir.
        assertEquals(0, a.epoch)

        val m1 = ratchet.encrypt(a, "uno".toByteArray()); a = m1.state
        b = ratchet.decrypt(b, secret, m1.ciphertext).state
        // Con la propuesta de A en la mano, B ya tiene las dos públicas de la época 1.
        assertEquals(1, b.epoch)

        val m2 = ratchet.encrypt(b, "dos".toByteArray()); b = m2.state
        val back = ratchet.decrypt(a, secret, m2.ciphertext); a = back.state
        assertEquals("dos", String(back.plaintext))

        // A sube dos de golpe: entra en la 1 con la pública que trae la cabecera y de ahí a la 2
        // con la propuesta que viene en el mismo mensaje. Es decir, **la época avanza por mensaje
        // recibido, no por turno de conversación** — cada mensaje trae una propuesta nueva y se
        // consume en el acto. Cuesta un X25519 por mensaje recibido y da un ratchet DH por
        // mensaje, que es más de lo que pedía el diseño, no menos.
        assertEquals(2, a.epoch)

        // Y nunca se separan más de una época: para avanzar hace falta una propuesta del otro, y
        // cada mensaje suyo trae exactamente una. De ahí que `decrypt` solo tenga que saber
        // alcanzar `epoch + 1`.
        assertTrue(kotlin.math.abs(a.epoch - b.epoch) <= 1)

        val m3 = ratchet.encrypt(a, "tres".toByteArray()); a = m3.state
        b = ratchet.decrypt(b, secret, m3.ciphertext).state
        assertTrue(b.epoch > 1)
        assertTrue(kotlin.math.abs(a.epoch - b.epoch) <= 1)
    }

    /**
     * Dos móviles que se añaden crean su sesión cada uno por su lado, con linajes distintos
     * por milisegundos. El que recibe primero tiene un linaje **mayor** que el del sobre: lo
     * abre por `openOld` (la época 0 de cualquier linaje es derivable) pero **no** adopta el
     * linaje menor ni consume la propuesta que venía, así que su primer mensaje sale en la
     * época 0 de su propio linaje, sin secreto hacia adelante, hasta que el otro responda.
     *
     * Se probó a adoptarlo cuando la sesión aún no había cifrado nada (12 sep 2026) y la prueba
     * de propiedades lo tumbó (semilla 102): tras una reinstalación la sesión también está
     * «virgen», y adoptar un linaje viejo del otro reutiliza ternas (linaje, época, N) que esta
     * identidad ya gastó antes de perder el estado. Los linajes tienen que ser monótonos por
     * identidad; este test fija que lo siguen siendo, y de paso documenta el coste.
     */
    @Test
    fun `una sesion nueva con linaje mayor abre el sobre pero no adopta el linaje menor`() {
        var a = ratchet.initial(secret, alice, bob, lineage = 1_000L)
        var b = ratchet.initial(secret, bob, alice, lineage = 2_000L) // nació después

        val m1 = ratchet.encrypt(a, "uno".toByteArray()); a = m1.state
        val en = ratchet.decrypt(b, secret, m1.ciphertext); b = en.state
        assertEquals("uno", String(en.plaintext))
        assertEquals("un linaje menor no se adopta nunca (monotonía por identidad)", 2_000L, b.lineage)
        assertEquals("y sin adoptarlo no hay con qué avanzar: sigue en la época 0", 0, b.epoch)

        // Coste: lo primero que escribe B va en la época 0 de su linaje. A lo adopta (es mayor)
        // y a partir de la respuesta de A los dos tienen material efímero.
        val m2 = ratchet.encrypt(b, "dos".toByteArray()); b = m2.state
        assertEquals(0, Ratchet.Header.decode(m2.ciphertext)!!.epoch)
        val back = ratchet.decrypt(a, secret, m2.ciphertext); a = back.state
        assertEquals("dos", String(back.plaintext))
        assertEquals(2_000L, a.lineage)
        assertEquals(1, a.epoch)
        val m3 = ratchet.encrypt(a, "tres".toByteArray()); a = m3.state
        b = ratchet.decrypt(b, secret, m3.ciphertext).state
        assertEquals(2, b.epoch)
    }

    /**
     * **Limitación conocida, fijada a propósito** (H-4 de `docs/REVISION-protocolo-2026-09-14.md`).
     * Quien tenga el secreto compartido —o sea, **cualquiera de las dos identidades**— puede
     * secuestrar la sesión con un solo sobre: uno de época 0 con un linaje mayor que el vigente.
     * El receptor lo adopta (es la misma regla que recupera una pérdida de estado, §1.6), avanza
     * con la propuesta que venía dentro, y todo lo que escriba desde ahí va con material que el
     * atacante conoce. Y **no hay vuelta atrás**: el extremo legítimo nunca crea un linaje mayor
     * que uno forjado muy alto, así que queda fuera hasta que alguien borre la sesión.
     *
     * No contradice lo que el diseño promete («forjar uno nuevo exige `S`, y quien tiene `S` ya
     * tiene la identidad»), pero sí lo que se suele entender por recuperación tras un compromiso:
     * con **un** sobre, el atacante activo pasa a leer en pasivo.
     *
     * **Desde el 11 oct 2026** (`docs/DISENO-ratchet.md` §1.13) el linaje forjado tiene que caber en
     * el tope (R1, «ahora + 10 min»): por eso aquí es `ahora + 5 min` y no `Long.MAX_VALUE / 2`, que
     * ya no se adopta (test de abajo). Dentro del tope el secuestro **en esta capa** sigue igual: lo
     * que lo deshace es el relevo (R2), que vive en `RatchetSessions`/`ChatService` y tiene sus
     * propios tests.
     */
    @Test
    fun `con el secreto compartido un linaje forjado dentro del tope secuestra la sesion hasta un relevo`() {
        var (a, b) = sessions()
        repeat(2) {
            val m = ratchet.encrypt(a, "a".toByteArray()); a = m.state
            b = ratchet.decrypt(b, secret, m.ciphertext).state
            val r = ratchet.encrypt(b, "b".toByteArray()); b = r.state
            a = ratchet.decrypt(a, secret, r.ciphertext).state
        }
        assertTrue("la sesión legítima debía ir ya por varias épocas", b.epoch >= 2)

        // El atacante solo tiene S (p. ej. la identidad de Alice sacada de un .krbk con su frase).
        val forjadoLinaje = System.currentTimeMillis() + 5 * 60 * 1000L
        var mallory = ratchet.initial(secret, alice, bob, lineage = forjadoLinaje)
        val forjado = ratchet.encrypt(mallory, "soy Alice".toByteArray()); mallory = forjado.state
        val abierto = ratchet.decrypt(b, secret, forjado.ciphertext); b = abierto.state
        assertEquals("soy Alice", String(abierto.plaintext))
        assertEquals("Bob adopta el linaje forjado", forjadoLinaje, b.lineage)

        // Lo que Bob escriba desde ahora lo lee el atacante, sin volver a intervenir...
        val deBob = ratchet.encrypt(b, "secreto".toByteArray()); b = deBob.state
        assertEquals("secreto", String(ratchet.decrypt(mallory, secret, deBob.ciphertext).plaintext))

        // ...Alice, la de verdad, no lo lee...
        assertThrows(RatchetException::class.java) { ratchet.decrypt(a, secret, deBob.ciphertext) }
        // ...y lo que Alice escribe en la sesión de antes Bob sí lo abre (desde el 23 dic 2026, E-7:
        // la sesión que dejó queda aparcada), pero no por eso sale de la del atacante.
        val deAlice = ratchet.encrypt(a, "¿sigues ahí?".toByteArray()); a = deAlice.state
        val rezagado = ratchet.decrypt(b, secret, deAlice.ciphertext); b = rezagado.state
        assertEquals("¿sigues ahí?", String(rezagado.plaintext))
        assertEquals("sigue en el linaje forjado", forjadoLinaje, b.lineage)

        // Y aunque Alice pierda el estado y empiece de cero, su linaje (la hora) no alcanza al
        // forjado: Bob abre su época 0 —derivable— pero no lo adopta, y sigue en el del atacante.
        val aliceDeCero = ratchet.initial(secret, alice, bob, lineage = System.currentTimeMillis())
        val reintento = ratchet.encrypt(aliceDeCero, "empiezo de cero".toByteArray())
        b = ratchet.decrypt(b, secret, reintento.ciphertext).state
        assertEquals("sin relevo, Bob sigue en el linaje forjado", forjadoLinaje, b.lineage)

        // El relevo (R2): Alice ve sobres de Bob en un linaje mayor que no abre y crea una sesión
        // por encima. Bob la adopta, porque cabe en su tope, y vuelve a hablar con la Alice de verdad.
        val relevo = requireNotNull(Ratchet.relayLineage(forjadoLinaje, System.currentTimeMillis()))
        var aliceRelevo = ratchet.restart(a, secret, relevo)
        val tras = ratchet.encrypt(aliceRelevo, "soy yo de verdad".toByteArray()); aliceRelevo = tras.state
        b = ratchet.decrypt(b, secret, tras.ciphertext).state
        assertEquals("con el relevo, Bob vuelve a una sesión de Alice", relevo, b.lineage)
        val respuesta = ratchet.encrypt(b, "te leo".toByteArray()); b = respuesta.state
        assertEquals("te leo", String(ratchet.decrypt(aliceRelevo, secret, respuesta.ciphertext).plaintext))
        assertThrows(
            "y el atacante, que no está en esa sesión, ya no lee a Bob",
            RatchetException::class.java,
        ) { ratchet.decrypt(mallory, secret, respuesta.ciphertext) }
    }

    /**
     * R1: un linaje por encima de «ahora + tope» no se adopta. Era la forma de dejar la sesión en
     * manos del atacante para siempre (A-03 de la auditoría interna del 11 oct 2026): ningún reloj
     * alcanza `Long.MAX_VALUE / 2`. Su época 0 se sigue abriendo —quien tiene S puede escribir como
     * el otro, W-3—, pero Bob se queda en su sesión.
     */
    @Test
    fun `un linaje por encima del tope no se adopta`() {
        var (a, b) = sessions()
        val m = ratchet.encrypt(a, "a".toByteArray()); a = m.state
        b = ratchet.decrypt(b, secret, m.ciphertext).state
        val antes = b.lineage

        val mallory = ratchet.initial(secret, alice, bob, lineage = Long.MAX_VALUE / 2)
        val forjado = ratchet.encrypt(mallory, "soy Alice".toByteArray())
        val abierto = ratchet.decrypt(b, secret, forjado.ciphertext); b = abierto.state
        assertEquals("se abre (W-3)", "soy Alice", String(abierto.plaintext))
        assertEquals("pero no se adopta", antes, b.lineage)
        assertTrue(Ratchet.relayLineage(Long.MAX_VALUE, System.currentTimeMillis()) == null)
    }

    /**
     * **Limitación conocida, fijada a propósito** (W-6 de `docs/ESPECIFICACION-protocolo.md`). La
     * monotonía del linaje la da el reloj. Si B pierde el estado (reinstala e importa su `.krbk`, o
     * el estado no se puede leer) y su reloj va **por detrás del linaje vigente** de la pareja, su
     * sesión nueva nace con un linaje menor, y entonces:
     *
     * - lo que escribe B **llega**, porque la época 0 de cualquier linaje es derivable, pero A no
     *   adopta un linaje menor y B **no sale nunca de la época 0**: sin secreto hacia adelante;
     * - lo que escribe A **se pierde**: va en una época > 0 del linaje vigente, que B ya no tiene;
     * - y **no se arregla solo** cuando el reloj de B alcanza la hora buena, porque el linaje de
     *   una sesión se fija al crearla. Lo arregla que **A** arranque un linaje nuevo (borrar y
     *   volver a añadir el contacto), o que lo haga B con el reloj ya bien.
     *
     * El caso realista no es un reloj que retrocede en marcha, sino restaurar con una fecha mal
     * puesta, o que el linaje vigente lo creara un móvil con el reloj adelantado. Repetir claves,
     * en cambio, exigiría crear un linaje en el mismo milisegundo que uno anterior. Si algún cambio
     * lo cierra, este test tiene que cambiar con él.
     */
    @Test
    fun `tras perder el estado con el reloj atrasado un sentido queda roto y no se arregla solo`() {
        var (a, b) = sessions(lineage = 5_000L)
        repeat(2) {
            val m = ratchet.encrypt(a, "a".toByteArray()); a = m.state
            b = ratchet.decrypt(b, secret, m.ciphertext).state
            val r = ratchet.encrypt(b, "b".toByteArray()); b = r.state
            a = ratchet.decrypt(a, secret, r.ciphertext).state
        }
        assertTrue("la sesión debía ir ya por varias épocas", a.epoch >= 2)

        // B pierde el estado y su reloj marca una hora anterior al linaje vigente.
        b = ratchet.initial(secret, bob, alice, lineage = 3_000L)

        repeat(3) {
            // B → A llega, siempre en la época 0 de su linaje, y A no lo adopta.
            val deB = ratchet.encrypt(b, "he vuelto".toByteArray()); b = deB.state
            assertEquals(0, Ratchet.Header.decode(deB.ciphertext)!!.epoch)
            val enA = ratchet.decrypt(a, secret, deB.ciphertext); a = enA.state
            assertEquals("he vuelto", String(enA.plaintext))
            assertEquals("A no adopta un linaje menor", 5_000L, a.lineage)

            // A → B no se abre, y el estado de B no se mueve.
            val deA = ratchet.encrypt(a, "¿me lees?".toByteArray()); a = deA.state
            assertThrows(RatchetException::class.java) { ratchet.decrypt(b, secret, deA.ciphertext) }
            assertEquals(3_000L, b.lineage)
        }

        // Lo arregla un linaje nuevo de A, que es mayor: B lo adopta.
        a = ratchet.initial(secret, alice, bob, lineage = 6_000L)
        val nuevo = ratchet.encrypt(a, "de nuevo".toByteArray()); a = nuevo.state
        val enB = ratchet.decrypt(b, secret, nuevo.ciphertext); b = enB.state
        assertEquals("de nuevo", String(enB.plaintext))
        assertEquals(6_000L, b.lineage)
        val respuesta = ratchet.encrypt(b, "te leo".toByteArray()); b = respuesta.state
        assertEquals("te leo", String(ratchet.decrypt(a, secret, respuesta.ciphertext).plaintext))
    }

    @Test
    fun `los dos hablan a la vez sin que se rompa la sesion`() {
        var (a, b) = sessions()
        val fromA = ratchet.encrypt(a, "a1".toByteArray()); a = fromA.state
        val fromB = ratchet.encrypt(b, "b1".toByteArray()); b = fromB.state

        val atB = ratchet.decrypt(b, secret, fromA.ciphertext); b = atB.state
        val atA = ratchet.decrypt(a, secret, fromB.ciphertext); a = atA.state
        assertEquals("a1", String(atB.plaintext))
        assertEquals("b1", String(atA.plaintext))

        // Y la conversación sigue viva en los dos sentidos después del cruce.
        val fromA2 = ratchet.encrypt(a, "a2".toByteArray()); a = fromA2.state
        assertEquals("a2", String(ratchet.decrypt(b, secret, fromA2.ciphertext).plaintext))
    }

    @Test
    fun `primer contacto con linajes distintos - el mayor gana y nada se pierde`() {
        // Cada lado crea su sesión por su cuenta, así que los linajes casi nunca coinciden.
        var a = ratchet.initial(secret, alice, bob, lineage = 5_000L)
        var b = ratchet.initial(secret, bob, alice, lineage = 9_000L)

        val fromA = ratchet.encrypt(a, "hola desde el linaje viejo".toByteArray()); a = fromA.state
        val fromB = ratchet.encrypt(b, "hola desde el nuevo".toByteArray()); b = fromB.state

        // B recibe un linaje menor: lo abre derivando su época 0 al vuelo, sin adoptarlo.
        val atB = ratchet.decrypt(b, secret, fromA.ciphertext); b = atB.state
        assertEquals("hola desde el linaje viejo", String(atB.plaintext))
        assertEquals(9_000L, b.lineage)

        // A recibe un linaje mayor: lo adopta y tira el suyo.
        val atA = ratchet.decrypt(a, secret, fromB.ciphertext); a = atA.state
        assertEquals("hola desde el nuevo", String(atA.plaintext))
        assertEquals(9_000L, a.lineage)

        val next = ratchet.encrypt(a, "ya convergidos".toByteArray()); a = next.state
        assertEquals("ya convergidos", String(ratchet.decrypt(b, secret, next.ciphertext).plaintext))
    }

    @Test
    fun `mensajes desordenados dentro de una cadena`() {
        var (a, b) = sessions()
        val sent = (1..3).map { ratchet.encrypt(a, "m$it".toByteArray()).also { s -> a = s.state } }

        // Llegan 3, 1, 2 (el buzón y el envío directo no se ordenan entre sí).
        val third = ratchet.decrypt(b, secret, sent[2].ciphertext); b = third.state
        assertEquals("m3", String(third.plaintext))
        val first = ratchet.decrypt(b, secret, sent[0].ciphertext); b = first.state
        assertEquals("m1", String(first.plaintext))
        val second = ratchet.decrypt(b, secret, sent[1].ciphertext); b = second.state
        assertEquals("m2", String(second.plaintext))
    }

    @Test
    fun `un mensaje en vuelo sobrevive al cambio de epoca`() {
        var (a, b) = sessions()
        // A envía en la época 0 y ese mensaje se queda por el camino (buzón, reintento…).
        val enVuelo = ratchet.encrypt(a, "tarde pero llega".toByteArray()); a = enVuelo.state

        // Mientras tanto la conversación avanza dos épocas por el otro camino.
        val m1 = ratchet.encrypt(a, "uno".toByteArray()); a = m1.state
        b = ratchet.decrypt(b, secret, m1.ciphertext).state
        val m2 = ratchet.encrypt(b, "dos".toByteArray()); b = m2.state
        a = ratchet.decrypt(a, secret, m2.ciphertext).state
        val m3 = ratchet.encrypt(a, "tres".toByteArray()); a = m3.state
        b = ratchet.decrypt(b, secret, m3.ciphertext).state
        assertTrue(b.epoch >= 2)

        val tarde = ratchet.decrypt(b, secret, enVuelo.ciphertext)
        assertEquals("tarde pero llega", String(tarde.plaintext))
    }

    @Test
    fun `un archivo troceado cruza un cambio de epoca`() {
        var (a, b) = sessions()
        // Ráfaga de "trozos" y, a mitad, un mensaje de vuelta que hace girar la época.
        val chunks = (0 until 40).map { ratchet.encrypt(a, "trozo $it".toByteArray()).also { s -> a = s.state } }
        for (i in 0 until 20) b = ratchet.decrypt(b, secret, chunks[i].ciphertext).state

        val vuelta = ratchet.encrypt(b, "voy recibiendo".toByteArray()); b = vuelta.state
        a = ratchet.decrypt(a, secret, vuelta.ciphertext).state
        val resto = (40 until 60).map { ratchet.encrypt(a, "trozo $it".toByteArray()).also { s -> a = s.state } }

        for (i in 20 until 40) {
            val open = ratchet.decrypt(b, secret, chunks[i].ciphertext); b = open.state
            assertEquals("trozo $i", String(open.plaintext))
        }
        for ((k, chunk) in resto.withIndex()) {
            val open = ratchet.decrypt(b, secret, chunk.ciphertext); b = open.state
            assertEquals("trozo ${40 + k}", String(open.plaintext))
        }
    }

    @Test
    fun `un duplicado del buzon ya no se puede abrir - hay que deduplicar antes`() {
        var (a, b) = sessions()
        val sealed = ratchet.encrypt(a, "una vez".toByteArray()); a = sealed.state
        val opened = ratchet.decrypt(b, secret, sealed.ciphertext); b = opened.state

        // La clave del mensaje se gasta. Por eso la reentrega del buzón se descarta por hash
        // ANTES de descifrar (§4.2 del diseño): si no, una repetición legítima parecería basura.
        assertThrows(RatchetException::class.java) { ratchet.decrypt(b, secret, sealed.ciphertext) }
    }

    @Test
    fun `un hueco enorme se rechaza en vez de derivar millones de claves`() {
        var (a, b) = sessions()
        repeat(Ratchet.MAX_SKIP + 2) { a = ratchet.encrypt(a, "x".toByteArray()).state }
        val lejano = ratchet.encrypt(a, "muy lejos".toByteArray())
        assertThrows(RatchetException::class.java) { ratchet.decrypt(b, secret, lejano.ciphertext) }
    }

    @Test
    fun `tocar la cabecera rompe la autenticacion`() {
        var (a, b) = sessions()
        val sealed = ratchet.encrypt(a, "intacto".toByteArray()); a = sealed.state
        val manipulado = sealed.ciphertext.copyOf()
        manipulado[14] = (manipulado[14] + 1).toByte() // el contador N
        assertThrows(RatchetException::class.java) { ratchet.decrypt(b, secret, manipulado) }
    }

    @Test
    fun `una cabecera forjada no mueve el estado`() {
        val (a, b) = sessions()
        val sealed = ratchet.encrypt(a, "hola".toByteArray())
        val forjado = sealed.ciphertext.copyOf()
        forjado[2] = 0x7F // un linaje altísimo: pediría reiniciar la sesión
        assertThrows(RatchetException::class.java) { ratchet.decrypt(b, secret, forjado) }
        // El estado que el llamante guarda es el que devuelve decrypt, y no ha devuelto ninguno.
        assertEquals(1_000L, b.lineage)
    }

    @Test
    fun `otro secreto compartido no abre nada`() {
        val (a, _) = sessions()
        val ajeno = ratchet.initial(ByteArray(32) { 9 }, bob, alice, lineage = 1_000L)
        val sealed = ratchet.encrypt(a, "privado".toByteArray())
        assertThrows(RatchetException::class.java) { ratchet.decrypt(ajeno, ByteArray(32) { 9 }, sealed.ciphertext) }
    }

    @Test
    fun `perder el estado no rompe la conversacion para siempre`() {
        var (a, b) = sessions()
        val m1 = ratchet.encrypt(a, "antes".toByteArray()); a = m1.state
        b = ratchet.decrypt(b, secret, m1.ciphertext).state
        val m2 = ratchet.encrypt(b, "y otro".toByteArray()); b = m2.state
        a = ratchet.decrypt(a, secret, m2.ciphertext).state

        // A reinstala: estado a cero, linaje nuevo. Puede escribir sin negociar nada.
        a = ratchet.initial(secret, alice, bob, lineage = 50_000L)
        val despues = ratchet.encrypt(a, "después de reinstalar".toByteArray()); a = despues.state
        val atB = ratchet.decrypt(b, secret, despues.ciphertext); b = atB.state
        assertEquals("después de reinstalar", String(atB.plaintext))
        assertEquals(50_000L, b.lineage)

        val vuelta = ratchet.encrypt(b, "te leo".toByteArray()); b = vuelta.state
        assertEquals("te leo", String(ratchet.decrypt(a, secret, vuelta.ciphertext).plaintext))
    }

    @Test
    fun `lo viejo deja de poder abrirse cuando pasan las epocas`() {
        var (a, b) = sessions()
        // Primero salir de la época 0, que es derivable del secreto compartido y por definición
        // no tiene PFS: un mensaje suyo se puede abrir siempre, y así está documentado (§1.1).
        val arranque = ratchet.encrypt(b, "arranca".toByteArray()); b = arranque.state
        a = ratchet.decrypt(a, secret, arranque.ciphertext).state
        assertTrue(a.epoch >= 1)

        // Un mensaje que B sí recibe, y justo detrás otro que se pierde para siempre. Que el
        // perdido sea el **último** de su cadena es lo que hace la prueba honesta: si B hubiera
        // recibido alguno posterior, su clave quedaría guardada como saltada a propósito, que es
        // otra cosa distinta de que el ratchet la conserve.
        val recibido = ratchet.encrypt(a, "este llega".toByteArray()); a = recibido.state
        b = ratchet.decrypt(b, secret, recibido.ciphertext).state
        val viejo = ratchet.encrypt(a, "el pasado".toByteArray()); a = viejo.state

        // Lo recibido no se reabre ni ahora ni nunca, por muchas cadenas que se guarden.
        assertThrows(RatchetException::class.java) { ratchet.decrypt(b, secret, recibido.ciphertext) }

        // Lo que se perdió se puede abrir mientras pueda estar de camino. Después su cadena ya no está
        // en ninguna parte: ni entre las retiradas ni entre las saltadas. Esa es la forma observable del
        // secreto hacia adelante.
        repeat(5) {
            val ping = ratchet.encrypt(b, "ping".toByteArray()); b = ping.state
            a = ratchet.decrypt(a, secret, ping.ciphertext).state
            val pong = ratchet.encrypt(a, "pong".toByteArray()); a = pong.state
            b = ratchet.decrypt(b, secret, pong.ciphertext).state
        }
        assertEquals("el pasado", String(ratchet.decrypt(b, secret, viejo.ciphertext).plaintext))
        val despues = System.currentTimeMillis() + Ratchet.LATE_TTL_MS
        assertThrows(RatchetException::class.java) { ratchet.decrypt(b, secret, viejo.ciphertext, now = despues) }
        assertTrue(
            "enviar también las tira, sin esperar a recibir",
            ratchet.encrypt(b, "x".toByteArray(), now = despues).state.past.all { it.epoch == 0 },
        )
    }

    // --- E-8: lo que llega tarde (docs/AUDITORIA-2026-12-18.md) ----------------------------

    /** Una ida y vuelta entregada en orden. Devuelve los dos estados y las dos cabeceras. */
    private fun idaYVuelta(a: RatchetState, b: RatchetState, now: Long): Pair<Pair<RatchetState, RatchetState>, List<Ratchet.Header>> {
        val ping = ratchet.encrypt(b, "ping".toByteArray(), v4 = true, now = now)
        val a1 = ratchet.decrypt(a, secret, ping.ciphertext, v4 = true, now = now).state
        val pong = ratchet.encrypt(a1, "pong".toByteArray(), v4 = true, now = now)
        val b1 = ratchet.decrypt(ping.state, secret, pong.ciphertext, v4 = true, now = now).state
        return (pong.state to b1) to listOf(ping, pong).map { Ratchet.Header.decode(it.ciphertext)!! }
    }

    /** Pareja v4 fuera de la época 0, y un mensaje de A que se queda en el buzón. */
    private fun conUnoAtascado(now: Long): Triple<RatchetState, RatchetState, ByteArray> {
        var a = ratchet.initial(secret, alice, bob, lineage = now, v4 = true)
        var b = ratchet.initial(secret, bob, alice, lineage = now, v4 = true)
        repeat(2) { idaYVuelta(a, b, now).first.let { a = it.first; b = it.second } }
        val atascado = ratchet.encrypt(a, "por el buzón".toByteArray(), v4 = true, now = now)
        return Triple(atascado.state, b, atascado.ciphertext)
    }

    /**
     * La época avanza con cada mensaje recibido, así que con tres cadenas retiradas un sobre que se
     * quedara en el buzón mientras la pareja seguía hablando por directo se perdía a las dos idas y
     * vueltas, y se confirmaba.
     */
    @Test
    fun `un mensaje que se queda atras se abre aunque la conversacion siga`() {
        val now = 1_000_000L
        val (a0, b0, atascado) = conUnoAtascado(now)
        var a = a0; var b = b0
        repeat(50) { idaYVuelta(a, b, now + it).first.let { p -> a = p.first; b = p.second } }
        assertEquals("por el buzón", String(ratchet.decrypt(b, secret, atascado, v4 = true, now = now + 60_000).plaintext))
    }

    /** El tope existe y es el que dice la constante; lo que se cae es lo más antiguo. */
    @Test
    fun `las cadenas retiradas tienen tope y el estado sigue siendo pequeno`() {
        val now = 1_000_000L
        val (a0, b0, atascado) = conUnoAtascado(now)
        var a = a0; var b = b0
        repeat(Ratchet.MAX_PAST_CHAINS / 2 + 1) { idaYVuelta(a, b, now).first.let { p -> a = p.first; b = p.second } }
        assertEquals(Ratchet.MAX_PAST_CHAINS, b.past.count { it.epoch > 0 })
        assertThrows(RatchetException::class.java) { ratchet.decrypt(b, secret, atascado, v4 = true, now = now) }
        assertTrue("se reescribe con cada mensaje: ${b.encode().size} bytes", b.encode().size < 20_000)
    }

    /**
     * Un estado de antes del formato 4 no dice cuándo se retiró cada cadena. Sus cadenas siguen valiendo
     * y el plazo cuenta desde el primer uso, no desde nunca.
     */
    @Test
    fun `las cadenas de un estado de formato 3 valen y empiezan a caducar al usarlo`() {
        val now = 0x0102030405060708L
        val (_, b0, atascado) = conUnoAtascado(now)
        val b = ratchet.restart(b0, secret, lineage = now + 1, v4 = true, now = now)

        // El formato 3 es el 4 sin los 8 bytes de fecha al final de cada cadena retirada.
        val f4 = b.encode()
        val blobs = listOf(b.rootKey, b.sendChain, b.recvChain, b.myCurPub, b.nextPriv, b.nextPub, b.peerNextPub ?: ByteArray(0))
        var pos = 1 + 8 + 4 + 1 + 3 * 4 + blobs.sumOf { 4 + it.size } + 4
        val f3 = java.io.ByteArrayOutputStream().apply { write(3); write(f4, 1, pos - 1) }
        for (p in b.past) {
            val largo = 8 + 4 + (4 + p.chainKey.size) + 4 + (4 + (p.bound?.size ?: 0))
            f3.write(f4, pos, largo)
            pos += largo + 8
        }
        f3.write(f4, pos, f4.size - pos)
        val leido = RatchetState.decode(f3.toByteArray())
        assertEquals(b.past.map { it.epoch to it.n }, leido.past.map { it.epoch to it.n })
        assertEquals(b.suspended, leido.suspended)

        assertEquals("por el buzón", String(ratchet.decrypt(leido, secret, atascado, v4 = true, now = now).plaintext))
        val usado = ratchet.encrypt(leido, "x".toByteArray(), v4 = true, now = now).state
        assertTrue(usado.past.filter { it.epoch > 0 }.all { it.at == now })
        assertTrue(ratchet.encrypt(usado, "y".toByteArray(), v4 = true, now = now + Ratchet.LATE_TTL_MS).state.past.none { it.epoch > 0 })
    }

    /**
     * Por qué no se arregla con `PN`: hablando por turnos, cada lado escribe una época sí y otra no,
     * y `PN` cuenta la anterior, que está siempre vacía. No dice nada de la que importa.
     */
    @Test
    fun `hablando por turnos PN siempre vale cero`() {
        val now = 1_000_000L
        val (a0, b0, _) = conUnoAtascado(now)
        var a = a0; var b = b0
        repeat(10) { i ->
            val (estados, cabeceras) = idaYVuelta(a, b, now)
            a = estados.first; b = estados.second
            // La primera ronda aún lleva detrás la época en la que A escribió dos.
            if (i > 0) assertTrue(cabeceras.all { it.pn == 0 && it.n == 0 })
        }
    }

    /**
     * Quien tiene S manda sobres de la época 0 con huecos de mil mensajes. Sus claves saltadas no pueden
     * echar a las de una época ≥ 1, que no se rederivan de nada.
     */
    @Test
    fun `las claves saltadas de la epoca 0 no echan a las que no se pueden rederivar`() {
        val now = 1_000_000L
        val (a0, b0, saltado) = conUnoAtascado(now)
        val siguiente = ratchet.encrypt(a0, "llega antes".toByteArray(), v4 = true, now = now)
        var b = ratchet.decrypt(b0, secret, siguiente.ciphertext, v4 = true, now = now).state

        repeat(3) { i ->
            var mallory = ratchet.initial(secret, alice, bob, lineage = 10L + i, v4 = true)
            repeat(Ratchet.MAX_SKIP) { mallory = ratchet.encrypt(mallory, byteArrayOf(1), v4 = true, now = now).state }
            val hueco = ratchet.encrypt(mallory, byteArrayOf(1), v4 = true, now = now).ciphertext
            b = ratchet.decrypt(b, secret, hueco, v4 = true, now = now).state
        }
        assertEquals("por el buzón", String(ratchet.decrypt(b, secret, saltado, v4 = true, now = now).plaintext))
    }

    @Test
    fun `el estado va y vuelve de su forma serializada`() {
        var (a, b) = sessions()
        val m1 = ratchet.encrypt(a, "uno".toByteArray()); a = m1.state
        b = ratchet.decrypt(b, secret, m1.ciphertext).state
        val saltado = ratchet.encrypt(a, "se pierde".toByteArray()); a = saltado.state
        val siguiente = ratchet.encrypt(a, "llega antes".toByteArray()); a = siguiente.state
        b = ratchet.decrypt(b, secret, siguiente.ciphertext).state
        assertTrue(b.skipped.isNotEmpty())

        val revivido = RatchetState.decode(b.encode())
        assertEquals(b, revivido)
        // Y sirve para lo que existe: el mensaje que faltaba se abre con el estado resucitado.
        assertEquals("se pierde", String(ratchet.decrypt(revivido, secret, saltado.ciphertext).plaintext))
    }

    @Test
    fun `dos linajes no comparten las claves de la epoca 0`() {
        val uno = ratchet.initial(secret, alice, bob, lineage = 1L)
        val otro = ratchet.initial(secret, alice, bob, lineage = 2L)
        assertNotEquals(
            uno.sendChain.toList(),
            otro.sendChain.toList(),
        )
    }

    @Test
    fun `el sentido de la cadena es opuesto en cada extremo`() {
        val (a, b) = sessions()
        assertEquals(0, a.sendDir)
        assertEquals(1, b.sendDir)
        assertArrayEquals(a.sendChain, b.recvChain)
        assertArrayEquals(a.recvChain, b.sendChain)
    }

    /**
     * Formato 2 del estado (protocolo v4): los flags y la propuesta atada viajan, y un estado
     * guardado por una versión anterior (formato 1) se sigue leyendo, con todo eso a falso.
     */
    @Test
    fun `el estado v4 se guarda entero y uno de formato 1 se sigue leyendo`() {
        val v4 = ratchet.initial(secret, alice, bob, 1_000L, v4 = true)
        val leido = RatchetState.decode(v4.encode())
        assertTrue(leido.nextV4 && leido.epochV4)
        assertEquals(v4, leido)

        // Un formato 2 es el 3 sin el contador de sesiones aparcadas (aquí, cero).
        val f3 = v4.encode()
        val deFormato2 = RatchetState.decode(byteArrayOf(2) + f3.copyOfRange(1, f3.size - 4))
        assertEquals(v4, deFormato2)

        // Un formato 1 es el 2 sin el byte de flags ni el blob de la propuesta atada (y sin el
        // blob por cadena retirada, que aquí no hay), con la versión a 1.
        val viejo = ratchet.initial(secret, alice, bob, 1_000L)
        val f2 = viejo.encode().let { it.copyOfRange(0, it.size - 4) }
        val f1 = byteArrayOf(1) + f2.copyOfRange(1, f2.size - 5)
        val deFormato1 = RatchetState.decode(f1)
        assertEquals(viejo.lineage, deFormato1.lineage)
        assertArrayEquals(viejo.sendChain, deFormato1.sendChain)
        assertTrue(!deFormato1.nextV4 && !deFormato1.epochV4 && deFormato1.recvBound == null)
    }

    // --- sesiones aparcadas (E-7, 23 dic 2026) ------------------------------------------------

    /** Una pareja v4 fuera de la época 0, con A una época por delante: su próximo sobre va en `b.epoch + 1`. */
    private fun conUnaPorDelante(linaje: Long): Pair<RatchetState, RatchetState> {
        var a = ratchet.initial(secret, alice, bob, linaje, v4 = true)
        var b = ratchet.initial(secret, bob, alice, linaje, v4 = true)
        repeat(2) {
            val m = ratchet.encrypt(a, "a".toByteArray(), v4 = true); a = m.state
            b = ratchet.decrypt(b, secret, m.ciphertext, v4 = true).state
            val r = ratchet.encrypt(b, "b".toByteArray(), v4 = true); b = r.state
            a = ratchet.decrypt(a, secret, r.ciphertext, v4 = true).state
        }
        assertEquals(b.epoch + 1, a.epoch)
        return a to b
    }

    /**
     * Lo aparcado se guarda, abre lo que venía de camino **una vez**, y la privada desaparece al
     * usarla: a partir de ahí esa época es una cadena retirada más, y una repetición no abre.
     */
    @Test
    fun `una sesion aparcada abre lo que venia de camino y se gasta`() {
        val ahora = 10_000_000L
        val (a, b0) = conUnaPorDelante(linaje = 1_000L)
        val uno = ratchet.encrypt(a, "uno".toByteArray(), v4 = true)
        val dos = ratchet.encrypt(uno.state, "dos".toByteArray(), v4 = true)

        var b = ratchet.restart(b0, secret, lineage = ahora, v4 = true, now = ahora)
        assertEquals(1, b.suspended.size)
        b = RatchetState.decode(b.encode()).also { assertEquals("viaja entera", b, it) }

        val segundo = ratchet.decrypt(b, secret, dos.ciphertext, v4 = true, now = ahora); b = segundo.state
        assertEquals("dos", String(segundo.plaintext))
        assertTrue("la privada se gasta con el primero que abre", b.suspended.isEmpty())
        val primero = ratchet.decrypt(b, secret, uno.ciphertext, v4 = true, now = ahora); b = primero.state
        assertEquals("el desordenado también", "uno", String(primero.plaintext))
        assertThrows(RatchetException::class.java) { ratchet.decrypt(b, secret, uno.ciphertext, v4 = true, now = ahora) }
        assertEquals("y seguimos en el linaje del relevo", ahora, b.lineage)
    }

    /** Lo aparcado caduca: es material que abre una época, y pasados los días del buzón no trae nada. */
    @Test
    fun `una sesion aparcada caduca, tambien si se fecho con el reloj adelantado`() {
        val ahora = 10_000_000L
        val ttl = Ratchet.LATE_TTL_MS
        val (a, b0) = conUnaPorDelante(linaje = 1_000L)
        val tarde = ratchet.encrypt(a, "tarde".toByteArray(), v4 = true).ciphertext

        val b = ratchet.restart(b0, secret, lineage = ahora, v4 = true, now = ahora)
        assertEquals("tarde", String(ratchet.decrypt(b, secret, tarde, v4 = true, now = ahora + ttl - 1).plaintext))
        assertThrows(RatchetException::class.java) { ratchet.decrypt(b, secret, tarde, v4 = true, now = ahora + ttl) }
        assertTrue(
            "enviar también la tira",
            ratchet.encrypt(b, "x".toByteArray(), v4 = true, now = ahora + ttl).state.suspended.isEmpty(),
        )

        // Aparcada con el reloj un año adelantado y ya corregido: cuenta desde ahora, no desde entonces.
        val adelantada = ratchet.restart(b0, secret, lineage = ahora, v4 = true, now = ahora + 365L * 86_400_000L)
        val corregida = ratchet.encrypt(adelantada, "x".toByteArray(), v4 = true, now = ahora).state
        assertEquals(ahora, corregida.suspended.single().at)
        assertTrue(ratchet.encrypt(corregida, "y".toByteArray(), v4 = true, now = ahora + ttl).state.suspended.isEmpty())
    }

    /** Si en la época en curso no se ha escrito nada, el otro no puede estar en la siguiente: no se guarda. */
    @Test
    fun `sin nada enviado en la epoca no hay nada que aparcar`() {
        val (a, _) = conUnaPorDelante(linaje = 1_000L)
        assertEquals(0, a.sendN)
        assertTrue(ratchet.restart(a, secret, lineage = 5_000L, v4 = true, now = 5_000L).suspended.isEmpty())
    }

    /**
     * Bajar de linaje no parte a la pareja: A bajó porque nadie contestaba en su sesión, pero B
     * acabó adoptándola. Con lo primero que B escribe en ella, A vuelve, sin repetir ninguna clave.
     */
    @Test
    fun `si el otro acaba adoptando la sesion de arriba se vuelve a ella`() {
        val vigente = 1_000_000L
        val arriba = vigente + 60_000L
        val ahora = arriba + Ratchet.UNANSWERED_MS
        val (_, b0) = conUnaPorDelante(linaje = vigente)
        var b = b0
        var a = ratchet.initial(secret, alice, bob, lineage = arriba, v4 = true)
        val anuncio = ratchet.encrypt(a, "V".toByteArray(), v4 = true, now = ahora); a = anuncio.state

        val ilegible = ratchet.encrypt(b, "se pierde".toByteArray(), v4 = true, now = ahora); b = ilegible.state
        assertThrows(RatchetException::class.java) { ratchet.decrypt(a, secret, ilegible.ciphertext, v4 = true, now = ahora) }
        assertEquals("aún es pronto", null, ratchet.relayTarget(a, secret, ilegible.ciphertext, now = ahora - 1))
        val objetivo = ratchet.relayTarget(a, secret, ilegible.ciphertext, now = ahora)
        assertEquals("justo por encima de la suya", vigente + 1, objetivo)
        a = ratchet.restart(a, secret, objetivo!!, v4 = true, now = ahora)

        // Llega por fin el anuncio de la de arriba: B la adopta y escribe en ella.
        b = ratchet.decrypt(b, secret, anuncio.ciphertext, v4 = true, now = ahora).state
        assertEquals(arriba, b.lineage)
        val deB = ratchet.encrypt(b, "aquí".toByteArray(), v4 = true, now = ahora); b = deB.state
        val abierto = ratchet.decrypt(a, secret, deB.ciphertext, v4 = true, now = ahora); a = abierto.state
        assertEquals("aquí", String(abierto.plaintext))
        assertEquals("A vuelve a la de arriba", arriba, a.lineage)

        val deA = ratchet.encrypt(a, "te leo".toByteArray(), v4 = true, now = ahora)
        assertTrue("y fuera de la época 0", !Ratchet.isEpochZero(deA.ciphertext))
        assertEquals("te leo", String(ratchet.decrypt(b, secret, deA.ciphertext, v4 = true, now = ahora).plaintext))
    }

    /** Una reentrega que se cuele hasta el ratchet no abre, pero no dice que el otro esté en otra sesión. */
    @Test
    fun `un duplicado no provoca un relevo`() {
        val (a, b0) = conUnaPorDelante(linaje = 1_000L)
        val m = ratchet.encrypt(a, "una vez".toByteArray(), v4 = true).ciphertext
        val b = ratchet.decrypt(b0, secret, m, v4 = true).state
        assertThrows(RatchetException::class.java) { ratchet.decrypt(b, secret, m, v4 = true) }
        assertEquals(null, ratchet.relayTarget(b, secret, m, now = System.currentTimeMillis()))
    }

    /**
     * E-8, primer defecto: dos sesiones hermanas (mismo linaje, otra propuesta) dejan claves saltadas
     * con el mismo número. La de una no puede tapar la de la otra, ni con la época 0 vigente ni ya
     * retirada. Lo encontró `RatchetPropertyTest` (semilla 1253) al ampliar las semillas.
     */
    @Test
    fun `una clave saltada de una sesion hermana no tapa la buena`() {
        val una = ratchet.initial(secret, alice, bob, 5_000L, v4 = true)
        val otra = ratchet.initial(secret, alice, bob, 5_000L, v4 = true)
        fun tres(st: RatchetState, quien: String): List<ByteArray> {
            var s = st
            return (0..2).map { n -> ratchet.encrypt(s, "$quien$n".toByteArray(), v4 = true).also { s = it.state }.ciphertext }
        }
        val deUna = tres(una, "una")
        val deOtra = tres(otra, "otra")
        // B va por un linaje mayor: los dos llegan por `openOld`.
        var b = ratchet.initial(secret, bob, alice, 9_000L, v4 = true)
        for (w in listOf(deUna[2], deOtra[2])) b = ratchet.decrypt(b, secret, w, v4 = true).state
        b = RatchetState.decode(b.encode())
        val leidos = listOf(deOtra[0], deUna[0], deUna[1], deOtra[1]).map { w ->
            ratchet.decrypt(b, secret, w, v4 = true).also { b = it.state }.plaintext.let(::String)
        }
        assertEquals(listOf("otra0", "una0", "una1", "otra1"), leidos)
        assertTrue(b.skipped.isEmpty())
    }
}
