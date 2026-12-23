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
    )

    private fun despues(ms: Long = hora) =
        base.copy(wallMs = base.wallMs + ms, elapsedMs = base.elapsedMs + ms)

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
        assertTrue(line, line.contains("Krypta: CPU 40s, wake lock 60s, 4.2 mAh, guardia 50, latidos 15"))
    }

    @Test
    fun `un contador que volvio a cero cuenta desde cero y no sale negativo`() {
        // Proceso nuevo (guardia y latidos) y Android con las cifras a cero tras una carga completa.
        val cur = despues().copy(uptimeMs = base.uptimeMs + hora, cpuMs = 3_000, wakelockMs = 0, microAh = 0, guardTurns = 7, beats = 1)
        val line = BatteryReport.line(base, cur, ZoneOffset.UTC)!!
        assertTrue(line, line.contains("Krypta: CPU 3s, wake lock 0s, guardia 7, latidos 1"))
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
    fun `una lectura guardada ilegible se descarta`() {
        assertNull(BatterySnapshot.decode("1,2,x"))
        assertNull(BatterySnapshot.decode("1,2,3"))
        assertEquals(base, BatterySnapshot.decode(base.encode()))
    }
}
