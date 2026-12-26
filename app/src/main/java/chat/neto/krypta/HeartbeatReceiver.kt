package chat.neto.krypta

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import chat.neto.krypta.p2p.ChatService
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * "Latido" de entrega: un `AlarmManager` despierta la app cada [INTERVAL_MS] con
 * `setAndAllowWhileIdle` (atraviesa Doze; sin límite al estar exenta de batería) y retira el
 * buzón. Es la **red de seguridad** para móviles que **suspenden la red en segundo plano**
 * (Transsion/TECNO, Xiaomi…), donde el stream de wake queda dormido y los mensajes no llegan
 * hasta abrir la app. El wake sigue siendo el camino rápido cuando la red está viva; esto
 * garantiza la entrega (y la notificación) en ≤ ~2 min aunque no lo esté.
 */
@AndroidEntryPoint
class HeartbeatReceiver : BroadcastReceiver() {

    @Inject
    lateinit var chat: ChatService

    override fun onReceive(context: Context, intent: Intent) {
        beats++
        DeliveryGuard.opened()
        // goAsync + wakelock: mantiene CPU y ventana de red mientras se retira el buzón.
        val pending = goAsync()
        val wakeLock = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "krypta:heartbeat")
            .apply { acquire(WAKELOCK_MS) }
        // Si el OEM mató el proceso, esta alarma es lo único que lo revive: relanzar el
        // servicio deja el nodo y el stream de wake otra vez en pie (y no solo hasta el
        // siguiente latido). La alarma `setAndAllowWhileIdle` abre la ventana que permite
        // arrancar un FGS desde segundo plano; si el sistema aun así lo rechaza, el aviso
        // igualmente sale porque IncomingNotifier vive en la Application.
        runCatching { KryptaForegroundService.start(context) }
        // El siguiente latido se programa **antes** de retirar, no al terminar (D-2 de
        // docs/AUDITORIA-2026-12-14.md). La alarma es de un disparo: si se programaba en el
        // `finally` y el proceso moría a mitad de `pollOnce` (ANR, el OEM, memoria) o la
        // retirada no volvía, ya no quedaba ninguna alarma y nada volvía a sembrarla mientras
        // el proceso siguiera vivo. Con el mismo PendingIntent, programar sustituye a la
        // anterior, así que hacerlo aquí es idempotente.
        schedule(context)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                chat.pollOnce()
            } finally {
                if (wakeLock.isHeld) runCatching { wakeLock.release() }
                // No `pending.finish()` a secas: en HiOS dejaría un hueco hasta el siguiente turno.
                DeliveryGuard.finish(context, pending)
            }
        }
    }

    companion object {
        /** Latidos de este proceso, para [BatteryLog]. Solo escribe el hilo principal. */
        @Volatile
        var beats = 0L
            private set

        private const val INTERVAL_MS = 2 * 60 * 1000L
        // Margen para que el sistema termine de desmontar el proceso antes de relanzarlo.
        private const val RESTART_DELAY_MS = 3_000L
        // Cubre todo `ChatService.pollOnce` (`POLL_BUDGET_MS`, 45 s) con margen. Era de 25 s con
        // un latido que podía tardar 105 s: la CPU podía dormirse a mitad de la retirada (O-5).
        private const val WAKELOCK_MS = 55_000L

        private fun pendingIntent(context: Context): PendingIntent =
            PendingIntent.getBroadcast(
                context, 0, Intent(context, HeartbeatReceiver::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        /** Programa el próximo latido. `setAndAllowWhileIdle` atraviesa Doze. */
        fun schedule(context: Context) = scheduleIn(context, INTERVAL_MS)

        /**
         * Latido **cuanto antes**, para resucitar la app tras una muerte del servicio: lo piden
         * `onTaskRemoved` (el usuario dio a "Cerrar todo" en recientes) y `onDestroy`. Reusa la
         * misma vía que ya funciona sola —el receptor relanza el FGS y retira el buzón—, pero
         * sin esperar los 2 min del ciclo normal, que en el TECNO se midieron como ~160 s con
         * la app a ciegas.
         *
         * No es 0 ms a propósito: al quitar la tarea el sistema aún está desmontando el
         * proceso, y un rearranque instantáneo se pisa con esa limpieza.
         */
        fun scheduleNow(context: Context) = scheduleIn(context, RESTART_DELAY_MS)

        /**
         * Hora (reloj de pared) a la que se programó el último latido; 0 si este proceso aún no
         * programó ninguno. Solo vive en memoria: un proceso nuevo siembra desde
         * `KryptaForegroundService.onCreate` o desde el primer ciclo WAN.
         */
        @Volatile
        private var nextAtMs = 0L

        /**
         * Red de seguridad de la red de seguridad (D-2): lo llama cada ciclo WAN, por el gancho
         * de `ChatService.setWanCycleHook`. Si el latido lleva más de
         * [HeartbeatPolicy.RESEED_GRACE_MS] vencido, lo vuelve a programar y devuelve `true`
         * para que el Diagnóstico lo diga. No resiembra antes porque HiOS **retiene** la alarma
         * (medido el 14 dic 2026: 26 min en vez de 2) y reprogramarla en cada ciclo podría
         * reiniciar esa espera.
         */
        fun reseedIfOverdue(context: Context): Boolean {
            if (!HeartbeatPolicy.shouldReseed(System.currentTimeMillis(), nextAtMs)) return false
            schedule(context)
            return true
        }

        private fun scheduleIn(context: Context, delayMs: Long) {
            val at = System.currentTimeMillis() + delayMs
            runCatching {
                context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    at,
                    pendingIntent(context),
                )
            }.onSuccess { nextAtMs = at }
        }
    }
}
