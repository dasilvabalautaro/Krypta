package chat.neto.krypta.core

/**
 * Stream de llamada full-duplex sobre libp2p (`/krypta/call/1.0.0`): frames binarios opacos
 * (cifrados E2EE por la capa superior), transporte fiable y ordenado (yamux/QUIC), directo
 * (DCUtR) o relayed. La implementación concreta envuelve el stream del puente Go.
 */
interface CallStream {
    /** Envía un frame (≤ 64 KiB). Lanza si el stream está caído. */
    suspend fun sendFrame(frame: ByteArray)

    /**
     * Espera el siguiente frame; null cuando el otro extremo cierra (fin de llamada) o vence
     * [timeoutMs] (0 = sin plazo). El plazo lo hace cumplir **la capa que bloquea**: un
     * `withTimeoutOrNull` alrededor de esta llamada no la corta (D-1, E-20).
     */
    suspend fun receiveFrame(timeoutMs: Long = 0): ByteArray?

    /**
     * Corta el stream (el otro extremo ve el fin) y **suelta** cualquier lectura o escritura
     * que estuviera esperando. Idempotente.
     */
    suspend fun close()
}
