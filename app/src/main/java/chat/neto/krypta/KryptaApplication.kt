package chat.neto.krypta

import android.app.Application
import chat.neto.krypta.p2p.ChatService
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Engancha [IncomingNotifier] al arrancar el proceso — **no** desde el servicio en primer
 * plano. Un proceso revivido solo por un `BroadcastReceiver` (el latido de entrega, el
 * arranque del móvil) también pasa por aquí, así que a partir de ahora siempre hay alguien
 * que postea el aviso de un mensaje o de una llamada entrante.
 */
@HiltAndroidApp
class KryptaApplication : Application() {

    @Inject
    lateinit var notifier: IncomingNotifier

    @Inject
    lateinit var chatService: ChatService

    @Inject
    lateinit var batteryLog: BatteryLog

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate() // Hilt inyecta los campos aquí
        notifier.attach()
        // Cada ciclo WAN comprueba que el latido siga programado y lo resiembra si se perdió
        // (D-2 de docs/AUDITORIA-2026-12-14.md). Va aquí y no en el servicio por lo mismo que
        // el aviso: un proceso revivido solo por una alarma también pasa por la Application.
        chatService.setWanCycleHook {
            DeliveryGuard.restartIfStalled(this)
            // Aparte: juntar las cifras puede tardar y el ciclo WAN no tiene que esperarlo.
            scope.launch { runCatching { batteryLog.tick() } }
            HeartbeatReceiver.reseedIfOverdue(this)
        }
        // Contra el congelado de HiOS (§13): también aquí, para que cubra cualquier arranque.
        DeliveryGuard.start(this, chatService::note)
        // Copias en claro que quedaron de un "abrir con otra app" de una sesión anterior. Se
        // limpian al arrancar el proceso y no al volver a la app: si el usuario está viendo un
        // PDF en otro visor, quitarle el fichero de debajo sería peor que dejarlo un rato más.
        chat.neto.krypta.ui.clearOpened(this)
    }
}
