package chat.neto.krypta.ui

import android.net.Uri
import chat.neto.krypta.BatteryLog
import chat.neto.krypta.SettingsStore
import chat.neto.krypta.core.IdentityStorage
import chat.neto.krypta.data.crypto.KeyPrefs
import chat.neto.krypta.p2p.BackupClient
import chat.neto.krypta.p2p.BootstrapResult
import chat.neto.krypta.p2p.IdentityBackup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.Collections

/**
 * [SettingsViewModel] en la JVM con dobles (A-13 de docs/AUDITORIA-2026-09-07.md): lo que carga
 * al abrir, el nodo bootstrap, el mDNS y los avisos de la copia de seguridad.
 *
 * `Dispatchers.Main` y el dispatcher de IO que recibe el ViewModel son no confinados, así que
 * todo corre en el sitio y los tests no esperan con reloj. Un `Uri` no se construye en la JVM:
 * la copia entra por `exportBackupTo` / `importBackupFrom`, que es lo que hay debajo de las
 * funciones que reciben el `Uri` (estas solo le pasan el `Uri` a [BackupDocuments]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private val chat = FakeChatClient()
    private val backup = FakeBackup()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newVm() = SettingsViewModel(
        chat = chat,
        backup = backup,
        documents = NoDocuments,
        settings = SettingsStore(MapPrefs(), appLockEnabled = { false }),
        battery = BatteryLog(MapPrefs(), { false }, { 0L }, { error("no usado") }),
        io = UnconfinedTestDispatcher(),
    )

    // --- Al abrir ----------------------------------------------------------------------------

    @Test
    fun `al abrir carga el PeerID, el nodo guardado y el estado del mDNS`() {
        chat.bootstrapAddr = "/dns4/nodo/tcp/443/wss/p2p/12D3KooWA"
        chat.lan = true

        val vm = newVm()

        assertEquals("yo", vm.myPeerId.value)
        assertEquals("/dns4/nodo/tcp/443/wss/p2p/12D3KooWA", vm.bootstrap.value)
        assertTrue(vm.lanDiscovery.value)
        assertNull(vm.bootstrapError.value)
    }

    @Test
    fun `sin nodo guardado el campo queda vacío`() {
        val vm = newVm()
        assertEquals("", vm.bootstrap.value)
        assertFalse(vm.lanDiscovery.value)
    }

    @Test
    fun `el diagnóstico es el registro del servicio`() {
        val vm = newVm()
        chat.log.value = listOf("una línea")
        assertEquals(listOf("una línea"), vm.diagnostics.value)
    }

    // --- Identidad guardada (E-4) ------------------------------------------------------------

    @Test
    fun `con la identidad cifrada no hay aviso`() {
        assertNull(newVm().identityWarning.value)
    }

    @Test
    fun `una identidad sin cifrar se avisa`() {
        chat.storage = IdentityStorage(wrapped = false, failure = "KeyStoreException")

        val vm = newVm()

        assertEquals("yo", vm.myPeerId.value)
        assertEquals(SettingsViewModel.IDENTITY_IN_CLEAR, vm.identityWarning.value)
    }

    @Test
    fun `una identidad ilegible no cierra la app y deja importar la copia`() {
        // La excepción salía de `init`, o sea, al abrir Krypta: sin app no hay dónde importar.
        chat.identityError = IllegalStateException("la identidad está guardada pero no se puede abrir")
        chat.bootstrapAddr = "/dns4/nodo/tcp/443/wss/p2p/12D3KooWA"

        val vm = newVm()

        assertEquals(SettingsViewModel.IDENTITY_UNREADABLE, vm.identityWarning.value)
        assertEquals("", vm.myPeerId.value)
        assertEquals("el resto se carga igual", chat.bootstrapAddr, vm.bootstrap.value)
        vm.importBackupFrom("pp") { FakeBackup.BLOB }
        assertEquals("12D3KooWImportado", vm.restoredPeerId.value)
    }

    // --- Nodo bootstrap ----------------------------------------------------------------------

    @Test
    fun `un nodo válido se guarda recortado y borra el error anterior`() {
        val vm = newVm()
        chat.bootstrapResult = BootstrapResult.INVALID
        vm.setBootstrap("basura")
        assertTrue(vm.bootstrapError.value != null)

        chat.bootstrapResult = BootstrapResult.OK
        vm.setBootstrap("  /ip4/1.2.3.4/tcp/4001/p2p/12D3KooWA \n")

        assertNull(vm.bootstrapError.value)
        assertEquals("/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWA", vm.bootstrap.value)
        // Al servicio le llega tal cual: normalizar es cosa suya.
        assertEquals("  /ip4/1.2.3.4/tcp/4001/p2p/12D3KooWA \n", chat.bootstrapsSet.last())
    }

    @Test
    fun `un nodo inválido da el error con un ejemplo y no toca el campo`() {
        chat.bootstrapAddr = "/ip4/9.9.9.9/tcp/4001/p2p/12D3KooWB"
        val vm = newVm()
        chat.bootstrapResult = BootstrapResult.INVALID

        vm.setBootstrap("no-es-un-multiaddr")

        val error = vm.bootstrapError.value
        assertTrue(error, error!!.startsWith("Multiaddr inválido") && "/p2p/" in error)
        assertEquals("/ip4/9.9.9.9/tcp/4001/p2p/12D3KooWB", vm.bootstrap.value)
    }

    @Test
    fun `vaciar el campo deja solo LAN sin error`() {
        chat.bootstrapAddr = "/ip4/9.9.9.9/tcp/4001/p2p/12D3KooWB"
        val vm = newVm()
        chat.bootstrapResult = BootstrapResult.CLEARED

        vm.setBootstrap("   ")

        assertNull(vm.bootstrapError.value)
        assertEquals("", vm.bootstrap.value)
    }

    @Test
    fun `si guardar el nodo falla no se muestra como guardado`() {
        chat.bootstrapAddr = "/ip4/9.9.9.9/tcp/4001/p2p/12D3KooWB"
        val vm = newVm()
        chat.setBootstrapError = IOException("disco lleno")

        vm.setBootstrap("/ip4/1.2.3.4/tcp/4001/p2p/12D3KooWA")

        assertEquals("No se pudo guardar el nodo", vm.bootstrapError.value)
        assertEquals("/ip4/9.9.9.9/tcp/4001/p2p/12D3KooWB", vm.bootstrap.value)
    }

    // --- mDNS --------------------------------------------------------------------------------

    @Test
    fun `el interruptor del mDNS muestra lo que el servicio dice después`() {
        val vm = newVm()

        vm.setLanDiscovery(true)
        assertTrue(vm.lanDiscovery.value)

        vm.setLanDiscovery(false)
        assertFalse(vm.lanDiscovery.value)
    }

    @Test
    fun `si activar el mDNS falla el interruptor vuelve a lo real`() {
        val vm = newVm()
        chat.setLanError = IllegalStateException("sin red")

        vm.setLanDiscovery(true)

        assertFalse(vm.lanDiscovery.value)
    }

    // --- Sonda de llamadas -------------------------------------------------------------------

    @Test
    fun `la sonda mide la latencia aunque los códecs no se puedan leer`() {
        // En la JVM `MediaCodecList` no existe: la línea de códecs falla y la sonda sigue.
        val vm = newVm()

        vm.probeCallLatency()

        assertEquals(1, chat.latencyProbes)
    }

    // --- Exportar ----------------------------------------------------------------------------

    @Test
    fun `exportar escribe lo cifrado con la passphrase y lo dice`() {
        val vm = newVm()
        val written = mutableListOf<ByteArray>()

        vm.exportBackupTo("correcta caballo") { written += it }

        assertEquals("correcta caballo", backup.exportPassphrases.single())
        assertArrayEquals(FakeBackup.BLOB, written.single())
        assertEquals("Copia de identidad exportada ✓", vm.backupMessage.value)

        vm.clearBackupMessage()
        assertNull(vm.backupMessage.value)
    }

    @Test
    fun `si cifrar falla no se escribe nada y se avisa`() {
        val vm = newVm()
        backup.exportError = IllegalStateException("sin identidad")
        var wrote = false

        vm.exportBackupTo("pp") { wrote = true }

        assertFalse(wrote)
        assertEquals("No se pudo exportar la copia", vm.backupMessage.value)
    }

    @Test
    fun `si el destino no se puede escribir se avisa del fallo, no del éxito`() {
        val vm = newVm()

        vm.exportBackupTo("pp") { throw IOException("no se pudo abrir el destino") }

        assertEquals("No se pudo exportar la copia", vm.backupMessage.value)
    }

    // --- Importar ----------------------------------------------------------------------------

    @Test
    fun `importar restaura y pide reiniciar con el PeerID nuevo`() {
        val vm = newVm()
        var asked = -1

        vm.importBackupFrom("pp") { limit -> asked = limit; FakeBackup.BLOB }

        // Pide un byte más que el tope, para saber si el archivo lo pasa.
        assertEquals(SettingsViewModel.MAX_BACKUP_BYTES + 1, asked)
        assertEquals("pp", backup.importPassphrases.single())
        assertArrayEquals(FakeBackup.BLOB, backup.imported.single())
        assertEquals("12D3KooWImportado", vm.restoredPeerId.value)
        assertNull(vm.backupMessage.value)
    }

    @Test
    fun `si la importada queda sin cifrar el diálogo lo dice`() {
        val vm = newVm()

        vm.importBackupFrom("pp") { FakeBackup.BLOB }
        assertNull(vm.restoredWarning.value)

        backup.importWrapped = false
        vm.importBackupFrom("pp") { FakeBackup.BLOB }
        assertEquals(SettingsViewModel.IDENTITY_IN_CLEAR, vm.restoredWarning.value)
    }

    @Test
    fun `una passphrase incorrecta se distingue de los demás fallos`() {
        val vm = newVm()
        backup.importError = IdentityBackup.InvalidBackup("etiqueta GCM")

        vm.importBackupFrom("mala") { FakeBackup.BLOB }

        assertEquals("Passphrase incorrecta o archivo no válido", vm.backupMessage.value)
        assertNull(vm.restoredPeerId.value)
    }

    @Test
    fun `un archivo que pasa del tope no llega a descifrarse`() {
        val vm = newVm()

        vm.importBackupFrom("pp") { limit -> ByteArray(limit) }

        assertTrue(backup.imported.isEmpty())
        assertEquals("No se pudo importar la copia", vm.backupMessage.value)
        assertNull(vm.restoredPeerId.value)
    }

    @Test
    fun `un archivo justo en el tope sí se descifra`() {
        val vm = newVm()

        vm.importBackupFrom("pp") { ByteArray(SettingsViewModel.MAX_BACKUP_BYTES) }

        assertEquals(1, backup.imported.size)
        assertEquals("12D3KooWImportado", vm.restoredPeerId.value)
    }

    @Test
    fun `si el archivo no se puede leer se avisa sin tocar la identidad`() {
        val vm = newVm()

        vm.importBackupFrom("pp") { throw IOException("no se pudo leer el archivo") }

        assertTrue(backup.imported.isEmpty())
        assertEquals("No se pudo importar la copia", vm.backupMessage.value)
    }

    // --- Dobles ------------------------------------------------------------------------------

    private class FakeBackup : BackupClient {
        val exportPassphrases: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val importPassphrases: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val imported: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())
        var exportError: Throwable? = null
        var importError: Throwable? = null
        var importWrapped = true

        override suspend fun export(passphrase: CharArray): ByteArray {
            exportError?.let { throw it }
            exportPassphrases += String(passphrase)
            return BLOB
        }

        override suspend fun import(passphrase: CharArray, blob: ByteArray): BackupClient.ImportResult {
            importError?.let { throw it }
            importPassphrases += String(passphrase)
            imported += blob
            return BackupClient.ImportResult("12D3KooWImportado", contactCount = 2, identityWrapped = importWrapped)
        }

        companion object {
            val BLOB = byteArrayOf(0x4B, 0x52, 0x42, 0x4B, 1, 2, 3)
        }
    }

    private class MapPrefs : KeyPrefs {
        private val map = mutableMapOf<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
    }

    /** Los tests de la copia entran por las funciones internas: nadie debería llegar aquí. */
    private object NoDocuments : BackupDocuments {
        override suspend fun write(uri: Uri, bytes: ByteArray) = error("no usado")
        override suspend fun read(uri: Uri, limit: Int): ByteArray = error("no usado")
    }
}
