package chat.neto.krypta.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import chat.neto.krypta.p2p.BackupClient
import chat.neto.krypta.p2p.BootstrapResult
import chat.neto.krypta.p2p.ChatClient
import chat.neto.krypta.p2p.IdentityBackup
import chat.neto.krypta.BatteryLog
import chat.neto.krypta.SettingsStore

/**
 * **Ajustes**: identidad, nodos, red local, copia de seguridad y diagnóstico. Se separó de
 * `ChatViewModel` el 12 oct 2026 (§5 de docs/AUDITORIA-2026-10-12.md): aquel servía a todas las
 * pantallas a la vez.
 *
 * No recibe `Context`: el archivo de la copia va por [BackupDocuments] y el respaldo por
 * [BackupClient], para que se pueda probar en la JVM (A-13 de docs/AUDITORIA-2026-09-07.md).
 */
@HiltViewModel
class SettingsViewModel internal constructor(
    private val chat: ChatClient,
    private val backup: BackupClient,
    private val documents: BackupDocuments,
    /** Preferencias locales de la UI (tema, fondo, avisos); la pantalla las lee y cambia aquí. */
    val settings: SettingsStore,
    battery: BatteryLog,
    /** Donde va el trabajo que bloquea; los tests pasan uno que corre en el sitio. */
    private val io: CoroutineDispatcher,
) : ViewModel() {

    @Inject
    constructor(
        chat: ChatClient,
        backup: BackupClient,
        documents: BackupDocuments,
        settings: SettingsStore,
        battery: BatteryLog,
    ) : this(chat, backup, documents, settings, battery, Dispatchers.IO)

    private val _myPeerId = MutableStateFlow("")

    /** PeerID propio, para compartir con quien te quiera añadir. */
    val myPeerId: StateFlow<String> = _myPeerId.asStateFlow()

    private val _identityWarning = MutableStateFlow<String?>(null)

    /** Qué va mal con la identidad guardada: sin cifrar, o que no se puede abrir (null = nada). */
    val identityWarning: StateFlow<String?> = _identityWarning.asStateFlow()

    private val _bootstrap = MutableStateFlow("")

    /** Multiaddr del nodo bootstrap WAN (vacío = solo LAN/mDNS). */
    val bootstrap: StateFlow<String> = _bootstrap.asStateFlow()

    private val _lanDiscovery = MutableStateFlow(false)

    /** ¿Descubrimiento en la red local (mDNS)? Apagado de serie; ver `security-model.md` §5.1. */
    val lanDiscovery: StateFlow<Boolean> = _lanDiscovery.asStateFlow()

    private val _bootstrapError = MutableStateFlow<String?>(null)

    /** Mensaje de error del campo bootstrap (null = sin error). */
    val bootstrapError: StateFlow<String?> = _bootstrapError.asStateFlow()

    val diagnostics: StateFlow<List<String>> = chat.log

    /** Gasto de batería por horas (ver [BatteryLog]). */
    val batteryLines: StateFlow<List<String>> = battery.lines

    /** Activa o desactiva el mDNS. Surte efecto en el momento, en los dos sentidos. */
    fun setLanDiscovery(enabled: Boolean) {
        viewModelScope.launch {
            runCatching { chat.setLanDiscovery(enabled) }
            _lanDiscovery.value = chat.lanDiscovery()
        }
    }

    /** Guarda el nodo bootstrap WAN y arranca el descubrimiento por rendezvous. */
    fun setBootstrap(addr: String) {
        viewModelScope.launch {
            // Un fallo al guardar no es «guardado»: el campo sigue mostrando el nodo de antes.
            when (runCatching { chat.setBootstrap(addr) }.getOrNull()) {
                BootstrapResult.INVALID ->
                    _bootstrapError.value =
                        "Multiaddr inválido (uno por línea). " +
                            "Ej: /ip4/216.128.169.83/tcp/4001/p2p/<PeerID>"
                null -> _bootstrapError.value = "No se pudo guardar el nodo"
                BootstrapResult.OK, BootstrapResult.CLEARED -> {
                    _bootstrapError.value = null
                    _bootstrap.value = addr.trim()
                }
            }
        }
    }

    /**
     * Sonda del gate de llamadas (Fase 7a): apunta los códecs de audio del móvil y mide el
     * RTT al nodo; ambos salen por el panel de diagnóstico.
     */
    fun probeCallLatency() {
        viewModelScope.launch(io) {
            runCatching { chat.diagnose("🎙 ${AudioCodecs.summary()}") }
            runCatching { chat.latencyProbe() }
        }
    }

    // --- Respaldo de identidad ---------------------------------------------------------

    private val _backupMessage = MutableStateFlow<String?>(null)

    /** Resultado del último export/import fallido o export OK (para un toast). */
    val backupMessage: StateFlow<String?> = _backupMessage.asStateFlow()

    fun clearBackupMessage() { _backupMessage.value = null }

    private val _restoredPeerId = MutableStateFlow<String?>(null)

    /** PeerID recién importado, pendiente de reiniciar Krypta (dispara el diálogo). */
    val restoredPeerId: StateFlow<String?> = _restoredPeerId.asStateFlow()

    private val _restoredWarning = MutableStateFlow<String?>(null)

    /** Aviso para el mismo diálogo si la identidad importada ha quedado sin cifrar. */
    val restoredWarning: StateFlow<String?> = _restoredWarning.asStateFlow()

    /** Cifra identidad + contactos con [passphrase] y lo escribe en [uri] (SAF). */
    fun exportBackup(passphrase: String, uri: Uri) =
        exportBackupTo(passphrase) { documents.write(uri, it) }

    /**
     * [exportBackup] con el destino como función: un `Uri` no se construye en la JVM, así que
     * los tests entran por aquí.
     */
    internal fun exportBackupTo(passphrase: String, write: suspend (ByteArray) -> Unit) {
        viewModelScope.launch(io) {
            runCatching {
                write(backup.export(passphrase.toCharArray()))
            }.onSuccess {
                _backupMessage.value = "Copia de identidad exportada ✓"
            }.onFailure {
                _backupMessage.value = "No se pudo exportar la copia"
            }
        }
    }

    /** Lee [uri], descifra con [passphrase] y restaura identidad + contactos. */
    fun importBackup(passphrase: String, uri: Uri) =
        importBackupFrom(passphrase) { limit -> documents.read(uri, limit) }

    /**
     * [importBackup] con el origen como función, que recibe cuántos bytes leer como mucho. Por
     * aquí entran los tests (ver [exportBackupTo]).
     */
    internal fun importBackupFrom(passphrase: String, read: suspend (limit: Int) -> ByteArray) {
        viewModelScope.launch(io) {
            runCatching {
                // Un byte de más basta para saber que no es un respaldo, sin leerlo entero.
                val blob = read(MAX_BACKUP_BYTES + 1)
                require(blob.size <= MAX_BACKUP_BYTES) { "demasiado grande para ser un respaldo" }
                backup.import(passphrase.toCharArray(), blob)
            }.onSuccess { result ->
                // Antes que el PeerID, que es lo que abre el diálogo.
                _restoredWarning.value = IDENTITY_IN_CLEAR.takeUnless { result.identityWrapped }
                _restoredPeerId.value = result.peerId
            }.onFailure {
                _backupMessage.value =
                    if (it is IdentityBackup.InvalidBackup) {
                        "Passphrase incorrecta o archivo no válido"
                    } else {
                        "No se pudo importar la copia"
                    }
            }
        }
    }

    init {
        viewModelScope.launch(io) {
            loadIdentity()
            _bootstrap.value = chat.bootstrap().orEmpty()
            _lanDiscovery.value = chat.lanDiscovery()
        }
    }

    /**
     * Este ViewModel se crea al abrir la app. Si la identidad no se puede abrir, dejar pasar la
     * excepción cerraba Krypta en cada arranque, y con ella el único sitio desde el que restaurar
     * el `.krbk` (E-4 de docs/AUDITORIA-2026-12-18.md).
     */
    private fun loadIdentity() {
        runCatching {
            _myPeerId.value = chat.myPeerId()
            _identityWarning.value = IDENTITY_IN_CLEAR.takeUnless { chat.identityStorage().wrapped }
        }.onFailure { _identityWarning.value = IDENTITY_UNREADABLE }
    }

    internal companion object {
        const val IDENTITY_IN_CLEAR =
            "El almacén de claves de este móvil ha fallado y tu identidad está guardada sin " +
                "cifrar: quien copie los ficheros de Krypta podría hacerse pasar por ti. " +
                "Krypta vuelve a intentar protegerla cada vez que arranca."
        const val IDENTITY_UNREADABLE =
            "Krypta no puede abrir tu identidad, porque el almacén de claves del móvil no " +
                "responde. Reinicia el móvil y, si sigue igual, importa aquí tu copia de " +
                "seguridad (.krbk)."

        /** Tope de un `.krbk`: identidad + contactos caben de sobra; más es otro archivo. */
        const val MAX_BACKUP_BYTES = 1_000_000
    }
}
