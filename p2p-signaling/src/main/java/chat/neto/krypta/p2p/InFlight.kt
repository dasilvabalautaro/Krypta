package chat.neto.krypta.p2p

import java.util.concurrent.ConcurrentHashMap

/**
 * Los mensajes que **se están enviando ahora mismo**, por id. La base no los distingue de los que se
 * quedaron a medias: los dos están en `PENDING`. Un `PENDING` que no está aquí es de un envío que ya
 * no existe (el proceso murió, o cancelaron a quien lo pidió), y nadie más va a terminarlo.
 *
 * Quien envíe un mensaje guardado lo reserva **antes** de guardarlo o de ponerlo en `PENDING`, y lo
 * suelta cuando su estado final ya está escrito. Así, con la reserva en la mano, el estado que se
 * lee de la base no lo está cambiando otro envío.
 */
internal class InFlight {
    private val ids: MutableSet<String> = ConcurrentHashMap.newKeySet()

    operator fun contains(id: String): Boolean = id in ids

    /** Corre [block] con [id] reservado; si ya lo tiene otro, devuelve [busy] sin correrlo. */
    suspend fun <T> hold(id: String, busy: T, block: suspend () -> T): T {
        if (!ids.add(id)) return busy
        try {
            return block()
        } finally {
            ids.remove(id)
        }
    }

    /** Como [hold] para un id recién creado, que nadie más puede tener. */
    suspend fun <T> holdNew(id: String, block: suspend () -> T): T {
        check(ids.add(id)) { "id repetido" }
        try {
            return block()
        } finally {
            ids.remove(id)
        }
    }
}
