package chat.neto.krypta.nativebridge

import android.content.SharedPreferences

/**
 * `SharedPreferences` con **memoria y disco por separado**, como las de Android: `apply` cambia la
 * memoria y deja el disco para luego; `commit` escribe antes de volver, y si no puede devuelve
 * `false` **con el valor nuevo ya en memoria**. [disk] es lo que vería el arranque siguiente si el
 * proceso muriera ahora.
 */
internal class DiskBackedPrefs(initial: Map<String, String> = emptyMap()) : SharedPreferences {
    private val memory = initial.toMutableMap()
    var disk: Map<String, String> = initial.toMap()
        private set
    var diskFails = false

    override fun getString(key: String, defValue: String?): String? = memory[key] ?: defValue
    override fun contains(key: String) = key in memory
    override fun getAll(): MutableMap<String, *> = memory.toMutableMap()
    override fun edit(): SharedPreferences.Editor = Edit()

    private inner class Edit : SharedPreferences.Editor {
        private val changes = mutableListOf<() -> Unit>()
        override fun putString(key: String, value: String?) = apply { changes += { if (value == null) memory.remove(key) else memory[key] = value } }
        override fun remove(key: String) = apply { changes += { memory.remove(key) } }
        override fun apply() = changes.forEach { it() }
        override fun commit(): Boolean {
            apply()
            if (diskFails) return false
            disk = memory.toMap()
            return true
        }
        override fun putStringSet(key: String, values: MutableSet<String>?) = throw NotImplementedError()
        override fun putInt(key: String, value: Int) = throw NotImplementedError()
        override fun putLong(key: String, value: Long) = throw NotImplementedError()
        override fun putFloat(key: String, value: Float) = throw NotImplementedError()
        override fun putBoolean(key: String, value: Boolean) = throw NotImplementedError()
        override fun clear() = throw NotImplementedError()
    }

    override fun getStringSet(key: String, defValues: MutableSet<String>?) = throw NotImplementedError()
    override fun getInt(key: String, defValue: Int) = throw NotImplementedError()
    override fun getLong(key: String, defValue: Long) = throw NotImplementedError()
    override fun getFloat(key: String, defValue: Float) = throw NotImplementedError()
    override fun getBoolean(key: String, defValue: Boolean) = throw NotImplementedError()
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}
