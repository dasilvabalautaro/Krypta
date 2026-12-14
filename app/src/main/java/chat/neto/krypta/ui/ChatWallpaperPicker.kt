package chat.neto.krypta.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import chat.neto.krypta.ChatWallpaper
import chat.neto.krypta.ui.theme.LocalChatColors

/**
 * Selector del fondo del chat: una miniatura por plantilla, con el fondo real y dos burbujas
 * de muestra (recibida y propia) encima, para elegir viendo cómo queda la conversación y no
 * solo el dibujo. La elegida lleva el aro y la marca del color de marca.
 */
@Composable
internal fun ChatWallpaperPicker(selected: ChatWallpaper, onSelect: (ChatWallpaper) -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ChatWallpaper.entries.forEach { w ->
            WallpaperOption(
                wallpaper = w,
                selected = w == selected,
                onClick = { onSelect(w) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun WallpaperOption(
    wallpaper: ChatWallpaper,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val chat = LocalChatColors.current
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier.selectable(selected = selected, onClick = onClick, role = Role.RadioButton),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(0.62f)
                .clip(shape)
                .background(scheme.surfaceContainerLow)
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) scheme.primary else scheme.outlineVariant,
                    shape = shape,
                ),
        ) {
            ChatWallpaperLayer(wallpaper, Modifier.matchParentSize(), scale = 0.5f)
            // Dos burbujas de muestra: la recibida a la izquierda y la propia a la derecha.
            Column(
                Modifier.matchParentSize().padding(horizontal = 6.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.Bottom,
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(0.7f)
                        .height(11.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(chat.incomingBubble)
                        .border(0.75.dp, chat.incomingBorder, RoundedCornerShape(5.dp)),
                )
                Box(
                    Modifier
                        .padding(top = 5.dp)
                        .fillMaxWidth(0.62f)
                        .height(11.dp)
                        .align(Alignment.End)
                        .clip(RoundedCornerShape(5.dp))
                        .background(scheme.primary),
                )
            }
            if (selected) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(scheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        KryptaCheckIcon,
                        contentDescription = null,
                        tint = scheme.onPrimary,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
        Text(
            wallpaper.label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) scheme.primary else scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}
