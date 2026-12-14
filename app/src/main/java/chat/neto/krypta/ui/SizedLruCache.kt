package chat.neto.krypta.ui

/**
 * Caché LRU acotada por **tamaño**, no por número de entradas: [sizeOf] dice cuánto pesa cada
 * valor y, al pasar de [maxSize], se sueltan los menos usados. Una entrada que sola ya supera
 * el tope no se guarda.
 *
 * Es Kotlin puro (y no `android.util.LruCache`) para poder probarla en la JVM. Está
 * sincronizada: la usan el hilo principal y el despachador que decodifica las imágenes.
 */
class SizedLruCache<K : Any, V : Any>(
    private val maxSize: Long,
    private val sizeOf: (V) -> Long,
) {
    // accessOrder = true: cada `get` mueve la entrada al final, así la primera es la menos usada.
    private val map = LinkedHashMap<K, V>(16, 0.75f, true)
    private var size = 0L

    @Synchronized
    fun get(key: K): V? = map[key]

    @Synchronized
    fun put(key: K, value: V) {
        val weight = sizeOf(value)
        map.remove(key)?.let { size -= sizeOf(it) }
        if (weight > maxSize) return
        map[key] = value
        size += weight
        val it = map.entries.iterator()
        while (size > maxSize && it.hasNext()) {
            val eldest = it.next()
            size -= sizeOf(eldest.value)
            it.remove()
        }
    }

    @Synchronized
    fun size(): Long = size
}
