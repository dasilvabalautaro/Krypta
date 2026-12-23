package chat.neto.krypta.p2p

import java.io.ByteArrayOutputStream

/**
 * Estado del ratchet de una conversación (ver [docs/DISENO-ratchet.md] §1).
 *
 * Es **inmutable a propósito**: [Ratchet.encrypt] y [Ratchet.decrypt] son funciones puras
 * `estado → (estado', bytes)` y no tocan nada por su cuenta. De ahí salen dos propiedades que
 * el diseño necesita:
 *
 * - El avance del ratchet se puede **confirmar en la misma transacción** que la persistencia del
 *   mensaje (§4.2). Si el proceso muere entre medias no se guarda ninguno de los dos, y la
 *   reentrega del buzón sigue siendo legible. Con un estado mutable, descifrar y morir después
 *   perdería el mensaje para siempre.
 * - Una cabecera **forjada** no puede mover nada: el estado nuevo solo existe si el AEAD ha
 *   validado, porque quien lo recibe es quien decide guardarlo.
 *
 * Lo que **no** guarda es el secreto compartido: se deriva por ECDH cuando hace falta (misma
 * razón por la que se sacó de la base en la v6). Se pasa como parámetro a [Ratchet.decrypt].
 */
data class RatchetState(
    /** Linaje: unix millis de cuándo nació esta sesión. El mayor gana (§1.6). */
    val lineage: Long,
    /** Época actual: 0 = derivable del secreto compartido; ≥ 1 = con material efímero. */
    val epoch: Int,
    /** Sentido de **mi** cadena de envío (0/1), del orden canónico de los dos PeerID. */
    val sendDir: Int,
    /** `RK(epoch)`. */
    val rootKey: ByteArray,
    val sendChain: ByteArray,
    val sendN: Int,
    /** Mensajes que hubo en mi cadena de envío de la época anterior (el `PN` de la cabecera). */
    val sendPN: Int,
    val recvChain: ByteArray,
    val recvN: Int,
    /** Mi pública de esta época (32 ceros en la época 0, que no tiene material efímero). */
    val myCurPub: ByteArray,
    /** Mi propuesta para la época siguiente; la privada se borra al consumirla. */
    val nextPriv: ByteArray,
    val nextPub: ByteArray,
    /** Su propuesta para la época siguiente, si ya ha llegado. Con las dos, se avanza. */
    val peerNextPub: ByteArray?,
    /** Cadenas de recepción retiradas (épocas/linajes anteriores) para lo que llegue tarde. */
    val past: List<PastChain>,
    /** Claves de mensajes saltados, acotadas. */
    val skipped: List<SkippedKey>,
    /**
     * Mi propuesta ([nextPub]) es **v4** (protocolo v4, [docs/DISENO-ratchet.md] §1.12): la época
     * que forme usará el KDF de raíz nuevo si la del otro también lo es. Se fija al sortearla y no
     * cambia: el otro la apunta de la cabecera, y si cambiara a mitad, cada lado elegiría un KDF.
     */
    val nextV4: Boolean = false,
    /**
     * La época actual usa derivaciones v4. En la época 0 quiere decir que **mi cadena de envío** va
     * atada a mi propuesta; en las demás, que la raíz y las cadenas salieron del KDF de tres salidas.
     */
    val epochV4: Boolean = false,
    /** La propuesta del otro ([peerNextPub]) es v4, según el bit de la cabecera que la trajo. */
    val peerNextV4: Boolean = false,
    /**
     * Época 0: la propuesta del otro a la que está atada [recvChain], o null si va sin atar (v3).
     * Se fija con el primer sobre v4 que llega en esta época.
     */
    val recvBound: ByteArray? = null,
    /** Sesiones abandonadas por un cambio de linaje, con lo justo para abrir lo que venía de camino (E-7). */
    val suspended: List<SuspendedSession> = emptyList(),
    /**
     * Esta conversación salió alguna vez de la época 0, en este linaje o en uno anterior. Es lo que
     * decide el aviso R3: mirar solo la época actual lo callaba justo después de un relevo.
     */
    val established: Boolean = epoch >= 1,
) {

    /**
     * Lo que hay que conservar de una sesión al cambiar de linaje para no perder lo que el otro ya
     * hubiera escrito en ella. Sin saber del cambio, el otro puede ir **una** época por delante y no
     * más, porque para la siguiente necesitaría una propuesta nuestra que ya no va a salir. Basta con
     * la raíz y la privada de esa época; lo de la época en curso va en [PastChain]. No guarda la cadena
     * de envío: por una sesión aparcada no se vuelve a escribir en la misma época.
     *
     * Se gasta al usarla y caduca ([Ratchet.LATE_TTL_MS]): mientras esté, quien obtenga el estado
     * puede abrir esa época.
     */
    data class SuspendedSession(
        val lineage: Long,
        val epoch: Int,
        val rootKey: ByteArray,
        val nextPriv: ByteArray,
        val nextPub: ByteArray,
        val nextV4: Boolean,
        val sendN: Int,
        /** Unix millis de cuándo se aparcó, para caducarla. */
        val at: Long,
    ) {
        override fun equals(other: Any?) = other is SuspendedSession &&
            lineage == other.lineage && epoch == other.epoch && nextV4 == other.nextV4 &&
            sendN == other.sendN && at == other.at && rootKey.contentEquals(other.rootKey) &&
            nextPriv.contentEquals(other.nextPriv) && nextPub.contentEquals(other.nextPub)

        override fun hashCode(): Int = (lineage.hashCode() * 31 + epoch) * 31 + nextPub.contentHashCode()

        override fun toString() = "SuspendedSession($lineage, $epoch)"
    }

    /** Cadena de recepción de una época ya abandonada, viva mientras quepa algo en vuelo. */
    data class PastChain(
        val lineage: Long,
        val epoch: Int,
        val chainKey: ByteArray,
        val n: Int,
        /** Solo en la época 0 v4: la propuesta del emisor a la que va atada esta cadena. */
        val bound: ByteArray? = null,
        /** Unix millis de cuándo se retiró, para caducarla ([Ratchet.LATE_TTL_MS]). */
        val at: Long,
    ) {
        override fun equals(other: Any?) = other is PastChain &&
            lineage == other.lineage && epoch == other.epoch && n == other.n && at == other.at &&
            chainKey.contentEquals(other.chainKey) &&
            (bound?.contentEquals(other.bound) ?: (other.bound == null))

        override fun hashCode(): Int =
            ((((lineage.hashCode() * 31) + epoch) * 31 + n) * 31 + chainKey.contentHashCode()) * 31 +
                (bound?.contentHashCode() ?: 0)

        override fun toString() = "PastChain($lineage, $epoch, $n)"
    }

    /** Clave de un mensaje que se saltó (llegó uno posterior antes). */
    data class SkippedKey(
        val lineage: Long,
        val epoch: Int,
        val n: Int,
        val messageKey: ByteArray,
        /**
         * Solo en la época 0 v4: la propuesta del emisor a la que va atada su cadena. Sin esto, la
         * clave de una sesión hermana (mismo linaje, W-16) tapaba la buena (E-8). Null también en las
         * guardadas antes del formato 3.
         */
        val bound: ByteArray? = null,
    ) {
        override fun equals(other: Any?) = other is SkippedKey &&
            lineage == other.lineage && epoch == other.epoch && n == other.n &&
            messageKey.contentEquals(other.messageKey) &&
            (bound?.contentEquals(other.bound) ?: (other.bound == null))

        override fun hashCode(): Int =
            (((lineage.hashCode() * 31) + epoch) * 31 + n) * 31 + messageKey.contentHashCode()

        override fun toString() = "SkippedKey($lineage, $epoch, $n)"
    }

    // Igualdad por contenido codificado: los ByteArray comparan por identidad, y este objeto
    // se compara en tests y se guarda en la base como un blob.
    override fun equals(other: Any?) = other is RatchetState && encode().contentEquals(other.encode())

    override fun hashCode(): Int = encode().contentHashCode()

    override fun toString(): String =
        "RatchetState(lineage=$lineage, epoch=$epoch, sendN=$sendN, recvN=$recvN, " +
            "past=${past.size}, skipped=${skipped.size}, suspended=${suspended.size})"

    /** Serializa el estado para guardarlo (va dentro de la base cifrada). */
    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(FORMAT_VERSION)
        out.writeLong(lineage)
        out.writeInt(epoch)
        out.write(sendDir)
        out.writeBlob(rootKey)
        out.writeBlob(sendChain)
        out.writeInt(sendN)
        out.writeInt(sendPN)
        out.writeBlob(recvChain)
        out.writeInt(recvN)
        out.writeBlob(myCurPub)
        out.writeBlob(nextPriv)
        out.writeBlob(nextPub)
        out.writeBlob(peerNextPub ?: ByteArray(0))
        out.writeInt(past.size)
        for (p in past) {
            out.writeLong(p.lineage); out.writeInt(p.epoch); out.writeBlob(p.chainKey); out.writeInt(p.n)
            out.writeBlob(p.bound ?: ByteArray(0))
            out.writeLong(p.at)
        }
        out.writeInt(skipped.size)
        for (s in skipped) {
            out.writeLong(s.lineage); out.writeInt(s.epoch); out.writeInt(s.n); out.writeBlob(s.messageKey)
            out.writeBlob(s.bound ?: ByteArray(0))
        }
        // Formato 2 (protocolo v4): los flags y la propuesta atada, al final.
        out.write(
            (if (nextV4) 1 else 0) or (if (epochV4) 2 else 0) or (if (peerNextV4) 4 else 0) or
                (if (established) 8 else 0),
        )
        out.writeBlob(recvBound ?: ByteArray(0))
        // Formato 3 (E-7): las sesiones aparcadas.
        out.writeInt(suspended.size)
        for (s in suspended) {
            out.writeLong(s.lineage); out.writeInt(s.epoch); out.writeBlob(s.rootKey)
            out.writeBlob(s.nextPriv); out.writeBlob(s.nextPub)
            out.write(if (s.nextV4) 1 else 0); out.writeInt(s.sendN); out.writeLong(s.at)
        }
        return out.toByteArray()
    }

    companion object {
        /**
         * 4 desde el 23 dic 2026 (E-8): cuándo se retiró cada cadena. Las de un estado anterior no lo
         * dicen; se leen con [UNDATED] y cuentan desde el primer uso.
         *
         * 3, del mismo día (E-7): añade las sesiones aparcadas, si la conversación salió alguna
         * vez de la época 0, y de qué propuesta es cada clave saltada. El 2 se sigue leyendo, sin ninguna aparcada.
         *
         * 2 desde el protocolo v4 (11 oct 2026): añade los flags v4 y la propuesta atada. El 1 se
         * sigue leyendo, con todo eso a falso. Un cliente anterior que lea un 2 lo trata como
         * ilegible y reengancha la conversación, que es el camino previsto para un estado perdido.
         */
        private const val FORMAT_VERSION = 4
        private const val FORMAT_V3 = 3
        private const val FORMAT_V2 = 2
        private const val FORMAT_V1 = 1

        /** Fecha en el futuro: [Ratchet] la cambia por la hora en cuanto usa el estado. */
        private const val UNDATED = Long.MAX_VALUE

        /** Lee un estado serializado por [encode]; lanza si el blob no es de una versión conocida. */
        fun decode(bytes: ByteArray): RatchetState {
            val r = Reader(bytes)
            val version = r.byte()
            require(version in FORMAT_V1..FORMAT_VERSION) { "estado de ratchet versión $version desconocida" }
            val v2 = version >= FORMAT_V2
            val v3 = version >= FORMAT_V3
            val v4 = version >= FORMAT_VERSION
            val lineage = r.long()
            val epoch = r.int()
            val sendDir = r.byte()
            val rootKey = r.blob()
            val sendChain = r.blob()
            val sendN = r.int()
            val sendPN = r.int()
            val recvChain = r.blob()
            val recvN = r.int()
            val myCurPub = r.blob()
            val nextPriv = r.blob()
            val nextPub = r.blob()
            val peerNext = r.blob().takeIf { it.isNotEmpty() }
            // Los contadores van acotados por lo que queda del blob: `List(n)` reserva `n`
            // huecos ANTES de leer nada, y con un contador corrupto a 2³¹ eso sería un
            // OutOfMemoryError, no un "blob truncado" (cerrado de paso al arreglar `blob()`).
            val past = List(r.count(PAST_CHAIN_MIN_BYTES + (if (v2) 4 else 0) + (if (v4) 8 else 0))) {
                PastChain(
                    r.long(), r.int(), r.blob(), r.int(),
                    bound = if (v2) r.blob().takeIf { it.isNotEmpty() } else null,
                    at = if (v4) r.long() else UNDATED,
                )
            }
            val skipped = List(r.count(minBytesEach = if (v3) SKIPPED_KEY_MIN_BYTES + 4 else SKIPPED_KEY_MIN_BYTES)) {
                SkippedKey(r.long(), r.int(), r.int(), r.blob(), if (v3) r.blob().takeIf { it.isNotEmpty() } else null)
            }
            val flags = if (v2) r.byte() else 0
            val recvBound = if (v2) r.blob().takeIf { it.isNotEmpty() } else null
            val suspended = if (!v3) emptyList() else List(r.count(minBytesEach = SUSPENDED_MIN_BYTES)) {
                SuspendedSession(r.long(), r.int(), r.blob(), r.blob(), r.blob(), r.byte() != 0, r.int(), r.long())
            }
            return RatchetState(
                lineage, epoch, sendDir, rootKey, sendChain, sendN, sendPN, recvChain, recvN,
                myCurPub, nextPriv, nextPub, peerNext, past, skipped,
                nextV4 = flags and 1 != 0,
                epochV4 = flags and 2 != 0,
                peerNextV4 = flags and 4 != 0,
                recvBound = recvBound,
                suspended = suspended,
                established = if (v3) flags and 8 != 0 else epoch >= 1 || past.any { it.epoch >= 1 },
            )
        }

        private fun ByteArrayOutputStream.writeInt(v: Int) {
            write(v ushr 24); write(v ushr 16 and 0xFF); write(v ushr 8 and 0xFF); write(v and 0xFF)
        }

        private fun ByteArrayOutputStream.writeLong(v: Long) {
            writeInt((v ushr 32).toInt()); writeInt(v.toInt())
        }

        private fun ByteArrayOutputStream.writeBlob(b: ByteArray) {
            writeInt(b.size); write(b)
        }

        /** Bytes mínimos de una entrada serializada: long + int + blob vacío (int) + int. */
        private const val PAST_CHAIN_MIN_BYTES = 8 + 4 + 4 + 4
        /** long + int + int + blob vacío (int). */
        private const val SKIPPED_KEY_MIN_BYTES = 8 + 4 + 4 + 4
        /** long + int + tres blobs vacíos + byte + int + long. */
        private const val SUSPENDED_MIN_BYTES = 8 + 4 + 3 * 4 + 1 + 4 + 8

        private class Reader(private val bytes: ByteArray) {
            private var pos = 0
            fun byte(): Int = bytes[pos++].toInt() and 0xFF
            fun int(): Int = (byte() shl 24) or (byte() shl 16) or (byte() shl 8) or byte()
            fun long(): Long = (int().toLong() and 0xFFFFFFFFL shl 32) or (int().toLong() and 0xFFFFFFFFL)
            fun blob(): ByteArray {
                val n = int()
                // Ojo a la forma: `pos + n <= bytes.size` desborda con n = 2³¹−1 (la suma
                // sale negativa y pasa), y `copyOfRange` calcula `to − from`, que vuelve a
                // dar n → `new byte[2³¹−1]` → OutOfMemoryError. Lo encontró `ParserFuzzTest`.
                require(n >= 0 && n <= bytes.size - pos) { "estado de ratchet truncado" }
                return bytes.copyOfRange(pos, pos + n).also { pos += n }
            }
            /** Un contador de entradas, que no puede superar las que caben en lo que queda. */
            fun count(minBytesEach: Int): Int {
                val n = int()
                require(n >= 0 && n <= (bytes.size - pos) / minBytesEach) { "estado de ratchet truncado" }
                return n
            }
        }
    }
}
