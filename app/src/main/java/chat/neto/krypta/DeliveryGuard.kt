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
 * **Entre dos turnos no hay ningún receptor abierto**, unos milisegundos, y ahí se perdía la guardia
 * a las horas (26 dic 2026). HiOS congela primero y mira después, una sola vez, si había algo en
 * ejecución; y el turno que se entrega a una app congelada lo descarta. Ese hueco lo tapa
 * [GuardRelayService]. Por eso **todo receptor nuestro que use `goAsync()` se cierra con [finish]**
 * y avisa con [opened] al abrirse: si no, deja el mismo hueco.
 *
 * **Ocupa la cola de broadcasts de la app.** Android los entrega de uno en uno por proceso, así que
 * cualquier otro receptor nuestro espera a que acabe el turno (17 s medidos en el TECNO). Por eso
 * nada que el usuario esté esperando puede ser un broadcast: contestar y rechazar una llamada van
 * a [KryptaForegroundService]. El latido sí puede esperar.
 */
class DeliveryGuard : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // Un turno repetido, o que dejó encolado otro proceso: se deja caer, para que nunca haya
        // dos cadenas a la vez.
        if (ticket == 0L || intent.getLongExtra(EXTRA_TICKET, 0L) != ticket) return
        ticket = 0L
        opened()
        val now = SystemClock.uptimeMillis()
        if (GuardPolicy.isStalled(now, lastTurnAt)) {
            log("guardia: ${(now - lastTurnAt) / 1000}s sin turno, el sistema detuvo la app")
        }
        lastTurnAt = now
        turns++
        val app = context.applicationContext
        val pending = goAsync()
        main.postDelayed({
            enqueue(app)
            finish(app, pending)
        }, GuardPolicy.TURN_MS)
    }

    /** Todo el estado, salvo lo marcado, es del hilo principal. */
    companion object {
        private const val EXTRA_TICKET = "turno"
        private val main = Handler(Looper.getMainLooper())

        /** Si este móvil lleva guardia y ya empezó. */
        @Volatile
        private var active = false

        /** El turno encolado que aún no se ha abierto; 0 si no hay ninguno. */
        private var ticket = 0L

        /** `uptimeMillis` del último turno abierto. */
        private var lastTurnAt = 0L

        /** Turnos abiertos en este proceso, para [BatteryLog]. Solo escribe el hilo principal. */
        @Volatile
        var turns = 0L
            private set

        /** Relevo en curso: se cerró un receptor y todavía no se ha abierto el siguiente. */
        private var relaying = false
        private var relayFrom = 0L
        private var sentAt = 0L
        private var laps = 0
        private var relayFailed = false

        @Volatile
        private var log: (String) -> Unit = {}

        /** La arranca [KryptaApplication], así que existe siempre que exista el proceso. */
        fun start(context: Context, log: (String) -> Unit) {
            if (active || !GuardPolicy.neededOn(Build.MANUFACTURER)) return
            this.log = log
            active = true
            val app = context.applicationContext
            main.post { newChain(app) }
            log("guardia: activa (${Build.MANUFACTURER})")
        }

        /**
         * Lo llama cada ciclo WAN. La cadena depende de que cada turno encole el siguiente, así que
         * un solo fallo la rompería para siempre; es la misma lección que la del latido (D-2).
         */
        fun restartIfStalled(context: Context) {
            if (!active) return
            val app = context.applicationContext
            main.post {
                val now = SystemClock.uptimeMillis()
                if (!GuardPolicy.isStalled(now, lastTurnAt)) return@post
                log("guardia: ${(now - lastTurnAt) / 1000}s sin turno, se reinicia")
                newChain(app)
            }
        }

        /** Un receptor nuestro acaba de abrirse: desde aquí es él quien evita el congelado. */
        fun opened() {
            relaying = false
        }

        /**
         * Cierra un receptor sin dejar hueco: el relevo ya está en ejecución cuando este acaba.
         * Vale desde cualquier hilo, y en un móvil sin guardia solo lo cierra.
         */
        fun finish(context: Context, pending: PendingResult) {
            if (!active) return pending.finish()
            val app = context.applicationContext
            val close = Runnable {
                relay(app)
                pending.finish()
            }
            if (Looper.myLooper() == Looper.getMainLooper()) close.run() else main.post(close)
        }

        /** Una vuelta de [GuardRelayService]. */
        internal fun relayLap(context: Context) {
            val now = SystemClock.uptimeMillis()
            when (GuardPolicy.relayStep(relaying, now, relayFrom, sentAt)) {
                RelayStep.DONE -> return
                RelayStep.GIVE_UP -> {
                    relaying = false
                    log("guardia: el turno no llega, se deja para el siguiente ciclo")
                    return
                }
                RelayStep.RESEND -> {
                    log("guardia: turno sin entregar, se repite")
                    enqueue(context)
                }
                RelayStep.WAIT -> Unit
            }
            // Lo normal son una o dos vueltas. Si tarda más, que no gire en vacío.
            if (++laps > GuardPolicy.RELAY_FREE_LAPS) SystemClock.sleep(GuardPolicy.RELAY_PAUSE_MS)
            startRelay(context)
        }

        private fun newChain(context: Context) {
            lastTurnAt = SystemClock.uptimeMillis()
            enqueue(context)
            relay(context)
        }

        private fun relay(context: Context) {
            relaying = true
            relayFrom = SystemClock.uptimeMillis()
            // El turno puede llevar encolado lo que duró un latido: el plazo cuenta desde ahora.
            sentAt = relayFrom
            laps = 0
            startRelay(context)
        }

        private fun startRelay(context: Context) {
            runCatching { context.startService(Intent(context, GuardRelayService::class.java)) }
                .onFailure {
                    // Sin relevo la guardia sigue, con el hueco de antes. Se apunta una vez: si
                    // falla, fallará en cada turno.
                    relaying = false
                    if (!relayFailed) log("guardia: sin relevo (${it.javaClass.simpleName})")
                    relayFailed = true
                }
        }

        private fun enqueue(context: Context) {
            // Único también entre procesos: el sistema puede entregar un turno del anterior.
            ticket = SystemClock.elapsedRealtimeNanos()
            sentAt = SystemClock.uptimeMillis()
            runCatching {
                context.sendBroadcast(
                    Intent(context, DeliveryGuard::class.java).putExtra(EXTRA_TICKET, ticket),
                )
            }.onFailure { log("guardia: no se pudo encolar el turno (${it.javaClass.simpleName})") }
        }
    }
}
