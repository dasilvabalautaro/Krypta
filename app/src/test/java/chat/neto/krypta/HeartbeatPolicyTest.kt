package chat.neto.krypta

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-2 de docs/AUDITORIA-2026-12-14.md: cuándo el ciclo WAN vuelve a sembrar el latido. */
class HeartbeatPolicyTest {

    private val ahora = 1_800_000_000_000L

    @Test
    fun `un proceso que aun no programo ningun latido lo siembra`() {
        assertTrue(HeartbeatPolicy.shouldReseed(ahora, nextAtMs = 0L))
    }

    @Test
    fun `un latido pendiente o recien vencido no se toca`() {
        assertFalse(HeartbeatPolicy.shouldReseed(ahora, nextAtMs = ahora + 60_000))
        assertFalse(HeartbeatPolicy.shouldReseed(ahora, nextAtMs = ahora - 60_000))
        // HiOS retiene la alarma decenas de minutos: dentro del margen se le deja en paz.
        assertFalse(HeartbeatPolicy.shouldReseed(ahora, nextAtMs = ahora - HeartbeatPolicy.RESEED_GRACE_MS))
    }

    @Test
    fun `un latido vencido de mas se da por perdido y se resiembra`() {
        assertTrue(HeartbeatPolicy.shouldReseed(ahora, nextAtMs = ahora - HeartbeatPolicy.RESEED_GRACE_MS - 1))
        assertTrue(HeartbeatPolicy.shouldReseed(ahora, nextAtMs = ahora - 6 * 60 * 60 * 1000L))
    }
}
