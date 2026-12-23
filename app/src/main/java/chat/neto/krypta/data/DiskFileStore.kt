package chat.neto.krypta.data

import android.content.Context
import chat.neto.krypta.core.AssembledFile
import chat.neto.krypta.core.FileStore
import chat.neto.krypta.core.IncomingFileMeta
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reensambla archivos recibidos por trozos. v2: **staging en disco** — cada trozo y la meta
 * se escriben en `<base>/incoming/<clave>/` al llegar, así que una transferencia a medias
 * **sobrevive a la muerte del proceso** (la fragilidad v1 acumulaba en memoria: si el
 * proceso moría con los sobres ya ack'd, el archivo era irrecuperable). Combinado con el
 * ack-tras-persistir del buzón, un trozo perdido se reentrega y el archivo se completa.
 * Cuando están la meta y todos los trozos, se concatena en `<base>/received/<clave>`, se deja
 * una marca de «ensamblado» en el staging y se devuelve el descriptor.
 *
 * **Confirmación en dos fases** (D-3 de docs/AUDITORIA-2026-12-14.md): el staging no se borra
 * al ensamblar sino en [commit], que `ChatService` llama cuando la transacción que guarda la
 * fila ya confirmó. Antes se borraba al ensamblar, dentro de esa transacción: si la fila no se
 * llegaba a guardar, la base volvía atrás pero el disco no, y la reentrega del último trozo
 * encontraba un staging sin meta, devolvía null, el sobre se confirmaba y el archivo no volvía
 * nunca. Ahora cualquier reentrega de un `fileId` con la marca devuelve el mismo archivo.
 * Reescribir un trozo ya staged es inocuo.
 *
 * **Ningún nombre del disco viene de fuera** (E-11 de docs/AUDITORIA-2026-12-18.md). La clave es un
 * hash de la conversación y el `fileId` ([key]), y el nombre que mandó el otro solo se enseña. Antes
 * las rutas se hacían con ellos: un archivo con `fileId = "sent"` caía en la carpeta de las copias
 * propias, y vaciar ese chat borraba lo enviado **a todos los contactos**; dos contactos con el mismo
 * `fileId` se pisaban el archivo; y un nombre de más de 255 bytes hacía fallar la escritura, así que
 * el sobre volvía del buzón en cada ciclo. Lo guardado con el esquema anterior se lee y se borra por
 * la ruta de su descriptor, y una transferencia a medias se adopta ([adoptLegacyStaging]).
 *
 * **Todo lo que escribe va cifrado en reposo** ([FileVault]): los trozos y la meta del staging
 * y el archivo ensamblado. Era lo último que quedaba en claro en el dispositivo. La lectura
 * ([read]) tolera los adjuntos anteriores, que no llevan la marca del almacén.
 */
@Singleton
class DiskFileStore(
    private val baseDir: File,
    private val vault: FileVault?,
) : FileStore {

    @Inject constructor(@ApplicationContext context: Context, vault: FileVault) :
        this(File(context.filesDir, "krypta_files"), vault)

    private val mutex = Mutex()
    private val incomingRoot get() = File(baseDir, INCOMING_DIR)
    private val receivedRoot get() = File(baseDir, RECEIVED_DIR)
    private val sentDir get() = File(baseDir, SENT_DIR)
    /** Staging de las versiones anteriores a E-11, por `fileId`. Ya no se escribe en él. */
    private val legacyStagingRoot get() = File(baseDir, LEGACY_STAGING_DIR)

    /** Nombre en disco de un archivo: un hash, igual de largo y de inocuo venga lo que venga. */
    private fun key(vararg parts: String): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        for (part in parts) {
            val bytes = part.toByteArray(Charsets.UTF_8)
            // Con la longitud delante: («ab», «c») y («a», «bc») no pueden dar lo mismo.
            md.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
            md.update(bytes)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** ¿[file] está dentro del almacén? Las rutas vienen de un descriptor persistido. */
    private fun isInside(file: File): Boolean =
        file.canonicalPath.startsWith(baseDir.canonicalPath + File.separator)

    /** Cifra si hay almacén; sin él (tests de la lógica de reensamblado) escribe tal cual. */
    private fun seal(bytes: ByteArray): ByteArray = vault?.seal(bytes) ?: bytes

    /** Descifra si hace falta. Un adjunto anterior al cifrado se devuelve tal cual. */
    private fun open(bytes: ByteArray): ByteArray = vault?.open(bytes) ?: bytes

    /** Lee y descifra un fichero del almacén. */
    private fun readSealed(file: File): ByteArray = open(file.readBytes())

    override suspend fun read(path: String): ByteArray? = mutex.withLock {
        val file = File(path)
        // Solo dentro del almacén: el path viene de un descriptor persistido y esto no debe
        // convertirse en un lector de cualquier fichero del dispositivo.
        if (!isInside(file)) return@withLock null
        runCatching { readSealed(file) }.getOrNull()
    }

    override suspend fun saveSent(name: String, bytes: ByteArray): String? = mutex.withLock {
        runCatching {
            sentDir.mkdirs()
            // También por hash: con el nombre del archivo elegido, uno largo se quedaba sin copia y
            // no se podía reenviar.
            val target = File(sentDir, key(name))
            writeAtomic(target, bytes)
            target.absolutePath
        }.getOrNull()
    }

    /**
     * Registra la meta de un archivo entrante. **Valida los límites**: el emisor se acota en
     * la UI (8 MB), pero eso no vale de nada aquí — lo que llega viene de otro dispositivo y
     * puede anunciar el tamaño que quiera. Sin este filtro, un contacto (o un cliente con un
     * fallo) podía hacer que el teléfono reservara disco sin techo. Una meta fuera de rango
     * se ignora: no se escribe nada y no se ensambla nunca.
     */
    override suspend fun onMeta(
        conversationId: String,
        fileId: String,
        meta: IncomingFileMeta,
    ): AssembledFile? = mutex.withLock {
        if (!isSaneMeta(meta)) return@withLock null
        sweepStagingIfDue()
        val key = key(conversationId, fileId)
        adoptLegacyStaging(fileId, key)
        writeAtomic(File(stagingDir(key), META_FILE), encodeMeta(meta))
        tryAssemble(key)
    }

    /**
     * Guarda un trozo. Se descartan los índices imposibles y los trozos desmesurados: el
     * índice viene del otro extremo y antes se aceptaba cualquiera ≥ 0, así que un solo
     * `fileId` podía sembrar el disco de ficheros. Si ya hay meta, el índice tiene además que
     * caber en el número de trozos anunciado.
     */
    override suspend fun onChunk(
        conversationId: String,
        fileId: String,
        index: Int,
        bytes: ByteArray,
    ): AssembledFile? = mutex.withLock {
        if (index < 0 || index >= MAX_CHUNKS || bytes.size > MAX_CHUNK_BYTES) return@withLock null
        val key = key(conversationId, fileId)
        adoptLegacyStaging(fileId, key)
        // Lectura de la meta SIN crear el directorio: un trozo que se va a rechazar no debe
        // dejar rastro en disco.
        val announced = runCatching { decodeMeta(readSealed(File(stagingPath(key), META_FILE))) }.getOrNull()
        if (announced != null && index >= announced.totalChunks) return@withLock null
        sweepStagingIfDue()
        writeAtomic(File(stagingDir(key), "$index$CHUNK_EXT"), bytes)
        tryAssemble(key)
    }

    /** ¿La meta anunciada cabe en los límites de lo que Krypta puede enviar? */
    private fun isSaneMeta(meta: IncomingFileMeta): Boolean =
        meta.size > 0 && meta.size <= MAX_FILE_BYTES &&
            meta.totalChunks in 1..MAX_CHUNKS &&
            // Un trozo no pasa del límite del buzón, así que N trozos no pueden traer más de
            // N·64 KiB: una meta que prometa más es incoherente.
            meta.size <= meta.totalChunks.toLong() * MAX_CHUNK_BYTES

    /**
     * Borra el staging de transferencias que se quedaron a medias hace mucho. Una transferencia
     * que nunca se completa (el emisor desaparece, o manda una meta y ningún trozo) dejaba sus
     * trozos en disco **para siempre**. Se ejecuta como mucho una vez por hora, aprovechando
     * que ya llegó algo (no hace falta un temporizador propio).
     */
    internal fun sweepStaging(now: Long = System.currentTimeMillis()) {
        val dirs = listOf(incomingRoot, legacyStagingRoot).flatMap { it.listFiles().orEmpty().asList() }
        for (dir in dirs) {
            if (dir.isDirectory && now - newestMtime(dir) > STAGING_TTL_MS) dir.deleteRecursively()
        }
    }

    /** mtime del fichero más reciente del staging de un archivo (0 si está vacío). */
    private fun newestMtime(dir: File): Long =
        dir.listFiles()?.maxOfOrNull { it.lastModified() } ?: dir.lastModified()

    private var lastSweep = 0L

    private fun sweepStagingIfDue() {
        val now = System.currentTimeMillis()
        if (now - lastSweep < SWEEP_EVERY_MS) return
        lastSweep = now
        runCatching { sweepStaging(now) }
    }

    override suspend fun commit(conversationId: String, fileId: String) = mutex.withLock {
        stagingPath(key(conversationId, fileId)).deleteRecursively()
        Unit
    }

    override suspend fun deleteLocal(conversationId: String, fileId: String, path: String?) = mutex.withLock {
        val key = key(conversationId, fileId)
        stagingPath(key).deleteRecursively()
        File(receivedRoot, key).delete()
        // La copia local (p. ej. nota de voz en sent/): solo si vive dentro del almacén —
        // el path viene de un descriptor persistido y no debe poder borrar nada externo.
        path?.let { File(it) }?.takeIf(::isInside)?.let { file ->
            file.delete()
            // Un adjunto anterior a E-11 vivía en su propia carpeta, `<base>/<fileId>/`: se va con
            // él si quedó vacía. `delete` no borra una carpeta con algo dentro, y las del almacén
            // no se tocan, aunque aquel `fileId` se llamara como una de ellas.
            val parent = file.canonicalFile.parentFile
            if (parent != null && parent.parentFile == baseDir.canonicalFile && parent.name !in OWN_DIRS) parent.delete()
        }
        Unit
    }

    /**
     * Si hay meta y todos los trozos en el staging, concatena y devuelve el archivo. Deja la
     * marca [ASSEMBLED_FILE] y **no** borra el staging: eso es de [commit]. Con la marca y el
     * archivo en su sitio, una reentrega devuelve el mismo descriptor sin volver a escribirlo.
     */
    private fun tryAssemble(key: String): AssembledFile? {
        val dir = stagingPath(key)
        val meta = runCatching { decodeMeta(readSealed(File(dir, META_FILE))) }.getOrNull() ?: return null
        val out = File(receivedRoot, key)
        val descriptor = AssembledFile(
            FileNames.safeName(meta.name), FileNames.safeMime(meta.mime), meta.size, out.absolutePath, meta.replyTo,
        )
        if (File(dir, ASSEMBLED_FILE).isFile && out.isFile) return descriptor
        val chunks = (0 until meta.totalChunks).map { File(dir, "$it$CHUNK_EXT") }
        if (!chunks.all { it.isFile }) return null
        // Los trozos están cifrados uno a uno: se abren y se vuelve a cerrar el resultado
        // entero. Un archivo de Krypta no pasa de 8 MB, así que cabe en memoria sin drama —
        // pero se concatena en un buffer, no con `+` en un fold: 171 trozos encadenados así
        // copiarían cientos de MB.
        val completo = java.io.ByteArrayOutputStream(meta.size.toInt())
        for (chunk in chunks) {
            val bytes = readSealed(chunk)
            // Los trozos tienen que sumar **exactamente** lo anunciado. Sin esto, el tope de tamaño
            // solo valía para lo que decía la meta: 512 trozos de 64 KiB son 32 MiB en memoria. No
            // se borra nada: si es un reenvío con otro troceado, los que faltan lo arreglan, y si no
            // llegan, se va con el barrido.
            if (completo.size() + bytes.size > meta.size) return null
            completo.write(bytes)
        }
        if (completo.size().toLong() != meta.size) return null
        receivedRoot.mkdirs()
        writeAtomic(out, completo.toByteArray())
        writeAtomic(File(dir, ASSEMBLED_FILE), byteArrayOf(1))
        return descriptor
    }

    /** Ruta del staging de un archivo, **sin** crearla. */
    private fun stagingPath(key: String): File = File(incomingRoot, key)

    private fun stagingDir(key: String): File = stagingPath(key).apply { mkdirs() }

    /**
     * Una transferencia a medias de antes de E-11 sigue donde la dejó la versión anterior. Sus
     * sobres ya están confirmados, así que sin esto se perdería al actualizar la app.
     */
    private fun adoptLegacyStaging(fileId: String, key: String) {
        val old = File(legacyStagingRoot, legacyName(fileId))
        if (!old.isDirectory || stagingPath(key).exists()) return
        incomingRoot.mkdirs()
        old.renameTo(stagingPath(key))
    }

    /** Escritura atómica (tmp + rename): nunca queda un trozo/meta a medio escribir. */
    private fun writeAtomic(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, ".${target.name}.tmp")
        tmp.writeBytes(seal(bytes))
        check(tmp.renameTo(target) || (target.delete() && tmp.renameTo(target))) {
            "no se pudo persistir ${target.name}"
        }
    }

    // Meta como texto por líneas (name/mime en Base64 por si traen saltos/raros). Se usa
    // java.util.Base64 (no android.util) para que la clase corra en unit tests JVM.
    private fun encodeMeta(meta: IncomingFileMeta): ByteArray = buildString {
        appendLine(java.util.Base64.getEncoder().encodeToString(meta.name.toByteArray()))
        appendLine(java.util.Base64.getEncoder().encodeToString(meta.mime.toByteArray()))
        appendLine(meta.size)
        appendLine(meta.totalChunks)
        appendLine(meta.replyTo.orEmpty())
    }.toByteArray()

    private fun decodeMeta(bytes: ByteArray): IncomingFileMeta {
        val lines = String(bytes).lines()
        return IncomingFileMeta(
            name = String(java.util.Base64.getDecoder().decode(lines[0])),
            mime = String(java.util.Base64.getDecoder().decode(lines[1])),
            size = lines[2].toLong(),
            totalChunks = lines[3].toInt(),
            // 5ª línea (cita) añadida después: una meta ya en staging de una versión anterior
            // no la trae, y una transferencia a medias debe seguir completándose.
            replyTo = lines.getOrNull(4)?.ifBlank { null },
        )
    }

    /** Cómo nombraba la versión anterior la carpeta de un `fileId`. Solo para encontrarla. */
    private fun legacyName(name: String): String =
        name.replace(Regex("[/\\\\]"), "_")
            .let { if (it.isBlank() || it == "." || it == "..") "archivo" else it }

    private companion object {
        const val INCOMING_DIR = "incoming"
        const val RECEIVED_DIR = "received"
        const val SENT_DIR = "sent"
        const val LEGACY_STAGING_DIR = "staging"
        val OWN_DIRS = setOf(INCOMING_DIR, RECEIVED_DIR, SENT_DIR, LEGACY_STAGING_DIR)
        const val META_FILE = "meta.txt"
        const val CHUNK_EXT = ".chunk"
        /** Marca de «ensamblado, a la espera de [commit]» dentro del staging. */
        const val ASSEMBLED_FILE = "assembled"
        /** Tope de recepción, con margen sobre el de envío (ChatViewModel.MAX_FILE_BYTES = 8 MB). */
        const val MAX_FILE_BYTES = 12L * 1024 * 1024
        /** Un trozo nunca pasa del blob máximo del buzón (64 KiB); los de Krypta son de 48 KiB. */
        const val MAX_CHUNK_BYTES = 64 * 1024
        /** Trozos por archivo: 8 MB a 48 KiB son 171; 512 deja aire de sobra. */
        const val MAX_CHUNKS = 512
        /** Un staging sin tocar durante este tiempo es basura de una transferencia abortada. */
        const val STAGING_TTL_MS = 24L * 60 * 60 * 1000
        const val SWEEP_EVERY_MS = 60L * 60 * 1000
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class FileStoreModule {
    @Binds
    abstract fun bindFileStore(impl: DiskFileStore): FileStore
}

@Module
@InstallIn(SingletonComponent::class)
object FileVaultModule {

    /** Clave de los adjuntos: aleatoria, envuelta por el Keystore, en sus propias prefs. */
    @Provides
    @Singleton
    fun provideFileVault(@ApplicationContext context: Context): FileVault {
        val prefs = context.getSharedPreferences("krypta_files", Context.MODE_PRIVATE)
        return FileVault(
            prefs = object : chat.neto.krypta.data.crypto.KeyPrefs {
                override fun get(key: String): String? = prefs.getString(key, null)
                override fun put(key: String, value: String) = prefs.edit().putString(key, value).apply()
            },
            vault = chat.neto.krypta.data.crypto.KeystoreVault(alias = "krypta_files_key"),
        )
    }
}
