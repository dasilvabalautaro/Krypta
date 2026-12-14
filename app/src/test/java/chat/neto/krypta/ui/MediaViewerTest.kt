package chat.neto.krypta.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Test

/** Tope del arrastre de una foto ampliada en el visor a pantalla completa ([clampOffset]). */
class MediaViewerTest {

    private val screen = Size(1000f, 2000f)

    /** Por componentes: `Offset` compara bits y -0.0 no es 0.0 (el tope de un eje sin margen). */
    private fun assertOffset(expected: Offset, actual: Offset) {
        assertEquals(expected.x, actual.x, 0.001f)
        assertEquals(expected.y, actual.y, 0.001f)
    }

    @Test
    fun `sin ampliar la foto queda centrada`() {
        assertOffset(Offset.Zero, clampOffset(Offset(300f, -400f), 1f, screen, aspect = 1f))
    }

    @Test
    fun `ampliada no deja ver mas alla de sus bordes`() {
        // Foto cuadrada encajada en 1000x1000; al doble mide 2000x2000 sobre 1000x2000:
        // se puede mover 500 a cada lado en horizontal y nada en vertical.
        val clamped = clampOffset(Offset(9_000f, 9_000f), 2f, screen, aspect = 1f)
        assertOffset(Offset(500f, 0f), clamped)
        assertOffset(Offset(-500f, 0f), clampOffset(Offset(-9_000f, -9_000f), 2f, screen, aspect = 1f))
    }

    @Test
    fun `dentro del margen el desplazamiento no se toca`() {
        assertOffset(Offset(120f, 0f), clampOffset(Offset(120f, 0f), 2f, screen, aspect = 1f))
    }

    @Test
    fun `sin proporcion conocida se topa con la pantalla`() {
        // GIF: se toma la pantalla entera como contenido (2000x4000 al doble).
        assertOffset(Offset(500f, 1000f), clampOffset(Offset(9_000f, 9_000f), 2f, screen, aspect = null))
    }

    @Test
    fun `foto alta se topa por su alto`() {
        // 1:4 encajada en 1000x2000 → 500x2000; al triple 1500x6000: ±250 y ±2000.
        assertOffset(Offset(250f, 2000f), clampOffset(Offset(9_000f, 9_000f), 3f, screen, aspect = 0.25f))
    }
}
