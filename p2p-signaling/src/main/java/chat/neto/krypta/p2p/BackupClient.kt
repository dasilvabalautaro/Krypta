package chat.neto.krypta.p2p

/**
 * Lo que la pantalla de ajustes ve de [BackupManager]: exportar e importar el `.krbk`. Existe,
 * como [ChatClient], para que `SettingsViewModel` se pueda probar en la JVM con un doble (A-13 de
 * docs/AUDITORIA-2026-09-07.md): [BackupManager] habla con `Libp2pNode`, que no carga fuera del
 * móvil.
 */
interface BackupClient {

    /**
     * PeerID de la identidad importada (efectiva al reiniciar) y cuántos contactos traía.
     * [identityWrapped] es false si el almacén de claves falló y ha quedado sin cifrar (E-4).
     */
    class ImportResult(val peerId: String, val contactCount: Int, val identityWrapped: Boolean)

    /** Identidad + contactos cifrados con [passphrase], en el formato de [IdentityBackup]. */
    suspend fun export(passphrase: CharArray): ByteArray

    /**
     * Descifra [blob] y restaura identidad y contactos. Lanza [IdentityBackup.InvalidBackup] si la
     * passphrase no es la suya o el archivo no es un respaldo.
     */
    suspend fun import(passphrase: CharArray, blob: ByteArray): ImportResult
}
