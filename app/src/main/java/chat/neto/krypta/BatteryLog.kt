package chat.neto.krypta

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Process
import android.os.SystemClock
import android.os.health.HealthStats
import android.os.health.SystemHealthManager
import android.os.health.UidHealthStats
import chat.neto.krypta.data.crypto.KeyPrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Registro de **gasto de batería**, para saber en móviles de verdad lo que cuesta la guardia
 * ([DeliveryGuard], PRUEBAS-PENDIENTES §13). Cada hora a batería apunta una línea con lo que bajó
 * el móvil y lo que Android le atribuye a Krypta. Se ve y se copia en Ajustes.
 *
 * - Lo lee de [SystemHealthManager], que le da a cada app **solo sus propias** cifras y sin permisos.
 * - Va enganchado al ciclo WAN, que ya tiene la CPU despierta: no programa nada ni despierta nada.
 * - Se guarda en disco, porque el Diagnóstico vive en memoria y lo que interesa es una noche entera.
 * - No sale del teléfono: ni se envía, ni va en la copia `.krbk`. Solo lleva horas y consumos.
 */
@Singleton
class BatteryLog internal constructor(
    private val prefs: KeyPrefs,
    private val plugged: () -> Boolean,
    private val elapsedMs: () -> Long,
    private val read: () -> BatterySnapshot,
) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(
        prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).let { sp ->
            object : KeyPrefs {
                override fun get(key: String): String? = sp.getString(key, null)
                override fun put(key: String, value: String) = sp.edit().putString(key, value).apply()
            }
        },
        plugged = { isPlugged(context) },
        elapsedMs = SystemClock::elapsedRealtime,
        read = { readSnapshot(context) },
    )

    private val _lines = MutableStateFlow(
        prefs.get(KEY_LINES)?.split("\n")?.filter { it.isNotBlank() }.orEmpty(),
    )

    /** Los tramos medidos, el más reciente al final. */
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    private val busy = AtomicBoolean(false)

    /**
     * Apunta el tramo si ya toca. Se llama en cada ciclo WAN: casi siempre se queda en dos lecturas
     * baratas. Bloquea mientras Android junta las cifras, así que no va en el hilo principal.
     */
    fun tick() {
        if (!busy.compareAndSet(false, true)) return
        try {
            val prev = BatterySnapshot.decode(prefs.get(KEY_LAST))
            if (prev != null && !BatteryReport.isDue(prev, elapsedMs(), plugged())) return
            val cur = read()
            prefs.put(KEY_LAST, cur.encode())
            val line = prev?.let { BatteryReport.line(it, cur) } ?: return
            val updated = (_lines.value + line).takeLast(BatteryReport.MAX_LINES)
            prefs.put(KEY_LINES, updated.joinToString("\n"))
            _lines.value = updated
        } finally {
            busy.set(false)
        }
    }

    private companion object {
        const val FILE = "krypta_battery"
        const val KEY_LAST = "last"
        const val KEY_LINES = "lines"

        /** El aviso fijo del sistema; con receptor `null` se lee en el sitio, sin pasar por la cola. */
        fun isPlugged(context: Context): Boolean =
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0

        fun readSnapshot(context: Context): BatterySnapshot {
            val battery = context.getSystemService(BatteryManager::class.java)
            val own = context.getSystemService(SystemHealthManager::class.java).takeMyUidSnapshot()
            // El consumo viene en mA·ms, y depende de que el fabricante haya rellenado su tabla:
            // puede ser 0 (en el TECNO lo es). Dividir entre 3 600 lo deja en µAh.
            val power = own.measure(UidHealthStats.MEASUREMENT_CPU_POWER_MAMS) +
                own.measure(UidHealthStats.MEASUREMENT_WIFI_POWER_MAMS) +
                own.measure(UidHealthStats.MEASUREMENT_MOBILE_POWER_MAMS)
            return BatterySnapshot(
                wallMs = System.currentTimeMillis(),
                elapsedMs = SystemClock.elapsedRealtime(),
                uptimeMs = SystemClock.uptimeMillis(),
                plugged = isPlugged(context),
                levelPct = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).toLong(),
                chargeUah = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
                    .toLong().coerceAtLeast(0),
                screenOffMs = own.measure(UidHealthStats.MEASUREMENT_REALTIME_SCREEN_OFF_BATTERY_MS),
                cpuMs = own.measure(UidHealthStats.MEASUREMENT_USER_CPU_TIME_MS) +
                    own.measure(UidHealthStats.MEASUREMENT_SYSTEM_CPU_TIME_MS),
                wakelockMs = own.partialWakelocksMs(),
                microAh = power / 3_600,
                guardTurns = DeliveryGuard.turns,
                beats = HeartbeatReceiver.beats,
                batteryMs = own.measure(UidHealthStats.MEASUREMENT_REALTIME_BATTERY_MS),
                procElapsedMs = Process.getStartElapsedRealtime(),
                procUptimeMs = Process.getStartUptimeMillis(),
            )
        }

        fun HealthStats.measure(key: Int): Long = if (hasMeasurement(key)) getMeasurement(key) else 0L

        /**
         * Incluye el de la alarma del latido, que Android apunta a quien la pidió. Es el tiempo
         * **repartido**: si otra app tiene la CPU despierta a la vez, a cada una le toca una parte.
         */
        fun HealthStats.partialWakelocksMs(): Long =
            if (!hasTimers(UidHealthStats.TIMERS_WAKELOCKS_PARTIAL)) 0L
            else getTimers(UidHealthStats.TIMERS_WAKELOCKS_PARTIAL).values.sumOf { it.time }
    }
}
