package chat.neto.krypta.p2p

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * `runCatching` para código `suspend` (§5.3 de docs/AUDITORIA-2026-12-14.md). El de la
 * biblioteca atrapa también la `CancellationException`, y eso tenía dos efectos:
 *
 * - **disfrazaba un plazo vencido de error de red**: «buzón: Timed out waiting for 20000 ms»
 *   salía en el Diagnóstico como si fuera un fallo del buzón;
 * - **dejaba que un bucle cancelado siguiera**: `announceAndFind` anotaba una línea de error
 *   por cada contacto que quedaba después del plazo.
 *
 * Este relanza la cancelación **solo si la corrutina actual está cancelada** (un `withTimeout`
 * que venció, un scope que se cierra). Una `CancellationException` suelta, lanzada por una
 * biblioteca sin que nadie nos cancele, se devuelve como fallo normal: relanzarla podría tumbar
 * el bucle WAN, que no tiene a nadie por encima que lo vuelva a arrancar.
 */
internal suspend inline fun <T> runSuspendCatching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: Throwable) {
        currentCoroutineContext().ensureActive()
        Result.failure(e)
    }
