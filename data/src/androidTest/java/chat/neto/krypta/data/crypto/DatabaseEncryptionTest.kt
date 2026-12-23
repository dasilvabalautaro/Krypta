package chat.neto.krypta.data.crypto

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * El cifrado de la base existente, que es la parte con datos reales de por medio: si sale mal,
 * el usuario pierde su historial y no hay copia de seguridad que lo devuelva.
 *
 * Instrumentado porque SQLCipher es código nativo. Como el resto de `:data`, corre en su propio
 * paquete (`chat.neto.krypta.data.test`) y no toca la app instalada.
 */
@RunWith(AndroidJUnit4::class)
class DatabaseEncryptionTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val passphrase = ByteArray(32) { (it + 1).toByte() }
    private lateinit var db: File

    @Before
    fun preparar() {
        db = File(ctx.cacheDir, "prueba-cifrado.db")
        // Ojo al `-journal`: un diario caliente que quede de una ejecución interrumpida bloquea
        // la apertura en solo-lectura de la siguiente, y el test se queda colgado sin decir por
        // qué. Pasó de verdad mientras se escribía esto.
        listOf("", "-wal", "-shm", "-journal").forEach { File(db.path + it).delete() }
        listOf("", "-wal", "-shm", "-journal").forEach { File(db.path + ".cipher.tmp" + it).delete() }
    }

    /** Crea una base **en claro** con datos y una versión de esquema, como la de antes. */
    private fun crearEnClaro() {
        val plain = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(db, null)
        plain.execSQL("CREATE TABLE contacts (id TEXT PRIMARY KEY, displayName TEXT)")
        plain.execSQL("INSERT INTO contacts VALUES ('12D3KooWX', 'Ana')")
        plain.execSQL("INSERT INTO contacts VALUES ('12D3KooWY', 'Beto')")
        plain.version = 6
        plain.close()
    }

    @Test
    fun cifraLaBaseConservandoDatosYVersion() {
        crearEnClaro()
        assertTrue("de partida debe estar en claro", DatabaseEncryption.needsEncrypting(db))
        // Y sus datos se leen con un simple grep del fichero, que es justo el problema.
        assertTrue(db.readBytes().toString(Charsets.ISO_8859_1).contains("Ana"))

        DatabaseEncryption.encryptInPlace(db, passphrase)

        assertFalse("ya no debe ser una base en claro", DatabaseEncryption.needsEncrypting(db))
        assertFalse(
            "los nombres no pueden seguir legibles en el fichero",
            db.readBytes().toString(Charsets.ISO_8859_1).contains("Ana"),
        )

        SqlCipher.load()
        val cifrada = net.zetetic.database.sqlcipher.SQLiteDatabase
            .openOrCreateDatabase(db, passphrase, null, null)
        try {
            // `sqlcipher_export` NO copia user_version: si no se copia a mano, Room ve una base
            // "recién creada" y podría recrear las tablas encima de los datos del usuario.
            assertEquals("la versión de esquema debe conservarse", 6, cifrada.version)
            cifrada.rawQuery("SELECT displayName FROM contacts ORDER BY id", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Ana", c.getString(0))
                assertTrue(c.moveToNext())
                assertEquals("Beto", c.getString(0))
                assertFalse("no debe haber filas de más", c.moveToNext())
            }
        } finally {
            cifrada.close()
        }
    }

    @Test
    fun esIdempotente() {
        crearEnClaro()
        DatabaseEncryption.encryptInPlace(db, passphrase)
        val despuesDelPrimero = db.readBytes()

        // Un segundo arranque no debe volver a tocarla (ni, sobre todo, cifrar lo ya cifrado).
        DatabaseEncryption.encryptInPlace(db, passphrase)

        assertArrayEqualsPrefijo(despuesDelPrimero, db.readBytes())
        assertFalse(File(db.path + ".cipher.tmp").exists())
    }

    @Test
    fun noHaceNadaSiNoHayBase() {
        assertFalse(DatabaseEncryption.needsEncrypting(db))
        DatabaseEncryption.encryptInPlace(db, passphrase) // no debe lanzar
        assertFalse(db.exists())
    }

    // --- Cortes a mitad (tarea 16 de docs/AUDITORIA-2026-12-18.md) ---

    /**
     * Clave en el formato directo de SQLCipher (`x'…'`), que se salta la derivación. Estos tests
     * abren la base muchas veces, y HiOS congela el paquete de pruebas a los ~5 s de arrancar.
     */
    private val claveDirecta = ("x'" + "0123456789abcdef".repeat(4) + "'").toByteArray(Charsets.US_ASCII)

    /** El proceso muere: lo que venga después en `encryptInPlace` no llega a ejecutarse. */
    private class Muerte : RuntimeException("proceso muerto")

    private val renombraYMuere = { nueva: File, vieja: File ->
        check(nueva.renameTo(vieja))
        throw Muerte()
    }

    /**
     * Deja en [db] lo que deja un proceso que muere con la base abierta: el fichero y su diario
     * tal como estaban. Se copian con la base de origen abierta, porque al cerrarla SQLite los
     * recogería. [preparar] recibe la base de origen y la deja en el estado que se quiere copiar.
     */
    private fun dejarComoTrasMorir(sufijos: List<String>, preparar: (android.database.sqlite.SQLiteDatabase) -> Unit) {
        val viva = File(ctx.cacheDir, "prueba-cifrado-viva.db")
        val restos = listOf("", "-wal", "-shm", "-journal")
        restos.forEach { File(viva.path + it).delete() }
        val origen = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(viva, null)
        try {
            preparar(origen)
            sufijos.forEach { File(viva.path + it).copyTo(File(db.path + it), overwrite = true) }
        } finally {
            origen.close()
            restos.forEach { File(viva.path + it).delete() }
        }
    }

    private fun insertar(base: android.database.sqlite.SQLiteDatabase, ids: IntRange) {
        base.beginTransaction()
        ids.forEach { base.execSQL("INSERT INTO messages VALUES ($it, 'mensaje en claro $it')") }
        base.setTransactionSuccessful()
        base.endTransaction()
    }

    /** 500 filas en modo WAL; las [enLaBase] primeras ya volcadas al fichero, el resto solo en el `-wal`. */
    private fun crearConWal(enLaBase: Int, sufijos: List<String> = listOf("", "-wal")) {
        dejarComoTrasMorir(sufijos) { base ->
            check(base.enableWriteAheadLogging())
            base.rawQuery("PRAGMA wal_autocheckpoint = 0", null).use { it.moveToFirst() }
            base.execSQL("CREATE TABLE messages (id INTEGER PRIMARY KEY, body TEXT)")
            base.version = 6
            if (enLaBase > 0) insertar(base, 1..enLaBase)
            base.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            insertar(base, enLaBase + 1..500)
        }
        assertTrue("sin nada en el -wal el test no prueba nada", File(db.path + "-wal").length() > 0)
    }

    /** Un arranque entero, con la base en WAL como la abre Room. Devuelve los textos que se leen. */
    private fun arrancarYLeer(): List<String> {
        DatabaseEncryption.encryptInPlace(db, claveDirecta)
        SqlCipher.load()
        val base = net.zetetic.database.sqlcipher.SQLiteDatabase.openOrCreateDatabase(db, claveDirecta, null, null)
        try {
            base.enableWriteAheadLogging()
            assertEquals(6, base.version)
            return base.rawQuery("SELECT body FROM messages ORDER BY id", null).use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0)) }
            }
        } finally {
            base.close()
        }
    }

    private fun comprobarTresArranques() {
        val esperado = (1..500).map { "mensaje en claro $it" }
        repeat(3) { n -> assertEquals("arranque ${n + 1}", esperado, arrancarYLeer()) }
        assertFalse(DatabaseEncryption.needsEncrypting(db))
        listOf("", "-wal", "-shm", "-journal").map { File(db.path + it) }.filter { it.exists() }.forEach {
            assertFalse(
                "queda texto en claro en ${it.name}",
                it.readBytes().toString(Charsets.ISO_8859_1).contains("mensaje en claro"),
            )
        }
    }

    private fun cifrarMuriendo(sustituir: (File, File) -> Boolean) {
        try {
            DatabaseEncryption.encryptInPlace(db, claveDirecta, sustituir)
        } catch (_: Muerte) {
            return
        }
        org.junit.Assert.fail("el corte no llegó a ocurrir")
    }

    @Test
    fun morirTrasSustituirConTodoEnElWalNoPierdeNada() {
        crearConWal(enLaBase = 0)
        cifrarMuriendo(renombraYMuere)
        comprobarTresArranques()
    }

    @Test
    fun morirTrasSustituirConParteEnElWalNoPierdeNada() {
        crearConWal(enLaBase = 400)
        cifrarMuriendo(renombraYMuere)
        comprobarTresArranques()
    }

    @Test
    fun morirAntesDeSustituirDejaLaBaseViejaEntera() {
        crearConWal(enLaBase = 400, sufijos = listOf("", "-wal", "-shm"))
        cifrarMuriendo { _, _ -> throw Muerte() }
        assertTrue(DatabaseEncryption.needsEncrypting(db))
        comprobarTresArranques()
    }

    @Test
    fun siNoSePuedeSustituirLaBaseViejaSigueAhi() {
        crearConWal(enLaBase = 400)
        val fallo = runCatching { DatabaseEncryption.encryptInPlace(db, claveDirecta) { _, _ -> false } }
        assertTrue(fallo.exceptionOrNull() is IllegalStateException)
        assertTrue("no se borra la única copia que hay", DatabaseEncryption.needsEncrypting(db))
        comprobarTresArranques()
    }

    /** Los móviles con poca memoria no usan WAL: ahí lo que queda es un `-journal` por deshacer. */
    @Test
    fun unDiarioDeTransaccionAMediasSeDeshaceAntesDeCopiar() {
        dejarComoTrasMorir(listOf("", "-journal")) { base ->
            base.rawQuery("PRAGMA journal_mode = DELETE", null).use { it.moveToFirst() }
            base.execSQL("CREATE TABLE messages (id INTEGER PRIMARY KEY, body TEXT)")
            base.version = 6
            insertar(base, 1..500)
            // Con la caché mínima, los cambios sin confirmar ya se escriben en el fichero.
            base.execSQL("PRAGMA cache_size = 1")
            base.beginTransaction()
            base.execSQL("UPDATE messages SET body = 'a medias ' || id")
        }
        assertTrue("el fichero debe llevar cambios sin confirmar", db.readBytes().toString(Charsets.ISO_8859_1).contains("a medias"))
        cifrarMuriendo(renombraYMuere)
        comprobarTresArranques()
    }

    /** Compara la cabecera: el resto del fichero puede variar por el diario de SQLite. */
    private fun assertArrayEqualsPrefijo(esperado: ByteArray, real: ByteArray) {
        val n = minOf(64, esperado.size, real.size)
        assertTrue(
            "la base ya cifrada no debía volver a transformarse",
            esperado.copyOfRange(0, n).contentEquals(real.copyOfRange(0, n)),
        )
    }
}
