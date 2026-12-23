package chat.neto.krypta.nativebridge

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sin host, la app decía «conectado» y daba por enviado lo que no había salido (23 dic 2026). Lo que
 * se fija aquí: pedir un host que no se puede crear **lanza**, y pedirlo otra vez lo vuelve a intentar.
 */
class HostHolderTest {

    private class FakeHost(var allowed: String?)

    private fun holder(create: (String?) -> FakeHost) =
        HostHolder(create = create, applyPeers = { h, peers -> h.allowed = peers })

    @Test
    fun `sin host se lanza, y el siguiente que lo pide lo vuelve a intentar`() = runBlocking {
        var attempts = 0
        val host = holder { if (++attempts < 3) error("sin red") else FakeHost(it) }

        repeat(2) {
            val e = runCatching { host.get() }.exceptionOrNull()
            assertEquals("el nodo no arranca: sin red", e?.message)
            assertNull(host.current)
        }
        val created = host.get()
        assertSame(created, host.current)
        assertSame("una vez creado, no se crea otro", created, host.get())
        assertEquals(3, attempts)
    }

    /** `Outbox.transmit` solo atrapa `Exception`: un `Error` al enviar cerraría la app. */
    @Test
    fun `un Error de la libreria nativa sale como excepcion`() = runBlocking {
        val host = holder { throw UnsatisfiedLinkError("libgojni.so") }
        assertTrue(runCatching { host.get() }.exceptionOrNull() is IllegalStateException)
    }

    /** Un mensaje escrito nada más abrir la app: antes se daba por enviado sin salir. */
    @Test
    fun `quien lo pide mientras se crea espera al mismo`() = runBlocking {
        val creating = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        val attempts = AtomicInteger()
        val host = holder {
            attempts.incrementAndGet()
            creating.complete(Unit)
            finish.await()
            FakeHost(it)
        }
        val asked = List(4) { async(Dispatchers.IO) { host.get() } }
        withTimeout(5_000) { creating.await() }
        assertNull(host.current)
        finish.countDown()
        assertEquals(1, withTimeout(5_000) { asked.awaitAll() }.distinct().size)
        assertEquals(1, attempts.get())
    }

    @Test
    fun `la lista fijada sin host se pone al crearlo`() = runBlocking {
        var broken = true
        val host = holder { if (broken) error("todavía no") else FakeHost(it) }
        runCatching { host.get() }
        host.setAllowedPeers("ana")
        broken = false
        assertEquals("nacería con el filtro abierto", "ana", host.get().allowed)
        host.setAllowedPeers("ana\nluis")
        assertEquals("ana\nluis", host.get().allowed)
    }

    /** La lista que llega mientras se crea no se pierde entre que nace el host y se publica. */
    @Test
    fun `la lista fijada mientras se crea tambien llega`() = runBlocking {
        val creating = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        val host = holder { creating.complete(Unit); finish.await(); FakeHost(it) }
        val asked = async(Dispatchers.IO) { host.get() }
        withTimeout(5_000) { creating.await() }
        val pushed = launch(Dispatchers.IO) { host.setAllowedPeers("ana") }
        finish.countDown()
        withTimeout(5_000) { pushed.join() }
        assertEquals("ana", withTimeout(5_000) { asked.await() }.allowed)
    }
}
