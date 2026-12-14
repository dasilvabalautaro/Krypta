package chat.neto.krypta

/**
 * Cuándo resembrar el latido desde el ciclo WAN (D-2 de docs/AUDITORIA-2026-12-14.md). Es
 * lógica pura, fuera de [HeartbeatReceiver] para poder probarla en la JVM sin cargar un
 * `BroadcastReceiver`.
 */
internal object HeartbeatPolicy {

    /**
     * Cuánto puede llevar vencido el latido antes de darlo por perdido. Es holgado a propósito:
     * HiOS retiene la alarma decenas de minutos (26 min el 14 dic 2026) y reprogramarla a cada
     * ciclo podría reiniciar esa espera. Una cadena rota de verdad no vuelve nunca, así que da
     * igual recuperarla a los 15 min que a los 3.
     */
    const val RESEED_GRACE_MS = 15 * 60 * 1000L

    /**
     * `true` si hay que volver a programar el latido: este proceso no ha programado ninguno
     * ([nextAtMs] = 0) o el último lleva más de [RESEED_GRACE_MS] vencido sin que nadie lo
     * reprogramara.
     */
    fun shouldReseed(nowMs: Long, nextAtMs: Long): Boolean =
        nextAtMs == 0L || nowMs - nextAtMs > RESEED_GRACE_MS
}
