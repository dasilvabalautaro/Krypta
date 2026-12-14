package chat.neto.krypta

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Lo que la pantalla de chat le pide a quien avisa: qué conversación se está mirando y retirar
 * el aviso de un contacto. Lo implementa [IncomingNotifier], que es el dueño de todos los
 * avisos. Es una interfaz para que `ChatViewModel` no necesite un `Context` y se pueda probar en
 * la JVM (A-13 de docs/AUDITORIA-2026-09-07.md).
 */
interface ConversationAlerts {

    /** La conversación abierta ahora mismo (null al salir); solo ella se silencia. */
    fun setVisibleConversation(contactId: String?)

    /** Retira la notificación de [contactId] (chat vaciado, contacto borrado o bloqueado). */
    fun dismiss(contactId: String)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ConversationAlertsModule {
    @Binds
    abstract fun bindConversationAlerts(impl: IncomingNotifier): ConversationAlerts
}
