package chat.neto.krypta

import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import chat.neto.krypta.core.model.Contact
import chat.neto.krypta.core.model.MessageStatus
import chat.neto.krypta.p2p.WanStatus
import chat.neto.krypta.ui.ConversationItem
import chat.neto.krypta.ui.ConversationsScreen
import chat.neto.krypta.ui.theme.KryptaTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Con la lista al final, «Nuevo contacto» no tapa la hora ni los no leídos de la última fila. */
@RunWith(AndroidJUnit4::class)
class ConversationListFabTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun theLastConversationEndsAboveTheButton() {
        compose.setContent {
            KryptaTheme {
                ConversationsScreen(
                    conversations = List(COUNT, ::conversation),
                    online = emptySet(),
                    wanStatus = WanStatus.DISABLED,
                    error = null,
                    onOpen = {}, onOpenSettings = {}, onOpenHelp = {}, onAddContact = { _, _ -> },
                    onClearError = {}, onClearChat = {}, onDeleteContact = {}, onSetBlocked = { _, _ -> },
                )
            }
        }
        // Con el dedo y hasta el tope, como el usuario: scrollToIndex pararía antes.
        repeat(8) { compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp() } }
        compose.waitForIdle()

        val last = compose.onNode(hasText("Contacto ${COUNT - 1}") and hasClickAction()).getBoundsInRoot()
        val button = compose.onNode(hasContentDescription("Nuevo contacto") and hasClickAction()).getBoundsInRoot()
        assertTrue("la fila acaba en ${last.bottom} y el botón empieza en ${button.top}", last.bottom <= button.top)
    }

    private fun conversation(i: Int) = ConversationItem(
        contact = Contact("c$i", "Contacto $i", "peer$i", publicKey = ByteArray(0), sharedSecret = null),
        preview = "Hola", previewMine = false, previewStatus = MessageStatus.DELIVERED,
        timestamp = 1_700_000_000_000, unread = 3,
    )

    private companion object {
        const val COUNT = 20
    }
}
