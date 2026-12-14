package chat.neto.krypta.p2p

import chat.neto.krypta.core.model.Contact
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Lo que la pantalla de llamada ve de [CallService]. Existe, como [ChatClient] y [BackupClient],
 * para que `CallViewModel` se pueda probar en la JVM con un doble (A-13 de
 * docs/AUDITORIA-2026-09-07.md): [CallService] necesita `ChatService`, el nodo y el motor de
 * audio. Hilt la enlaza al mismo singleton.
 */
interface CallClient {

    /** La llamada en curso; IDLE = ninguna. */
    val state: StateFlow<CallState>

    /** Frames de vídeo del otro extremo ya descifrados (H.264), para el decodificador. */
    val remoteVideoFrames: Flow<ByteArray>

    /** Llama a [contact]. No-op si ya hay una llamada o el contacto no tiene secreto. */
    suspend fun startCall(contact: Contact)

    /** Acepta la llamada que está sonando (RINGING); si no, no hace nada. */
    suspend fun accept()

    /** Rechaza la llamada que está sonando (RINGING); si no, no hace nada. */
    suspend fun reject()

    /** Cancela la saliente o termina la activa. */
    suspend fun hangup()

    fun setMuted(muted: Boolean)

    fun setSpeakerphone(on: Boolean)

    /** Abre el envío de cámara en una llamada ACTIVE. True si quedó encendido. */
    suspend fun startVideo(): Boolean

    /** Apaga el envío de cámara. Idempotente. */
    suspend fun stopVideo()

    /** Un frame tipado del codificador local, para cifrar y enviar. */
    fun sendVideoFrame(frame: ByteArray)
}
