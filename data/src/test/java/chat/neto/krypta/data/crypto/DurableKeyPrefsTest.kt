package chat.neto.krypta.data.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Una clave que no está en disco no se usa para nada (E-3 de docs/AUDITORIA-2026-12-18.md). */
class DurableKeyPrefsTest {

    private object Vault : KeyVault {
        override fun wrap(plain: ByteArray) = byteArrayOf(0x2A) + plain.reversedArray()
        override fun unwrap(wrapped: ByteArray) = wrapped.drop(1).toByteArray().reversedArray()
    }

    @Test
    fun `la frase-clave esta en disco antes de que nadie la use`() {
        val prefs = DiskBackedPrefs()

        val passphrase = DatabaseKey(DurableKeyPrefs(prefs), Vault).passphrase()

        // El proceso muere aquí: el arranque siguiente solo tiene lo que hubiera en disco.
        val next = DatabaseKey(DurableKeyPrefs(DiskBackedPrefs(prefs.disk)), Vault).passphrase()
        assertArrayEquals("la base se quedaría cifrada con una clave perdida", passphrase, next)
    }

    @Test
    fun `si no se puede guardar falla, y el reintento no la da por guardada`() {
        val prefs = DiskBackedPrefs().apply { diskFails = true }
        val key = DatabaseKey(DurableKeyPrefs(prefs), Vault)

        // Dos veces: `commit` deja el valor en memoria aunque falle, y la segunda lo encontraría.
        repeat(2) { assertNotNull("intento $it", runCatching { key.passphrase() }.exceptionOrNull()) }
        assertNull(prefs.getString(DatabaseKey.KEY_WRAPPED, null))

        prefs.diskFails = false
        key.passphrase()
        assertEquals(setOf(DatabaseKey.KEY_WRAPPED), prefs.disk.keys)
    }

    @Test
    fun `un fallo al sustituir conserva el valor anterior`() {
        val prefs = DiskBackedPrefs(mapOf("k" to "antes")).apply { diskFails = true }

        assertNotNull(runCatching { DurableKeyPrefs(prefs).put("k", "despues") }.exceptionOrNull())

        assertEquals("antes", prefs.getString("k", null))
    }
}
