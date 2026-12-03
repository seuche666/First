package de.fernfahrer.fahrtenbuch.sync

import android.content.Context
import android.util.Log
import de.fernfahrer.fahrtenbuch.data.AppDatabase
import de.fernfahrer.fahrtenbuch.data.Backup
import de.fernfahrer.fahrtenbuch.data.BackupData
import de.fernfahrer.fahrtenbuch.data.PreMigrationBackup
import de.fernfahrer.fahrtenbuch.data.Settings
import de.fernfahrer.fahrtenbuch.data.SyncAccount
import de.fernfahrer.fahrtenbuch.work.WorkController
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Abgleich mit der eigenen NAS in der App: Anmeldung, erster Abgleich, Abgleich nach Änderungen,
 * beim Öffnen, bei Netz-Rückkehr ([SyncWorker]) und live ([RealtimeListener], im Vordergrund der App
 * bzw. dauerhaft im [SyncService] auf dem Aufzeichnungsgerät). Ohne Anmeldung passiert nichts.
 */
@OptIn(FlowPreview::class)
class SyncManager(
    private val context: Context,
    db: AppDatabase,
    private val settings: Settings,
    private val work: WorkController,
    private val backupData: suspend () -> BackupData,
    private val secrets: SecretStore = KeystoreSecretStore(context),
    /** NAS-Client je Adresse (im Test mit nachgebautem Server). */
    private val clientFactory: (String) -> PocketBaseClient = { PocketBaseClient(it) },
    /** Hier laufen alle Netzwerk-, Datenbank- und Dateizugriffe – nie im Hauptthread. */
    private val io: kotlin.coroutines.CoroutineContext = Dispatchers.IO,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val store = RoomSyncStore(
        db,
        SettingsSyncAdapter(settings) { onRecordingChanged() },
        SettingsCursorStore(settings),
    )

    /** Während des Einrichtens kein automatischer Abgleich (die NAS wird nie blind überschrieben). */
    @Volatile private var setupRunning = false

    val runner = SyncRunner(store, ::remoteOrNull, afterChange = { work.onRemoteChange() })

    /** Zustand für die Anzeige. */
    val state: StateFlow<SyncState> = runner.state

    /** Zahl der noch nicht hochgeladenen Änderungen. */
    val pendingCount: Flow<Int> = db.syncDao().observePendingCount()

    val account: StateFlow<SyncAccount?> = settings.syncAccount

    /** Nach dem Ersetzen der Daten durch die der NAS (Meilensteine still nachziehen). */
    @Volatile var onReplacedFromNas: (() -> Unit)? = null

    private var appLive: Job? = null
    private var soon: Job? = null

    private var watching: Job? = null

    /** Beim Start der App. Ohne Anmeldung passiert nichts (App wie bisher, nur lokal). */
    fun start() {
        settings.onSharedChange = { key -> scope.launch { store.markSettingChanged(key) } }
        runner.reset(settings.syncLastOk)
        scope.launch {
            runner.state.collect { if (it is SyncState.Ok) settings.syncLastOk = it.atMillis }
        }
        if (account.value != null) {
            watchChanges()
            SyncWorker.schedulePeriodic(context, true)
            SyncService.update(context, settings)
        }
    }

    /** Nach jeder Änderung (kurz gesammelt) abgleichen. */
    private fun watchChanges() {
        if (watching?.isActive == true) return
        watching = scope.launch {
            pendingCount.debounce(CHANGE_DELAY_MS).collect { n -> if (n > 0 && account.value != null) syncSoon() }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Zugang zur NAS
    // ---------------------------------------------------------------------------------------------

    private var cachedClient: Pair<String, PocketBaseClient>? = null

    @Synchronized
    private fun client(url: String): PocketBaseClient {
        cachedClient?.let { (u, c) -> if (u == url) return c }
        return clientFactory(url).also { cachedClient = url to it }
    }

    private val auth = object : AuthSession {
        override val userId: String get() = account.value?.userId.orEmpty()
        override val token: String get() = account.value?.token.orEmpty()

        override suspend fun renew(): String {
            val acc = account.value ?: throw SyncException.NotLoggedIn()
            val c = client(acc.serverUrl)
            val login = c.refresh(acc.token)
                ?: c.login(acc.email, secrets.password() ?: throw SyncException.LoginFailed("Anmeldung abgelaufen – bitte neu anmelden."))
            settings.setSyncAccount(acc.copy(token = login.token))
            return login.token
        }
    }

    private fun remoteOrNull(): SyncRemote? {
        if (setupRunning) return null
        val acc = account.value ?: return null
        return PocketBaseRemote(client(acc.serverUrl), auth, settings.deviceId)
    }

    // ---------------------------------------------------------------------------------------------
    // Abgleichen
    // ---------------------------------------------------------------------------------------------

    /** Jetzt abgleichen (Knopf, Öffnen der App). Klappt es nicht, wird bei Netz-Rückkehr nachgeholt. */
    suspend fun syncNow(): SyncState = withContext(io) {
        if (account.value == null) return@withContext runner.state.value
        runner.sync()
        val s = runner.state.value
        if (s is SyncState.Failed) SyncWorker.enqueueRetry(context)
        s
    }

    /** Bald abgleichen (mehrere Auslöser kurz hintereinander werden zusammengefasst). */
    fun syncSoon(delayMs: Long = 500) {
        soon?.cancel()
        soon = scope.launch {
            delay(delayMs)
            syncNow()
        }
    }

    /** App sichtbar: abgleichen und – falls nicht schon der Dienst des Aufzeichnungsgeräts lauscht – live verbinden. */
    fun setAppVisible(visible: Boolean) {
        if (!visible) {
            appLive?.cancel()
            appLive = null
            return
        }
        if (account.value == null) return
        syncSoon(0)
        if (appLive?.isActive != true && !SyncService.shouldRun(settings)) {
            appLive = scope.launch { runLive() }
        }
    }

    /** Live-Verbindung halten, bis die Coroutine beendet wird. */
    suspend fun runLive() {
        val acc = account.value ?: return
        RealtimeListener(
            client(acc.serverUrl),
            token = { account.value?.token.orEmpty() },
            onConnected = { syncSoon(0) },
            onChange = { _, device -> if (device != settings.deviceId) syncSoon(LIVE_DELAY_MS) },
            onError = { Log.i(TAG, "Live-Verbindung unterbrochen: ${it.message}") },
        ).run()
    }

    private fun onRecordingChanged() {
        scope.launch {
            work.syncTracking()
            SyncService.update(context, settings)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Einrichten
    // ---------------------------------------------------------------------------------------------

    /** Angemeldet, aber erster Abgleich noch nicht bestätigt. */
    private class PendingLogin(val url: String, val email: String, val password: String, val login: PocketBaseClient.Login)

    @Volatile private var pending: PendingLogin? = null

    /** „Testen“: Läuft unter der Adresse die Fahrtenbuch-PocketBase? Gibt die vereinheitlichte Adresse zurück. */
    suspend fun testServer(input: String): String = withContext(io) {
        val url = TailscaleGuard.normalizeAddress(input) ?: throw SyncException.BadAddress()
        client(url).check()
        url
    }

    /**
     * Anmelden und herausfinden, wie der erste Abgleich läuft. Noch wird nichts geändert; bei
     * [SyncSetup.Plan.ASK_REPLACE] muss der Nutzer zuerst bestätigen ([finishSetup]).
     */
    suspend fun beginSetup(input: String, email: String, password: String): SyncSetup.Plan = withContext(io) {
        val url = testServer(input)
        val c = client(url)
        val login = c.login(email.trim(), password)
        pending = PendingLogin(url, email.trim(), password, login)
        val probe = PocketBaseRemote(c, object : AuthSession {
            override val userId = login.userId
            override val token = login.token
            override suspend fun renew() = throw SyncException.LoginFailed()
        }, settings.deviceId)
        SyncSetup(store, settings, ::backupBeforeSync).plan(probe)
    }

    fun cancelSetup() {
        pending = null
    }

    /** Erster Abgleich nach Bestätigung. Gibt eine Meldung für die Anzeige zurück. */
    suspend fun finishSetup(plan: SyncSetup.Plan): String = withContext(io) {
        val p = pending ?: throw SyncException.NotLoggedIn()
        val setup = SyncSetup(store, settings, ::backupBeforeSync)
        setupRunning = true
        val backupFile = try {
            when (plan) {
                SyncSetup.Plan.UPLOAD_ALL -> setup.uploadAll()
                SyncSetup.Plan.DOWNLOAD, SyncSetup.Plan.ASK_REPLACE -> setup.replaceWithRemote().also {
                    onReplacedFromNas?.invoke()
                }
            }
        } finally {
            setupRunning = false
        }
        secrets.savePassword(p.password)
        settings.lastSyncServer = p.url
        settings.setSyncAccount(SyncAccount(p.url, p.email, p.login.userId, p.login.token))
        pending = null
        watchChanges()
        runner.sync()
        work.onReminderSettingsChanged()
        work.syncTracking()
        de.fernfahrer.fahrtenbuch.work.ReportReminder.schedule(
            context, settings.reportReminder.value, androidx.work.ExistingWorkPolicy.REPLACE,
        )
        SyncWorker.schedulePeriodic(context, true)
        SyncService.update(context, settings)
        val result = when (val s = runner.state.value) {
            is SyncState.Failed -> "Angemeldet, aber der erste Abgleich ist noch nicht fertig: ${s.message}"
            else -> if (plan == SyncSetup.Plan.UPLOAD_ALL) "Abgleich eingerichtet – deine Daten liegen jetzt auch auf der NAS."
            else "Abgleich eingerichtet – die Daten von der NAS sind jetzt auf diesem Gerät."
        }
        if (backupFile != null) "$result Vorher gesichert: $backupFile" else result
    }

    /** Abmelden: Die Daten bleiben auf dem Gerät, die App arbeitet wieder nur lokal. */
    fun logout() {
        appLive?.cancel()
        watching?.cancel()
        settings.setSyncAccount(null)
        secrets.clear()
        scope.launch { store.forgetServer() }
        SyncWorker.schedulePeriodic(context, false)
        SyncService.update(context, settings)
        runner.reset()
    }

    /** Sicherung (JSON) vor dem ersten Abgleich: im App-Speicher und unter Download/Fahrtenbuch. */
    private suspend fun backupBeforeSync(reason: String): String? {
        val json = Backup.toJson(backupData()).toByteArray()
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"))
        val name = "Fahrtenbuch_Sicherung_${reason}_$stamp.json"
        val dir = File(File(context.filesDir, PreMigrationBackup.DIR_NAME), "abgleich").apply { mkdirs() }
        File(dir, name).writeBytes(json)
        val public = try {
            PreMigrationBackup.DownloadsWriter.write(context, name, json)
        } catch (e: Exception) {
            Log.w(TAG, "Sicherung in Download nicht möglich", e)
            null
        }
        return public ?: "App-Speicher ($name)"
    }

    companion object {
        private const val TAG = "SyncManager"
        const val CHANGE_DELAY_MS = 3_000L
        const val LIVE_DELAY_MS = 1_000L
    }
}
