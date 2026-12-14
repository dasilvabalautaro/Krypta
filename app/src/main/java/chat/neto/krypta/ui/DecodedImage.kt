package chat.neto.krypta.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Estado de la foto de una burbuja mientras se decodifica fuera del hilo principal. */
sealed interface DecodedImage {
    /** Decodificando. [width]×[height] salen de la cabecera y reservan el hueco exacto. */
    data class Loading(val width: Int, val height: Int) : DecodedImage
    data class Ready(val bitmap: ImageBitmap) : DecodedImage
    data object Failed : DecodedImage
}

/**
 * Fotos ya decodificadas de la conversación abierta, por id de mensaje. La provee
 * `ChatScreen`, así que vive lo que vive el chat: al salir, los bitmaps en claro se sueltan con
 * él. Sin caché (null) cada burbuja vuelve a decodificar al entrar en pantalla.
 */
val LocalImageCache = staticCompositionLocalOf<SizedLruCache<String, ImageBitmap>?> { null }

/** Lo que pesa un bitmap en la caché: ARGB_8888, 4 bytes por píxel. */
fun imageBitmapBytes(bitmap: ImageBitmap): Long = bitmap.width.toLong() * bitmap.height * 4

/**
 * Decodifica [bytes] en `Dispatchers.Default`, no en el hilo principal (§5 de
 * docs/AUDITORIA-2026-12-14.md: antes se hacía dentro de `remember`, en la composición de cada
 * burbuja, y una galería larga tironeaba al desplazarse).
 *
 * En la composición solo se lee la cabecera ([ImageCodec.bounds]), que da el tamaño sin
 * decodificar los píxeles; con él, [ImagePlaceholder] ocupa exactamente lo que ocupará la foto
 * y la lista no salta cuando llega. El id basta como clave porque el contenido de un id no
 * cambia nunca (D-5).
 */
@Composable
fun rememberDecodedImage(id: String, bytes: ByteArray): DecodedImage {
    val cache = LocalImageCache.current
    val state = remember(id) {
        val initial = cache?.get(id)?.let { DecodedImage.Ready(it) }
            ?: ImageCodec.bounds(bytes)?.let { (w, h) -> DecodedImage.Loading(w, h) }
            ?: DecodedImage.Failed
        mutableStateOf(initial)
    }
    LaunchedEffect(id) {
        if (state.value !is DecodedImage.Loading) return@LaunchedEffect
        val bitmap = withContext(Dispatchers.Default) { ImageCodec.decode(bytes) }
        if (bitmap != null) cache?.put(id, bitmap)
        state.value = bitmap?.let { DecodedImage.Ready(it) } ?: DecodedImage.Failed
    }
    return state.value
}

/**
 * Hueco de una foto que aún se decodifica: un rectángulo de [color] con el mismo tamaño
 * intrínseco que tendrá el bitmap, para que el mismo `Image(…)` lo mida igual.
 */
class ImagePlaceholder(width: Int, height: Int, private val color: Color) : Painter() {
    override val intrinsicSize = Size(width.toFloat(), height.toFloat())
    override fun DrawScope.onDraw() {
        drawRect(color)
    }
}
