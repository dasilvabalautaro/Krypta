package chat.neto.krypta.ui

import android.content.Context
import android.net.Uri
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject

/**
 * El archivo `.krbk` que el usuario elige con el selector del sistema (SAF), para exportar o
 * importar la copia. Va detrás de una interfaz para que `SettingsViewModel` no necesite un
 * `Context` (A-13 de docs/AUDITORIA-2026-09-07.md), igual que [PickedContent] en el chat.
 */
interface BackupDocuments {

    /** Escribe [bytes] en [uri], truncando lo que hubiera. Lanza si no se puede abrir. */
    suspend fun write(uri: Uri, bytes: ByteArray)

    /** Hasta [limit] bytes de [uri]: un archivo más grande se lee cortado. Lanza si no se puede abrir. */
    suspend fun read(uri: Uri, limit: Int): ByteArray
}

/** [BackupDocuments] sobre el `ContentResolver` de la app. */
class ContentResolverBackupDocuments @Inject constructor(
    @ApplicationContext private val context: Context,
) : BackupDocuments {

    override suspend fun write(uri: Uri, bytes: ByteArray) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
            ?: error("no se pudo abrir el destino")
    }

    override suspend fun read(uri: Uri, limit: Int): ByteArray = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.use { input ->
            // Se para en [limit]: un archivo enorme elegido por error no se carga entero en memoria.
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            while (out.size() < limit) {
                val n = input.read(buf, 0, minOf(buf.size, limit - out.size()))
                if (n < 0) break
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } ?: error("no se pudo leer el archivo")
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class BackupDocumentsModule {
    @Binds
    abstract fun bindBackupDocuments(impl: ContentResolverBackupDocuments): BackupDocuments
}
