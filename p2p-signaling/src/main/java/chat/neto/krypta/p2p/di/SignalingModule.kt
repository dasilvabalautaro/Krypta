package chat.neto.krypta.p2p.di

import chat.neto.krypta.core.Curve25519
import chat.neto.krypta.core.ISignalingService
import chat.neto.krypta.core.Kem
import chat.neto.krypta.core.KeyExchange
import chat.neto.krypta.core.MessageCipher
import chat.neto.krypta.p2p.AesGcmMessageCipher
import chat.neto.krypta.p2p.BackupClient
import chat.neto.krypta.p2p.BackupManager
import chat.neto.krypta.p2p.CallClient
import chat.neto.krypta.p2p.CallService
import chat.neto.krypta.p2p.ChatClient
import chat.neto.krypta.p2p.ChatService
import chat.neto.krypta.nativebridge.BridgeCurve25519
import chat.neto.krypta.nativebridge.BridgeKem
import chat.neto.krypta.p2p.Libp2pKeyExchange
import chat.neto.krypta.p2p.SignalingService
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class SignalingModule {

    @Binds
    abstract fun bindSignalingService(impl: SignalingService): ISignalingService

    // La UI ve ChatService por su interfaz, para que los ViewModel se puedan probar con un
    // doble (A-13). Es el mismo @Singleton: no hay una segunda instancia.
    @Binds
    abstract fun bindChatClient(impl: ChatService): ChatClient

    // Ídem para el respaldo: SettingsViewModel ve BackupManager por su interfaz.
    @Binds
    abstract fun bindBackupClient(impl: BackupManager): BackupClient

    // Ídem para la llamada: CallViewModel ve CallService por su interfaz.
    @Binds
    abstract fun bindCallClient(impl: CallService): CallClient

    @Binds
    abstract fun bindMessageCipher(impl: AesGcmMessageCipher): MessageCipher

    @Binds
    abstract fun bindKeyExchange(impl: Libp2pKeyExchange): KeyExchange

    // X25519 efímero para el ratchet: lo pone el puente Go porque Android no trae `XDH`
    // hasta la API 33 y el minSdk es 30 (ver [Curve25519]).
    @Binds
    abstract fun bindCurve25519(impl: BridgeCurve25519): Curve25519

    // ML-KEM-768 para la parte post-cuántica, también del puente Go — aquí no hay alternativa
    // que esperar: Android no lo trae a **ninguna** API (ver [Kem] y
    // docs/DISENO-postcuantico.md). Todavía no lo inyecta nadie: el protocolo que lo usará es la
    // fase 4 de ese diseño, que espera revisión externa.
    @Binds
    abstract fun bindKem(impl: BridgeKem): Kem
}
