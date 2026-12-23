package chat.neto.krypta.p2p

/**
 * Plazos del ciclo WAN y del latido. Vivían en `ChatService.Companion` y siete piezas los
 * importaban de ahí: dependían de la clase que las compone (§5.4 de
 * docs/AUDITORIA-2026-12-14.md). Recuerda que **un plazo de Kotlin no corta una llamada al
 * puente**: el que se cumple es el que se le pasa a Go ([bridgeTimeout], D-1).
 */
object Budgets {
    // Bucle ágil cuando el wake no está (sonda buzón + redescubre). Bien por debajo del
    // corte por inactividad de Cloudflare (~100 s) para sanar la wss de la DHT a tiempo.
    const val REDISCOVER_MS = 30_000L
    // Bucle relajado cuando el wake empuja la entrega: renueva relay (TTL ~1 h) y
    // redescubre cada 3 min; el buzón sigue como red de seguridad. Menos despertares.
    const val WAKE_IDLE_MS = 180_000L
    // Plazos por paso del ciclo WAN. Existen porque el bucle es secuencial: sin ellos una
    // sola llamada de red colgada para la entrega entera (medido en vivo el 2 sep 2026).
    // El presupuesto del ciclo es menor que el intervalo relajado, así que un ciclo malo
    // nunca puede solaparse con el siguiente ni "comerse" varios turnos.
    const val CONNECT_BUDGET_MS = 30_000L
    const val MAILBOX_BUDGET_MS = 45_000L
    const val RELAY_BUDGET_MS = 30_000L
    const val RENDEZVOUS_BUDGET_MS = 45_000L
    const val CYCLE_BUDGET_MS = 150_000L
    // Topes de cada llamada del paso de rendezvous; el que manda es lo que quede del paso, si es menos.
    const val ANNOUNCE_MS = 30_000L
    const val FIND_MS = 20_000L

    // Latido (O-5): la suma cabe en [POLL_BUDGET_MS], y ese en el wake lock del receptor
    // (`HeartbeatReceiver.WAKELOCK_MS`) y en el plazo de un broadcast en segundo plano.
    const val POLL_START_BUDGET_MS = 10_000L
    const val POLL_CONNECT_BUDGET_MS = 15_000L
    const val POLL_MAILBOX_BUDGET_MS = 20_000L
    const val POLL_BUDGET_MS = 45_000L

    /**
     * Cuánto antes que el plazo de Kotlin vence el que se pasa al puente nativo. Un
     * `withTimeoutOrNull` no corta una llamada JNI (D-1 de docs/AUDITORIA-2026-12-14.md):
     * el plazo lo hace cumplir Go, y este margen hace que Go devuelva su error antes de que
     * el paso se dé por vencido.
     */
    const val BRIDGE_MARGIN_MS = 1_000L

    /** Por debajo de esto no merece la pena llamar al puente: no da tiempo a nada. */
    const val MIN_BRIDGE_TIMEOUT_MS = 1_000L

    /** El plazo para el puente de un paso de [budgetMs]. */
    fun bridgeTimeout(budgetMs: Long): Long = budgetMs - BRIDGE_MARGIN_MS
}
