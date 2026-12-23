package chat.neto.krypta.nativebridge

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * El host nativo, que puede **no existir**: porque aún se está creando, o porque crearlo falló.
 *
 * Hasta el 23 dic 2026 eso era un `node?.` en cada llamada, y no hacer nada se tomaba por haberlo
 * hecho: la app decía «conectado» sin host, nadie volvía a intentar crearlo, y un mensaje escrito
 * mientras tanto quedaba como enviado sin haber salido ni ido al buzón. Ahora quien necesita el host
 * lo pide con [get], que espera al que se esté creando, lo crea si falta y **lanza** si no se puede.
 * Cada intento de usarlo es, de paso, un reintento.
 *
 * Aparte de [Libp2pNode], y genérico, para poder probarlo en la JVM.
 *
 * @param create crea el host ya con la lista de permitidos puesta (null = aún no se ha fijado).
 * @param applyPeers cambia la lista de un host en marcha.
 */
internal class HostHolder<T : Any>(
    private val create: (allowedPeers: String?) -> T,
    private val applyPeers: (T, String) -> Unit,
) {
    private val lock = Mutex()

    private var allowedPeers: String? = null

    /** El host, si lo hay. Solo para lo que sin él no tiene sentido: su estado, o apagar algo suyo. */
    @Volatile
    var current: T? = null
        private set

    suspend fun get(): T = current ?: lock.withLock {
        current ?: try {
            create(allowedPeers).also { current = it }
        } catch (e: Throwable) {
            // También los `Error` (la librería nativa que no carga): quien envía solo espera `Exception`.
            throw IllegalStateException("el nodo no arranca: ${e.message ?: e}", e)
        }
    }

    /**
     * Fija la lista de permitidos. Sin host **se guarda** para cuando lo haya: si se perdiera, nacería
     * con el filtro abierto. Bajo el cerrojo, para no colarse entre que se crea y se publica.
     */
    suspend fun setAllowedPeers(peers: String) = lock.withLock {
        allowedPeers = peers
        current?.let { applyPeers(it, peers) }
        Unit
    }

    /** Lo suelta y lo devuelve, para cerrarlo. */
    suspend fun take(): T? = lock.withLock { current.also { current = null } }
}
