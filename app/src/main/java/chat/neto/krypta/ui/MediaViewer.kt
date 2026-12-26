package chat.neto.krypta.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import androidx.compose.ui.unit.min

/**
 * Visor a pantalla completa de una foto o GIF del chat: se abre al tocar la burbuja, como en
 * cualquier mensajero.
 *
 * - **Pellizcar** amplía (hasta [MAX_ZOOM]) y, ampliada, **arrastrar** la mueve sin dejar ver
 *   más allá de sus bordes. **Doble toque** amplía en el punto tocado o vuelve al tamaño normal.
 * - Sin ampliar, **arrastrar hacia arriba o abajo** la descarta (el fondo se aclara conforme se
 *   aleja); atrás y ✕ también cierran.
 * - Un **toque** muestra u oculta la barra de arriba (autor, fecha, «Guardar» y «Responder»).
 *
 * Es un `Dialog` y no una pantalla de la navegación: así hereda el `FLAG_SECURE` del chat
 * ([DialogProperties.securePolicy] es `Inherit` de serie), y la foto en claro no sale de la
 * memoria del chat — se pinta con el mismo bitmap de [LocalImageCache], sin escribirla a disco.
 *
 * [onSave] copia la imagen original a la galería, sin cifrar. Es la única forma de sacarla de aquí
 * (la captura del sistema está bloqueada), y siempre a petición; el aviso lo da `ChatScreen`.
 *
 * [onReply] null oculta «Responder» (contacto bloqueado: no hay barra de entrada a la que volver).
 */
@Composable
internal fun MediaViewer(
    message: DisplayMessage,
    author: String,
    onDismiss: () -> Unit,
    onReply: (() -> Unit)?,
    onSave: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val scope = rememberCoroutineScope()
        val dismiss by rememberUpdatedState(onDismiss)
        var chromeVisible by remember { mutableStateOf(true) }
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        // Desplazamiento vertical del gesto de descartar (solo sin ampliar).
        var dismissY by remember { mutableFloatStateOf(0f) }

        val image = message.image?.let { rememberDecodedImage(message.id, it) }
        // Proporción del contenido, para que al ampliar el arrastre se tope en los bordes de la
        // foto y no en los de la pantalla. Del GIF no se sabe antes de decodificarlo: se toma la
        // de la pantalla (deja algo de margen negro al moverlo, nada más).
        val aspect = when (image) {
            is DecodedImage.Ready -> image.bitmap.width.toFloat() / image.bitmap.height
            is DecodedImage.Loading -> image.width.toFloat() / image.height
            else -> null
        }

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val containerHeight = constraints.maxHeight.toFloat()
            val gifSize = min(maxWidth, maxHeight)
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = backdropAlpha(dismissY, containerHeight)))
                    // Toque y doble toque en el contenedor; pellizco y arrastre en el hijo. Cada
                    // elemento lleva un solo detector (ver CLAUDE.md): el hijo recibe el evento
                    // primero y solo lo consume al pasar el umbral de arrastre, así que un toque
                    // quieto llega intacto hasta aquí.
                    .pointerInput(aspect) {
                        detectTapGestures(
                            onTap = { chromeVisible = !chromeVisible },
                            onDoubleTap = { tap ->
                                val container = Size(size.width.toFloat(), size.height.toFloat())
                                val fromScale = scale
                                val fromOffset = offset
                                val toScale = if (scale > 1.05f) 1f else DOUBLE_TAP_ZOOM
                                // Amplía hacia el punto tocado: ese punto queda donde estaba.
                                val c = tap - container.center()
                                val toOffset = clampOffset(-c * (toScale - 1f), toScale, container, aspect)
                                scope.launch {
                                    animate(0f, 1f) { t, _ ->
                                        scale = fromScale + (toScale - fromScale) * t
                                        offset = fromOffset + (toOffset - fromOffset) * t
                                    }
                                }
                            },
                        )
                    },
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(aspect) {
                            val slop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                val container = Size(size.width.toFloat(), size.height.toFloat())
                                var zoomAcc = 1f
                                var panAcc = Offset.Zero
                                var pastSlop = false
                                var dismissing = false
                                do {
                                    val event = awaitPointerEvent()
                                    if (event.changes.any { it.isConsumed }) break
                                    val zoom = event.calculateZoom()
                                    val pan = event.calculatePan()
                                    val fingers = event.changes.count { it.pressed }
                                    if (!pastSlop) {
                                        zoomAcc *= zoom
                                        panAcc += pan
                                        val zoomMotion = abs(1f - zoomAcc) * event.calculateCentroidSize(useCurrent = false)
                                        if (zoomMotion > slop || panAcc.getDistance() > slop) pastSlop = true
                                    }
                                    if (pastSlop) {
                                        if (fingers >= 2 || scale > 1f) {
                                            // Pellizco alrededor del centro de los dedos + arrastre.
                                            val newScale = (scale * zoom).coerceIn(1f, MAX_ZOOM)
                                            val c = event.calculateCentroid(useCurrent = true) - container.center()
                                            val moved = c - (c - offset) * (newScale / scale) + pan
                                            scale = newScale
                                            offset = clampOffset(moved, newScale, container, aspect)
                                            dismissY = 0f
                                        } else {
                                            dismissing = true
                                            dismissY += pan.y
                                        }
                                        event.changes.forEach { if (it.pressed) it.consume() }
                                    }
                                } while (event.changes.any { it.pressed })
                                if (dismissing) {
                                    if (abs(dismissY) > container.height * DISMISS_FRACTION) {
                                        dismiss()
                                    } else {
                                        val from = dismissY
                                        scope.launch { animate(from, 0f) { v, _ -> dismissY = v } }
                                    }
                                }
                            }
                        }
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y + dismissY
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        image is DecodedImage.Ready -> Image(
                            bitmap = image.bitmap,
                            contentDescription = "Foto de $author",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                        image is DecodedImage.Loading -> CircularProgressIndicator(color = Color.White)
                        image is DecodedImage.Failed -> Text("No se pudo abrir la imagen", color = Color.White)
                        message.file?.localPath != null -> AnimatedImage(
                            message.file.localPath,
                            maxSize = gifSize,
                            shape = androidx.compose.ui.graphics.RectangleShape,
                            loading = { CircularProgressIndicator(color = Color.White) },
                        ) {
                            Text("No se pudo abrir la imagen", color = Color.White)
                        }
                    }
                }

                // Barra superior sobre la foto, con degradado para que se lea sobre cualquier imagen.
                // Desaparece mientras se arrastra para descartar.
                AnimatedVisibility(
                    visible = chromeVisible && dismissY == 0f,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.TopCenter),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent),
                                ),
                            )
                            .statusBarsPadding()
                            .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(KryptaBackIcon, contentDescription = "Cerrar la imagen", tint = Color.White)
                        }
                        Column(Modifier.weight(1f).padding(start = 4.dp)) {
                            Text(
                                author,
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (message.timestamp > 0) {
                                Text(
                                    viewerTime(message.timestamp),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White.copy(alpha = 0.8f),
                                )
                            }
                        }
                        // Solo si hay algo que guardar: ni mientras decodifica ni si no se pudo abrir.
                        if (image is DecodedImage.Ready || (image == null && message.file?.localPath != null)) {
                            IconButton(onClick = onSave) {
                                Icon(KryptaDownloadIcon, contentDescription = "Guardar en galería", tint = Color.White)
                            }
                        }
                        if (onReply != null) {
                            IconButton(onClick = onReply) {
                                Icon(KryptaReplyIcon, contentDescription = "Responder a esta imagen", tint = Color.White)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Fondo negro que se aclara conforme la foto se arrastra para descartarla. */
private fun backdropAlpha(dismissY: Float, height: Float): Float =
    if (height <= 0f) 1f else (1f - abs(dismissY) / (height * 0.6f)).coerceIn(0.25f, 1f)

private fun Size.center() = Offset(width / 2f, height / 2f)

/**
 * Topa el desplazamiento de la foto ampliada para que no deje ver más allá de sus bordes. La
 * foto se pinta encajada ([ContentScale.Fit]) dentro de [container]; con [aspect] se sabe qué
 * parte del contenedor ocupa de verdad. Sin ampliar, siempre centrada.
 */
internal fun clampOffset(offset: Offset, scale: Float, container: Size, aspect: Float?): Offset {
    if (scale <= 1f || container.width <= 0f || container.height <= 0f) return Offset.Zero
    val fitted = if (aspect == null || aspect <= 0f) {
        container
    } else if (aspect > container.width / container.height) {
        Size(container.width, container.width / aspect)
    } else {
        Size(container.height * aspect, container.height)
    }
    val maxX = max(0f, (fitted.width * scale - container.width) / 2f)
    val maxY = max(0f, (fitted.height * scale - container.height) / 2f)
    return Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY))
}

private fun viewerTime(timestamp: Long): String =
    SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(timestamp))

/** Ampliación máxima con pellizco. */
private const val MAX_ZOOM = 5f

/** Ampliación del doble toque. */
private const val DOUBLE_TAP_ZOOM = 2.5f

/** Fracción del alto de pantalla que hay que arrastrar la foto para descartarla. */
private const val DISMISS_FRACTION = 0.18f
