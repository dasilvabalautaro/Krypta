package chat.neto.krypta

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import chat.neto.krypta.core.model.MessageStatus
import chat.neto.krypta.ui.DisplayMessage
import chat.neto.krypta.ui.FileInfo
import chat.neto.krypta.ui.LocalAttachmentReader
import chat.neto.krypta.ui.MediaViewer
import chat.neto.krypta.ui.theme.KryptaTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * El visor, con un GIF: mientras se lee y decodifica enseña que está cargando, y solo dice que no
 * se pudo abrir cuando de verdad no se pudo. Hasta el 24 dic 2026 decía lo segundo en los dos casos.
 */
@RunWith(AndroidJUnit4::class)
class MediaViewerLoadingTest {

    @get:Rule
    val compose = createComposeRule()

    /** Lo que devuelve la lectura del adjunto; hasta completarlo, el GIF está cargando. */
    private val content = CompletableDeferred<ByteArray?>()

    @Test
    fun aGifStillLoadingIsNotReportedAsBroken() {
        showViewer()
        assertEquals(0, count(ERROR))
        assertEquals(1, spinners())
    }

    @Test
    fun aGifWhoseFileIsGoneIsReported() {
        showViewer()
        content.complete(null)
        waitForError()
        assertEquals(0, spinners())
    }

    @Test
    fun aGifThatDoesNotDecodeIsReported() {
        showViewer()
        content.complete(ByteArray(64))
        waitForError()
        assertEquals(0, spinners())
    }

    private fun showViewer() {
        // El indicador de carga gira sin fin: con el reloj automático Compose nunca queda en reposo.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            KryptaTheme {
                CompositionLocalProvider(LocalAttachmentReader provides { content.await() }) {
                    MediaViewer(message, author = "Prueba", onDismiss = {}, onReply = null, onSave = {})
                }
            }
        }
        repeat(10) { compose.mainClock.advanceTimeByFrame() }
    }

    private fun waitForError() = compose.waitUntil(10_000) {
        compose.mainClock.advanceTimeByFrame()
        count(ERROR) > 0
    }

    private fun count(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    private fun spinners() = compose
        .onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNodes().size

    private companion object {
        const val ERROR = "No se pudo abrir la imagen"

        val message = DisplayMessage(
            id = "m1", text = "", image = null,
            file = FileInfo("prueba.gif", "image/gif", 64, "ruta"),
            mine = false, status = MessageStatus.DELIVERED,
        )
    }
}
