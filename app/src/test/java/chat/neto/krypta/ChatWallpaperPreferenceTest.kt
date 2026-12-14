package chat.neto.krypta

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatWallpaperPreferenceTest {

    @Test
    fun `el fondo por defecto es Krypta`() {
        assertEquals(ChatWallpaper.MOTIFS, ChatWallpaperPreference.DEFAULT)
    }

    @Test
    fun `un valor ausente o desconocido cae al fondo por defecto`() {
        assertEquals(ChatWallpaperPreference.DEFAULT, ChatWallpaperPreference.read(null))
        assertEquals(ChatWallpaperPreference.DEFAULT, ChatWallpaperPreference.read(""))
        assertEquals(ChatWallpaperPreference.DEFAULT, ChatWallpaperPreference.read("PLANTILLA_RETIRADA"))
    }

    @Test
    fun `quien eligio liso lo conserva`() {
        assertEquals(ChatWallpaper.PLAIN, ChatWallpaperPreference.read("PLAIN"))
    }

    @Test
    fun `cada plantilla se lee tal como se guarda`() {
        for (w in ChatWallpaper.entries) {
            assertEquals(w, ChatWallpaperPreference.read(w.name))
        }
    }
}
