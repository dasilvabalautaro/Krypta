package chat.neto.krypta

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** El tipo con el que se guarda una imagen sale de sus bytes, no de lo que diga quien la envió. */
class GalleryImageTypeTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private val padding = ByteArray(8)

    @Test
    fun `reconoce los formatos que pinta el chat`() {
        assertEquals(GalleryImageType.JPEG, GalleryImageType.of(bytes(0xFF, 0xD8, 0xFF, 0xE0) + padding))
        assertEquals(
            GalleryImageType.PNG,
            GalleryImageType.of(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + padding),
        )
        assertEquals(GalleryImageType.GIF, GalleryImageType.of("GIF89a".toByteArray() + padding))
        assertEquals(GalleryImageType.WEBP, GalleryImageType.of("RIFF\u0001\u0001\u0001\u0001WEBPVP8 ".toByteArray()))
    }

    @Test
    fun `lo que no es una imagen no se guarda`() {
        assertNull(GalleryImageType.of(ByteArray(0)))
        assertNull(GalleryImageType.of(bytes(0xFF, 0xD8)))
        assertNull("un RIFF de audio no es WebP", GalleryImageType.of("RIFF\u0001\u0001\u0001\u0001WAVEfmt ".toByteArray()))
        assertNull("RIFF cortado", GalleryImageType.of("RIFF".toByteArray()))
        assertNull(GalleryImageType.of("<html></html>".toByteArray()))
    }
}
