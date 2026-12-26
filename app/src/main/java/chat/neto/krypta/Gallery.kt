package chat.neto.krypta

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import chat.neto.krypta.ui.ImageLimits
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

/**
 * Las dos formas de sacar algo de un chat a la galería. Cada una avisa **la primera vez** de que la
 * copia queda sin cifrar ([SettingsStore.needsGalleryNotice]): van por separado porque no exponen
 * lo mismo, una foto suelta o la conversación con su nombre y sus horas.
 */
enum class GalleryCopy(internal val noticeKey: String) {
    PHOTO("gallery_notice_photo"),
    SCREENSHOT("gallery_notice_screenshot"),
}

/** Guarda en la galería una foto o un GIF del chat. Interfaz para que el ViewModel no toque Android. */
interface PhotoGallery {
    /** Los bytes tal cual, sin recomprimir. False si no son una imagen conocida o no se pudo escribir. */
    suspend fun save(image: ByteArray): Boolean
}

class MediaStorePhotoGallery @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : PhotoGallery {

    override suspend fun save(image: ByteArray): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val type = requireNotNull(GalleryImageType.of(image)) { "no es una imagen conocida" }
            // Lo que Krypta se niega a abrir por tamaño tampoco se le deja a la galería.
            val header = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(image, 0, image.size, header)
            require(ImageLimits.attachmentFits(header.outWidth, header.outHeight)) { "imagen demasiado grande" }
            Gallery.write(context, type) { it.write(image) }
        }.isSuccess
    }
}

/**
 * Tipo de imagen según sus **primeros bytes**. No se usa el mime ni el nombre del mensaje: los pone
 * el otro extremo, y aquí acabarían siendo el nombre y el tipo de un archivo público del móvil.
 */
internal enum class GalleryImageType(val mime: String, val extension: String) {
    JPEG("image/jpeg", "jpg"),
    PNG("image/png", "png"),
    GIF("image/gif", "gif"),
    WEBP("image/webp", "webp");

    companion object {
        fun of(bytes: ByteArray): GalleryImageType? = when {
            bytes.hasAt(0, 0xFF, 0xD8, 0xFF) -> JPEG
            bytes.hasAt(0, 0x89, 'P'.code, 'N'.code, 'G'.code, 0x0D, 0x0A, 0x1A, 0x0A) -> PNG
            bytes.hasAt(0, 'G'.code, 'I'.code, 'F'.code, '8'.code) -> GIF
            bytes.hasAt(0, 'R'.code, 'I'.code, 'F'.code, 'F'.code) &&
                bytes.hasAt(8, 'W'.code, 'E'.code, 'B'.code, 'P'.code) -> WEBP
            else -> null
        }

        private fun ByteArray.hasAt(offset: Int, vararg expected: Int): Boolean =
            size >= offset + expected.size &&
                expected.indices.all { this[offset + it] == expected[it].toByte() }
    }
}

/** Escritura en `Imágenes › Krypta`, común a la captura propia y a «Guardar en galería». */
internal object Gallery {

    /**
     * Crea el archivo y lo llena con [write]. Bloquea: se llama en E/S. No necesita permiso de
     * almacenamiento, porque se escribe por `MediaStore` con `RELATIVE_PATH` dentro de la colección
     * de la app. El nombre lleva solo la fecha de guardado: ni contacto ni nombre original.
     */
    fun write(context: Context, type: GalleryImageType, write: (OutputStream) -> Unit): Uri {
        val name = "Krypta_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) +
            "." + type.extension
        val resolver = context.contentResolver
        val pending = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, type.mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Krypta")
            // IS_PENDING: la galería no enseña el archivo hasta que está entero.
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, pending)
            ?: error("la galería no aceptó el archivo")
        try {
            resolver.openOutputStream(uri)?.use(write) ?: error("no se pudo abrir el destino")
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                null, null,
            )
            return uri
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) } // no dejes una entrada a medias
            throw e
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class GalleryModule {
    @Binds
    abstract fun photoGallery(impl: MediaStorePhotoGallery): PhotoGallery
}
