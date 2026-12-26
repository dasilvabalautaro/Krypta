package chat.neto.krypta

/** Qué toca en una vuelta del relevo entre dos turnos. */
internal enum class RelayStep { DONE, WAIT, RESEND, GIVE_UP }

/**
 * Reglas de la guardia ([DeliveryGuard]): en qué móviles hace falta y cuándo darla por rota. Es
 * lógica pura, fuera del receptor para poder probarla en la JVM.
 */
internal object GuardPolicy {

    /**
     * Lo que dura cada turno. Android da unos 60 s a un broadcast normal antes de tratarlo como
     * ANR; 20 s es lo que se midió con la sonda (PRUEBAS-PENDIENTES §13, 23 dic 2026).
     */
    const val TURN_MS = 20_000L

    /**
     * Sin un turno nuevo en este tiempo, la guardia no está funcionando. Cubre el caso legítimo
     * más largo: un turno entero más un latido, que ocupa la misma cola hasta 45 s
     * (`POLL_BUDGET_MS`).
     */
    const val STALL_MS = 90_000L

    /**
     * Solo en Transsion, el único fabricante en el que se ha comprobado que el sistema congela la
     * app y que respeta un componente en ejecución. Está medido en un TECNO; Infinix e itel van
     * por llevar el mismo sistema, sin haberlos probado. En los demás sería un gasto sin motivo.
     */
    fun neededOn(manufacturer: String): Boolean =
        manufacturer.trim().lowercase() in setOf("tecno", "infinix", "itel", "transsion")

    /**
     * Los tiempos son de `uptimeMillis`, que se para con la CPU dormida igual que el temporizador
     * del turno: con el reloj normal, un móvil en reposo parecería una guardia rota.
     */
    fun isStalled(nowUptimeMs: Long, lastTurnUptimeMs: Long): Boolean =
        nowUptimeMs - lastTurnUptimeMs > STALL_MS

    /**
     * Un turno encolado se abre en milisegundos (13 como mucho en 30 min). Pasado esto, lo normal es
     * que HiOS lo haya descartado por llegar con la app congelada: se manda otro. Si solo iba lento
     * no pasa nada, porque del repetido solo vale el último.
     */
    const val RESEND_MS = 500L

    /**
     * Tope de un relevo. Va por el hilo principal y Android da 20 s a la orden de un servicio, así
     * que mejor rendirse mucho antes y que lo recoja el ciclo WAN.
     */
    const val RELAY_MAX_MS = 5_000L

    /** Vueltas seguidas sin pausa, y la pausa de las demás. */
    const val RELAY_FREE_LAPS = 10
    const val RELAY_PAUSE_MS = 5L

    /** Tiempos de `uptimeMillis`, como los de [isStalled]. */
    fun relayStep(relaying: Boolean, nowMs: Long, fromMs: Long, sentMs: Long): RelayStep = when {
        !relaying -> RelayStep.DONE
        nowMs - fromMs > RELAY_MAX_MS -> RelayStep.GIVE_UP
        nowMs - sentMs > RESEND_MS -> RelayStep.RESEND
        else -> RelayStep.WAIT
    }
}
