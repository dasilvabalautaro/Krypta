package chat.neto.krypta.data.crypto

import android.content.SharedPreferences
import java.io.IOException

/**
 * [KeyPrefs] para **claves**: [put] vuelve con el valor ya en disco, o lanza.
 *
 * Con `apply` la clave se usaba mientras Android la escribía en segundo plano. Si el proceso moría
 * antes, quedaba una base (o unos adjuntos) cifrados con una clave que ya no existía (E-3 de
 * docs/AUDITORIA-2026-12-18.md). Los ajustes no necesitan esto y siguen con `apply`.
 */
class DurableKeyPrefs(private val prefs: SharedPreferences) : KeyPrefs {
    override fun get(key: String): String? = prefs.getString(key, null)

    override fun put(key: String, value: String) {
        val before = get(key)
        if (prefs.edit().putString(key, value).commit()) return
        // Aunque falle, `commit` deja el valor en memoria: sin deshacerlo, el siguiente intento
        // encontraría la clave y la daría por guardada. `putString` con null borra.
        prefs.edit().putString(key, before).apply()
        throw IOException("no se pudo guardar $key en disco")
    }
}
