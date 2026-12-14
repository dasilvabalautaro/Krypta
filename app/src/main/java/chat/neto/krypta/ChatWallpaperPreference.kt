package chat.neto.krypta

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
 * Valor por defecto y lectura del fondo del chat; lo elegido y su persistencia viven en
 * [SettingsStore]. Es puramente local: no sale del teléfono ni entra en la copia `.krbk`. Por
 * defecto [DEFAULT]; quien eligió otro (incluido Liso) lo conserva, porque lo elegido queda
 * guardado por nombre.
 */
object ChatWallpaperPreference {

    /** El fondo de quien nunca eligió uno. */
    val DEFAULT = ChatWallpaper.MOTIFS

    /** Tolera un valor ausente o corrupto (p. ej. de una plantilla retirada) cayendo a [DEFAULT]. */
    internal fun read(stored: String?): ChatWallpaper =
        stored?.let { name -> ChatWallpaper.entries.firstOrNull { it.name == name } } ?: DEFAULT
}
