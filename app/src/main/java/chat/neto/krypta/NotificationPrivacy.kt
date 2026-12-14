package chat.neto.krypta

/** Qué enseña un aviso de mensaje o de llamada. De más a menos revelador. */
enum class NotificationContent { NAME_AND_MESSAGE, NAME_ONLY, NOTHING }

/**
 * Cuánto dice un aviso. Hasta el 12 oct 2026 cada aviso llevaba siempre el nombre del contacto y
 * el **texto descifrado**, y ese texto sale de Krypta: se ve en la pantalla de bloqueo (según el
 * ajuste del sistema), lo lee cualquier app con acceso a notificaciones (relojes, launchers,
 * "asistentes"), queda en el historial de notificaciones si está activado y se ve en la cortina
 * aunque el bloqueo de la app esté puesto (O-4 de docs/AUDITORIA-2026-10-12.md).
 *
 * Aquí quedan las decisiones puras; el valor elegido y su persistencia viven en [SettingsStore].
 * Por defecto [NotificationContent.NAME_AND_MESSAGE], que es el comportamiento de siempre y el de
 * cualquier mensajería; quien quiera menos lo elige en Ajustes.
 */
object NotificationPrivacy {

    /** Tolera un valor ausente o corrupto cayendo al de siempre. */
    internal fun read(stored: String?): NotificationContent =
        runCatching { NotificationContent.valueOf(stored ?: NotificationContent.NAME_AND_MESSAGE.name) }
            .getOrDefault(NotificationContent.NAME_AND_MESSAGE)

    /**
     * Con el **bloqueo de la app** activado nunca se enseña el texto: el bloqueo promete que quien
     * coja el móvil no lee tus conversaciones sin desbloquear, y la cortina se lo saltaba. El
     * nombre sí, salvo que se haya elegido no enseñar nada. Pura, para probarla en la JVM.
     */
    fun effective(chosen: NotificationContent, appLockEnabled: Boolean): NotificationContent =
        if (appLockEnabled && chosen == NotificationContent.NAME_AND_MESSAGE) NotificationContent.NAME_ONLY
        else chosen
}
