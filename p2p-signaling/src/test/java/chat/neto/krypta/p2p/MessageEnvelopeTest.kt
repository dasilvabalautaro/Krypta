package chat.neto.krypta.p2p

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageEnvelopeTest {

    @Test
    fun `text round-trips id and body (including newlines in body)`() {
        val body = "hola\ncon salto".toByteArray()
        val decoded = MessageEnvelope.decode(MessageEnvelope.encodeText("id-123", body))
        assertTrue(decoded is MessageEnvelope.Decoded.Text)
        decoded as MessageEnvelope.Decoded.Text
        assertEquals("id-123", decoded.id)
        assertArrayEquals(body, decoded.body)
    }

    @Test
    fun `text supports arbitrary bytes in body`() {
        val body = ByteArray(256) { it.toByte() }
        val decoded = MessageEnvelope.decode(MessageEnvelope.encodeText("x", body))
        assertArrayEquals(body, (decoded as MessageEnvelope.Decoded.Text).body)
    }

    @Test
    fun `image round-trips id and jpeg bytes`() {
        val jpeg = ByteArray(500) { (it % 256).toByte() }
        val decoded = MessageEnvelope.decode(MessageEnvelope.encodeImage("img-1", jpeg))
        assertTrue(decoded is MessageEnvelope.Decoded.Image)
        decoded as MessageEnvelope.Decoded.Image
        assertEquals("img-1", decoded.id)
        assertArrayEquals(jpeg, decoded.bytes)
    }

    @Test
    fun `file meta, chunk and descriptor round-trip`() {
        val meta = MessageEnvelope.decode(
            MessageEnvelope.encodeFileMeta("fid", "mi archivo.pdf", "application/pdf", 12345L, 3),
        )
        assertTrue(meta is MessageEnvelope.Decoded.FileMeta)
        meta as MessageEnvelope.Decoded.FileMeta
        assertEquals("fid", meta.fileId)
        assertEquals("mi archivo.pdf", meta.name)
        assertEquals("application/pdf", meta.mime)
        assertEquals(12345L, meta.size)
        assertEquals(3, meta.totalChunks)

        val chunkBytes = ByteArray(200) { (it % 256).toByte() }
        val chunk = MessageEnvelope.decode(MessageEnvelope.encodeFileChunk("fid", 2, chunkBytes))
        chunk as MessageEnvelope.Decoded.FileChunk
        assertEquals("fid", chunk.fileId)
        assertEquals(2, chunk.index)
        assertArrayEquals(chunkBytes, chunk.bytes)

        val desc = MessageEnvelope.decode(
            MessageEnvelope.encodeFileDescriptor("doc.txt", "text/plain", 99L, "/data/doc.txt"),
        )
        desc as MessageEnvelope.Decoded.FileDescriptor
        assertEquals("doc.txt", desc.name)
        assertEquals("/data/doc.txt", desc.path)
        assertEquals(99L, desc.size)
    }

    @Test
    fun `read round-trips the id list`() {
        val decoded = MessageEnvelope.decode(MessageEnvelope.encodeRead(listOf("a", "b", "c")))
        assertEquals(listOf("a", "b", "c"), (decoded as MessageEnvelope.Decoded.Read).ids)
    }

    @Test
    fun `call signal round-trips kind, callId and ts`() {
        val decoded = MessageEnvelope.decode(MessageEnvelope.encodeCall("invite", "call-42", 1_720_000_000_000))
        val call = decoded as MessageEnvelope.Decoded.Call
        assertEquals("invite", call.kind)
        assertEquals("call-42", call.callId)
        assertEquals(1_720_000_000_000, call.ts)
        // Malformados → null (no revientan el decode).
        assertNull(MessageEnvelope.decode("C\ninvite\nsolo-dos-campos".toByteArray()))
        assertNull(MessageEnvelope.decode("C\n\nid\n123".toByteArray()))
    }

    @Test
    fun `reply wraps any envelope and keeps the quoted id`() {
        // Texto: el cuerpo y el id del mensaje sobreviven al envoltorio de cita.
        val text = MessageEnvelope.decode(
            MessageEnvelope.encodeReply("citado-1", MessageEnvelope.encodeText("m1", "hola".toByteArray())),
        )
        val reply = text as MessageEnvelope.Decoded.Reply
        assertEquals("citado-1", reply.replyTo)
        val inner = reply.inner as MessageEnvelope.Decoded.Text
        assertEquals("m1", inner.id)
        assertEquals("hola", String(inner.body))

        // Imagen: bytes binarios intactos (el envoltorio no toca el cuerpo).
        val jpeg = byteArrayOf(1, 0, 10, -3, 7)
        val image = MessageEnvelope.decode(
            MessageEnvelope.encodeReply("citado-2", MessageEnvelope.encodeImage("m2", jpeg)),
        ) as MessageEnvelope.Decoded.Reply
        assertArrayEquals(jpeg, (image.inner as MessageEnvelope.Decoded.Image).bytes)

        // Meta de archivo: así viaja la cita de una foto/nota de voz/GIF troceados.
        val meta = MessageEnvelope.decode(
            MessageEnvelope.encodeReply(
                "citado-3",
                MessageEnvelope.encodeFileMeta("fid", "nota.m4a", "audio/mp4", 1234L, 3),
            ),
        ) as MessageEnvelope.Decoded.Reply
        assertEquals("citado-3", meta.replyTo)
        assertEquals("nota.m4a", (meta.inner as MessageEnvelope.Decoded.FileMeta).name)
    }

    @Test
    fun `wrapReply only wraps when there is a quoted id`() {
        val plain = MessageEnvelope.encodeText("m1", "hola".toByteArray())
        assertArrayEquals(plain, MessageEnvelope.wrapReply(null, plain))
        assertArrayEquals(plain, MessageEnvelope.wrapReply("", plain))
        val wrapped = MessageEnvelope.decode(MessageEnvelope.wrapReply("q", plain))
        assertEquals("q", (wrapped as MessageEnvelope.Decoded.Reply).replyTo)
    }

    @Test
    fun `malformed or nested replies decode to null`() {
        // Sin id citado, sin sobre interior, o con un interior ilegible.
        assertNull(MessageEnvelope.decode("Y\n\nT\nm1\nhola".toByteArray()))
        assertNull(MessageEnvelope.decode("Y\ncitado".toByteArray()))
        assertNull(MessageEnvelope.decode("Y\ncitado\nesto no es un sobre".toByteArray()))
        // Una respuesta no puede envolver a otra: la recursión no tendría fondo.
        assertNull(
            MessageEnvelope.decode(
                MessageEnvelope.encodeReply(
                    "a",
                    MessageEnvelope.encodeReply("b", MessageEnvelope.encodeText("m", "x".toByteArray())),
                ),
            ),
        )
    }

    @Test
    fun `unknown envelope type decodes as unsupported, not as legacy text`() {
        // Un tipo de una versión futura: se reconoce como sobre (no se pinta su cabecera
        // cruda como si fuera texto de un mensaje antiguo).
        assertEquals(
            MessageEnvelope.Decoded.Unsupported,
            MessageEnvelope.decode("Z\nalgo nuevo".toByteArray()),
        )
    }

    @Test
    fun `decode returns null for non-enveloped (legacy) bytes`() {
        assertNull(MessageEnvelope.decode("mensaje viejo sin sobre".toByteArray()))
        assertNull(MessageEnvelope.decode(ByteArray(0)))
        assertNull(MessageEnvelope.decode(byteArrayOf('T'.code.toByte()))) // sin salto
    }

    @Test
    fun `el anuncio de capacidad va y vuelve, y uno antiguo no lo entiende como texto`() {
        val decoded = MessageEnvelope.decode(MessageEnvelope.encodeHello(2))
        assertEquals(2, (decoded as MessageEnvelope.Decoded.Hello).protocol)

        // Una versión futura puede añadir líneas detrás: el número sigue leyéndose.
        val futuro = MessageEnvelope.decode("V\n3\ncosas-nuevas".toByteArray())
        assertEquals(3, (futuro as MessageEnvelope.Decoded.Hello).protocol)

        // Y algo que no es un número no se cuela como anuncio.
        assertNull(MessageEnvelope.decode("V\nhola".toByteArray()))
    }

    /** E-13: la tercera línea pide confirmación, y un cliente hasta la 1.8 lee las dos primeras igual. */
    @Test
    fun `el anuncio puede pedir confirmacion sin romper a un cliente anterior`() {
        val bytes = MessageEnvelope.encodeHello(4, knows = 3, asks = true)
        assertEquals(MessageEnvelope.Decoded.Hello(4, knows = 3, asks = true), MessageEnvelope.decode(bytes))
        assertEquals(
            MessageEnvelope.Decoded.Hello(4, knows = 3, asks = false),
            MessageEnvelope.decode(MessageEnvelope.encodeHello(4, knows = 3)),
        )
        // Lo que hacía el cliente anterior con esos bytes.
        val lines = String(bytes, 2, bytes.size - 2, Charsets.UTF_8).split('\n')
        assertEquals(4, lines[0].trim().toIntOrNull())
        assertEquals(3, lines.getOrNull(1)?.trim()?.toIntOrNull())
    }

    /**
     * H-1 de `docs/REVISION-protocolo-2026-09-14.md`: el anuncio lleva además **lo que tengo
     * apuntado del otro**, para que quien lo haya perdido pueda pedir que se le repita. Tiene que
     * seguir leyéndose igual en un cliente anterior, que solo mira la primera línea.
     */
    @Test
    fun `el anuncio lleva lo que tengo apuntado del otro sin romper a un cliente anterior`() {
        val con = MessageEnvelope.decode(MessageEnvelope.encodeHello(3, knows = 0)) as MessageEnvelope.Decoded.Hello
        assertEquals(3, con.protocol)
        assertEquals(0, con.knows)

        val sin = MessageEnvelope.decode(MessageEnvelope.encodeHello(3)) as MessageEnvelope.Decoded.Hello
        assertNull("sin segunda línea no se inventa nada", sin.knows)

        // Así leía el anuncio el cliente anterior (hasta el 14 sep 2026): solo la primera línea.
        val bytes = MessageEnvelope.encodeHello(3, knows = 2)
        assertEquals(3, String(bytes, 2, bytes.size - 2).substringBefore('\n').trim().toInt())

        // Basura en la segunda línea no invalida el anuncio: solo se ignora.
        val basura = MessageEnvelope.decode("V\n3\nxx".toByteArray()) as MessageEnvelope.Decoded.Hello
        assertEquals(3, basura.protocol)
        assertNull(basura.knows)
    }

    /** Una mitad de clave de llamada que no mide 32 bytes invalida la señal (A-09, 11 oct 2026). */
    @Test
    fun `una mitad de clave de llamada de otro tamaño invalida la señal`() {
        val corta = MessageEnvelope.encodeCall("invite", "c1", 1L, ByteArray(16) { 7 })
        assertEquals(MessageEnvelope.Decoded.Unsupported, MessageEnvelope.decode(corta))
        val basura = "C\ninvite\nc1\n1\nzz".toByteArray()
        assertEquals(MessageEnvelope.Decoded.Unsupported, MessageEnvelope.decode(basura))

        val buena = MessageEnvelope.decode(MessageEnvelope.encodeCall("invite", "c1", 1L, ByteArray(32) { 7 }))
        assertEquals(32, (buena as MessageEnvelope.Decoded.Call).key!!.size)
        val sinMitad = MessageEnvelope.decode(MessageEnvelope.encodeCall("invite", "c1", 1L))
        assertNull((sinMitad as MessageEnvelope.Decoded.Call).key)
    }

    // --- E-14 de docs/AUDITORIA-2026-12-18.md ---------------------------------------------------

    private fun uuids(n: Int) = List(n) { java.util.UUID.randomUUID().toString() }

    /** El tamaño del acuse decía cuántos mensajes se acababan de leer. Ahora solo si son pocos o muchos. */
    @Test
    fun `los acuses miden solo dos tamaños y se leen igual`() {
        for (n in 1..100) {
            val ids = uuids(n)
            val bytes = MessageEnvelope.encodeRead(ids)
            assertEquals("n=$n", if (n <= 4) 149 else 3839, bytes.size)
            assertEquals(ids, (MessageEnvelope.decode(bytes) as MessageEnvelope.Decoded.Read).ids)
            // Así los ha leído siempre cualquier cliente publicado: las líneas en blanco no cuentan.
            assertEquals(ids, String(bytes, 2, bytes.size - 2).split("\n").filter { it.isNotBlank() })
        }
        // Los ids de las filas locales (llamada perdida) son más largos: 100 no caben en el segundo.
        assertEquals(2 * 3839, MessageEnvelope.encodeRead(List(100) { "f".repeat(64) }).size)
        // Los dos caen en un borde del relleno, así que por v3 tampoco sobra nada.
        assertEquals(160, Padding.pad(MessageEnvelope.encodeRead(uuids(4))).size)
        assertEquals(3840, Padding.pad(MessageEnvelope.encodeRead(uuids(100))).size)
    }

    @Test
    fun `el anuncio mide siempre lo que un acuse corto y un cliente anterior lo entiende`() {
        for (bytes in listOf(
            MessageEnvelope.encodeHello(4),
            MessageEnvelope.encodeHello(4, knows = 3),
            MessageEnvelope.encodeHello(4, knows = 0, asks = true),
        )) {
            assertEquals(MessageEnvelope.encodeRead(uuids(1)).size, bytes.size)
            // 10 sep 2026: solo la primera línea.
            assertEquals(4, String(bytes, 2, bytes.size - 2).substringBefore('\n').trim().toInt())
        }
        assertEquals(MessageEnvelope.Decoded.Hello(4), MessageEnvelope.decode(MessageEnvelope.encodeHello(4)))
        assertEquals(MessageEnvelope.Decoded.Hello(4, knows = 3), MessageEnvelope.decode(MessageEnvelope.encodeHello(4, knows = 3)))
    }

    @Test
    fun `un archivo sin id se descarta en vez de guardarse con el id vacio`() {
        for (id in listOf("", "  ")) {
            assertEquals(MessageEnvelope.Decoded.Unsupported, MessageEnvelope.decode(MessageEnvelope.encodeFileMeta(id, "a", "text/plain", 1, 1)))
            assertEquals(MessageEnvelope.Decoded.Unsupported, MessageEnvelope.decode(MessageEnvelope.encodeFileChunk(id, 0, byteArrayOf(1))))
        }
    }

    @Test
    fun `una mitad de clave con signos no es hexadecimal`() {
        for (par in listOf("+f", "-f", "\u0661\u0661")) { // el último, dígitos árabes: `toInt(16)` también los acepta
            val linea = "C\ninvite\nc1\n1\n" + par.repeat(32)
            assertEquals(par, MessageEnvelope.Decoded.Unsupported, MessageEnvelope.decode(linea.toByteArray()))
        }
        val mayusculas = "C\ninvite\nc1\n1\n" + "AB".repeat(32)
        assertEquals(32, (MessageEnvelope.decode(mayusculas.toByteArray()) as MessageEnvelope.Decoded.Call).key!!.size)
    }

    @Test
    fun `una cita solo envuelve contenido`() {
        val control = listOf(
            MessageEnvelope.encodeRead(listOf("m1")),
            MessageEnvelope.encodeHello(4),
            MessageEnvelope.encodeCall("invite", "c1", 1L),
            MessageEnvelope.encodeFileChunk("f1", 0, byteArrayOf(1)),
        )
        for (inner in control) {
            assertEquals(MessageEnvelope.Decoded.Unsupported, MessageEnvelope.decode(MessageEnvelope.encodeReply("q", inner)))
        }
        // El descriptor propio sí: es la burbuja local de un archivo que responde a algo.
        val propio = MessageEnvelope.decode(MessageEnvelope.encodeReply("q", MessageEnvelope.encodeFileDescriptor("a", "b", 1, null)))
        assertTrue((propio as MessageEnvelope.Decoded.Reply).inner is MessageEnvelope.Decoded.FileDescriptor)
    }

    /** Un `data class` imprime el contenido de sus `ByteArray`. */
    @Test
    fun `lo que lleva claves no las imprime`() {
        val clave = ByteArray(32) { 77 }
        val contacto = chat.neto.krypta.core.model.Contact("id", "Ana", "peer", ByteArray(0), clave)
        val estado = Ratchet(JdkCurve25519()).initial(clave, "a", "b")
        val textos = listOf(
            contacto.toString(),
            MessageEnvelope.Decoded.Call("invite", "c", 1L, clave).toString(),
            estado.copy(rootKey = clave, sendChain = clave).toString(),
            RatchetState.SuspendedSession(1, 1, clave, clave, clave, true, 0, 0).toString(),
            RatchetState.PastChain(1, 1, clave, 0, null, 0).toString(),
            RatchetState.SkippedKey(1, 1, 0, clave).toString(),
        )
        for (t in textos) assertTrue(t, "77, 77" !in t && "[" !in t)
    }
}
