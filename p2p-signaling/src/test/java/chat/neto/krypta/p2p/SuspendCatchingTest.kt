package chat.neto.krypta.p2p

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §5.3 de docs/AUDITORIA-2026-12-14.md: `runCatching` en código `suspend`. */
class SuspendCatchingTest {

    /**
     * Con `runCatching`, un bucle cuyo plazo vence sigue dando vueltas y anota un «fallo» por
     * cada una (así salían «buzón: Timed out…» y una línea por contacto en `announceAndFind`).
     * Con [runSuspendCatching] la cancelación sale a la primera y no se anota nada.
     */
    @Test
    fun `un plazo vencido corta el bucle y no se anota como fallo`() = runTest {
        val conLaBiblioteca = mutableListOf<String>()
        withTimeoutOrNull(1_000) {
            for (i in 1..5) runCatching { awaitCancellation() }.onFailure { conLaBiblioteca += "fallo $i" }
        }
        assertEquals("el comportamiento que se corrige", 5, conLaBiblioteca.size)

        val conLaNueva = mutableListOf<String>()
        val r = withTimeoutOrNull(1_000) {
            for (i in 1..5) runSuspendCatching { awaitCancellation() }.onFailure { conLaNueva += "fallo $i" }
        }
        assertNull(r)
        assertTrue(conLaNueva.toString(), conLaNueva.isEmpty())
    }

    /**
     * Una `CancellationException` suelta, sin que nadie nos cancele, es un fallo normal:
     * relanzarla podría tumbar el bucle WAN, que no tiene quien lo vuelva a arrancar.
     */
    @Test
    fun `una CancellationException suelta es un fallo, no una cancelacion`() = runTest {
        val r = runSuspendCatching { throw CancellationException("canal cerrado") }
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull() is CancellationException)
    }

    @Test
    fun `los errores normales y los exitos pasan igual que con runCatching`() = runTest {
        assertEquals(7, runSuspendCatching { 7 }.getOrNull())
        assertTrue(runSuspendCatching { error("red") }.exceptionOrNull() is IllegalStateException)
    }
}
