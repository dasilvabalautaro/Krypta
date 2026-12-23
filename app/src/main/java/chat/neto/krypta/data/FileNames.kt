package chat.neto.krypta.data

/**
 * El nombre y el tipo de un archivo los escribe **el otro extremo** (E-11 de
 * docs/AUDITORIA-2026-12-18.md). El almacén nunca los usa como ruta; esto los deja en algo que se
 * pueda enseñar y con lo que se pueda crear la copia que se abre con otra app.
 */
object FileNames {

    /** Bytes de un nombre en UTF-8. El sistema de archivos admite 255; sobra para prefijos. */
    const val MAX_NAME_BYTES = 200
    private const val MAX_EXTENSION_BYTES = 20
    private const val MAX_MIME_CHARS = 127
    private const val FALLBACK_NAME = "archivo"
    const val FALLBACK_MIME = "application/octet-stream"

    /**
     * [name] sin separadores de ruta, sin caracteres de control ni marcas de dirección (con ellas
     * `foto<RLO>gpj.apk` se lee «fotokpa.jpg») y recortado a [MAX_NAME_BYTES] **conservando la
     * extensión**, que es lo que mira quien lo abre.
     */
    fun safeName(name: String): String {
        val clean = name
            .filterNot { it.isISOControl() || it.isDirectionMark() || it == LINE_SEPARATOR || it == PARAGRAPH_SEPARATOR }
            .replace('/', '_').replace('\\', '_')
            .trim()
        if (clean.isEmpty() || clean == "." || clean == "..") return FALLBACK_NAME
        if (clean.utf8Size() <= MAX_NAME_BYTES) return clean
        val dot = clean.lastIndexOf('.')
        val extension = if (dot > 0) clean.substring(dot).takeIf { it.utf8Size() <= MAX_EXTENSION_BYTES }.orEmpty() else ""
        return clean.removeSuffix(extension).takeUtf8(MAX_NAME_BYTES - extension.utf8Size()) + extension
    }

    /** [mime] si tiene forma de tipo; si no, el genérico. */
    fun safeMime(mime: String): String =
        mime.takeIf { it.length <= MAX_MIME_CHARS && '/' in it && it.none(Char::isISOControl) } ?: FALLBACK_MIME

    private fun String.utf8Size() = toByteArray(Charsets.UTF_8).size

    /** Lo que quepa en [max] bytes, sin partir un carácter (un emoji son dos `Char`). */
    private fun String.takeUtf8(max: Int): String {
        var used = 0
        var end = 0
        while (end < length) {
            val next = offsetByCodePoints(end, 1)
            used += substring(end, next).utf8Size()
            if (used > max) break
            end = next
        }
        return substring(0, end)
    }

    // Por número y no escritos: son invisibles, y en el fuente no se distinguirían.
    private val LINE_SEPARATOR = Char(0x2028)
    private val PARAGRAPH_SEPARATOR = Char(0x2029)
    private fun Char.isDirectionMark(): Boolean =
        code == 0x061C || code in 0x200E..0x200F || code in 0x202A..0x202E || code in 0x2066..0x2069
}
