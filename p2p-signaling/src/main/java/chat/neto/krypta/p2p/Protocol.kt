package chat.neto.krypta.p2p

/**
 * Versión de protocolo, mínimo de cada capacidad e interruptores de emergencia. Vivían en
 * `ChatService.Companion` (§5.4 de docs/AUDITORIA-2026-12-14.md); los usan las piezas
 * ([ProtocolGates], [Outbox], [CapabilityNegotiator]) sin pasar por `ChatService`.
 */
object Protocol {
    /**
     * Versión de protocolo que habla este cliente y que se anuncia a cada contacto (sobre
     * `V`). La 1 es implícita: no la anuncia nadie, es "lo que había antes".
     *
     * **Esta constante no es el umbral de ninguna capacidad**, y la distinción cuesta un
     * fallo silencioso si se olvida: cuando subió a 3 (relleno por tramos), comparar
     * `peerProtocol >= PROTOCOL_VERSION` habría **apagado el ratchet y la negociación de
     * clave de llamada** con todos los contactos que anunciaron 2 — una regresión de
     * seguridad por añadir una función. Cada capacidad tiene su propio mínimo.
     */
    const val PROTOCOL_VERSION = 4

    /**
     * Mínimo para el **ratchet** y para la **clave de llamada negociada**: las dos llegaron
     * con la v2, así que quien anuncie 2 o más las entiende.
     */
    const val RATCHET_MIN_PROTOCOL = 2

    /**
     * Mínimo para el **relleno por tramos** (ver [Padding]), que llegó con la v3. A quien
     * anuncie 2 se le sigue enviando sin relleno: no sabría quitarlo y se comería el final
     * del mensaje como si fuera contenido.
     */
    const val PADDING_MIN_PROTOCOL = 3

    /**
     * Mínimo para el **KDF de raíz v4** y la **época 0 atada a la propuesta** (W-15 y W-16,
     * auditoría interna del 11 oct 2026). Llegó con la v4.
     */
    const val KDF4_MIN_PROTOCOL = 4

    /** Tope del reengache de sesiones desincronizadas: uno por contacto cada 5 min. */
    internal const val REHOOK_MIN_INTERVAL_MS = 5 * 60 * 1000L

    /** Primera espera antes de repetir un anuncio que el contacto no ha confirmado; se va doblando. */
    internal const val ANNOUNCE_FIRST_WAIT_MS = 60 * 60 * 1000L

    /**
     * Espera máxima entre anuncios sin confirmar. Es también lo que tarda como mucho en deshacerse
     * una negociación que alguien suprimió, contado desde que deja de suprimirla (P9). Un sobre al
     * día es poco para el buzón de quien no va a contestar nunca (un cliente antiguo).
     */
    internal const val ANNOUNCE_MAX_WAIT_MS = 24 * 60 * 60 * 1000L

    /**
     * ¿Se **envía** ya con ratchet? **Sí, desde el 10 sep 2026.**
     *
     * A quién se le envía así lo decide `contact.peerProtocol` —lo que cada contacto haya
     * anunciado con el sobre `V`—, no esta constante: con un contacto que aún no lo
     * anuncia se sigue en v1, y eso no cambia por encenderla. Es decir, **esto no empieza
     * a tener efecto hasta que el otro extremo actualiza**.
     *
     * Se encendió **antes** de la prueba con dos móviles que pedía el §10 del diseño, a
     * decisión del autor (10 sep 2026): la colaboradora que presta el segundo móvil no
     * responde y eso tenía el trabajo parado. La prueba sigue pendiente y está en
     * `docs/PRUEBAS-PENDIENTES.md` §16 — conviene hacerla **con un contacto desechable en
     * cuanto los dos móviles tengan este build**, antes de fiarle una conversación real.
     *
     * Sigue siendo `var` y no `const` a propósito: es el **interruptor de emergencia**. Si
     * algo va mal en vivo, ponerlo a `false` devuelve todo a v1 sin perder nada de lo que
     * ya está guardado (lo que se hubiera enviado con ratchet y no se pudiera abrir, sí).
     * Nada del código de producción lo escribe; los tests lo usan para cubrir los dos
     * caminos.
     */
    @Volatile
    internal var RATCHET_SEND = true

    /**
     * Interruptor del **depósito ciego** (ver `DISENO-buzon-ciego.md`). Encendido el 12 sep
     * 2026; a quién se le aplica lo decide [BLIND_MIN_PROTOCOL], no este valor. `var` por
     * lo mismo que [RATCHET_SEND]: los tests cubren los dos caminos y un `false` en una
     * publicación posterior devuelve todos los depósitos a v1 sin tocar nada más.
     */
    @Volatile
    internal var BLIND_DEPOSIT = true

    /**
     * Mínimo para depositar **a ciegas** a un contacto. La retirada por etiquetas (fase 4
     * del buzón ciego, 9 sep 2026) entró en el cliente **antes** que el anuncio de
     * capacidad (10 sep), así que no existe ningún cliente que anuncie 2 y no sepa retirar
     * por etiquetas. Igual que con el ratchet: una versión nueva no es el umbral de nada,
     * cada capacidad tiene el suyo.
     */
    const val BLIND_MIN_PROTOCOL = 2
}
