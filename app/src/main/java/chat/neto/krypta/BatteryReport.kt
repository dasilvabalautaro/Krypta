package chat.neto.krypta

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Una lectura de los contadores del registro de batería ([BatteryLog]). Menos la hora y el nivel,
 * todos son **acumulados**: lo que dice algo es la diferencia entre dos lecturas.
 */
internal data class BatterySnapshot(
    /** Hora de pared, solo para enseñarla. */
    val wallMs: Long,
    /** `elapsedRealtime`: cuenta también con la CPU dormida y vuelve a 0 al reiniciar el móvil. */
    val elapsedMs: Long,
    /** `uptimeMillis`: se para con la CPU dormida. */
    val uptimeMs: Long,
    val plugged: Boolean,
    val levelPct: Long,
    /** Carga que queda, en µAh; 0 si el móvil no la da. */
    val chargeUah: Long,
    /** Tiempo con la pantalla apagada y a batería, de todo el móvil. */
    val screenOffMs: Long,
    /** CPU, wake locks y consumo estimado **de Krypta**, según Android. Solo cuentan a batería. */
    val cpuMs: Long,
    val wakelockMs: Long,
    val microAh: Long,
    /** Turnos de la guardia y latidos de este proceso. */
    val guardTurns: Long,
    val beats: Long,
    /** Tiempo a batería, de todo el móvil: se para al enchufarlo. 0 si Android no lo da. */
    val batteryMs: Long,
    /** Cuándo arrancó este proceso, en los relojes de [elapsedMs] y [uptimeMs]. */
    val procElapsedMs: Long,
    val procUptimeMs: Long,
) {
    fun encode(): String = listOf(
        wallMs, elapsedMs, uptimeMs, if (plugged) 1L else 0L, levelPct, chargeUah,
        screenOffMs, cpuMs, wakelockMs, microAh, guardTurns, beats,
        batteryMs, procElapsedMs, procUptimeMs,
    ).joinToString(",")

    companion object {
        fun decode(text: String?): BatterySnapshot? {
            val v = text?.split(",")?.map { it.toLongOrNull() ?: return null } ?: return null
            if (v.size != 15) return null
            return BatterySnapshot(
                v[0], v[1], v[2], v[3] == 1L, v[4], v[5], v[6], v[7], v[8], v[9], v[10], v[11],
                v[12], v[13], v[14],
            )
        }
    }
}

/** Las cuentas y el texto del registro de batería. Lógica pura, para probarla en la JVM. */
internal object BatteryReport {

    /** Un tramo por hora: menos no da para que el nivel se mueva, y así caben unos ocho días. */
    const val INTERVAL_MS = 60 * 60 * 1000L

    /** Lo mínimo que tiene que durar un tramo que se corta al enchufar o desenchufar. */
    const val MIN_INTERVAL_MS = 5 * 60 * 1000L

    const val MAX_LINES = 200

    /**
     * Lo más que puede haber estado enchufado un tramo para apuntarlo. No es cero porque el que se
     * cierra al enchufar se cierra en el siguiente ciclo WAN, unos minutos después.
     */
    const val MAX_PLUGGED_MS = 5 * 60 * 1000L

    /**
     * El registro tal como se copia. La versión es la que hay **al copiar**: los tramos de antes de
     * una actualización los midió la anterior, y por eso la cabecera no dice «medido con».
     */
    fun export(lines: List<String>, version: String): String =
        (listOf("Copiado desde $version") + lines).joinToString("\n")

    fun isDue(prev: BatterySnapshot, elapsedMs: Long, plugged: Boolean): Boolean {
        val passed = elapsedMs - prev.elapsedMs
        return passed < 0 || passed >= INTERVAL_MS || (plugged != prev.plugged && passed >= MIN_INTERVAL_MS)
    }

    /**
     * La línea del tramo entre dos lecturas, o `null` si no se puede medir: el móvil estuvo
     * enchufado (Android no apunta consumo entonces) o se reinició por medio.
     *
     * De la guardia se dice también cuántos turnos tocaban con la CPU despierta: muchos menos
     * significa que el sistema tuvo la app congelada. Si el proceso es nuevo, las dos cifras y los
     * latidos cuentan desde que arrancó, y la línea dice a qué hora fue.
     */
    fun line(prev: BatterySnapshot, cur: BatterySnapshot, zone: ZoneId = ZoneId.systemDefault()): String? {
        val span = cur.elapsedMs - prev.elapsedMs
        if (span <= 0 || prev.plugged || chargedBetween(prev, cur, span)) return null
        val from = Instant.ofEpochMilli(prev.wallMs).atZone(zone).format(DAY_HOUR)
        val to = Instant.ofEpochMilli(cur.wallMs).atZone(zone).format(HOUR)
        val phone = buildList {
            add("batería ${prev.levelPct}→${cur.levelPct}%")
            if (prev.chargeUah > 0 && cur.chargeUah > 0) add("${(cur.chargeUah - prev.chargeUah) / 1000} mAh")
            add("pantalla apagada ${pct(since(prev.screenOffMs, cur.screenOffMs), span)}")
            add("CPU despierta ${pct(cur.uptimeMs - prev.uptimeMs, span)}")
        }
        val newProcess = cur.procElapsedMs != prev.procElapsedMs
        val app = buildList {
            add("CPU ${since(prev.cpuMs, cur.cpuMs) / 1000}s")
            add("wake lock ${since(prev.wakelockMs, cur.wakelockMs) / 1000}s")
            val microAh = since(prev.microAh, cur.microAh)
            if (microAh > 0) add(String.format(Locale.ROOT, "%.1f mAh", microAh / 1000.0))
            // Aquí no vale `since`: un proceso nuevo puede llevar ya más turnos que el anterior.
            val turns = if (newProcess) cur.guardTurns else cur.guardTurns - prev.guardTurns
            val awake = cur.uptimeMs - if (newProcess) cur.procUptimeMs else prev.uptimeMs
            // Sin ningún turno en todo el proceso es que este móvil no lleva guardia.
            add(if (cur.guardTurns > 0) "guardia $turns de ${awake / GuardPolicy.TURN_MS}" else "guardia 0")
            add("latidos ${if (newProcess) cur.beats else cur.beats - prev.beats}")
            if (newProcess) {
                val started = Instant.ofEpochMilli(cur.wallMs - (cur.elapsedMs - cur.procElapsedMs))
                add("proceso nuevo a las ${started.atZone(zone).format(HOUR)}")
            }
        }
        return "$from–$to (${span / 60_000} min) móvil: ${phone.joinToString(", ")} | Krypta: ${app.joinToString(", ")}"
    }

    /**
     * Si el móvil se cargó entre las dos lecturas aunque en ambas estuviera desenchufado: con la app
     * congelada no hay ciclo WAN que lo vea (25 dic 2026: un tramo «44→99%»). Lo dice el tiempo a
     * batería, que se queda corto; el nivel solo no basta, porque puede acabar más bajo.
     */
    private fun chargedBetween(prev: BatterySnapshot, cur: BatterySnapshot, span: Long): Boolean {
        if (cur.levelPct > prev.levelPct) return true
        if (cur.batteryMs == 0L) return false
        return span - since(prev.batteryMs, cur.batteryMs) > minOf(MAX_PLUGGED_MS, span / 10)
    }

    /**
     * Cuánto subió un contador de Android, que los pone a cero al cargar del todo: si el nuevo es
     * menor que el anterior, lo que hay es lo contado desde entonces.
     */
    private fun since(prev: Long, cur: Long): Long = if (cur >= prev) cur - prev else cur

    private fun pct(part: Long, whole: Long): String = "${(part * 100 / whole).coerceIn(0, 100)}%"

    private val DAY_HOUR = DateTimeFormatter.ofPattern("dd/MM HH:mm")
    private val HOUR = DateTimeFormatter.ofPattern("HH:mm")
}
