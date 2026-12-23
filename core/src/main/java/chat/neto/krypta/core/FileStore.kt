package chat.neto.krypta.core

/**
 * Metadatos de un archivo entrante (llegan en el mensaje "meta", antes de los trozos).
 * [replyTo] es el id del mensaje citado si el archivo se envió como respuesta: viaja aquí
 * porque la burbuja no se crea hasta que el archivo está completo, y para entonces el sobre
 * que traía la cita ya se procesó (y el proceso pudo haber muerto entre medias).
 */
data class IncomingFileMeta(
    val name: String,
    val mime: String,
    val size: Long,
    val totalChunks: Int,
    val replyTo: String? = null,
)

/** Archivo ya reensamblado y escrito en disco. */
data class AssembledFile(
    val name: String,
    val mime: String,
    val size: Long,
    val path: String,
    val replyTo: String? = null,
)

/**
 * Reensambla archivos recibidos por trozos (chunking). La meta y los trozos llegan como
 * mensajes independientes y en cualquier orden; esta interfaz los junta y, cuando están todos
 * (y hay meta), escribe el archivo en disco y devuelve su descriptor. La implementación
 * (con acceso a almacenamiento) vive en la capa de app; se inyecta vía Hilt.
 *
 * El `fileId` y el nombre los elige **el otro extremo**: un archivo se identifica siempre por
 * (conversación, `fileId`), para que un contacto no alcance lo de otro, y ninguno de los dos
 * nombra nada en disco (E-11 de docs/AUDITORIA-2026-12-18.md).
 */
interface FileStore {
    /** Registra la meta; devuelve el archivo si los trozos ya estaban todos, o null. */
    suspend fun onMeta(conversationId: String, fileId: String, meta: IncomingFileMeta): AssembledFile?

    /**
     * Guarda un trozo; devuelve el archivo si con este se completó (y hay meta), o null.
     *
     * Un archivo ya ensamblado **no suelta su staging** hasta [commit]: si la transacción que
     * guarda su fila falla, la reentrega de cualquiera de sus sobres vuelve a devolver el
     * archivo (D-3 de docs/AUDITORIA-2026-12-14.md).
     */
    suspend fun onChunk(conversationId: String, fileId: String, index: Int, bytes: ByteArray): AssembledFile?

    /**
     * Segunda fase: la fila del archivo ya está confirmada en la base, así que su staging se
     * puede borrar. Se llama **después** de la transacción, nunca dentro. No lanza si no existe.
     */
    suspend fun commit(conversationId: String, fileId: String)

    /**
     * Contenido **en claro** de un adjunto del almacén, o null si no está (o no es del
     * almacén). Los adjuntos se guardan cifrados en reposo, así que la UI no puede leer el
     * fichero por su cuenta: tiene que pedirlo aquí.
     */
    suspend fun read(path: String): ByteArray?

    /**
     * Guarda la copia del emisor de un adjunto (nota de voz, GIF) **ya cifrada** y devuelve su
     * ruta, o null si no se pudo. Es lo que hace reproducible la burbuja propia.
     */
    suspend fun saveSent(name: String, bytes: ByteArray): String?

    /**
     * Borra los restos locales de un archivo al vaciar su chat: el staging pendiente y el
     * ensamblado de [fileId] **en esa conversación**, y la copia local en [path] (p. ej. una nota
     * de voz enviada) si pertenece al almacén. No lanza si no existen.
     */
    suspend fun deleteLocal(conversationId: String, fileId: String, path: String?)
}
