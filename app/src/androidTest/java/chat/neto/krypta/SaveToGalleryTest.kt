package chat.neto.krypta

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import chat.neto.krypta.core.model.MessageStatus
import chat.neto.krypta.ui.DisplayMessage
import chat.neto.krypta.ui.GalleryNoticeDialog
import chat.neto.krypta.ui.MediaViewer
import chat.neto.krypta.ui.theme.KryptaTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/** «Guardar en galería»: lo que se escribe de verdad en `MediaStore`, el botón del visor y el aviso. */
@RunWith(AndroidJUnit4::class)
class SaveToGalleryTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val gallery = MediaStorePhotoGallery(context)
    private val before = ids()

    @After
    fun deleteWhatWasSaved() {
        (ids() - before).forEach { context.contentResolver.delete(uri(it), null, null) }
    }

    @Test
    fun theOriginalBytesLandInTheKryptaAlbum() {
        val photo = jpeg(320, 200)
        assertTrue(runBlocking { gallery.save(photo) })

        val saved = uri((ids() - before).single())
        assertArrayEquals(photo, context.contentResolver.openInputStream(saved)!!.use { it.readBytes() })
        context.contentResolver.query(
            saved,
            arrayOf(
                MediaStore.Images.Media.MIME_TYPE, MediaStore.Images.Media.RELATIVE_PATH,
                MediaStore.Images.Media.IS_PENDING, MediaStore.Images.Media.DISPLAY_NAME,
            ),
            null, null, null,
        )!!.use {
            assertTrue(it.moveToFirst())
            assertEquals("image/jpeg", it.getString(0))
            assertEquals("Pictures/Krypta/", it.getString(1))
            assertEquals("la galería no enseña lo pendiente", 0, it.getInt(2))
            assertTrue(it.getString(3), it.getString(3).matches(Regex("Krypta_\\d{8}_\\d{6}.*\\.jpg")))
        }
    }

    @Test
    fun aGifStaysAGif() {
        val gif = android.util.Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", 0)
        assertTrue(runBlocking { gallery.save(gif) })
        val saved = uri((ids() - before).single())
        assertEquals("image/gif", context.contentResolver.getType(saved))
        assertArrayEquals(gif, context.contentResolver.openInputStream(saved)!!.use { it.readBytes() })
    }

    @Test
    fun whatIsNotAnImageOrIsHugeLeavesNothingBehind() {
        assertFalse(runBlocking { gallery.save("no soy una imagen".toByteArray()) })
        assertFalse(runBlocking { gallery.save(hugeGif()) })
        assertEquals(before, ids())
    }

    @Test
    fun theViewerOffersToSaveAnOpenPhoto() {
        var saves = 0
        showViewer(jpeg(320, 200)) { saves++ }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription(SAVE).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(SAVE).performClick()
        assertEquals(1, saves)
    }

    @Test
    fun aBrokenPhotoHasNothingToSave() {
        showViewer(ByteArray(16)) {}
        compose.onNodeWithText("No se pudo abrir la imagen").assertExists()
        compose.onAllNodesWithContentDescription(SAVE).assertCountEquals(0)
    }

    @Test
    fun bothNoticesSayTheCopyIsNotEncrypted() {
        val kind = androidx.compose.runtime.mutableStateOf(GalleryCopy.PHOTO)
        var confirmed = 0
        compose.setContent {
            KryptaTheme { GalleryNoticeDialog(kind.value, onConfirm = { confirmed++ }, onDismiss = {}) }
        }
        compose.onNodeWithText("sin cifrar", substring = true).assertExists()
        compose.onNodeWithText("Guardar").performClick()
        compose.runOnIdle { kind.value = GalleryCopy.SCREENSHOT }
        compose.onNodeWithText("sin cifrar", substring = true).assertExists()
        compose.onNodeWithText("Capturar").performClick()
        assertEquals(2, confirmed)
    }

    private fun showViewer(photo: ByteArray, onSave: () -> Unit) = compose.setContent {
        KryptaTheme {
            MediaViewer(
                DisplayMessage(
                    id = "m1", text = "", image = photo, mine = false, status = MessageStatus.DELIVERED,
                ),
                author = "Prueba", onDismiss = {}, onReply = null, onSave = onSave,
            )
        }
    }

    private fun jpeg(w: Int, h: Int): ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it)
    }.toByteArray()

    /** Cabecera de un GIF de 16000×16000: basta para que se rechace sin mirar más. */
    private fun hugeGif(): ByteArray =
        "GIF89a".toByteArray() + byteArrayOf(0x80.toByte(), 0x3E, 0x80.toByte(), 0x3E, 0, 0, 0) + ByteArray(32)

    /** Solo salen las imágenes de esta app: no tiene permiso para ver otras. */
    private fun ids(): Set<Long> = context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID), null, null, null,
    )!!.use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }

    private fun uri(id: Long) = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

    private companion object {
        const val SAVE = "Guardar en galería"
    }
}
