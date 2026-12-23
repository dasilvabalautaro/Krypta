package chat.neto.krypta

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * La **guardia**: una cadena de receptores propios en la que siempre hay uno abierto, para que
 * HiOS no congele Krypta en segundo plano (PRUEBAS-PENDIENTES §13).
 *
 * HiOS congela el uid 5 s después de salir de la pantalla, retiene sus alarmas y destruye sus
 * sockets, aunque haya servicio en primer plano, wake lock y exención de batería. Lo que sí
 * respeta es una app **con un componente en ejecución**. Así que cada turno se queda abierto
 * [GuardPolicy.TURN_MS] con `goAsync()` y deja encolado el siguiente justo antes de cerrarse. No
 * hace nada más: ni red, ni wake lock, y su temporizador se para con la CPU dormida.
 *
 * **Ocupa la cola de broadcasts de la app.** Android los entrega de uno en uno por proceso, así que
 * cualquier otro receptor nuestro espera a que acabe el turno (17 s medidos en el TECNO). Por eso
 * nada que el usuario esté esperando puede ser un broadcast: contestar y rechazar una llamada van
 * a [KryptaForegroundService]. El latido sí puede esperar.
 */
class DeliveryGuard : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // Un turno que dejó encolado otro proceso, o una cadena ya sustituida: se deja caer, para
        // que nunca haya dos cadenas a la vez.
        val own = intent.getLongExtra(EXTRA_CHAIN, 0L)
        if (own != chain) return
        val now = SystemClock.uptimeMillis()
        if (GuardPolicy.isStalled(now, lastTurnAt)) {
            log("guardia: ${(now - lastTurnAt) / 1000}s sin turno, el sistema detuvo la app")
        }
        lastTurnAt = now
        turns++
        val app = context.applicationContext
        val pending = goAsync()
        main.postDelayed({
            // Primero el siguiente y después cerrar: así el hueco entre los dos es de milisegundos.
            if (own == chain) enqueue(app, own)
            pending.finish()
        }, GuardPolicy.TURN_MS)
    }

    companion object {
        private const val EXTRA_CHAIN = "cadena"
        private val main = Handler(Looper.getMainLooper())

        /** Identifica la cadena en curso; 0 si este móvil no la necesita o aún no empezó. */
        @Volatile
        private var chain = 0L

        /** `uptimeMillis` del último turno abierto. */
        @Volatile
        private var lastTurnAt = 0L

        /** Turnos abiertos en este proceso, para [BatteryLog]. Solo escribe el hilo principal. */
        @Volatile
        var turns = 0L
            private set

        @Volatile
        private var log: (String) -> Unit = {}

        /** La arranca [KryptaApplication], así que existe siempre que exista el proceso. */
        fun start(context: Context, log: (String) -> Unit) {
            if (chain != 0L || !GuardPolicy.neededOn(Build.MANUFACTURER)) return
            this.log = log
            newChain(context)
            log("guardia: activa (${Build.MANUFACTURER})")
        }

        /**
         * Lo llama cada ciclo WAN. La cadena depende de que cada turno encole el siguiente, así que
         * un solo fallo la rompería para siempre; es la misma lección que la del latido (D-2).
         */
        fun restartIfStalled(context: Context) {
            if (chain == 0L || !GuardPolicy.isStalled(SystemClock.uptimeMillis(), lastTurnAt)) return
            log("guardia: ${(SystemClock.uptimeMillis() - lastTurnAt) / 1000}s sin turno, se reinicia")
            newChain(context)
        }

        private fun newChain(context: Context) {
            // Único también entre procesos: el sistema puede entregar un turno del anterior.
            chain = SystemClock.elapsedRealtimeNanos()
            lastTurnAt = SystemClock.uptimeMillis()
            enqueue(context, chain)
        }

        private fun enqueue(context: Context, chain: Long) {
            runCatching {
                context.sendBroadcast(
                    Intent(context, DeliveryGuard::class.java).putExtra(EXTRA_CHAIN, chain),
                )
            }.onFailure { log("guardia: no se pudo encolar el turno (${it.javaClass.simpleName})") }
        }
    }
}
