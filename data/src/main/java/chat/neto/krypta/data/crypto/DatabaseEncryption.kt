package chat.neto.krypta.data.crypto

import android.util.Log
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File

/**
 * Convierte la base de datos en claro que dejaron las versiones anteriores en una base
 * **cifrada** con SQLCipher, una sola vez y sin perder nada.
 *
 * El contenido de los mensajes ya no era legible con el fichero solo —el secreto compartido
 * salió de la base el 9 sep 2026— pero seguían a la vista los metadatos locales: nombres,
 * PeerID, marcas de tiempo, quién habla con quién y cuánto. Esto los tapa.
 *
 * **Por qué copia a mano en vez de usar `sqlcipher_export`.** La receta habitual —abrir la base
 * en claro con SQLCipher usando clave vacía, adjuntarle la cifrada y volcar— se quedó **colgada
 * indefinidamente** en el dispositivo de pruebas (TECNO, Android 15): el proceso seguía vivo,
 * sin error y sin avanzar, con y sin diario WAL. En vez de seguir adivinando por qué, la
 * conversión usa dos caminos que sí son de fiar: se **lee** con el SQLite del sistema y se
 * **escribe** con SQLCipher. Es más código, pero es código que se sigue de arriba abajo.
 */
object DatabaseEncryption {

    private const val TAG = "KryptaDbCipher"

    /**
     * Cabecera de un fichero SQLite sin cifrar. En una base cifrada los primeros bytes son
     * indistinguibles del azar, así que basta mirar aquí para saber qué hay delante.
     */
    private val PLAINTEXT_HEADER = "SQLite format 3".toByteArray(Charsets.US_ASCII)

    /** ¿Existe y está **sin cifrar**? (Si no existe, o ya está cifrada, no hay nada que hacer.) */
    fun needsEncrypting(db: File): Boolean {
        if (!db.isFile || db.length() < PLAINTEXT_HEADER.size) return false
        val head = ByteArray(PLAINTEXT_HEADER.size)
        db.inputStream().use { if (it.read(head) != head.size) return false }
        return head.contentEquals(PLAINTEXT_HEADER)
    }

    /**
     * Cifra [db] en el sitio con [passphrase]. No hace nada si ya estaba cifrada.
     *
     * Trabaja sobre un fichero aparte y solo sustituye el original **después de comprobar** que
     * la copia tiene las mismas tablas y las mismas filas. Un corte a mitad, o una copia
     * incompleta, dejan la base vieja intacta y el intento se repite en el siguiente arranque:
     * el historial de mensajes no tiene copia de seguridad de ninguna clase, así que aquí no
     * vale el "casi seguro que ha ido bien".
     *
     * **La sustitución es lo último que se hace** (tarea 16 de docs/AUDITORIA-2026-12-18.md). Un
     * diario (`-wal` o `-journal`) lleva el nombre de la base, no su contenido: si la cifrada ocupa
     * el sitio de la vieja con el diario de la vieja todavía al lado, SQLite lo toma por suyo y
     * escribe esas páginas en claro encima. Antes se borraba después de sustituir, y morir en medio
     * destruía el historial. Por eso aquí el diario se recoge y se quita **antes**.
     */
    fun encryptInPlace(db: File, passphrase: ByteArray) = encryptInPlace(db, passphrase, File::renameTo)

    /** Con [sustituir] aparte para que un test pueda matar el proceso justo antes o justo después. */
    internal fun encryptInPlace(db: File, passphrase: ByteArray, sustituir: (File, File) -> Boolean) {
        if (!needsEncrypting(db)) return
        SqlCipher.load()

        val encrypted = File(db.parentFile, db.name + ".cipher.tmp")
        encrypted.delete()
        quitarDiarios(encrypted)

        // Con escritura, aunque solo se lea: hace falta para recoger el `-wal`, y para deshacer un
        // `-journal` que quedara a medias (en solo lectura SQLite se niega a abrir la base).
        val origen = android.database.sqlite.SQLiteDatabase.openDatabase(
            db.absolutePath, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE,
        )
        val esperado: Map<String, Int>
        try {
            recogerWal(origen)
            val destino = SQLiteDatabase.openOrCreateDatabase(encrypted, passphrase, null, null)
            try {
                copiarEsquema(origen, destino)
                esperado = copiarFilas(origen, destino)
                destino.version = origen.version
            } finally {
                destino.close()
            }
        } finally {
            origen.close()
        }

        verificar(encrypted, passphrase, esperado)

        // Ya no llevan nada: la base vieja está entera en su fichero y sigue valiendo sin ellos.
        quitarDiarios(db)
        // `rename` reemplaza el destino de una vez. Si falla no se borra la vieja para reintentarlo:
        // es la única copia, y el siguiente arranque lo intentará de nuevo.
        check(sustituir(encrypted, db)) { "no se pudo sustituir la base por su versión cifrada" }
        Log.i(TAG, "base de datos cifrada (" + esperado.size + " tablas, " + esperado.values.sum() + " filas)")
    }

    /** Vuelca el `-wal` en el fichero de la base. Si no puede volcarlo entero, no se sigue. */
    private fun recogerWal(origen: android.database.sqlite.SQLiteDatabase) {
        val ocupado = origen.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { c ->
            !c.moveToFirst() || c.getInt(0) != 0
        }
        check(!ocupado) { "no se pudo recoger el diario de la base en claro: no se cifra todavía" }
    }

    /** Borra los ficheros que SQLite deja al lado de [base]. Solo con la base cerrada y recogida. */
    private fun quitarDiarios(base: File) {
        listOf("-wal", "-shm", "-journal").map { File(base.path + it) }.forEach {
            check(it.delete() || !it.exists()) { "no se pudo borrar " + it.name }
        }
    }

    /** Copia tablas e índices tal como los definió Room, sin interpretarlos. */
    private fun copiarEsquema(origen: android.database.sqlite.SQLiteDatabase, destino: SQLiteDatabase) {
        origen.rawQuery(
            "SELECT sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%'",
            null,
        ).use { c ->
            while (c.moveToNext()) destino.execSQL(c.getString(0))
        }
    }

    /** Copia las filas de cada tabla. Devuelve cuántas por tabla, para poder verificarlo luego. */
    private fun copiarFilas(
        origen: android.database.sqlite.SQLiteDatabase,
        destino: SQLiteDatabase,
    ): Map<String, Int> {
        val tablas = mutableListOf<String>()
        origen.rawQuery(
            "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'",
            null,
        ).use { c -> while (c.moveToNext()) tablas.add(c.getString(0)) }

        val cuenta = mutableMapOf<String, Int>()
        for (tabla in tablas) {
            var filas = 0
            origen.rawQuery("SELECT * FROM `" + tabla + "`", null).use { c ->
                val columnas = c.columnNames
                val huecos = columnas.joinToString(",") { "?" }
                val nombres = columnas.joinToString(",") { "`" + it + "`" }
                val sql = "INSERT INTO `" + tabla + "` (" + nombres + ") VALUES (" + huecos + ")"
                destino.beginTransaction()
                try {
                    while (c.moveToNext()) {
                        val valores = arrayOfNulls<Any>(columnas.size)
                        for (i in columnas.indices) {
                            valores[i] = when (c.getType(i)) {
                                android.database.Cursor.FIELD_TYPE_NULL -> null
                                android.database.Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                                android.database.Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                                android.database.Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                                else -> c.getString(i)
                            }
                        }
                        destino.execSQL(sql, valores)
                        filas++
                    }
                    destino.setTransactionSuccessful()
                } finally {
                    destino.endTransaction()
                }
            }
            cuenta[tabla] = filas
        }
        return cuenta
    }

    /** Reabre la copia cifrada y comprueba que está todo antes de dejar que sustituya nada. */
    private fun verificar(encrypted: File, passphrase: ByteArray, esperado: Map<String, Int>) {
        val comprobacion = SQLiteDatabase.openOrCreateDatabase(encrypted, passphrase, null, null)
        val real = mutableMapOf<String, Int>()
        try {
            for (tabla in esperado.keys) {
                comprobacion.rawQuery("SELECT count(*) FROM `" + tabla + "`", null).use { c ->
                    real[tabla] = if (c.moveToFirst()) c.getInt(0) else -1
                }
            }
        } finally {
            comprobacion.close()
        }
        if (real != esperado) {
            encrypted.delete()
            error("la copia cifrada no coincide con el original (" + real + " vs " + esperado + "): no se sustituye")
        }
    }
}
