package chat.neto.krypta

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dónde hace falta la guardia contra el congelado de HiOS y cuándo se da por rota (§13). */
class GuardPolicyTest {

    @Test
    fun `solo en los moviles de Transsion`() {
        // Así lo declara el TECNO KM5s en ro.product.manufacturer.
        assertTrue(GuardPolicy.neededOn("TECNO"))
        assertTrue(GuardPolicy.neededOn("INFINIX"))
        assertTrue(GuardPolicy.neededOn("itel"))
        assertFalse(GuardPolicy.neededOn("Google"))
        assertFalse(GuardPolicy.neededOn("samsung"))
        assertFalse(GuardPolicy.neededOn("Xiaomi"))
        assertFalse(GuardPolicy.neededOn(""))
    }

    @Test
    fun `un turno seguido de un latido entero no es una guardia rota`() {
        val latido = 45_000L // POLL_BUDGET_MS, en la misma cola de broadcasts
        assertFalse(GuardPolicy.isStalled(1_000_000L + GuardPolicy.TURN_MS + latido, 1_000_000L))
        assertFalse(GuardPolicy.isStalled(1_000_000L + GuardPolicy.STALL_MS, 1_000_000L))
        assertTrue(GuardPolicy.isStalled(1_000_000L + GuardPolicy.STALL_MS + 1, 1_000_000L))
    }

    @Test
    fun `el turno cabe con holgura en los 60 s que Android da a un broadcast`() {
        assertTrue(GuardPolicy.TURN_MS <= 30_000L)
    }

    @Test
    fun `el relevo acaba en cuanto se abre un receptor, aunque ya tocara repetir`() {
        assertEquals(RelayStep.DONE, GuardPolicy.relayStep(false, 99_000, 1_000, 1_000))
    }

    @Test
    fun `un turno que no llega se repite, y el plazo del siguiente cuenta desde el repetido`() {
        val t = 1_000L
        assertEquals(RelayStep.WAIT, GuardPolicy.relayStep(true, t + GuardPolicy.RESEND_MS, t, t))
        val repetido = t + GuardPolicy.RESEND_MS + 1
        assertEquals(RelayStep.RESEND, GuardPolicy.relayStep(true, repetido, t, t))
        assertEquals(RelayStep.WAIT, GuardPolicy.relayStep(true, repetido + 1, t, repetido))
    }

    @Test
    fun `el relevo se rinde aunque siga repitiendo, y mucho antes de los 20 s de un servicio`() {
        val t = 1_000L
        val tarde = t + GuardPolicy.RELAY_MAX_MS + 1
        assertEquals(RelayStep.GIVE_UP, GuardPolicy.relayStep(true, tarde, t, tarde - 1))
        assertTrue(GuardPolicy.RELAY_MAX_MS <= 10_000L)
        // Da tiempo a repetir el turno varias veces antes de rendirse.
        assertTrue(GuardPolicy.RELAY_MAX_MS >= 5 * GuardPolicy.RESEND_MS)
    }
}
