package chat.neto.krypta.video

import android.view.Surface
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.StateFlow

/**
 * Lo que la pantalla de llamada usa del motor de vídeo ([MediaCodecVideoEngine]): cámara y
 * codificador hacia fuera, decodificador hacia la `Surface` del otro. Es una interfaz para que
 * `CallViewModel` se pueda probar en la JVM, donde no hay cámara ni MediaCodec (A-13 de
 * docs/AUDITORIA-2026-09-07.md).
 */
interface CallVideo {

    /** Orientación del sensor local (grados), para girar el PiP propio. */
    val localRotation: StateFlow<Int>

    /** Rotación que anuncia el otro extremo (grados), para girar su vídeo. */
    val remoteRotation: StateFlow<Int>

    /**
     * Enciende cámara y codificador; [onFrame] recibe cada frame tipado. Lanza si no hay cámara,
     * falta el permiso o ya está encendida.
     */
    fun startCapture(previewSurface: Surface?, onFrame: (ByteArray) -> Unit)

    /** Alterna cámara frontal/trasera (reinicia la captura si está encendida). */
    fun switchCamera()

    /** Apaga cámara y codificador. Idempotente. */
    fun stopCapture()

    /** La `Surface` donde pintar el vídeo remoto, o null al retirarla. */
    fun setRemoteSurface(surface: Surface?)

    /** Un frame remoto ya descifrado. */
    fun onRemoteFrame(frame: ByteArray)

    /** Apaga todo al terminar la llamada. Idempotente. */
    fun stopAll()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class CallVideoModule {
    @Binds
    abstract fun bindCallVideo(impl: MediaCodecVideoEngine): CallVideo
}
