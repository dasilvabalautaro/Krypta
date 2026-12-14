package chat.neto.krypta

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Fondo de la pantalla de chat. Todos se dibujan con código a partir de los colores del tema
 * (ver `ChatWallpaperLayer`), así que se adaptan solos a claro/oscuro y ninguno mete un color
 * ajeno a la paleta. El orden es el del selector de Ajustes.
 */
enum class ChatWallpaper(val label: String) {
    PLAIN("Liso"),
    DOTS("Puntos"),
    LINES("Líneas"),
    MOTIFS("Krypta"),
    GRADIENT("Suave"),
}

/**
 * Preferencia del fondo del chat. Mismo patrón que [ThemePreference]: estado en el proceso
 * (singleton) y valor en `krypta_settings`. Es puramente local: no sale del teléfono ni entra
 * en la copia `.krbk`. Por defecto [DEFAULT]; quien eligió otro (incluido Liso) lo conserva,
 * porque lo elegido queda guardado por nombre.
 */
object ChatWallpaperPreference {

    private const val KEY = "chat_wallpaper"

    /** El fondo de quien nunca eligió uno. */
    val DEFAULT = ChatWallpaper.MOTIFS

    private val _wallpaper = MutableStateFlow(DEFAULT)
    val wallpaper: StateFlow<ChatWallpaper> = _wallpaper

    private var initialized = false

    private fun settings(context: Context) =
        context.getSharedPreferences("krypta_settings", Context.MODE_PRIVATE)

    /** Carga la preferencia guardada. Idempotente. */
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        _wallpaper.value = read(settings(context).getString(KEY, null))
    }

    fun set(context: Context, value: ChatWallpaper) {
        settings(context).edit().putString(KEY, value.name).apply()
        _wallpaper.value = value
    }

    /** Tolera un valor ausente o corrupto (p. ej. de una plantilla retirada) cayendo a [DEFAULT]. */
    internal fun read(stored: String?): ChatWallpaper =
        stored?.let { name -> ChatWallpaper.entries.firstOrNull { it.name == name } } ?: DEFAULT
}
