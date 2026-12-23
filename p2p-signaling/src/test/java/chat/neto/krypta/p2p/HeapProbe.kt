package chat.neto.krypta.p2p

import java.io.File
import java.lang.management.ManagementFactory

/**
 * Busca bytes en un volcado del montón de esta JVM, solo con los objetos **alcanzables**: lo que
 * aparece es lo que alguien sigue guardando, no basura pendiente de recoger (E-5/E-21).
 *
 * Quien busca una clave no puede tenerla a mano, o se encontraría a sí mismo: se guarda enmascarada
 * ([masked]) y se compara así.
 */
internal object HeapProbe {
    private const val MASK = 0x5A

    fun masked(bytes: ByteArray) = ByteArray(bytes.size) { (bytes[it].toInt() xor MASK).toByte() }

    /** Cuántas veces está en el montón cada uno de los valores enmascarados de [needles]. */
    fun count(vararg needles: ByteArray): List<Int> {
        val dir = kotlin.io.path.createTempDirectory("krypta-heap").toFile()
        try {
            val file = File(dir, "live.hprof")
            // Por nombre: `com.sun.management` no está en el android.jar con el que se compila.
            val server = ManagementFactory.getPlatformMBeanServer()
            server.invoke(
                javax.management.ObjectName("com.sun.management:type=HotSpotDiagnostic"),
                "dumpHeap",
                arrayOf<Any>(file.path, true),
                arrayOf("java.lang.String", "boolean"),
            )
            val heap = file.readBytes()
            return needles.map { needle -> occurrences(heap, needle) }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun occurrences(heap: ByteArray, needle: ByteArray): Int {
        val first = (needle[0].toInt() xor MASK).toByte()
        var found = 0
        for (i in 0..heap.size - needle.size) {
            if (heap[i] != first) continue
            var j = 1
            while (j < needle.size && heap[i + j] == (needle[j].toInt() xor MASK).toByte()) j++
            if (j == needle.size) found++
        }
        return found
    }
}
