package chat.neto.krypta.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageLimitsTest {

    @Test
    fun `lo que envia Krypta cabe`() {
        assertTrue(ImageLimits.inlineFits(1280, 1280))
        assertTrue(ImageLimits.inlineFits(1280, 1))
    }

    @Test
    fun `una foto en linea se limita por cada lado`() {
        assertTrue(ImageLimits.inlineFits(2048, 2048))
        assertFalse(ImageLimits.inlineFits(2049, 1))
        assertFalse(ImageLimits.inlineFits(1, 2049))
        assertFalse(ImageLimits.inlineFits(12_000, 12_000))
    }

    @Test
    fun `un adjunto se limita por pixeles`() {
        assertTrue(ImageLimits.attachmentFits(4608, 3456)) // foto de 16 Mpx
        assertTrue(ImageLimits.attachmentFits(4096, 4096))
        assertFalse(ImageLimits.attachmentFits(4097, 4096))
        assertFalse(ImageLimits.attachmentFits(16_000, 16_000))
    }

    @Test
    fun `el producto no desborda un Int`() {
        // 65536 × 65536 = 2^32, que en un Int es 0 y pasaría cualquier tope.
        assertFalse(ImageLimits.attachmentFits(65_536, 65_536))
        assertFalse(ImageLimits.attachmentFits(Int.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test
    fun `sin tamano no se decodifica`() {
        assertFalse(ImageLimits.inlineFits(0, 10))
        assertFalse(ImageLimits.inlineFits(-1, -1))
        assertFalse(ImageLimits.attachmentFits(-1, -1))
    }
}
