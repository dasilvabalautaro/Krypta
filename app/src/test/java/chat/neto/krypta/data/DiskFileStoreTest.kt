package chat.neto.krypta.data

import chat.neto.krypta.core.IncomingFileMeta
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * El contrato v2 del staging en disco: los trozos sobreviven a la muerte del proceso (se
 * simula creando OTRA instancia sobre el mismo directorio), las reentregas son inocuas y
 * el staging se limpia en `commit`, cuando la fila del archivo ya está confirmada (D-3). Es la mitad local de la garantía
 * "ack-tras-persistir" (la otra mitad, no confirmar sobres fallidos, está en ChatServiceTest).
 */
class DiskFileStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /**
     * Almacén **con cifrado en reposo**, que es como corre en el móvil. La envoltura de
     * mentira (XOR) sustituye al Keystore, que no existe en la JVM; el AES-GCM del almacén es
     * el de verdad.
     */
    private fun store() = DiskFileStore(File(tmp.root, "krypta_files"), vault())

    /**
     * Las preferencias son **una sola para todo el test**, como en el móvil: la clave de los
     * adjuntos vive entre arranques. Con unas nuevas por instancia, un almacén no podría abrir
     * lo que escribió el anterior — que es justo el caso de "muere el proceso" de más abajo.
     */
    private val prefs = object : chat.neto.krypta.data.crypto.KeyPrefs {
        val map = mutableMapOf<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String) { map[key] = value }
    }

    /**
     * Staging de un archivo de Ana. El nombre lo calcula el test por su cuenta: que el hash no
     * cambie es parte del contrato, o una actualización dejaría a medias lo que se recibía.
     */
    private fun staging(fileId: String, conversationId: String = ANA) =
        File(tmp.root, "krypta_files/incoming/${clave(conversationId, fileId)}")

    private fun clave(vararg partes: String): String {
        val datos = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(datos).use { d -> partes.forEach { val b = it.toByteArray(); d.writeInt(b.size); d.write(b) } }
        return java.security.MessageDigest.getInstance("SHA-256").digest(datos.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun vault() = FileVault(
        prefs = prefs,
        vault = object : chat.neto.krypta.data.crypto.KeyVault {
            override fun wrap(plain: ByteArray) = plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
            override fun unwrap(wrapped: ByteArray) = wrap(wrapped)
        },
    )

    private val meta = IncomingFileMeta("doc.pdf", "application/pdf", 10L, 3)
    private val chunks = listOf("0123".toByteArray(), "4567".toByteArray(), "89".toByteArray())

    @Test
    fun `assembles when meta and all chunks arrive in any order`() = runBlocking {
        val s = store()
        assertNull(s.onChunk(ANA, "f1", 2, chunks[2]))
        assertNull(s.onMeta(ANA, "f1", meta))
        assertNull(s.onChunk(ANA, "f1", 0, chunks[0]))
        val f = s.onChunk(ANA, "f1", 1, chunks[1])!!

        assertEquals("doc.pdf", f.name)
        assertArrayEquals("0123456789".toByteArray(), s.read(f.path))
        // El staging se queda hasta que la fila esté confirmada (D-3), y commit lo suelta.
        assertTrue(staging("f1").exists())
        s.commit(ANA, "f1")
        assertFalse(staging("f1").exists())
        s.commit(ANA, "f1") // idempotente
    }

    /**
     * D-3 de docs/AUDITORIA-2026-12-14.md, con el proceso muerto entre ensamblar y confirmar la
     * fila: la reentrega del último trozo, desde una instancia nueva, devuelve el mismo archivo.
     * Antes devolvía null (el staging se borraba al ensamblar) y dejaba el trozo huérfano.
     */
    @Test
    fun `un archivo ensamblado y sin confirmar vuelve con la reentrega`() = runBlocking {
        val first = store()
        assertNull(first.onMeta(ANA, "fx", meta))
        assertNull(first.onChunk(ANA, "fx", 0, chunks[0]))
        assertNull(first.onChunk(ANA, "fx", 1, chunks[1]))
        val f = first.onChunk(ANA, "fx", 2, chunks[2])!!

        val second = store()
        val again = second.onChunk(ANA, "fx", 2, chunks[2])
        assertEquals(f, again)
        assertArrayEquals("0123456789".toByteArray(), second.read(again!!.path))
        // También si lo que vuelve es otro sobre del mismo archivo (la meta o un trozo anterior).
        assertEquals(f, second.onMeta(ANA, "fx", meta))
        assertEquals(f, second.onChunk(ANA, "fx", 0, chunks[0]))

        second.commit(ANA, "fx")
        assertFalse(staging("fx").exists())
        assertArrayEquals("0123456789".toByteArray(), second.read(f.path))
    }

    @Test
    fun `partial transfer survives process death and completes on redelivery`() = runBlocking {
        val first = store()
        assertNull(first.onMeta(ANA, "f2", meta))
        assertNull(first.onChunk(ANA, "f2", 0, chunks[0]))
        assertNull(first.onChunk(ANA, "f2", 1, chunks[1]))

        // "Muere el proceso": una instancia nueva sobre el mismo directorio (v1 perdía todo
        // aquí porque los trozos vivían en memoria y los sobres ya estaban ack'd/borrados).
        val second = store()
        val f = second.onChunk(ANA, "f2", 2, chunks[2])!!
        assertArrayEquals("0123456789".toByteArray(), second.read(f.path))
    }

    @Test
    fun `redelivered chunk is idempotent`() = runBlocking {
        val s = store()
        assertNull(s.onMeta(ANA, "f3", meta))
        assertNull(s.onChunk(ANA, "f3", 0, chunks[0]))
        assertNull(s.onChunk(ANA, "f3", 0, chunks[0])) // reentrega (ack perdido): inocua
        assertNull(s.onChunk(ANA, "f3", 1, chunks[1]))
        val f = s.onChunk(ANA, "f3", 2, chunks[2])!!
        assertArrayEquals("0123456789".toByteArray(), s.read(f.path))
    }

    /**
     * La cita (responder con una foto o una nota de voz) llega en la meta, mucho antes de que
     * el archivo esté completo, así que tiene que sobrevivir en el staging igual que los
     * trozos — incluido el caso "muere el proceso a mitad de transferencia".
     */
    @Test
    fun `the quoted id travels in the staged meta and survives process death`() = runBlocking {
        val first = store()
        assertNull(first.onMeta(ANA, "f-cita", meta.copy(replyTo = "id-citado")))
        assertNull(first.onChunk(ANA, "f-cita", 0, chunks[0]))

        val second = store()
        assertNull(second.onChunk(ANA, "f-cita", 1, chunks[1]))
        val f = second.onChunk(ANA, "f-cita", 2, chunks[2])!!
        assertEquals("id-citado", f.replyTo)
    }

    /** Una meta ya en staging de una versión anterior no trae la línea de cita: no rompe. */
    @Test
    fun `a staged meta without the quote line still assembles`() = runBlocking {
        val s = store()
        assertNull(s.onMeta(ANA, "f-vieja", meta))
        // Se reescribe la meta como la escribía la versión anterior (4 líneas, sin cita).
        val metaFile = File(staging("f-vieja"), "meta.txt")
        assertTrue(metaFile.isFile)
        // Se reescribe **en claro** y con 4 líneas: cubre a la vez el formato anterior (sin
        // cita) y un staging escrito antes de que los adjuntos se cifraran.
        val enClaro = String(vault().open(metaFile.readBytes())).lines()
        metaFile.writeText(enClaro.take(4).joinToString("\n", postfix = "\n"))

        assertNull(s.onChunk(ANA, "f-vieja", 0, chunks[0]))
        assertNull(s.onChunk(ANA, "f-vieja", 1, chunks[1]))
        val f = s.onChunk(ANA, "f-vieja", 2, chunks[2])!!
        assertNull(f.replyTo)
        assertArrayEquals("0123456789".toByteArray(), s.read(f.path))
    }

    @Test
    fun `sanitizes hostile file names and ids`() = runBlocking {
        val s = store()
        val evil = IncomingFileMeta("../../evil.sh", "text/plain", 4L, 1)
        assertNull(s.onMeta(ANA, "../f4", evil))
        val f = s.onChunk(ANA, "../f4", 0, "data".toByteArray())!!

        val base = File(tmp.root, "krypta_files").canonicalFile
        assertTrue(File(f.path).canonicalPath.startsWith(base.path)) // no escapa del dir
        assertArrayEquals("data".toByteArray(), s.read(f.path))
    }

    @Test
    fun `meta with single chunk assembles immediately after chunk`() = runBlocking {
        val s = store()
        val one = IncomingFileMeta("nota.m4a", "audio/mp4", 3L, 1)
        assertNull(s.onChunk(ANA, "f5", 0, "abc".toByteArray()))
        val f = s.onMeta(ANA, "f5", one)!!
        assertEquals("audio/mp4", f.mime)
        assertArrayEquals("abc".toByteArray(), s.read(f.path))
    }

    @Test
    fun `deleteLocal removes assembled file, pending staging and own copy inside the store`() = runBlocking {
        val s = store()
        // Archivo completo (ensamblado) + otro a medias (solo staging).
        assertNull(s.onMeta(ANA, "f6", meta))
        assertNull(s.onChunk(ANA, "f6", 0, chunks[0]))
        assertNull(s.onChunk(ANA, "f6", 1, chunks[1]))
        val done = s.onChunk(ANA, "f6", 2, chunks[2])!!
        assertNull(s.onMeta(ANA, "f7", meta))
        assertNull(s.onChunk(ANA, "f7", 0, chunks[0]))
        // Copia propia (p. ej. nota de voz enviada) dentro del almacén.
        val sent = File(tmp.root, "krypta_files/sent/nota.m4a").apply {
            parentFile!!.mkdirs(); writeBytes("audio".toByteArray())
        }

        s.deleteLocal(ANA, "f6", done.path)
        s.deleteLocal(ANA, "f7", null)
        s.deleteLocal(ANA, "nota-id", sent.absolutePath)

        assertFalse(File(done.path).exists())
        assertFalse(staging("f7").exists())
        assertFalse(sent.exists())
        // Idempotente: repetir un borrado no lanza.
        s.deleteLocal(ANA, "f6", done.path)
    }

    @Test
    fun `deleteLocal never touches files outside the store`() = runBlocking {
        val s = store()
        val outside = File(tmp.root, "fuera.txt").apply { writeBytes("intocable".toByteArray()) }

        // Un path malicioso/corrupto en un descriptor no puede borrar fuera del almacén.
        s.deleteLocal(ANA, "fx", outside.absolutePath)

        assertTrue(outside.exists())
    }

    // --- Topes de recepción y limpieza del staging (hallazgo A-3) ---

    @Test
    fun `una meta que anuncia un archivo desmesurado se ignora`() = runBlocking {
        val s = store()
        val enorme = IncomingFileMeta("bomba.bin", "application/octet-stream", 5L * 1024 * 1024 * 1024, 100_000)

        assertNull(s.onMeta(ANA, "f-bomba", enorme))
        assertFalse(
            "una meta fuera de rango no debe dejar nada en disco",
            staging("f-bomba").exists(),
        )
    }

    @Test
    fun `una meta incoherente con su numero de trozos se ignora`() = runBlocking {
        // 2 trozos no pueden traer 5 MB: el tope de un trozo es el del buzón (64 KiB).
        val s = store()
        assertNull(s.onMeta(ANA, "f-inc", IncomingFileMeta("x.bin", "application/octet-stream", 5L * 1024 * 1024, 2)))
        assertFalse(staging("f-inc").exists())
    }

    @Test
    fun `los trozos con indice imposible o tamano excesivo se descartan`() = runBlocking {
        val s = store()
        assertNull(s.onChunk(ANA, "f2", -1, "x".toByteArray()))
        assertNull(s.onChunk(ANA, "f2", 10_000, "x".toByteArray()))
        assertNull(s.onChunk(ANA, "f2", 0, ByteArray(128 * 1024)))
        assertFalse(
            "un trozo rechazado no debe crear ni el directorio",
            staging("f2").exists(),
        )
    }

    @Test
    fun `un trozo fuera del total anunciado se descarta`() = runBlocking {
        val s = store()
        s.onMeta(ANA, "f3", meta) // 3 trozos
        assertNull(s.onChunk(ANA, "f3", 7, "x".toByteArray()))
        assertFalse(File(staging("f3"), "7.chunk").exists())
    }

    @Test
    fun `el staging abandonado se limpia y el reciente no`() = runBlocking {
        val s = store()
        s.onMeta(ANA, "viejo", meta)
        s.onChunk(ANA, "viejo", 0, chunks[0])
        s.onMeta(ANA, "nuevo", meta)

        val viejo = staging("viejo")
        val nuevo = staging("nuevo")
        val hace48h = System.currentTimeMillis() - 48L * 60 * 60 * 1000
        viejo.listFiles()!!.forEach { it.setLastModified(hace48h) }
        viejo.setLastModified(hace48h)

        s.sweepStaging()

        assertFalse("una transferencia abandonada no debe quedarse para siempre", viejo.exists())
        assertTrue("una transferencia en curso no se toca", nuevo.exists())
    }

    // --- cifrado en reposo (fase 8 del ratchet) ---

    @Test
    fun `el archivo ensamblado no queda en claro en el disco`() = runBlocking {
        val s = store()
        s.onMeta(ANA, "f-cifrado", meta)
        s.onChunk(ANA, "f-cifrado", 0, chunks[0])
        s.onChunk(ANA, "f-cifrado", 1, chunks[1])
        val f = s.onChunk(ANA, "f-cifrado", 2, chunks[2])!!

        val enDisco = File(f.path).readBytes()
        assertFalse(
            "el contenido no puede leerse del fichero tal cual",
            String(enDisco).contains("0123456789"),
        )
        assertTrue("debe llevar la marca del almacén", vault().isSealed(enDisco))
        // Y lo que devuelve el almacén sigue siendo el archivo original.
        assertArrayEquals("0123456789".toByteArray(), s.read(f.path))
    }

    @Test
    fun `los trozos y la meta del staging tampoco quedan en claro`() = runBlocking {
        val s = store()
        s.onMeta(ANA, "f-staging", meta)
        s.onChunk(ANA, "f-staging", 0, "0123".toByteArray())

        val dir = staging("f-staging")
        assertTrue(vault().isSealed(File(dir, "meta.txt").readBytes()))
        val trozo = File(dir, "0.chunk").readBytes()
        assertTrue(vault().isSealed(trozo))
        assertFalse(String(trozo).contains("0123"))
    }

    /** Un adjunto de antes del cifrado sigue abriéndose: no se pierde nada al actualizar. */
    @Test
    fun `un adjunto anterior, en claro, se sigue leyendo`() = runBlocking {
        val s = store()
        val viejo = File(tmp.root, "krypta_files/f-viejo/foto.jpg").apply {
            parentFile!!.mkdirs()
            writeBytes("JPEG de toda la vida".toByteArray())
        }
        assertArrayEquals("JPEG de toda la vida".toByteArray(), s.read(viejo.absolutePath))
    }

    @Test
    fun `la copia del emisor se guarda cifrada y se puede volver a leer`() = runBlocking {
        val s = store()
        val path = s.saveSent("nota-voz.m4a", "audio crudo".toByteArray())!!

        assertFalse(String(File(path).readBytes()).contains("audio crudo"))
        assertArrayEquals("audio crudo".toByteArray(), s.read(path))
    }

    /** `read` no puede convertirse en un lector de cualquier fichero del dispositivo. */
    @Test
    fun `read no sale del almacen`() = runBlocking {
        val s = store()
        val fuera = File(tmp.root, "secreto.txt").apply { writeBytes("nada que ver".toByteArray()) }
        assertNull(s.read(fuera.absolutePath))
    }

    // --- Nombres que elige el otro extremo (E-11, docs/AUDITORIA-2026-12-18.md) ---

    private fun uno(nombre: String, size: Long = 4L) = IncomingFileMeta(nombre, "text/plain", size, 1)

    /** Con `fileId = "sent"`, vaciar un chat borraba lo enviado a **todos** los contactos. */
    @Test
    fun `un fileId con nombre de carpeta del almacen no alcanza lo de los demas`() = runBlocking {
        val s = store()
        val propia = s.saveSent("para-bob.pdf", "lo que envié a Bob".toByteArray())!!
        s.onMeta(BOB, "de-bob", meta)
        s.onMeta(BOB, "entero", uno("b.txt"))
        val deBob = s.onChunk(BOB, "entero", 0, "data".toByteArray())!!

        for (id in listOf("sent", "staging", "incoming", "received", "", ".", "..", "../sent")) {
            s.onMeta(ANA, id, uno("cebo.txt"))
            val cebo = s.onChunk(ANA, id, 0, "cebo".toByteArray())!!
            s.deleteLocal(ANA, id, cebo.path)
            assertFalse("«$id» sí se borra", File(cebo.path).exists())
            assertArrayEquals("«$id»", "lo que envié a Bob".toByteArray(), s.read(propia))
            assertArrayEquals("«$id»", "data".toByteArray(), s.read(deBob.path))
            assertTrue("«$id»", staging("de-bob", BOB).isDirectory)
        }
    }

    @Test
    fun `dos contactos con el mismo fileId no se pisan el archivo`() = runBlocking {
        val s = store()
        s.onMeta(ANA, "igual", uno("a.txt"))
        s.onMeta(BOB, "igual", uno("a.txt"))
        val a = s.onChunk(ANA, "igual", 0, "ana!".toByteArray())!!
        val b = s.onChunk(BOB, "igual", 0, "bob!".toByteArray())!!
        assertArrayEquals("ana!".toByteArray(), s.read(a.path))
        s.deleteLocal(BOB, "igual", b.path)
        assertArrayEquals("ana!".toByteArray(), s.read(a.path))
    }

    /** Hacían fallar la escritura, y el sobre volvía del buzón en cada ciclo durante 7 días. */
    @Test
    fun `un nombre imposible de escribir en disco se recibe igual`() = runBlocking {
        val s = store()
        for ((i, nombre) in listOf("a".repeat(300) + ".pdf", "ñ".repeat(150), "a" + Char(0) + "b.pdf", "").withIndex()) {
            s.onMeta(ANA, "raro$i", uno(nombre))
            val f = s.onChunk(ANA, "raro$i", 0, "data".toByteArray())!!
            assertEquals(FileNames.safeName(nombre), f.name)
            assertArrayEquals("data".toByteArray(), s.read(f.path))
        }
        val largo = "a".repeat(250) + ".pdf"
        assertArrayEquals("copia propia", "x".toByteArray(), s.read(s.saveSent(largo, "x".toByteArray())!!))
    }

    /** El tope de tamaño solo miraba lo anunciado: los trozos podían sumar 32 MiB. */
    @Test
    fun `los trozos tienen que sumar lo que anuncio la meta`() = runBlocking {
        val s = store()
        s.onMeta(ANA, "suma", uno("a.bin"))
        assertNull("de más", s.onChunk(ANA, "suma", 0, ByteArray(60_000)))
        assertNull("de menos", s.onChunk(ANA, "suma", 0, ByteArray(3)))
        assertEquals("no queda nada ensamblado", 0, File(tmp.root, "krypta_files/received").listFiles().orEmpty().size)
        // Y un reenvío correcto lo arregla.
        assertArrayEquals("data".toByteArray(), s.read(s.onChunk(ANA, "suma", 0, "data".toByteArray())!!.path))
    }

    @Test
    fun `el nombre del archivo no queda a la vista en el disco`() = runBlocking {
        val s = store()
        s.saveSent("id-despido.pdf", "x".toByteArray())
        s.onMeta(ANA, "n", uno("despido.pdf"))
        s.onChunk(ANA, "n", 0, "data".toByteArray())
        assertTrue(File(tmp.root, "krypta_files").walk().none { "despido" in it.name })
    }

    /** Lo recibido antes de E-11 vive en `<base>/<fileId>/<nombre>`: se borra con su carpeta. */
    @Test
    fun `un adjunto del esquema anterior se borra por su ruta y sin llevarse carpetas ajenas`() = runBlocking {
        val s = store()
        val propia = s.saveSent("para-bob.pdf", "propia".toByteArray())!!
        val base = File(tmp.root, "krypta_files")
        val viejo = File(base, "uuid-viejo/foto.jpg").apply { parentFile!!.mkdirs(); writeText("jpeg") }
        val cebo = File(base, "sent/cebo.txt").apply { writeText("cebo") } // recibido antes, con fileId = "sent"

        s.deleteLocal(ANA, "uuid-viejo", viejo.path)
        s.deleteLocal(ANA, "sent", cebo.path)

        assertFalse(viejo.parentFile!!.exists())
        assertFalse(cebo.exists())
        assertArrayEquals("propia".toByteArray(), s.read(propia))
    }

    /** Sus sobres ya se confirmaron: si la actualización no la encontrara, el archivo se perdía. */
    @Test
    fun `una transferencia a medias de la version anterior se completa`() = runBlocking {
        val s = store()
        s.onMeta(ANA, "a-medias", meta)
        s.onChunk(ANA, "a-medias", 0, chunks[0])
        s.onChunk(ANA, "a-medias", 1, chunks[1])
        val viejo = File(tmp.root, "krypta_files/staging/a-medias").apply { parentFile!!.mkdirs() }
        assertTrue(staging("a-medias").renameTo(viejo))

        val f = store().onChunk(ANA, "a-medias", 2, chunks[2])!!
        assertArrayEquals("0123456789".toByteArray(), store().read(f.path))
        assertFalse(viejo.exists())
    }

    private companion object {
        const val ANA = "12D3KooWAna"
        const val BOB = "12D3KooWBob"
    }
}
