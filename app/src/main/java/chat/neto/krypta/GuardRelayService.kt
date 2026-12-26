package chat.neto.krypta

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * El relevo de la guardia ([DeliveryGuard]): tapa los milisegundos entre que se cierra un receptor y
 * se abre el siguiente, que es cuando HiOS dejaba Krypta congelada (PRUEBAS-PENDIENTES §13).
 *
 * Para HiOS, un servicio **con una orden a medias** también es un componente en ejecución. Cada
 * vuelta pide la siguiente antes de volver, así que la cuenta de órdenes no baja a cero hasta que un
 * receptor se abre. Tiene que ser un servicio: los broadcasts de un proceso van de uno en uno y dos
 * receptores no pueden solaparse. No hace nada más, y no se para: arrancarlo y destruirlo cada 20 s
 * costaría más que dejarlo.
 */
class GuardRelayService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DeliveryGuard.relayLap(applicationContext)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
