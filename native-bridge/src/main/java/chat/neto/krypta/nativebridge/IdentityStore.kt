package chat.neto.krypta.nativebridge

import chat.neto.krypta.core.IdentityStorage
import java.util.Base64

/**
 * Envoltura de material sensible con una clave que **no sale del dispositivo**. La
 * implementación real usa el Android Keystore ([KeystoreKeyWrapper]); en tests se sustituye
 * por una falsa.
 */
interface KeyWrapper {
    fun wrap(plain: ByteArray): ByteArray
    fun unwrap(wrapped: ByteArray): ByteArray
}

/**
 * Acceso mínimo a preferencias, para poder probar [IdentityStore] sin Android. Las escrituras
 * vuelven con el cambio **en disco**, o lanzan sin haber cambiado nada (E-3).
 */
interface IdentityPrefs {
    fun get(key: String): String?

    /**
     * Guarda [value] en [key] y borra [drop] **en una sola escritura**. En dos, un proceso que
     * muriera en medio dejaba las dos copias: la de en claro para siempre, o la identidad anterior
     * tapando a la recién importada (E-4 de docs/AUDITORIA-2026-12-18.md).
     */
    fun replace(key: String, value: String, drop: String)

    fun remove(key: String)
}

/**
 * Guarda la **identidad Ed25519** del dispositivo — la raíz de todo: de ella salen el PeerID
 * y, por ECDH, el secreto compartido (y por tanto la clave de cifrado) de cada contacto.
 *
 * Hasta ahora se guardaba en Base64 **en claro** dentro de `SharedPreferences`, junto a la
 * base de mensajes. Quien pudiera leer el directorio de datos de la app (móvil rooteado,
 * extracción forense) se llevaba la identidad, y con ella el historial entero y la capacidad
 * de suplantar al usuario para siempre — el PeerID *es* la identidad y no hay revocación.
 * Ahora se guarda **envuelta** con una clave del Android Keystore, que vive en el TEE y no
 * puede extraerse aunque se copie el fichero (auditoría A-4).
 *
 * Regla de oro de esta clase: **nunca perder la identidad**. Perderla es peor que cualquier
 * ataque que evite, porque todos los contactos se quedan apuntando a un PeerID muerto. Por
 * eso:
 *  - la copia en claro solo se borra tras **verificar** que lo envuelto se recupera igual;
 *  - si el Keystore no está o falla (OEM raro, clave invalidada), se sigue usando el
 *    almacenamiento en claro en vez de dejar al usuario sin identidad;
 *  - descifrar mal nunca genera una identidad nueva: se cae a la copia en claro si existe.
 *
 * Quedarse en claro es una decisión, pero **no puede ser muda** (E-4): [storage] lo dice, y de ahí
 * sale al Diagnóstico y a Ajustes. Cada arranque vuelve a intentar envolverla.
 *
 * Lo público va con cerrojo: importar un `.krbk` mientras se migra la anterior la perdería.
 */
class IdentityStore(
    private val prefs: IdentityPrefs,
    private val wrapper: KeyWrapper?,
    private val generate: () -> ByteArray,
    private val log: (String) -> Unit = {},
) {

    /** Por qué falló el último intento de envolver; null si salió bien o no ha habido. */
    @Volatile
    private var failure: String? = null

    /**
     * Cómo está guardada ahora mismo. Con cualquier copia en claro la respuesta es que no está
     * envuelta, aunque también haya una que sí: basta con una para llevársela.
     */
    @Synchronized
    fun storage(): IdentityStorage {
        val wrapped = prefs.get(KEY_WRAPPED) != null && prefs.get(KEY_PLAIN) == null
        return IdentityStorage(wrapped, failure.takeUnless { wrapped })
    }

    /** Identidad del dispositivo: la existente (migrándola si hace falta) o una nueva. */
    @Synchronized
    fun load(): ByteArray {
        wrapped()?.let { identity ->
            dropLeftover(identity)
            return identity
        }
        legacy()?.let { plain ->
            migrate(plain)
            return plain
        }
        // Había una identidad envuelta y no se ha podido abrir, y ya no queda copia en claro.
        // Aquí NO se genera otra: rotar el PeerID en silencio es el peor desenlace posible —
        // todos los contactos se quedarían escribiendo a un móvil que ya no existe y nadie se
        // enteraría. Fallar a la vista es recuperable (restaurar el respaldo .krbk); perder la
        // identidad sin avisar, no.
        check(prefs.get(KEY_WRAPPED) == null) {
            "la identidad está guardada pero no se puede abrir con el almacén de claves del " +
                "sistema; restaura tu copia de seguridad (.krbk) en vez de crear una nueva"
        }
        val fresh = generate()
        persist(fresh)
        return fresh
    }

    /**
     * Sustituye la identidad guardada (importación de un respaldo `.krbk`). Lanza si no llega al
     * disco, y entonces sigue la anterior: a continuación la app se cierra.
     */
    @Synchronized
    fun save(identity: ByteArray) = persist(identity)

    private fun wrapped(): ByteArray? {
        val w = wrapper ?: return null
        val stored = prefs.get(KEY_WRAPPED) ?: return null
        return runCatching { w.unwrap(decode(stored)) }
            .onFailure { log("identidad envuelta ilegible (${it.javaClass.simpleName}); se usa la copia en claro si la hay") }
            .getOrNull()
    }

    private fun legacy(): ByteArray? =
        prefs.get(KEY_PLAIN)?.let { runCatching { decode(it) }.getOrNull() }

    /**
     * Retira la copia en claro que dejó un cambio interrumpido, **solo si es la misma** identidad
     * que se acaba de abrir. Si es otra no se sabe cuál quería el usuario, así que se conserva y
     * [storage] sigue avisando.
     */
    private fun dropLeftover(identity: ByteArray) {
        val plain = legacy() ?: return
        if (plain.contentEquals(identity)) {
            // Si no se puede borrar, la identidad está abierta igual y [storage] sigue avisando.
            runCatching { prefs.remove(KEY_PLAIN) }
                .onSuccess { log("retirada una copia en claro que sobraba") }
                .onFailure {
                    failure = it.javaClass.simpleName
                    log("no se pudo borrar una copia en claro que sobra ($failure)")
                }
        } else {
            log("hay otra identidad guardada en claro; no se borra")
        }
    }

    /** Envuelve la identidad ya existente y **solo entonces** retira la copia en claro. */
    private fun migrate(plain: ByteArray) {
        val blob = wrapVerified(plain)
        if (blob != null) {
            // Un disco lleno no puede dejar sin identidad a quien ya la tiene.
            runCatching { prefs.replace(KEY_WRAPPED, blob, drop = KEY_PLAIN) }
                .onFailure { failure = it.javaClass.simpleName }
        }
        if (failure == null) {
            log("identidad migrada al almacén de claves del sistema")
        } else {
            log("no se pudo envolver la identidad ($failure); se mantiene como estaba")
        }
    }

    private fun persist(identity: ByteArray) {
        val blob = wrapVerified(identity)
        if (blob != null) {
            prefs.replace(KEY_WRAPPED, blob, drop = KEY_PLAIN)
            return
        }
        val before = if (prefs.get(KEY_WRAPPED) != null) "; la que sustituye sí estaba envuelta" else ""
        log("almacén de claves no disponible ($failure): la identidad queda sin cifrar$before")
        prefs.replace(KEY_PLAIN, encode(identity), drop = KEY_WRAPPED)
    }

    /**
     * [identity] envuelta, o null si no se puede (y [failure] dice por qué). Se abre antes de darla
     * por buena: si el Keystore de este móvil se comporta de forma rara, más vale seguir en claro
     * que quedarse sin identidad.
     */
    private fun wrapVerified(identity: ByteArray): String? {
        val result = runCatching {
            val w = wrapper ?: error("sin almacén de claves")
            val blob = w.wrap(identity)
            check(w.unwrap(blob).contentEquals(identity)) { "no devuelve lo que guarda" }
            encode(blob)
        }
        failure = result.exceptionOrNull()?.let { e ->
            listOfNotNull(e, e.cause).joinToString(" ← ") { it.javaClass.simpleName }
        }
        return result.getOrNull()
    }

    // java.util.Base64 (no android.util) para que la clase corra en tests JVM. El alfabeto y
    // el relleno son los mismos que usaba android.util.Base64.NO_WRAP, así que lee sin
    // problema lo que guardaron versiones anteriores.
    private fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun decode(text: String): ByteArray = Base64.getDecoder().decode(text)

    companion object {
        /** Identidad envuelta con la clave del Keystore. */
        const val KEY_WRAPPED = "ed25519_wrapped"
        /** Formato anterior: identidad en claro (se migra y se borra). */
        const val KEY_PLAIN = "ed25519"
    }
}
