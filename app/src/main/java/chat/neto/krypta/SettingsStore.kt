package chat.neto.krypta

import android.content.Context
import chat.neto.krypta.data.crypto.KeyPrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Las preferencias de la UI que son puramente locales: tema, fondo del chat, contenido de los
 * avisos y qué avisos de copia a la galería ya se aceptaron. Viven en `krypta_settings`, el mismo fichero en el que `Libp2pNode` guarda el nodo
 * bootstrap y el mDNS (claves distintas), y [AppLock] su bloqueo.
 *
 * Hasta el 14 dic 2026 eran tres `object` con la misma forma (`ThemePreference`,
 * `NotificationPrivacy`, `ChatWallpaperPreference`): un `init(context)` que había que acordarse de
 * llamar, un `initialized` sin sincronizar y ninguna forma de sustituirlas en un test (§5 de
 * docs/AUDITORIA-2026-12-14.md). Ahora es un único singleton inyectado que lee lo guardado al
 * construirse, así que no hay estado «sin cargar». Lo que queda en aquellos `object` son las
 * decisiones puras (`read`, `resolveDark`, `effective`), que se prueban en la JVM.
 *
 * Nada de esto sale del teléfono ni entra en la copia `.krbk`.
 */
@Singleton
class SettingsStore internal constructor(
    private val prefs: KeyPrefs,
    private val appLockEnabled: () -> Boolean,
) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).let { sp ->
            object : KeyPrefs {
                override fun get(key: String): String? = sp.getString(key, null)
                override fun put(key: String, value: String) = sp.edit().putString(key, value).apply()
            }
        },
        // AppLock lee su propia preferencia si el proceso no ha pasado por su init (uno revivido
        // por el latido, sin Activity).
        appLockEnabled = { AppLock.isEnabled(context) },
    )

    private val _themeMode = MutableStateFlow(ThemePreference.read(prefs.get(KEY_THEME)))

    /** Claro / oscuro / según el sistema. Por defecto [ThemeMode.SYSTEM]. */
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _wallpaper = MutableStateFlow(ChatWallpaperPreference.read(prefs.get(KEY_WALLPAPER)))

    /** Fondo de la pantalla de chat. Por defecto [ChatWallpaperPreference.DEFAULT]. */
    val wallpaper: StateFlow<ChatWallpaper> = _wallpaper.asStateFlow()

    private val _notificationContent =
        MutableStateFlow(NotificationPrivacy.read(prefs.get(KEY_NOTIFICATION_CONTENT)))

    /** Lo que el usuario eligió que enseñe un aviso (sin contar el bloqueo de la app). */
    val notificationContent: StateFlow<NotificationContent> = _notificationContent.asStateFlow()

    fun setThemeMode(value: ThemeMode) {
        prefs.put(KEY_THEME, value.name)
        _themeMode.value = value
    }

    fun setWallpaper(value: ChatWallpaper) {
        prefs.put(KEY_WALLPAPER, value.name)
        _wallpaper.value = value
    }

    fun setNotificationContent(value: NotificationContent) {
        prefs.put(KEY_NOTIFICATION_CONTENT, value.name)
        _notificationContent.value = value
    }

    /** Lo que un aviso enseña de verdad ahora mismo, con el bloqueo de la app tenido en cuenta. */
    fun effectiveNotificationContent(): NotificationContent =
        NotificationPrivacy.effective(_notificationContent.value, appLockEnabled())

    /** Si aún hay que avisar de que la copia sale sin cifrar, antes de la primera de [copy]. */
    fun needsGalleryNotice(copy: GalleryCopy): Boolean = prefs.get(copy.noticeKey) == null

    /** El usuario leyó el aviso y siguió adelante; cancelarlo no cuenta y se vuelve a enseñar. */
    fun galleryNoticeAccepted(copy: GalleryCopy) = prefs.put(copy.noticeKey, "1")

    internal companion object {
        const val FILE = "krypta_settings"

        // Las claves de siempre: quien actualice conserva lo que eligió.
        const val KEY_THEME = "theme_mode"
        const val KEY_WALLPAPER = "chat_wallpaper"
        const val KEY_NOTIFICATION_CONTENT = "notification_content"
    }
}
