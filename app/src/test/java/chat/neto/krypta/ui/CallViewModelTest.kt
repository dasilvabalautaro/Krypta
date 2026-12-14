package chat.neto.krypta.ui

import android.view.Surface
import chat.neto.krypta.core.model.Contact
import chat.neto.krypta.p2p.CallClient
import chat.neto.krypta.p2p.CallPhase
import chat.neto.krypta.p2p.CallState
import chat.neto.krypta.video.CallVideo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * [CallViewModel] en la JVM con dobles de la llamada y de la cámara (A-13 de
 * docs/AUDITORIA-2026-09-07.md): los botones, la vuelta a cero al colgar y el encendido del
 * vídeo, que es donde el ViewModel decide algo por su cuenta.
 *
 * `Dispatchers.Main` y el dispatcher de fondo son no confinados, así que todo corre en el sitio.
 * Una `Surface` no se construye en la JVM: el PiP entra por `onPreviewReady(null)`, que es lo que
 * hay debajo de `onPreviewSurfaceReady`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CallViewModelTest {

    private val calls = FakeCallClient()
    private val video = FakeCallVideo()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newVm() = CallViewModel(calls, video, UnconfinedTestDispatcher())

    private val ana = Contact("ana", "Ana", "12D3KooWAna", publicKey = ByteArray(32), sharedSecret = ByteArray(32))

    private fun active(videoSending: Boolean = false) =
        CallState(CallPhase.ACTIVE, ana, "c1", outgoing = true, videoSending = videoSending)

    /** Llamada activa con el usuario pidiendo vídeo: el punto de partida del encendido. */
    private fun vmWantingVideo(): CallViewModel {
        calls.state.value = active()
        return newVm().also { it.toggleVideo() }
    }

    // --- Lo que la pantalla lee ----------------------------------------------------------------

    @Test
    fun `el estado y las rotaciones son los del servicio y el motor`() {
        val vm = newVm()
        calls.state.value = active()
        video.localRotation.value = 90
        video.remoteRotation.value = 270

        assertEquals(CallPhase.ACTIVE, vm.callState.value.phase)
        assertEquals(90, vm.localVideoRotation.value)
        assertEquals(270, vm.remoteVideoRotation.value)
    }

    // --- Botones de la llamada -----------------------------------------------------------------

    @Test
    fun `llamar, aceptar, rechazar y colgar van al servicio`() {
        val vm = newVm()
        vm.startCall(ana)
        vm.acceptCall()
        vm.rejectCall()
        vm.hangupCall()
        assertEquals(listOf("startCall:ana", "accept", "reject", "hangup"), calls.actions)
    }

    @Test
    fun `un fallo del servicio no tumba la pantalla`() {
        calls.failActions = true
        val vm = newVm()
        vm.startCall(ana)
        vm.acceptCall()
        vm.rejectCall()
        vm.hangupCall()
        assertEquals(4, calls.actions.size)
    }

    @Test
    fun `silenciar alterna y se lo dice al servicio`() {
        val vm = newVm()
        vm.toggleCallMute()
        assertTrue(vm.callMuted.value)
        vm.toggleCallMute()
        assertFalse(vm.callMuted.value)
        assertEquals(listOf(true, false), calls.muted)
    }

    @Test
    fun `el altavoz alterna y se lo dice al servicio`() {
        val vm = newVm()
        vm.toggleCallSpeaker()
        assertTrue(vm.callSpeaker.value)
        vm.toggleCallSpeaker()
        assertFalse(vm.callSpeaker.value)
        assertEquals(listOf(true, false), calls.speaker)
    }

    // --- Fin de la llamada ---------------------------------------------------------------------

    @Test
    fun `al terminar la llamada vuelven micro y altavoz y se apaga todo el vídeo`() {
        calls.state.value = active()
        val vm = newVm()
        vm.toggleCallMute()
        vm.toggleCallSpeaker()

        calls.state.value = active().copy(phase = CallPhase.ENDED, endReason = "finalizada")

        assertFalse(vm.callMuted.value)
        assertFalse(vm.callSpeaker.value)
        // ENDED apaga el decodificador aunque no enviáramos: el otro pudo estar enviando.
        assertEquals(1, video.stopAllCount)
    }

    @Test
    fun `volver a IDLE sin vídeo pedido no toca el motor`() {
        calls.state.value = active()
        val vm = newVm()
        vm.toggleCallMute()

        calls.state.value = CallState()

        assertFalse(vm.callMuted.value)
        assertEquals(0, video.stopAllCount)
    }

    @Test
    fun `volver a IDLE con el vídeo pedido lo baja y apaga el motor`() {
        val vm = vmWantingVideo()

        calls.state.value = CallState()

        assertFalse(vm.videoWanted.value)
        assertEquals(1, video.stopAllCount)
    }

    // --- Encender y apagar el vídeo ------------------------------------------------------------

    @Test
    fun `pedir vídeo solo enseña el PiP, no enciende nada todavía`() {
        val vm = vmWantingVideo()
        assertTrue(vm.videoWanted.value)
        assertEquals(0, calls.startVideoCount)
        assertEquals(0, video.startCaptureCount)
    }

    @Test
    fun `con la Surface del PiP se abre el canal, se enciende la cámara y los frames salen`() {
        val vm = vmWantingVideo()

        vm.onPreviewReady(null)

        assertEquals(1, calls.startVideoCount)
        assertEquals(1, video.startCaptureCount)
        video.emitLocalFrame(byteArrayOf(1, 2))
        assertEquals(listOf(listOf<Byte>(1, 2)), calls.sentFrames)
        assertTrue(vm.videoWanted.value)
        assertNull(vm.error.value)
    }

    @Test
    fun `una Surface sin vídeo pedido no enciende nada`() {
        calls.state.value = active()
        val vm = newVm()

        vm.onPreviewReady(null)

        assertEquals(0, calls.startVideoCount)
        assertEquals(0, video.startCaptureCount)
    }

    @Test
    fun `una Surface nueva con el vídeo ya saliendo no lo vuelve a abrir`() {
        val vm = vmWantingVideo()
        calls.state.value = active(videoSending = true)

        vm.onPreviewReady(null)

        assertEquals(0, calls.startVideoCount)
    }

    @Test
    fun `si el canal no se abre se baja el vídeo sin encender la cámara`() {
        calls.startVideoResult = false
        val vm = vmWantingVideo()

        vm.onPreviewReady(null)

        assertFalse(vm.videoWanted.value)
        assertEquals(0, video.startCaptureCount)
    }

    @Test
    fun `si abrir el canal lanza se baja el vídeo`() {
        calls.startVideoThrows = true
        val vm = vmWantingVideo()

        vm.onPreviewReady(null)

        assertFalse(vm.videoWanted.value)
        assertEquals(0, video.startCaptureCount)
    }

    @Test
    fun `si la cámara no arranca se cierra el canal y se avisa una vez`() {
        video.failCapture = true
        val vm = vmWantingVideo()

        vm.onPreviewReady(null)

        assertFalse(vm.videoWanted.value)
        assertEquals(1, calls.stopVideoCount)
        assertEquals("No se pudo encender la cámara", vm.error.value)
        vm.clearError()
        assertNull(vm.error.value)
    }

    @Test
    fun `apagar el vídeo cierra el canal y la cámara`() {
        val vm = vmWantingVideo()
        vm.onPreviewReady(null)

        vm.toggleVideo()

        assertFalse(vm.videoWanted.value)
        assertEquals(1, calls.stopVideoCount)
        assertEquals(1, video.stopCaptureCount)
    }

    @Test
    fun `apagar el vídeo mientras se abre el canal no deja la cámara encendida`() {
        val gate = CompletableDeferred<Boolean>()
        calls.startVideoGate = gate
        val vm = vmWantingVideo()
        vm.onPreviewReady(null) // se queda abriendo el canal

        vm.toggleVideo() // el usuario se arrepiente antes de que abra
        gate.complete(true) // y el canal abre después

        assertFalse(vm.videoWanted.value)
        assertFalse("la cámara no debe quedar encendida", video.capturing)
        assertFalse("el canal abierto tarde debe cerrarse", calls.videoOpen)
    }

    @Test
    fun `si la llamada termina mientras se abre el canal no se enciende la cámara`() {
        val gate = CompletableDeferred<Boolean>()
        calls.startVideoGate = gate
        val vm = vmWantingVideo()
        vm.onPreviewReady(null)

        calls.state.value = active().copy(phase = CallPhase.ENDED, endReason = "finalizada")
        gate.complete(true)

        assertFalse(vm.videoWanted.value)
        assertFalse(video.capturing)
        assertFalse(calls.videoOpen)
    }

    @Test
    fun `dos Surfaces seguidas mientras se abre el canal lo abren una sola vez`() {
        val gate = CompletableDeferred<Boolean>()
        calls.startVideoGate = gate
        val vm = vmWantingVideo()

        vm.onPreviewReady(null)
        vm.onPreviewReady(null) // el PiP se recrea antes de que abra el canal
        gate.complete(true)

        assertEquals(1, calls.startVideoCount)
        assertEquals(1, video.startCaptureCount)
        assertTrue(vm.videoWanted.value)
        assertNull(vm.error.value)
    }

    // --- Vídeo remoto y cámara -----------------------------------------------------------------

    @Test
    fun `los frames remotos llegan al decodificador aunque uno falle`() {
        newVm()
        video.failNextRemoteFrame = true

        calls.remoteFrames.tryEmit(byteArrayOf(9))
        calls.remoteFrames.tryEmit(byteArrayOf(8))

        assertEquals(listOf(listOf<Byte>(9), listOf<Byte>(8)), video.remoteFrames)
    }

    @Test
    fun `la Surface remota y el cambio de cámara van al motor, y un fallo de este no sube`() {
        val vm = newVm()
        vm.setRemoteVideoSurface(null)
        video.failSwitch = true
        vm.switchCamera()

        assertEquals(listOf<Surface?>(null), video.remoteSurfaces)
        assertEquals(1, video.switchCount)
    }
}

/** [CallClient] en memoria: apunta lo que le piden; [state] lo mueve el test. */
private class FakeCallClient : CallClient {
    override val state = MutableStateFlow(CallState())
    val remoteFrames = MutableSharedFlow<ByteArray>(extraBufferCapacity = 8)
    override val remoteVideoFrames = remoteFrames

    val actions = mutableListOf<String>()
    var failActions = false
    val muted = mutableListOf<Boolean>()
    val speaker = mutableListOf<Boolean>()

    var startVideoResult = true
    var startVideoThrows = false

    /** Si no es null, `startVideo` espera a que el test lo complete (canal abriéndose). */
    var startVideoGate: CompletableDeferred<Boolean>? = null
    var startVideoCount = 0
    var stopVideoCount = 0

    /** Como el servicio: el canal queda abierto si `startVideo` dio true y nadie lo cerró luego. */
    var videoOpen = false
    val sentFrames = mutableListOf<List<Byte>>()

    private fun act(name: String) {
        actions += name
        if (failActions) throw IOException("sin conexión")
    }

    override suspend fun startCall(contact: Contact) = act("startCall:${contact.id}")
    override suspend fun accept() = act("accept")
    override suspend fun reject() = act("reject")
    override suspend fun hangup() = act("hangup")

    override fun setMuted(muted: Boolean) {
        this.muted += muted
    }

    override fun setSpeakerphone(on: Boolean) {
        speaker += on
    }

    override suspend fun startVideo(): Boolean {
        startVideoCount++
        if (startVideoThrows) throw IOException("sin stream")
        val ok = startVideoGate?.await() ?: startVideoResult
        if (ok) videoOpen = true
        return ok
    }

    override suspend fun stopVideo() {
        stopVideoCount++
        videoOpen = false
    }

    override fun sendVideoFrame(frame: ByteArray) {
        sentFrames += frame.toList()
    }
}

/** [CallVideo] sin cámara: cuenta lo que le piden y puede fallar donde el test diga. */
private class FakeCallVideo : CallVideo {
    override val localRotation = MutableStateFlow(0)
    override val remoteRotation = MutableStateFlow(0)

    var failCapture = false
    var failSwitch = false
    var failNextRemoteFrame = false
    var startCaptureCount = 0
    var stopCaptureCount = 0
    var stopAllCount = 0

    /** Como el motor: encendida desde `startCapture` hasta `stopCapture` o `stopAll`. */
    var capturing = false
    var switchCount = 0
    val remoteSurfaces = mutableListOf<Surface?>()
    val remoteFrames = mutableListOf<List<Byte>>()
    private var sink: ((ByteArray) -> Unit)? = null

    fun emitLocalFrame(frame: ByteArray) = sink!!.invoke(frame)

    override fun startCapture(previewSurface: Surface?, onFrame: (ByteArray) -> Unit) {
        startCaptureCount++
        if (failCapture) throw IllegalStateException("sin cámara")
        sink = onFrame
        capturing = true
    }

    override fun switchCamera() {
        switchCount++
        if (failSwitch) throw IllegalStateException("sin cámara trasera")
    }

    override fun stopCapture() {
        stopCaptureCount++
        sink = null
        capturing = false
    }

    override fun setRemoteSurface(surface: Surface?) {
        remoteSurfaces += surface
    }

    override fun onRemoteFrame(frame: ByteArray) {
        remoteFrames += frame.toList()
        if (failNextRemoteFrame) {
            failNextRemoteFrame = false
            throw IllegalStateException("decoder roto")
        }
    }

    override fun stopAll() {
        stopAllCount++
        sink = null
        capturing = false
    }
}
