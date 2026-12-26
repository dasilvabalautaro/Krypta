package chat.neto.krypta.ui

import android.net.Uri
import chat.neto.krypta.ConversationAlerts
import chat.neto.krypta.PhotoGallery
import chat.neto.krypta.SettingsStore
import chat.neto.krypta.core.FileStore
import chat.neto.krypta.core.AssembledFile
import chat.neto.krypta.core.model.DecodedMessage
import chat.neto.krypta.core.IncomingFileMeta
import chat.neto.krypta.core.model.MessageContent
import chat.neto.krypta.core.model.MessageStatus
import chat.neto.krypta.data.crypto.KeyPrefs
import chat.neto.krypta.ui.FakeChatClient.Companion.SELF
import chat.neto.krypta.ui.FakeChatClient.Companion.contact
import chat.neto.krypta.ui.FakeChatClient.Companion.message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Collections

/**
 * [ChatViewModel] en la JVM con dobles (A-13 de docs/AUDITORIA-2026-09-07.md): lista de
 * conversaciones, citas, caché de decodificado y los avisos de error de cada acción.
 *
 * `Dispatchers.Main` es un dispatcher no confinado, así que lo que se lanza en `viewModelScope`
 * corre en el sitio. Lo que salta a `Dispatchers.IO` o `Default` (las listas, la nota de voz) se
 * espera con [eventually], con reloj real: por eso `runBlocking` y no `runTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {

    private val chat = FakeChatClient()
    private val alerts = RecordingAlerts()
    private val files = RecordingFileStore()
    private val gallery = RecordingGallery()
    private lateinit var vm: ChatViewModel

    private val ana = contact("ana", "Ana")
    private val bruno = contact("bruno", "bruno")
    private val carla = contact("carla", "Carla")

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        vm = ChatViewModel(
            chat, alerts, files, NoPickedContent, gallery,
            SettingsStore(object : KeyPrefs {
                override fun get(key: String): String? = null
                override fun put(key: String, value: String) = Unit
            }, appLockEnabled = { false }),
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // --- Lista de conversaciones -------------------------------------------------------------

    @Test
    fun `la lista va por actividad reciente y los contactos sin mensajes al final por nombre`() = runBlocking {
        chat.contacts.value = listOf(carla, bruno, ana, contact("dani", "Dani"))
        chat.messages.value = listOf(
            message("a1", "ana", "ana", timestamp = 10),
            message("d1", "dani", SELF, timestamp = 30),
        )
        chat.unread.value = mapOf("ana" to 2)

        val list = vm.conversations.first { it.size == 4 }

        // Dani (30) antes que Ana (10); Bruno y Carla sin mensajes, por nombre sin mayúsculas.
        assertEquals(listOf("dani", "ana", "bruno", "carla"), list.map { it.contact.id })
        val anaRow = list[1]
        assertEquals("resumen de a1", anaRow.preview)
        assertFalse("lo escribió Ana, no yo", anaRow.previewMine)
        assertEquals(2, anaRow.unread)
        assertTrue("el último de Dani es mío", list[0].previewMine)
        assertNull(list[2].preview)
        assertEquals(0, list[2].unread)
    }

    // --- Guardar en la galería ---------------------------------------------------------------

    private fun shown(image: ByteArray? = null, file: FileInfo? = null) = DisplayMessage(
        id = "m", text = "", image = image, file = file, mine = false, status = MessageStatus.DELIVERED,
    )

    @Test
    fun `guardar una foto entrega a la galeria los bytes originales`() = runBlocking {
        val photo = byteArrayOf(1, 2, 3)
        assertTrue(vm.saveToGallery(shown(image = photo)))
        assertArrayEquals(photo, gallery.saved.single())
    }

    @Test
    fun `guardar un GIF pasa por el almacen que lo descifra`() = runBlocking {
        files.contents["/vault/a.gif"] = byteArrayOf(7, 8)
        assertTrue(vm.saveToGallery(shown(file = FileInfo("a.gif", "image/gif", 2, "/vault/a.gif"))))
        assertArrayEquals(byteArrayOf(7, 8), gallery.saved.single())
    }

    @Test
    fun `sin copia que leer o si la galeria falla no se da por guardada`() = runBlocking {
        assertFalse(vm.saveToGallery(shown(file = FileInfo("a.gif", "image/gif", 2, "/vault/borrado"))))
        assertFalse(vm.saveToGallery(shown(file = FileInfo("a.gif", "image/gif", 2, null))))
        assertTrue("sin bytes no se llama a la galería", gallery.saved.isEmpty())
        gallery.result = false
        assertFalse(vm.saveToGallery(shown(image = byteArrayOf(1))))
    }

    // --- Mensajes y citas --------------------------------------------------------------------

    @Test
    fun `una respuesta lleva la cita resuelta contra la ventana`() = runBlocking {
        chat.messages.value = listOf(
            message("foto", "ana", "ana", timestamp = 1),
            message("nota", "ana", SELF, timestamp = 2),
            message("r1", "ana", SELF, timestamp = 3),
            message("r2", "ana", "ana", timestamp = 4),
        )
        chat.decoded["foto"] = DecodedMessage(MessageContent.Image(byteArrayOf(1)))
        chat.decoded["nota"] = DecodedMessage(MessageContent.File("v.m4a", "audio/mp4", 10, "/v"))
        chat.decoded["r1"] = DecodedMessage(MessageContent.Text("qué foto"), replyTo = "foto")
        chat.decoded["r2"] = DecodedMessage(MessageContent.Text("la oigo"), replyTo = "nota")

        val shown = vm.messages(ana, flowOf(50)).first().associateBy { it.id }

        assertEquals(QuotedMessage("foto", author = "Ana", preview = "📷 Foto"), shown.getValue("r1").quoted)
        assertEquals(QuotedMessage("nota", author = "Tú", preview = "🎤 Nota de voz"), shown.getValue("r2").quoted)
        assertNull(shown.getValue("foto").quoted)
        assertTrue(shown.getValue("r1").mine)
        assertFalse(shown.getValue("r2").mine)
    }

    @Test
    fun `una cita fuera de la ventana se busca por id y una que no está se avisa`() = runBlocking {
        chat.messages.value = listOf(
            message("viejo", "ana", "ana", timestamp = 1),
            message("relleno", "ana", "ana", timestamp = 2),
            message("r1", "ana", SELF, timestamp = 3),
            message("r2", "ana", SELF, timestamp = 4),
        )
        chat.decoded["viejo"] = DecodedMessage(MessageContent.Text("hola"))
        chat.decoded["relleno"] = DecodedMessage(MessageContent.Text("…"))
        chat.decoded["r1"] = DecodedMessage(MessageContent.Text("¡hola!"), replyTo = "viejo")
        chat.decoded["r2"] = DecodedMessage(MessageContent.Text("¿eh?"), replyTo = "borrado")

        // Ventana de 2: solo r1 y r2; "viejo" queda fuera.
        val shown = vm.messages(ana, flowOf(2)).first().associateBy { it.id }

        assertEquals(setOf("r1", "r2"), shown.keys)
        assertEquals(QuotedMessage("viejo", author = "Ana", preview = "hola"), shown.getValue("r1").quoted)
        assertEquals(
            QuotedMessage("borrado", author = "", preview = "Mensaje no disponible", available = false),
            shown.getValue("r2").quoted,
        )
    }

    @Test
    fun `un mensaje que no se puede abrir se pinta como cifrado`() = runBlocking {
        chat.messages.value = listOf(message("raro", "ana", "ana", timestamp = 1))

        val shown = vm.messages(ana, flowOf(50)).first().single()

        assertEquals("[cifrado]", shown.text)
        assertNull(shown.image)
        assertNull(shown.file)
    }

    @Test
    fun `texto y archivo se decodifican una sola vez y la imagen cada vez`() = runBlocking {
        chat.messages.value = listOf(
            message("t", "ana", "ana", timestamp = 1),
            message("f", "ana", "ana", timestamp = 2),
            message("i", "ana", "ana", timestamp = 3),
        )
        chat.decoded["t"] = DecodedMessage(MessageContent.Text("hola"))
        chat.decoded["f"] = DecodedMessage(MessageContent.File("a.pdf", "application/pdf", 3, "/a"))
        chat.decoded["i"] = DecodedMessage(MessageContent.Image(byteArrayOf(1, 2)))

        vm.messages(ana, flowOf(50)).first()
        vm.messages(ana, flowOf(50)).first()

        // La caché es del ViewModel: la segunda pantalla del mismo chat reutiliza el texto y el
        // archivo; la imagen no se guarda en memoria a propósito.
        assertEquals(1, chat.decodeCalls.count { it == "t" })
        assertEquals(1, chat.decodeCalls.count { it == "f" })
        assertEquals(2, chat.decodeCalls.count { it == "i" })
    }

    // --- Envío -------------------------------------------------------------------------------

    @Test
    fun `un texto en blanco no se envía`() {
        vm.send(ana, "   \n ")
        vm.send(ana, "hola", replyTo = "m1")

        assertEquals(listOf("hola" to "m1"), chat.sentTexts.toList())
    }

    @Test
    fun `una nota de voz se guarda cifrada, borra el temporal y viaja como audio`() = runBlocking {
        val tmp = File.createTempFile("nota", ".m4a").apply { writeBytes(ByteArray(300) { 7 }) }

        vm.sendVoiceNote(ana, tmp, replyTo = "m9")

        val sent = eventually { chat.sentFiles.firstOrNull() }
        assertEquals(FakeChatClient.SentFile(tmp.name, "audio/mp4", 300, "/vault/${tmp.name}", "m9"), sent)
        assertEquals(listOf(tmp.name), files.saved.toList())
        assertFalse("el temporal en claro no se queda en la caché", tmp.exists())
        assertNull(vm.error.value)
    }

    @Test
    fun `una nota de voz vacía no se envía y se avisa`() = runBlocking {
        val tmp = File.createTempFile("nota", ".m4a")
        try {
            vm.sendVoiceNote(ana, tmp)

            assertEquals("Nota de voz vacía", eventually { vm.error.value })
            assertTrue(chat.sentFiles.isEmpty())
            assertTrue(files.saved.isEmpty())
        } finally {
            tmp.delete()
        }
    }

    // --- Contactos ---------------------------------------------------------------------------

    @Test
    fun `el alta limpia los espacios y no avisa si el contacto es nuevo`() {
        vm.addContact("  Ana  ", "  ana  ")

        assertEquals(listOf("add:Ana:ana"), chat.actions.toList())
        assertNull(vm.error.value)
    }

    @Test
    fun `dar de alta un PeerID ya guardado con otro nombre avisa del renombrado`() {
        chat.contacts.value = listOf(ana)

        vm.addContact("Ana del trabajo", "ana")

        val error = vm.error.value.orEmpty()
        assertTrue(error, error.contains("“Ana”") && error.contains("“Ana del trabajo”"))
    }

    @Test
    fun `el alta rechazada da el motivo del servicio y si no lo hay uno genérico`() {
        chat.addContactError = IllegalArgumentException("Ese PeerID es el tuyo")
        vm.addContact("Yo", "yo")
        assertEquals("Ese PeerID es el tuyo", vm.error.value)

        vm.clearError()
        chat.addContactError = IllegalStateException("interno")
        vm.addContact("X", "basura")
        assertEquals("PeerID inválido o no soportado", vm.error.value)
    }

    @Test
    fun `vaciar el chat retira su aviso aunque falle`() {
        vm.clearChat(ana)
        chat.clearError = IllegalStateException("disco")
        vm.clearChat(bruno)

        assertEquals(listOf("clear:ana"), chat.actions.toList())
        assertEquals(listOf("ana", "bruno"), alerts.dismissed.toList())
        assertEquals("No se pudo vaciar el chat", vm.error.value)
    }

    @Test
    fun `borrar un contacto retira su aviso`() {
        vm.deleteContact(ana)

        assertEquals(listOf("delete:ana"), chat.actions.toList())
        assertEquals(listOf("ana"), alerts.dismissed.toList())
    }

    @Test
    fun `solo bloquear retira el aviso, desbloquear no`() {
        vm.setBlocked(ana, blocked = true)
        vm.setBlocked(bruno, blocked = false)

        assertEquals(listOf("blocked:ana:true", "blocked:bruno:false"), chat.actions.toList())
        assertEquals(listOf("ana"), alerts.dismissed.toList())
    }

    @Test
    fun `un bloqueo que falla se avisa`() {
        chat.blockError = IllegalStateException("base")
        vm.setBlocked(ana, blocked = true)

        assertEquals("No se pudo cambiar el bloqueo", vm.error.value)
    }

    @Test
    fun `un reintento que falla enseña el motivo del servicio`() {
        chat.retryError = IllegalStateException("Este archivo no tiene copia local: vuelve a adjuntarlo")
        vm.retry(ana, "m1")

        assertEquals("Este archivo no tiene copia local: vuelve a adjuntarlo", vm.error.value)
    }

    @Test
    fun `la conversación visible se le dice a quien avisa`() {
        vm.onConversationVisible("ana")
        vm.onConversationVisible(null)

        assertEquals(listOf("ana", null), alerts.visible.toList())
    }

    // --- Utilidades --------------------------------------------------------------------------

    /** Espera, con reloj real, a que [read] dé algo (lo que salta a IO no corre en el sitio). */
    private suspend fun <T : Any> eventually(read: () -> T?): T = withTimeout(5_000) {
        var value = read()
        while (value == null) {
            delay(10)
            value = read()
        }
        value
    }

    private class RecordingAlerts : ConversationAlerts {
        val visible: MutableList<String?> = Collections.synchronizedList(mutableListOf())
        val dismissed: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override fun setVisibleConversation(contactId: String?) { visible += contactId }
        override fun dismiss(contactId: String) { dismissed += contactId }
    }

    private class RecordingFileStore : FileStore {
        val saved: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override suspend fun onMeta(conversationId: String, fileId: String, meta: IncomingFileMeta): AssembledFile? = null
        override suspend fun onChunk(conversationId: String, fileId: String, index: Int, bytes: ByteArray): AssembledFile? = null
        override suspend fun commit(conversationId: String, fileId: String) {}
        val contents = mutableMapOf<String, ByteArray>()
        override suspend fun read(path: String): ByteArray? = contents[path]
        override suspend fun saveSent(name: String, bytes: ByteArray): String { saved += name; return "/vault/$name" }
        override suspend fun deleteLocal(conversationId: String, fileId: String, path: String?) {}
    }

    private class RecordingGallery : PhotoGallery {
        val saved = mutableListOf<ByteArray>()
        var result = true
        override suspend fun save(image: ByteArray): Boolean { saved += image; return result }
    }

    /** Ningún test elige nada del sistema: un `Uri` no se puede construir en la JVM. */
    private object NoPickedContent : PickedContent {
        override suspend fun mimeOf(uri: Uri): String? = error("no usado")
        override suspend fun compressImage(uri: Uri): ByteArray? = error("no usado")
        override suspend fun read(uri: Uri, maxBytes: Int): PickedFile? = error("no usado")
    }
}
