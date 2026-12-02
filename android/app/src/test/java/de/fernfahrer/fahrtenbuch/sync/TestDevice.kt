package de.fernfahrer.fahrtenbuch.sync

import android.content.Context
import androidx.room.Room
import de.fernfahrer.fahrtenbuch.data.AppDatabase
import de.fernfahrer.fahrtenbuch.data.ExpenseRepository
import de.fernfahrer.fahrtenbuch.data.Repository
import de.fernfahrer.fahrtenbuch.data.Settings
import de.fernfahrer.fahrtenbuch.data.TrackRepository
import de.fernfahrer.fahrtenbuch.data.WorkSettings
import de.fernfahrer.fahrtenbuch.location.LocationProvider
import de.fernfahrer.fahrtenbuch.work.ReminderScheduler
import de.fernfahrer.fahrtenbuch.work.TrackingControl
import de.fernfahrer.fahrtenbuch.work.WorkController
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking

/** Ein simuliertes Gerät mit eigener Datenbank und eigenen Einstellungen für Abgleich-Tests. */
class TestDevice(context: Context, val name: String, private val server: SyncRemote, clock: () -> LocalDateTime) {
    /** false = Gerät ist offline (Abgleich schlägt fehl). */
    var online = true

    /** Zugang zur NAS mit Gerätename (wie das Feld „device“ in PocketBase). */
    val remoteForTest: SyncRemote get() = remote
    private val remote = object : SyncRemote {
        override suspend fun pull(collection: String, after: SyncCursor?, limit: Int): List<SyncRecord> {
            if (!online) throw SyncException.Unreachable()
            return server.pull(collection, after, limit)
        }

        override suspend fun push(records: List<SyncRecord>) {
            if (!online) throw SyncException.Unreachable()
            server.push(records.map { it.copy(device = name) })
        }
    }

    val db: AppDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .addCallback(AppDatabase.SYNC_CALLBACK).allowMainThreadQueries().build()
    val settings = Settings(context, "test_$name").apply {
        setWorkSettings(WorkSettings(reminderEnabled = false, reminderHours = 15, gpsEnabled = false))
    }
    val repo = Repository(db, settings.rules)
    val tracks = TrackRepository(db)
    val expenses = ExpenseRepository(db)

    /** Läuft die Streckenaufzeichnung gerade? */
    var recording = false
        private set
    val tracking = TrackingControl { running -> recording = running && settings.map.value.trackingEnabled }
    val reminders = ReminderScheduler(context, settings)
    val work = WorkController(repo, settings, reminders, LocationProvider(context), clock = clock, tracking = tracking)
    val store = RoomSyncStore(db, SettingsSyncAdapter(settings), SettingsCursorStore(settings))
    val runner = SyncRunner(store, { remote }, afterChange = { work.onRemoteChange() })

    init {
        settings.onSharedChange = { key -> runBlocking { store.markSettingChanged(key) } }
    }

    fun sync(): SyncOutcome? = runBlocking { runner.sync() }

    fun close() {
        reminders.cancel()
        db.close()
    }
}
