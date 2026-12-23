package chat.neto.krypta.nativebridge

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Lo que [IdentityStore] da por guardado está en disco (E-3 de docs/AUDITORIA-2026-12-18.md). */
class DurableIdentityPrefsTest {

    private open class Wrapper : KeyWrapper {
        override fun wrap(plain: ByteArray) = byteArrayOf(0x7F) + plain.reversedArray()
        override fun unwrap(wrapped: ByteArray) = wrapped.drop(1).toByteArray().reversedArray()
    }

    private val mine = ByteArray(32) { (it + 1).toByte() }
    private val imported = ByteArray(32) { (it + 100).toByte() }

    private fun b64(b: ByteArray) = java.util.Base64.getEncoder().encodeToString(b)
    private fun wrappedMine() = mapOf(IdentityStore.KEY_WRAPPED to b64(Wrapper().wrap(mine)))
    private fun plainMine() = mapOf(IdentityStore.KEY_PLAIN to b64(mine))

    private fun store(prefs: DiskBackedPrefs, wrapper: KeyWrapper = Wrapper(), generate: () -> ByteArray = { error("no") }) =
        IdentityStore(DurableIdentityPrefs(prefs), wrapper, generate)

    /** Lo que cargaría el arranque siguiente si el proceso muriera ahora. */
    private fun afterDeath(prefs: DiskBackedPrefs) = store(DiskBackedPrefs(prefs.disk)).load()

    @Test
    fun `una identidad nueva esta en disco antes de usarse`() {
        val prefs = DiskBackedPrefs()
        store(prefs, generate = { mine }).load()
        assertArrayEquals(mine, afterDeath(prefs))
    }

    @Test
    fun `la importada esta en disco antes de ofrecer cerrar Krypta`() {
        val prefs = DiskBackedPrefs(wrappedMine())
        store(prefs).save(imported)
        assertArrayEquals(imported, afterDeath(prefs))
    }

    @Test
    fun `si no se puede guardar la importada falla y sigue la anterior`() {
        val prefs = DiskBackedPrefs(wrappedMine()).apply { diskFails = true }
        val store = store(prefs)

        assertNotNull(runCatching { store.save(imported) }.exceptionOrNull())

        assertArrayEquals(mine, store.load())
        assertArrayEquals(mine, afterDeath(prefs))
    }

    @Test
    fun `sin poder escribir, la identidad en claro se sigue usando y se dice`() {
        val prefs = DiskBackedPrefs(plainMine()).apply { diskFails = true }
        val store = store(prefs)

        assertArrayEquals(mine, store.load())

        assertEquals(false, store.storage().wrapped)
        assertNotNull("sin motivo no se puede diagnosticar", store.storage().failure)
        assertArrayEquals(mine, afterDeath(prefs))
    }

    @Test
    fun `sin poder borrar la copia que sobra, la identidad se abre y se sigue avisando`() {
        val prefs = DiskBackedPrefs(wrappedMine() + plainMine()).apply { diskFails = true }
        val store = store(prefs)

        assertArrayEquals(mine, store.load())
        assertEquals("la copia en claro sigue en disco", false, store.storage().wrapped)
    }

    @Test
    fun `importar mientras se migra la anterior no pierde la importada`() {
        val migrating = CountDownLatch(1)
        val saved = CountDownLatch(1)
        val wrapper = object : Wrapper() {
            override fun wrap(plain: ByteArray): ByteArray {
                if (plain.contentEquals(mine)) {
                    migrating.countDown()
                    saved.await(500, TimeUnit.MILLISECONDS) // con cerrojo vence: el otro espera
                }
                return super.wrap(plain)
            }
        }
        val prefs = DiskBackedPrefs(plainMine())
        val store = store(prefs, wrapper)

        val loading = thread { store.load() }
        assertTrue(migrating.await(5, TimeUnit.SECONDS))
        store.save(imported)
        saved.countDown()
        loading.join(5_000)

        assertArrayEquals(imported, store.load())
    }
}
