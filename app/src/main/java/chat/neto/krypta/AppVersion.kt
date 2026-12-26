package chat.neto.krypta

/**
 * Qué Krypta está corriendo. Sale al final de Ajustes y encabeza el registro de batería al copiarlo:
 * las pruebas entre dos móviles piden saber qué lleva cada uno.
 */
internal object AppVersion {

    /** La de este código, no la que diga el sistema. */
    val current: String = label(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)

    fun label(name: String, code: Int): String = "Krypta $name ($code)"
}
