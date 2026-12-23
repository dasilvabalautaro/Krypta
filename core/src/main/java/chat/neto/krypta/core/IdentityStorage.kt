package chat.neto.krypta.core

/**
 * Cómo está guardada en disco la identidad de este dispositivo (E-4 de
 * docs/AUDITORIA-2026-12-18.md). Lo normal es [wrapped]: cifrada con una clave del almacén del
 * sistema, que no sale del móvil. Si ese almacén falla se guarda **en claro**, porque perder la
 * identidad sería peor; lo que no puede pasar es que nadie se entere.
 *
 * @property failure por qué no se pudo envolver, si se sabe. Solo nombres de excepción.
 */
data class IdentityStorage(val wrapped: Boolean, val failure: String? = null)
