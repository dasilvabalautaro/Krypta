package chat.neto.krypta.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import chat.neto.krypta.ChatWallpaper

/**
 * Fondo con dibujo de la pantalla de chat, pintado **detrás** de la lista de mensajes.
 *
 * Reglas para que ninguna plantilla rompa el diseño:
 * - **Solo colores del tema** (`onSurface` o `primary`) con una transparencia muy baja: cada
 *   plantilla es el mismo fondo `surfaceContainerLow` con un matiz encima, nunca un color
 *   nuevo. Así combinan con las burbujas por construcción, en claro y en oscuro.
 * - **Vectores, no imágenes**: nítido a cualquier densidad y sin peso en el APK.
 * - **Fijo**: los mensajes se desplazan por encima y el fondo no se mueve. Va en su propia
 *   capa (`graphicsLayer`), así el desplazamiento de la lista no lo vuelve a dibujar.
 *
 * Las transparencias se ajustaron mirando el resultado en un teléfono real; la burbuja recibida
 * mantiene su contraste encima porque el borde lo da ([chat.neto.krypta.ui.theme.ChatColors]).
 */
@Composable
internal fun ChatWallpaperLayer(
    wallpaper: ChatWallpaper,
    modifier: Modifier = Modifier,
    /** Escala del dibujo: las miniaturas de Ajustes lo encogen para que se reconozca. */
    scale: Float = 1f,
) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surfaceContainerLow.luminance() < 0.5f
    // En una miniatura, el mismo matiz que en pantalla completa casi no se ve: se refuerza.
    val boost = if (scale < 1f) 1.8f else 1f
    when (wallpaper) {
        ChatWallpaper.PLAIN -> Unit
        ChatWallpaper.DOTS -> DotsLayer(scheme.onSurface.copy(alpha = boost * if (dark) 0.11f else 0.13f), scale, modifier)
        ChatWallpaper.LINES -> LinesLayer(scheme.onSurface.copy(alpha = boost * if (dark) 0.055f else 0.06f), scale, modifier)
        ChatWallpaper.MOTIFS -> MotifsLayer(
            scheme.primary.copy(alpha = boost * if (dark) 0.055f else 0.06f),
            // La tesela de motivos es grande: en miniatura se encoge algo más para que quepan.
            if (scale < 1f) scale * 0.75f else scale,
            modifier,
        )
        ChatWallpaper.GRADIENT -> GradientLayer(scheme.primary, scheme.tertiary, dark, modifier)
    }
}

/** Retícula de puntos diminutos en tresbolillo (filas alternas desplazadas medio paso). */
@Composable
private fun DotsLayer(ink: Color, scale: Float, modifier: Modifier) {
    Spacer(
        modifier
            .graphicsLayer()
            .drawWithCache {
                val step = 18.dp.toPx() * scale
                val rowStep = step * 0.866f // altura de un triángulo equilátero: retícula regular
                val dot = 2.2.dp.toPx() * scale.coerceAtLeast(0.7f)
                // Fuera de `buildList`: dentro, `size` sería el de la lista, no el del lienzo.
                val w = size.width
                val h = size.height
                val points = buildList {
                    var y = rowStep / 2f
                    var row = 0
                    while (y < h + rowStep) {
                        var x = if (row % 2 == 0) step / 2f else 0f
                        while (x < w + step) {
                            add(Offset(x, y))
                            x += step
                        }
                        y += rowStep
                        row++
                    }
                }
                onDrawBehind {
                    drawPoints(points, PointMode.Points, ink, strokeWidth = dot, cap = StrokeCap.Round)
                }
            },
    )
}

/** Trama diagonal de líneas finas. */
@Composable
private fun LinesLayer(ink: Color, scale: Float, modifier: Modifier) {
    Spacer(
        modifier
            .graphicsLayer()
            .drawWithCache {
                val gap = 10.dp.toPx() * scale
                val path = Path().apply {
                    // Líneas a 45° que cruzan todo el área: arrancan en el borde superior,
                    // desde fuera por la izquierda (−alto) hasta salir por la derecha.
                    var x0 = -size.height
                    while (x0 < size.width) {
                        moveTo(x0, size.height)
                        lineTo(x0 + size.height, 0f)
                        x0 += gap
                    }
                }
                val stroke = Stroke(width = 0.8.dp.toPx())
                onDrawBehind { drawPath(path, ink, style = stroke) }
            },
    )
}

/**
 * Motivos de Krypta esparcidos (la burbuja con candado del icono, candado, escudo, llave y
 * burbuja), en el color de marca muy tenue. Se repite una tesela de [MOTIF_TILE] con los
 * motivos en posiciones y giros fijos, y cada fila de teselas se desplaza media tesela para
 * que no se lea la cuadrícula.
 */
@Composable
private fun MotifsLayer(ink: Color, scale: Float, modifier: Modifier) {
    val painters = MOTIFS.map { rememberVectorPainter(it.icon) }
    Spacer(
        modifier
            .graphicsLayer()
            .drawWithCache {
                val tile = MOTIF_TILE.toPx() * scale
                val filter = ColorFilter.tint(ink)
                onDrawBehind {
                    var row = 0
                    var ty = -tile / 2f
                    while (ty < size.height) {
                        var tx = if (row % 2 == 0) 0f else -tile / 2f
                        while (tx < size.width) {
                            MOTIFS.forEachIndexed { i, m ->
                                val s = m.size.toPx() * scale
                                val x = tx + m.x * tile
                                val y = ty + m.y * tile
                                translate(x, y) {
                                    rotate(m.degrees, pivot = Offset(s / 2f, s / 2f)) {
                                        with(painters[i]) { draw(Size(s, s), colorFilter = filter) }
                                    }
                                }
                            }
                            tx += tile
                        }
                        ty += tile
                        row++
                    }
                }
            },
    )
}

/**
 * Degradado suave: el fondo liso arriba y, hacia abajo, un velo del color de marca, con un
 * resplandor terciario apenas perceptible en la esquina superior opuesta. Es el más discreto
 * de los que tienen "algo": no hay dibujo, solo luz.
 */
@Composable
private fun GradientLayer(brand: Color, accent: Color, dark: Boolean, modifier: Modifier) {
    Spacer(
        modifier
            .graphicsLayer()
            .drawWithCache {
                val vertical = Brush.verticalGradient(
                    0f to Color.Transparent,
                    1f to brand.copy(alpha = if (dark) 0.13f else 0.10f),
                )
                val glow = Brush.radialGradient(
                    0f to accent.copy(alpha = if (dark) 0.08f else 0.07f),
                    1f to Color.Transparent,
                    center = Offset(size.width, 0f),
                    radius = size.maxDimension * 0.7f,
                )
                onDrawBehind {
                    drawRect(vertical)
                    drawRect(glow)
                }
            },
    )
}

private class Motif(
    val icon: ImageVector,
    /** Posición de la esquina superior izquierda, en fracción de la tesela. */
    val x: Float,
    val y: Float,
    val degrees: Float,
    val size: androidx.compose.ui.unit.Dp,
)

private val MOTIF_TILE = 152.dp

private val MOTIFS by lazy {
    listOf(
        Motif(KryptaBrandIcon, x = 0.08f, y = 0.08f, degrees = -14f, size = 26.dp),
        Motif(KryptaLockIcon, x = 0.58f, y = 0.16f, degrees = 12f, size = 20.dp),
        Motif(KryptaKeyIcon, x = 0.30f, y = 0.46f, degrees = -32f, size = 22.dp),
        Motif(KryptaShieldIcon, x = 0.74f, y = 0.58f, degrees = 8f, size = 20.dp),
        Motif(KryptaChatBubbleIcon, x = 0.06f, y = 0.76f, degrees = 10f, size = 18.dp),
    )
}
