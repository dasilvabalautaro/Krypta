package chat.neto.krypta.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNamesTest {

    @Test
    fun `un nombre normal no cambia`() {
        for (n in listOf("informe final.pdf", "niño ñandú.jpg", "👨‍👩‍👧 familia.png", "sin extension", ".oculto", "契約書.docx"))
            assertEquals(n, FileNames.safeName(n))
    }

    @Test
    fun `no sale de la carpeta ni se queda en blanco`() {
        assertEquals(".._.._evil.sh", FileNames.safeName("../../evil.sh"))
        assertEquals("a_b", FileNames.safeName("a\\b"))
        for (n in listOf("", "  ", ".", "..", "\n", Char(0).toString())) assertEquals("archivo", FileNames.safeName(n))
    }

    /** Con la marca de derecha a izquierda, un APK se lee como si fuera un JPG. */
    @Test
    fun `quita controles y marcas de direccion`() {
        assertEquals("fotogpj.apk", FileNames.safeName("foto" + Char(0x202E) + "gpj.apk"))
        assertEquals("ab.txt", FileNames.safeName("a" + Char(0) + "\n\r" + Char(0x2028) + Char(0x2066) + "b.txt"))
    }

    @Test
    fun `recorta por bytes, sin partir caracteres y con la extension`() {
        for (letra in listOf("a", "ñ", "契", "😀")) {
            val n = FileNames.safeName(letra.repeat(300) + ".pdf")
            val bytes = n.toByteArray().size
            assertTrue("$letra: $bytes", bytes in FileNames.MAX_NAME_BYTES - 3..FileNames.MAX_NAME_BYTES)
            assertTrue(n.endsWith(".pdf"))
            assertFalse("carácter partido", n.contains('\uFFFD') || String(n.toByteArray()) != n)
        }
        // Una «extensión» desmesurada no es una extensión.
        assertEquals("a." + "b".repeat(198), FileNames.safeName("a." + "b".repeat(300)))
    }

    @Test
    fun `un tipo sin forma de tipo pasa a ser el generico`() {
        for (m in listOf("image/gif", "text/plain; charset=utf-8", "*/*")) assertEquals(m, FileNames.safeMime(m))
        for (m in listOf("", "pdf", "a/" + "b".repeat(200), "a/b" + Char(0))) assertEquals(FileNames.FALLBACK_MIME, FileNames.safeMime(m))
    }
}
