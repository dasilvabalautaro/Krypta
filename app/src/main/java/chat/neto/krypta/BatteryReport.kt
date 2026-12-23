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
) {
    fun encode(): String = listOf(
        wallMs, elapsedMs, uptimeMs, if (plugged) 1L else 0L, levelPct, chargeUah,
        screenOffMs, cpuMs, wakelockMs, microAh, guardTurns, beats,
    ).joinToString(",")

    companion object {
        fun decode(text: String?): BatterySnapshot? {
            val v = text?.split(",")?.map { it.toLongOrNull() ?: return null } ?: return null
            if (v.size != 12) return null
            return BatterySnapshot(
                v[0], v[1], v[2], v[3] == 1L, v[4], v[5], v[6], v[7], v[8], v[9], v[10], v[11],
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

    fun isDue(prev: BatterySnapshot, elapsedMs: Long, plugged: Boolean): Boolean {
        val passed = elapsedMs - prev.elapsedMs
        return passed < 0 || passed >= INTERVAL_MS || (plugged != prev.plugged && passed >= MIN_INTERVAL_MS)
    }

    /**
     * La línea del tramo entre dos lecturas, o `null` si no se puede medir: el móvil estuvo
     * enchufado (Android no apunta consumo entonces) o se reinició por medio.
     */
    fun line(prev: BatterySnapshot, cur: BatterySnapshot, zone: ZoneId = ZoneId.systemDefault()): String? {
        val span = cur.elapsedMs - prev.elapsedMs
        if (span <= 0 || prev.plugged) return null
        val from = Instant.ofEpochMilli(prev.wallMs).atZone(zone).format(DAY_HOUR)
        val to = Instant.ofEpochMilli(cur.wallMs).atZone(zone).format(HOUR)
        val phone = buildList {
            add("batería ${prev.levelPct}→${cur.levelPct}%")
            if (prev.chargeUah > 0 && cur.chargeUah > 0) add("${(cur.chargeUah - prev.chargeUah) / 1000} mAh")
            add("pantalla apagada ${pct(since(prev.screenOffMs, cur.screenOffMs), span)}")
            add("CPU despierta ${pct(cur.uptimeMs - prev.uptimeMs, span)}")
        }
        val app = buildList {
            add("CPU ${since(prev.cpuMs, cur.cpuMs) / 1000}s")
            add("wake lock ${since(prev.wakelockMs, cur.wakelockMs) / 1000}s")
            val microAh = since(prev.microAh, cur.microAh)
            if (microAh > 0) add(String.format(Locale.ROOT, "%.1f mAh", microAh / 1000.0))
            add("guardia ${since(prev.guardTurns, cur.guardTurns)}")
            add("latidos ${since(prev.beats, cur.beats)}")
        }
        return "$from–$to (${span / 60_000} min) móvil: ${phone.joinToString(", ")} | Krypta: ${app.joinToString(", ")}"
    }

    /**
     * Cuánto subió un contador. Android los pone a cero al cargar del todo, y los nuestros al morir
     * el proceso: si el nuevo es menor que el anterior, lo que hay es lo contado desde entonces.
     */
    private fun since(prev: Long, cur: Long): Long = if (cur >= prev) cur - prev else cur

    private fun pct(part: Long, whole: Long): String = "${(part * 100 / whole).coerceIn(0, 100)}%"

    private val DAY_HOUR = DateTimeFormatter.ofPattern("dd/MM HH:mm")
    private val HOUR = DateTimeFormatter.ofPattern("HH:mm")
}
