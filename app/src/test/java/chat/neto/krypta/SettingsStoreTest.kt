package chat.neto.krypta

import chat.neto.krypta.data.crypto.KeyPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [SettingsStore] sobre un fichero de preferencias en memoria. */
class SettingsStoreTest {

    private class MapPrefs(val map: MutableMap<String, String> = mutableMapOf()) : KeyPrefs {
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
    }

    @Test
    fun `sin nada guardado da los valores por defecto de siempre`() {
        val store = SettingsStore(MapPrefs(), appLockEnabled = { false })
        assertEquals(ThemeMode.SYSTEM, store.themeMode.value)
        assertEquals(ChatWallpaperPreference.DEFAULT, store.wallpaper.value)
        assertEquals(NotificationContent.NAME_AND_MESSAGE, store.notificationContent.value)
    }

    @Test
    fun `lo elegido sobrevive a un reinicio del proceso`() {
        val prefs = MapPrefs()
        SettingsStore(prefs, appLockEnabled = { false }).apply {
            setThemeMode(ThemeMode.DARK)
            setWallpaper(ChatWallpaper.PLAIN)
            setNotificationContent(NotificationContent.NOTHING)
        }
        val again = SettingsStore(prefs, appLockEnabled = { false })
        assertEquals(ThemeMode.DARK, again.themeMode.value)
        assertEquals(ChatWallpaper.PLAIN, again.wallpaper.value)
        assertEquals(NotificationContent.NOTHING, again.notificationContent.value)
    }

    @Test
    fun `lee las claves que guardaban las versiones anteriores`() {
        // Quien actualiza desde la 1.7.1 conserva lo que eligió: mismas claves, mismos valores.
        val prefs = MapPrefs(
            mutableMapOf(
                "theme_mode" to "LIGHT",
                "chat_wallpaper" to "DOTS",
                "notification_content" to "NAME_ONLY",
            ),
        )
        val store = SettingsStore(prefs, appLockEnabled = { false })
        assertEquals(ThemeMode.LIGHT, store.themeMode.value)
        assertEquals(ChatWallpaper.DOTS, store.wallpaper.value)
        assertEquals(NotificationContent.NAME_ONLY, store.notificationContent.value)
    }

    @Test
    fun `un valor corrupto cae al de por defecto`() {
        val prefs = MapPrefs(
            mutableMapOf(
                "theme_mode" to "x",
                "chat_wallpaper" to "PLANTILLA_RETIRADA",
                "notification_content" to "",
            ),
        )
        val store = SettingsStore(prefs, appLockEnabled = { false })
        assertEquals(ThemeMode.SYSTEM, store.themeMode.value)
        assertEquals(ChatWallpaperPreference.DEFAULT, store.wallpaper.value)
        assertEquals(NotificationContent.NAME_AND_MESSAGE, store.notificationContent.value)
    }

    @Test
    fun `el aviso de la galeria se da una vez por tipo de copia y sobrevive al reinicio`() {
        val prefs = MapPrefs()
        val store = SettingsStore(prefs, appLockEnabled = { false })
        assertTrue(store.needsGalleryNotice(GalleryCopy.PHOTO))
        assertTrue("preguntar no es aceptar", store.needsGalleryNotice(GalleryCopy.PHOTO))

        store.galleryNoticeAccepted(GalleryCopy.PHOTO)

        val again = SettingsStore(prefs, appLockEnabled = { false })
        assertFalse(again.needsGalleryNotice(GalleryCopy.PHOTO))
        assertTrue("la captura expone más: avisa aparte", again.needsGalleryNotice(GalleryCopy.SCREENSHOT))
    }

    @Test
    fun `el contenido efectivo sigue al bloqueo de la app en el momento`() {
        var locked = false
        val store = SettingsStore(MapPrefs(), appLockEnabled = { locked })
        assertEquals(NotificationContent.NAME_AND_MESSAGE, store.effectiveNotificationContent())
        locked = true
        assertEquals(NotificationContent.NAME_ONLY, store.effectiveNotificationContent())
        store.setNotificationContent(NotificationContent.NOTHING)
        assertEquals(NotificationContent.NOTHING, store.effectiveNotificationContent())
    }
}
