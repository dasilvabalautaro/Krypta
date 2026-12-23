package chat.neto.krypta.nativebridge

import android.content.SharedPreferences
import java.io.IOException

/**
 * Adaptador de `SharedPreferences` a [IdentityPrefs]: cada escritura vuelve con el cambio ya en
 * disco, o lanza y lo deja todo como estaba. Gemelo de `DurableKeyPrefs` (:data), que cuenta por
 * qué; duplicado por lo mismo que `KeystoreKeyWrapper`.
 */
internal class DurableIdentityPrefs(private val prefs: SharedPreferences) : IdentityPrefs {
    override fun get(key: String): String? = prefs.getString(key, null)

    override fun replace(key: String, value: String, drop: String) = write(mapOf(key to value, drop to null))

    override fun remove(key: String) = write(mapOf(key to null))

    /** Aplica [changes] en una sola escritura; null borra. */
    private fun write(changes: Map<String, String?>) {
        val before = changes.mapValues { get(it.key) }
        if (edit(changes).commit()) return
        edit(before).apply() // `commit` cambia la memoria aunque falle
        throw IOException("no se pudo guardar la identidad en disco")
    }

    private fun edit(changes: Map<String, String?>) =
        prefs.edit().apply { changes.forEach { (key, value) -> putString(key, value) } }
}
