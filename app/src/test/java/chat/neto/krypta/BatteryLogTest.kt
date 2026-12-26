package chat.neto.krypta

import chat.neto.krypta.data.crypto.KeyPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** El registro de batería: qué tramos se apuntan, las cuentas y lo que sobrevive al proceso. */
class BatteryLogTest {

    private class MapPrefs : KeyPrefs {
        private val map = mutableMapOf<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
    }

    private val hora = BatteryReport.INTERVAL_MS

    private val base = BatterySnapshot(
        wallMs = 1_798_034_400_000L, elapsedMs = 500_000L, uptimeMs = 400_000L, plugged = false,
        levelPct = 80, chargeUah = 4_000_000L, screenOffMs = 0, cpuMs = 10_000, wakelockMs = 5_000,
        microAh = 1_000, guardTurns = 100, beats = 10,
        batteryMs = 300_000L, procElapsedMs = 20_000L, procUptimeMs = 15_000L,
    )

    private fun despues(ms: Long = hora) =
        base.copy(wallMs = base.wallMs + ms, elapsedMs = base.elapsedMs + ms, batteryMs = base.batteryMs + ms)

    @Test
    fun `la linea lleva diferencias y no acumulados`() {
        val cur = despues().copy(
            uptimeMs = base.uptimeMs + hora / 4, levelPct = 78, chargeUah = 3_900_000L,
            screenOffMs = hora, cpuMs = 50_000, wakelockMs = 65_000, microAh = 5_200,
            guardTurns = 150, beats = 25,
        )
        val line = BatteryReport.line(base, cur, ZoneOffset.UTC)!!
        assertTrue(line, line.contains("(60 min)"))
        assertTrue(line, line.contains("batería 80→78%, -100 mAh, pantalla apagada 100%, CPU despierta 25%"))
        assertTrue(line, line.contains("Krypta: CPU 40s, wake lock 60s, 4.2 mAh, guardia 50 de 45, latidos 15"))
    }

    @Test
    fun `un contador que volvio a cero cuenta desde cero y no sale negativo`() {
        // Android con las cifras a cero, en un móvil que no da el tiempo a batería.
        val cur = despues().copy(cpuMs = 3_000, wakelockMs = 0, microAh = 0, batteryMs = 0)
        val line = BatteryReport.line(base, cur, ZoneOffset.UTC)!!
        assertTrue(line, line.contains("Krypta: CPU 3s, wake lock 0s, guardia 0 de 0, latidos 0"))
    }

    @Test
    fun `una app congelada se ve en los turnos que faltan`() {
        // La noche del 25 dic 2026: 867 min, 4143 s de CPU despierta y un solo turno.
        val cur = despues(867 * 60_000L).copy(uptimeMs = base.uptimeMs + 4_143_000L, guardTurns = 101, beats = 11)
        val line = BatteryReport.line(base, cur, ZoneOffset.UTC)!!
        assertTrue(line, line.endsWith("guardia 1 de 207, latidos 1"))
    }

    @Test
    fun `un proceso nuevo se dice, y cuenta desde que arranco aunque lleve mas turnos que el anterior`() {
        val arranque = base.elapsedMs + hora / 2
        val cur = despues().copy(
            uptimeMs = base.uptimeMs + hora, guardTurns = 88, beats = 12,
            procElapsedMs = arranque, procUptimeMs = base.uptimeMs + hora / 2,
        )
        val line = BatteryReport.line(base.copy(guardTurns = 40), cur, ZoneOffset.UTC)!!
        val hhmm = java.time.Instant.ofEpochMilli(base.wallMs + hora / 2).atZone(ZoneOffset.UTC)
            .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
        assertTrue(line, line.endsWith("guardia 88 de 90, latidos 12, proceso nuevo a las $hhmm"))
    }

    @Test
    fun `un movil sin guardia no dice cuantos turnos tocaban`() {
        val prev = base.copy(guardTurns = 0)
        val line = BatteryReport.line(prev, despues().copy(guardTurns = 0, uptimeMs = base.uptimeMs + hora))!!
        assertTrue(line, line.contains("guardia 0, latidos"))
    }

    @Test
    fun `no se mide un tramo con una carga por medio que nadie vio`() {
        val tramo = 165 * 60_000L
        // El del 25 dic 2026: 44→99 %, con las cifras a cero por la carga completa.
        assertNull(BatteryReport.line(base.copy(levelPct = 44), despues(tramo).copy(levelPct = 99, batteryMs = 6_720_000L)))
        // Lo mismo en un móvil que no da el tiempo a batería: lo delata el nivel.
        assertNull(BatteryReport.line(base.copy(levelPct = 44), despues(tramo).copy(levelPct = 99, batteryMs = 0)))
        // Una carga corta que acaba con menos batería que al empezar: solo la ve el tiempo.
        val corta = despues(tramo).copy(levelPct = 70, batteryMs = base.batteryMs + tramo - 20 * 60_000L)
        assertNull(BatteryReport.line(base, corta))
        // El tramo que se cierra al enchufar lleva un par de minutos enchufado, y ese sí vale.
        val cierre = despues().copy(plugged = true, batteryMs = base.batteryMs + hora - 2 * 60_000L)
        assertTrue(BatteryReport.line(base, cierre) != null)
    }

    @Test
    fun `no se mide un tramo enchufado ni uno con un reinicio por medio`() {
        assertNull(BatteryReport.line(base.copy(plugged = true), despues()))
        assertNull(BatteryReport.line(base, base.copy(elapsedMs = 1_000)))
    }

    @Test
    fun `se apunta cada hora o al enchufar, y la lectura sobrevive a otro proceso`() {
        val prefs = MapPrefs()
        var now = base
        fun log() = BatteryLog(prefs, { now.plugged }, { now.elapsedMs }, { now })

        log().tick() // solo la lectura de partida
        now = despues(hora / 2)
        log().tick()
        assertEquals(0, log().lines.value.size)

        now = despues(hora)
        log().tick()
        assertEquals(1, log().lines.value.size)

        now = despues(hora + 10 * 60_000L).copy(plugged = true)
        log().tick() // enchufado a los 10 min: cierra el tramo que iba a batería
        assertEquals(2, log().lines.value.size)
        now = despues(3 * hora).copy(plugged = true)
        log().tick() // todo el tramo enchufado: no se apunta
        assertEquals(2, log().lines.value.size)
    }

    @Test
    fun `guarda como mucho MAX_LINES`() {
        val prefs = MapPrefs()
        var now = base
        val log = BatteryLog(prefs, { false }, { now.elapsedMs }, { now })
        repeat(BatteryReport.MAX_LINES + 5) { i -> now = despues(hora * i); log.tick() }
        assertEquals(BatteryReport.MAX_LINES, log.lines.value.size)
    }

    @Test
    fun `al copiar, la primera línea dice qué versión hay`() {
        val version = AppVersion.label("1.9.1", 12)
        assertEquals("Copiado desde Krypta 1.9.1 (12)\na\nb", BatteryReport.export(listOf("a", "b"), version))
    }

    @Test
    fun `una lectura guardada ilegible se descarta`() {
        assertNull(BatterySnapshot.decode("1,2,x"))
        assertNull(BatterySnapshot.decode("1,2,3"))
        assertEquals(base, BatterySnapshot.decode(base.encode()))
    }
}
