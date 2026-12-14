package chat.neto.krypta.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SizedLruCacheTest {

    /** Cada valor pesa su longitud. */
    private fun cache(max: Long) = SizedLruCache<String, String>(max) { it.length.toLong() }

    @Test
    fun `al pasar del tope suelta el menos usado`() {
        val c = cache(10)
        c.put("a", "xxxx")
        c.put("b", "xxxx")
        c.put("c", "xxxx")
        assertNull(c.get("a"))
        assertEquals("xxxx", c.get("b"))
        assertEquals("xxxx", c.get("c"))
        assertEquals(8L, c.size())
    }

    @Test
    fun `un get cuenta como uso`() {
        val c = cache(10)
        c.put("a", "xxxx")
        c.put("b", "xxxx")
        c.get("a")
        c.put("c", "xxxx")
        assertEquals("xxxx", c.get("a"))
        assertNull(c.get("b"))
    }

    @Test
    fun `lo que solo ya supera el tope no se guarda ni expulsa nada`() {
        val c = cache(10)
        c.put("a", "xxxx")
        c.put("grande", "x".repeat(11))
        assertNull(c.get("grande"))
        assertEquals("xxxx", c.get("a"))
        assertEquals(4L, c.size())
    }

    @Test
    fun `reemplazar una clave descuenta el peso anterior`() {
        val c = cache(10)
        c.put("a", "xxxxxxxx")
        c.put("a", "xx")
        c.put("b", "xxxxxxxx")
        assertEquals("xx", c.get("a"))
        assertEquals("xxxxxxxx", c.get("b"))
        assertEquals(10L, c.size())
    }
}
