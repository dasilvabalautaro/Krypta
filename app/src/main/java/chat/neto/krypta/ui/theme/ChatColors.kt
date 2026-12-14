package chat.neto.krypta.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Colores propios de la pantalla de chat que no son un rol de Material 3.
 *
 * La burbuja recibida usaba `surfaceContainerHighest` con un borde `outlineVariant` al 50 %.
 * En oscuro eso daba **1,39:1** contra el fondo del chat (`surfaceContainerLow`) y el borde
 * apenas se veía: los mensajes recibidos se fundían con el fondo, más aún sobre un fondo con
 * dibujo ([ChatWallpaper][chat.neto.krypta.ui.ChatWallpaper]). Cambiar ese rol global habría
 * afectado a tarjetas y menús de toda la app, así que el chat tiene sus propios valores:
 *
 * - **Oscuro**: relleno `#3D4846` (1,80:1 contra el fondo; el texto encima, 7,3:1) y borde
 *   `#64716E` (3,37:1, el 3:1 que pide WCAG para el contorno de un elemento no textual). El
 *   relleno no puede llegar a 3:1 sin volverse un gris claro que rompe el modo oscuro: es el
 *   borde el que da ese contraste.
 * - **Claro**: burbuja blanca (como en cualquier mensajero) con borde `#94A09D` (2,45:1) y la
 *   sombra. Un borde de 3:1 ahí ya parece el de un campo de formulario.
 *
 * La **tarjeta de cada conversación** en la lista (sobre `surfaceContainerLow`, igual que el
 * chat) usa el mismo borde que la burbuja recibida, para que ambas pantallas hablen igual:
 * antes la fila no tenía relleno ni borde y la lista se veía plana. Relleno: blanco en claro
 * (1,10:1, lo que eleva es el borde) y `#252B2A` en oscuro (1,19:1; el borde, 2,83:1 contra él).
 *
 * Valores medidos con la fórmula de luminancia relativa de WCAG 2.x.
 */
@Immutable
data class ChatColors(
    val incomingBubble: Color,
    val onIncomingBubble: Color,
    val incomingBorder: Color,
    /** Relleno de la tarjeta de una conversación en la lista; el borde es [incomingBorder]. */
    val listCard: Color,
)

val DarkChatColors = ChatColors(
    incomingBubble = Color(0xFF3D4846),
    onIncomingBubble = md_dark_onSurface,
    incomingBorder = Color(0xFF64716E),
    listCard = md_dark_surfaceContainerHigh,
)

val LightChatColors = ChatColors(
    incomingBubble = Color(0xFFFFFFFF),
    onIncomingBubble = md_light_onSurface,
    incomingBorder = Color(0xFF94A09D),
    listCard = md_light_surfaceContainerLowest,
)

/** Con Material You (paleta del fondo de pantalla) los fijos no casan: se derivan del esquema. */
internal fun dynamicChatColors(scheme: ColorScheme) = ChatColors(
    incomingBubble = scheme.surfaceContainerHighest,
    onIncomingBubble = scheme.onSurface,
    incomingBorder = scheme.outline.copy(alpha = 0.6f),
    listCard = scheme.surfaceContainerHigh,
)

val LocalChatColors = staticCompositionLocalOf { DarkChatColors }
