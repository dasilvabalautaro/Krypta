package chat.neto.krypta.ui

/**
 * Cuánto puede medir una imagen **recibida** para que se decodifique. Lo que pesa no dice nada de
 * lo que mide: un PNG de 17 KB puede ser de 12000×12000 (576 MB en memoria) y un WebP de 38 bytes,
 * de 16000×16000. Android lanza al dibujar un bitmap demasiado grande, en el hilo principal, así
 * que un solo mensaje cerraba la app cada vez que se abría el chat (medido el 24 dic 2026).
 *
 * Se mira en la cabecera, antes de reservar memoria para los píxeles.
 */
internal object ImageLimits {

    /** Lado máximo de una foto en línea. Krypta las envía a ≤1280 px; a 2048 son 16 MB. */
    const val MAX_INLINE_SIDE = 2048

    /**
     * Píxeles máximos de un GIF o WebP adjunto. Se pinta submuestreado, pero para un GIF Android
     * reserva antes el lienzo entero, a 4 bytes por píxel: uno de 16000×16000 (350 KB) gastaba
     * 727 MB. Con este tope son unos 64 MB, y cabe una foto WebP de 16 Mpx de un móvil.
     */
    const val MAX_ATTACHMENT_PIXELS = 4096L * 4096L

    fun inlineFits(width: Int, height: Int): Boolean =
        width in 1..MAX_INLINE_SIDE && height in 1..MAX_INLINE_SIDE

    fun attachmentFits(width: Int, height: Int): Boolean =
        width > 0 && height > 0 && width.toLong() * height <= MAX_ATTACHMENT_PIXELS
}
