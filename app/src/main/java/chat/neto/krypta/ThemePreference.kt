package chat.neto.krypta

/** Modo de tema elegible por el usuario. [SYSTEM] sigue el ajuste claro/oscuro de Android. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * Decisiones puras del tema (claro / oscuro / según el sistema). El valor elegido y su
 * persistencia viven en [SettingsStore]; por defecto [ThemeMode.SYSTEM].
 *
 * `MainActivity` combina el modo elegido con el tema del sistema mediante [resolveDark] y lo pasa
 * a `KryptaTheme`, así "Sistema" sigue cambiando en caliente si el móvil alterna claro/oscuro.
 */
object ThemePreference {

    /** Tolera un valor ausente o corrupto en prefs cayendo a [ThemeMode.SYSTEM]. */
    internal fun read(stored: String?): ThemeMode =
        runCatching { ThemeMode.valueOf(stored ?: ThemeMode.SYSTEM.name) }
            .getOrDefault(ThemeMode.SYSTEM)

    /**
     * ¿Debe pintarse en oscuro? Decisión pura (separada para testear en JVM): [ThemeMode.SYSTEM]
     * delega en [systemDark]; los modos fijos ignoran el sistema.
     */
    fun resolveDark(mode: ThemeMode, systemDark: Boolean): Boolean = when (mode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
}
