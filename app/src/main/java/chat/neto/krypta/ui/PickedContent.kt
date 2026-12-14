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
import javax.inject.Inject

/**
 * Lectura de lo que el usuario elige para enviar (photo picker, file picker, teclado). Va detrás
 * de una interfaz para que `ChatViewModel` no necesite un `Context` y se pueda probar en la JVM
 * (A-13 de docs/AUDITORIA-2026-09-07.md). Todas las lecturas van en `Dispatchers.IO`.
 */
interface PickedContent {

    /** Tipo MIME de [uri], o null si no se sabe. */
    suspend fun mimeOf(uri: Uri): String?

    /** [uri] reducida y comprimida para ir en línea; null si no se puede. Ver [ImageCodec]. */
    suspend fun compressImage(uri: Uri): ByteArray?

    /** Nombre, MIME y bytes de [uri]; null si pasa de [maxBytes] o no se puede leer. */
    suspend fun read(uri: Uri, maxBytes: Int): PickedFile?
}

/** [PickedContent] sobre el `ContentResolver` de la app. */
class ContentResolverPickedContent @Inject constructor(
    @ApplicationContext private val context: Context,
) : PickedContent {

    override suspend fun mimeOf(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.getType(uri) }.getOrNull()
    }

    override suspend fun compressImage(uri: Uri): ByteArray? = withContext(Dispatchers.IO) {
        ImageCodec.compress(context, uri)
    }

    override suspend fun read(uri: Uri, maxBytes: Int): PickedFile? = withContext(Dispatchers.IO) {
        FilePicker.read(context, uri, maxBytes)
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PickedContentModule {
    @Binds
    abstract fun bindPickedContent(impl: ContentResolverPickedContent): PickedContent
}
