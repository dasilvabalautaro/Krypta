package chat.neto.krypta

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import chat.neto.krypta.core.model.MessageStatus
import chat.neto.krypta.ui.DisplayMessage
import chat.neto.krypta.ui.FileInfo
import chat.neto.krypta.ui.LocalAttachmentReader
import chat.neto.krypta.ui.MessageBubble
import chat.neto.krypta.ui.theme.KryptaTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * Una imagen recibida pesa poco y puede medir muchísimo: un PNG de un solo color de 12000×12000
 * ocupa 17 KB y, decodificado, 576 MB. Android lanza al dibujarlo, en el hilo principal: la app se
 * cerraba al abrir el chat, y otra vez en cada intento, porque el mensaje ya estaba guardado.
 *
 * Hace falta instrumentarlo: el fallo está en el `Canvas` del sistema, que en la JVM no existe. No
 * basta con 6000×6000 (144 MB): el tope depende del móvil, y en el emulador se dibujaba.
 */
@RunWith(AndroidJUnit4::class)
class ReceivedImageLimitTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun normalInlineImageIsPainted() {
        showImage(png(1280, 960))
        waitForDescription("Imagen")
        settle()
        compose.onNode(hasContentDescription("Imagen")).assertExists()
    }

    @Test
    fun hugeInlineImageDoesNotCrashTheChat() {
        val bytes = png(12_000, 12_000)
        assertTrue("tiene que caber en un sobre: ${bytes.size} B", bytes.size < 58 * 1024)
        showImage(bytes)
        settle()
        compose.onNode(hasText("📷 [imagen no disponible]")).assertExists()
    }

    @Test
    fun normalAnimationIsPainted() {
        compose.mainClock.autoAdvance = false // la animación no deja nunca a Compose en reposo
        showFile(gif(320, 240))
        waitForDescription("GIF animado")
    }

    @Test
    fun hugeAnimationFallsBackToTheFileBubble() {
        compose.mainClock.autoAdvance = false
        showFile(gif(20_000, 20_000))
        settle()
        assertTrue(compose.onAllNodesWithContentDescription("GIF animado").fetchSemanticsNodes().isEmpty())
        compose.onNode(hasText("prueba.gif", substring = true)).assertExists()
    }

    /** Tiempo real para decodificar y dibujar: el fallo salía al dibujar, no al decodificar. */
    private fun settle() {
        val until = System.currentTimeMillis() + 3_000
        compose.waitUntil(10_000) { tick(); System.currentTimeMillis() > until }
    }

    private fun tick() {
        if (!compose.mainClock.autoAdvance) compose.mainClock.advanceTimeByFrame()
    }

    private fun waitForDescription(text: String) = compose.waitUntil(10_000) {
        tick()
        compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun showImage(bytes: ByteArray) = compose.setContent {
        KryptaTheme {
            MessageBubble(message(image = bytes), first = true, onRetry = {})
        }
    }

    private fun showFile(bytes: ByteArray) = compose.setContent {
        KryptaTheme {
            CompositionLocalProvider(LocalAttachmentReader provides { bytes }) {
                val file = FileInfo("prueba.gif", "image/gif", bytes.size.toLong(), "ruta")
                MessageBubble(message(file = file), first = true, onRetry = {})
            }
        }
    }

    private fun message(image: ByteArray? = null, file: FileInfo? = null) = DisplayMessage(
        id = "m1", text = "", image = image, file = file, mine = false,
        status = MessageStatus.DELIVERED,
    )

    /** PNG en escala de grises de 1 bit, todo negro: comprime unas mil veces. */
    private fun png(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        fun chunk(type: String, data: ByteArray) {
            val body = type.toByteArray(Charsets.US_ASCII) + data
            DataOutputStream(out).apply {
                writeInt(data.size)
                write(body)
                writeInt(CRC32().apply { update(body) }.value.toInt())
            }
        }
        val header = ByteArrayOutputStream()
        DataOutputStream(header).apply {
            writeInt(width)
            writeInt(height)
            write(byteArrayOf(1, 0, 0, 0, 0)) // 1 bit, gris, sin entrelazar
        }
        chunk("IHDR", header.toByteArray())
        val pixels = ByteArrayOutputStream()
        DeflaterOutputStream(pixels, Deflater(Deflater.BEST_COMPRESSION)).use { z ->
            val row = ByteArray(1 + (width + 7) / 8)
            repeat(height) { z.write(row) }
        }
        chunk("IDAT", pixels.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    /** GIF de dos fotogramas de 1×1 sobre un lienzo de [width]×[height]. */
    private fun gif(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        fun bytes(vararg v: Int) = v.forEach { out.write(it) }
        fun short(v: Int) = bytes(v and 0xFF, v shr 8)
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        short(width)
        short(height)
        bytes(0x80, 0, 0) // tabla global de 2 colores
        bytes(0, 0, 0, 0xFF, 0xFF, 0xFF)
        repeat(2) {
            bytes(0x21, 0xF9, 4, 0, 10, 0, 0, 0) // 100 ms por fotograma
            bytes(0x2C)
            repeat(2) { short(0) }
            repeat(2) { short(1) }
            bytes(0)
            bytes(2, 2, 0x44, 0x01, 0) // LZW de un solo píxel
        }
        bytes(0x3B)
        return out.toByteArray()
    }
}
