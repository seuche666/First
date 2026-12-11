package de.fernfahrer.fahrtenbuch.data

import android.content.Context
import de.fernfahrer.fahrtenbuch.domain.CountingRules
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Anmeldung an der eigenen NAS (gerätebezogen; das Passwort liegt verschlüsselt im [de.fernfahrer.fahrtenbuch.sync.SecretStore]). */
data class SyncAccount(val serverUrl: String, val email: String, val userId: String, val token: String)

/** Gewähltes Bluetooth-Gerät des LKW (Adresse und angezeigter Name). */
data class TruckBluetooth(val address: String, val name: String)

/** Einfache Einstellungen, gespeichert in SharedPreferences. */
class Settings(context: Context, prefsName: String = "einstellungen") {
    private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    private val _driverName = MutableStateFlow(prefs.getString(KEY_DRIVER, "").orEmpty())
    val driverName: StateFlow<String> = _driverName.asStateFlow()

    fun setDriverName(name: String) {
        val changed = name != _driverName.value
        _driverName.value = name
        prefs.edit().putString(KEY_DRIVER, name).apply()
        if (changed) sharedChanged(SHARED_NAME)
    }

    /**
     * Wird aufgerufen, wenn sich eine gemeinsame (mit dem anderen Gerät abgeglichene) Einstellung
     * ändert – Schlüssel siehe [SHARED_KEYS]. Gesetzt vom Abgleich.
     */
    @Volatile var onSharedChange: ((String) -> Unit)? = null

    private fun sharedChanged(key: String) {
        onSharedChange?.invoke(key)
    }

    /**
     * Zählregeln für Auswertung und Jahresexport (Steuer): immer die gesetzliche Regel. Die Firmenregel
     * (eintägig bis 8 Std. = halber Tag) gilt nur in der Reisekostenabrechnung
     * ([de.fernfahrer.fahrtenbuch.export.TravelReportSource.COMPANY_RULES]) und ist nicht mehr einstellbar.
     */
    val rules: StateFlow<CountingRules> = MutableStateFlow(CountingRules()).asStateFlow()

    private val _reportReminder = MutableStateFlow(prefs.getBoolean(KEY_REPORT_REMINDER, true))

    /** Benachrichtigung am 1. des Monats „Reisekostenabrechnung erstellen?“. */
    val reportReminder: StateFlow<Boolean> = _reportReminder.asStateFlow()

    fun setReportReminder(enabled: Boolean) {
        _reportReminder.value = enabled
        prefs.edit().putBoolean(KEY_REPORT_REMINDER, enabled).apply()
    }

    /** Monat (z. B. „2026-10“), für den zuletzt an die Abrechnung erinnert wurde. */
    var lastReportReminder: String?
        get() = prefs.getString(KEY_REPORT_REMINDER_LAST, null)
        set(value) = prefs.edit().putString(KEY_REPORT_REMINDER_LAST, value).apply()

    private val _work = MutableStateFlow(
        WorkSettings(
            reminderEnabled = prefs.getBoolean(KEY_REMINDER, true),
            reminderHours = prefs.getInt(KEY_REMINDER_HOURS, 15),
            gpsEnabled = prefs.getBoolean(KEY_GPS, true),
        ),
    )

    /** Erinnerung bei langer Arbeitszeit und GPS-Ländererkennung. */
    val work: StateFlow<WorkSettings> = _work.asStateFlow()

    fun setWorkSettings(value: WorkSettings) {
        val v = value.copy(reminderHours = value.reminderHours.coerceIn(MIN_HOURS, MAX_HOURS))
        val old = _work.value
        _work.value = v
        prefs.edit()
            .putBoolean(KEY_REMINDER, v.reminderEnabled)
            .putInt(KEY_REMINDER_HOURS, v.reminderHours)
            .putBoolean(KEY_GPS, v.gpsEnabled)
            .apply()
        if (old.reminderHours != v.reminderHours) sharedChanged(SHARED_REMINDER_HOURS)
        if (old.gpsEnabled != v.gpsEnabled) sharedChanged(SHARED_GPS)
    }

    private val _map = MutableStateFlow(
        MapSettings(
            trackingEnabled = prefs.getBoolean(KEY_TRACKING, true),
            showOvernights = prefs.getBoolean(KEY_SHOW_OVERNIGHTS, true),
            corridorMeters = MapSettings.validCorridor(prefs.getInt(KEY_CORRIDOR, MapSettings.DEFAULT_CORRIDOR)),
            fuelPer100Km = MapSettings.validFuel(prefs.getFloat(KEY_FUEL, MapSettings.DEFAULT_FUEL.toFloat()).toDouble()),
        ),
    )

    /** Streckenaufzeichnung und Korridorbreite der Karte. */
    val map: StateFlow<MapSettings> = _map.asStateFlow()

    fun setMapSettings(value: MapSettings) {
        val v = value.copy(
            corridorMeters = MapSettings.validCorridor(value.corridorMeters),
            fuelPer100Km = MapSettings.validFuel(value.fuelPer100Km),
        )
        val old = _map.value
        storeMap(v)
        if (old.corridorMeters != v.corridorMeters) sharedChanged(SHARED_CORRIDOR)
        if (old.showOvernights != v.showOvernights) sharedChanged(SHARED_SHOW_OVERNIGHTS)
        if (old.fuelPer100Km != v.fuelPer100Km) sharedChanged(SHARED_FUEL)
        // Immer höchstens ein Aufzeichnungsgerät: eingeschaltet → dieses Gerät ist es.
        if (old.trackingEnabled != v.trackingEnabled) {
            if (v.trackingEnabled) {
                setRecordingDevice(deviceId)
            } else if (recordingDevice == deviceId) {
                setRecordingDevice("")
            }
        }
    }

    private fun storeMap(v: MapSettings) {
        _map.value = v
        prefs.edit().putBoolean(KEY_TRACKING, v.trackingEnabled).putInt(KEY_CORRIDOR, v.corridorMeters)
            .putBoolean(KEY_SHOW_OVERNIGHTS, v.showOvernights).putFloat(KEY_FUEL, v.fuelPer100Km.toFloat()).apply()
    }

    // ---------------------------------------------------------------------------------------------
    // Abgleich mit der NAS (gerätebezogen)
    // ---------------------------------------------------------------------------------------------

    /** Zufällige Kennung dieses Geräts (bleibt bis zur Deinstallation). */
    val deviceId: String = prefs.getString(KEY_DEVICE_ID, null) ?: java.util.UUID.randomUUID().toString()
        .replace("-", "").also { prefs.edit().putString(KEY_DEVICE_ID, it).apply() }

    /** Gerät, das die Strecke aufzeichnet (gemeinsam); leer = keins festgelegt. */
    val recordingDevice: String get() = prefs.getString(KEY_RECORDING_DEVICE, "").orEmpty()

    /** Erster Abgleich: Zeichnet dieses Gerät auf, wird es das Aufzeichnungsgerät für beide. */
    fun claimRecordingIfEnabled() {
        setRecordingDevice(if (_map.value.trackingEnabled) deviceId else "")
    }

    private fun setRecordingDevice(id: String) {
        prefs.edit().putString(KEY_RECORDING_DEVICE, id).apply()
        sharedChanged(SHARED_RECORDING_DEVICE)
    }

    /**
     * Ein anderes Gerät ist Aufzeichnungsgerät geworden (vom Abgleich): hier ausschalten. Gibt true
     * zurück, wenn die Aufzeichnung hier ausgeschaltet wurde.
     */
    fun applyRecordingDevice(id: String): Boolean {
        prefs.edit().putString(KEY_RECORDING_DEVICE, id).apply()
        if (id.isNotEmpty() && id != deviceId && _map.value.trackingEnabled) {
            storeMap(_map.value.copy(trackingEnabled = false))
            return true
        }
        return false
    }

    /** Gemeinsame Einstellung vom Abgleich setzen (ohne sie erneut vorzumerken). */
    fun applyShared(key: String, value: Any?) {
        when (key) {
            SHARED_NAME -> (value as? String)?.let {
                _driverName.value = it
                prefs.edit().putString(KEY_DRIVER, it).apply()
            }
            SHARED_REMINDER_HOURS -> (value as? Number)?.toInt()?.coerceIn(MIN_HOURS, MAX_HOURS)?.let {
                _work.value = _work.value.copy(reminderHours = it)
                prefs.edit().putInt(KEY_REMINDER_HOURS, it).apply()
            }
            SHARED_GPS -> (value as? Boolean)?.let {
                _work.value = _work.value.copy(gpsEnabled = it)
                prefs.edit().putBoolean(KEY_GPS, it).apply()
            }
            SHARED_CORRIDOR -> (value as? Number)?.let { storeMap(_map.value.copy(corridorMeters = MapSettings.validCorridor(it.toInt()))) }
            SHARED_SHOW_OVERNIGHTS -> (value as? Boolean)?.let { storeMap(_map.value.copy(showOvernights = it)) }
            SHARED_FUEL -> (value as? Number)?.let { storeMap(_map.value.copy(fuelPer100Km = MapSettings.validFuel(it.toDouble()))) }
            SHARED_RECORDING_DEVICE -> (value as? String)?.let { applyRecordingDevice(it) }
        }
    }

    /** Aktueller Wert einer gemeinsamen Einstellung (für den Abgleich). */
    fun sharedValue(key: String): Any? = when (key) {
        SHARED_NAME -> _driverName.value
        SHARED_REMINDER_HOURS -> _work.value.reminderHours
        SHARED_GPS -> _work.value.gpsEnabled
        SHARED_CORRIDOR -> _map.value.corridorMeters
        SHARED_SHOW_OVERNIGHTS -> _map.value.showOvernights
        SHARED_FUEL -> _map.value.fuelPer100Km
        SHARED_RECORDING_DEVICE -> recordingDevice
        else -> null
    }

    private val _sync = MutableStateFlow(readSyncAccount())

    /** Anmeldung an der NAS; null = Abgleich nicht eingerichtet (App arbeitet nur lokal). */
    val syncAccount: StateFlow<SyncAccount?> = _sync.asStateFlow()

    private fun readSyncAccount(): SyncAccount? {
        val url = prefs.getString(KEY_SYNC_URL, null) ?: return null
        val user = prefs.getString(KEY_SYNC_USER, null) ?: return null
        return SyncAccount(url, prefs.getString(KEY_SYNC_EMAIL, "").orEmpty(), user, prefs.getString(KEY_SYNC_TOKEN, "").orEmpty())
    }

    fun setSyncAccount(account: SyncAccount?) {
        _sync.value = account
        prefs.edit().apply {
            if (account == null) {
                remove(KEY_SYNC_URL); remove(KEY_SYNC_EMAIL); remove(KEY_SYNC_USER); remove(KEY_SYNC_TOKEN)
            } else {
                putString(KEY_SYNC_URL, account.serverUrl).putString(KEY_SYNC_EMAIL, account.email)
                    .putString(KEY_SYNC_USER, account.userId).putString(KEY_SYNC_TOKEN, account.token)
            }
        }.apply()
    }

    /** Zeitpunkt (epoch ms) des letzten erfolgreichen Abgleichs; 0 = noch keiner. */
    var syncLastOk: Long
        get() = prefs.getLong(KEY_SYNC_LAST_OK, 0L)
        set(value) = prefs.edit().putLong(KEY_SYNC_LAST_OK, value).apply()

    /** Zuletzt eingegebene Server-Adresse (bleibt nach dem Abmelden zum bequemen Wiederanmelden). */
    var lastSyncServer: String
        get() = prefs.getString(KEY_SYNC_LAST_URL, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_SYNC_LAST_URL, value).apply()

    /** Lesepositionen des Abgleichs je Tabelle. */
    fun syncCursor(collection: String): String? = prefs.getString(KEY_SYNC_CURSOR + collection, null)
    fun setSyncCursor(collection: String, value: String?) {
        prefs.edit().apply { if (value == null) remove(KEY_SYNC_CURSOR + collection) else putString(KEY_SYNC_CURSOR + collection, value) }.apply()
    }

    private val _autoBackup = MutableStateFlow(
        AutoBackupSettings(
            enabled = prefs.getBoolean(KEY_AUTO_BACKUP, false),
            interval = AutoBackupSettings.Interval.entries
                .firstOrNull { it.name == prefs.getString(KEY_AUTO_BACKUP_INTERVAL, null) }
                ?: AutoBackupSettings.Interval.WEEKLY,
            keep = AutoBackupSettings.validKeep(prefs.getInt(KEY_AUTO_BACKUP_KEEP, AutoBackupSettings.DEFAULT_KEEP)),
        ),
    )

    /** Automatisches Backup (an/aus, Abstand, Anzahl). */
    val autoBackup: StateFlow<AutoBackupSettings> = _autoBackup.asStateFlow()

    fun setAutoBackup(value: AutoBackupSettings) {
        val v = value.copy(keep = AutoBackupSettings.validKeep(value.keep))
        _autoBackup.value = v
        prefs.edit().putBoolean(KEY_AUTO_BACKUP, v.enabled).putString(KEY_AUTO_BACKUP_INTERVAL, v.interval.name)
            .putInt(KEY_AUTO_BACKUP_KEEP, v.keep).apply()
    }

    private val _backupFolder = MutableStateFlow(prefs.getString(KEY_AUTO_BACKUP_FOLDER, null))

    /** Vom Nutzer gewählter Ordner (Android-Ordnerauswahl, als URI) oder null. */
    val backupFolder: StateFlow<String?> = _backupFolder.asStateFlow()

    fun setBackupFolder(uri: String?) {
        _backupFolder.value = uri
        prefs.edit().putString(KEY_AUTO_BACKUP_FOLDER, uri).apply()
    }

    private val _lastAutoBackup = MutableStateFlow(prefs.getLong(KEY_AUTO_BACKUP_LAST, 0L))

    /** Zeitpunkt (epoch ms) des letzten erfolgreichen Backups in den Ordner; 0 = noch keins. */
    val lastAutoBackup: StateFlow<Long> = _lastAutoBackup.asStateFlow()

    fun setLastAutoBackup(epochMs: Long) {
        _lastAutoBackup.value = epochMs
        prefs.edit().putLong(KEY_AUTO_BACKUP_LAST, epochMs).apply()
    }

    /**
     * Wurden die früher berechneten Übernachtungsplätze (bis Datenbank-Version 5) schon einmalig
     * als feste Plätze übernommen?
     */
    var overnightPlacesImported: Boolean
        get() = prefs.getBoolean(KEY_PLACES_IMPORTED, false)
        set(value) = prefs.edit().putBoolean(KEY_PLACES_IMPORTED, value).apply()

    private val _truckBluetooth = MutableStateFlow(readTruckBluetooth())

    /**
     * Bluetooth des LKW (nur dieses Gerät, wird nicht abgeglichen und nicht gesichert): Verbinden →
     * „Arbeit beginnen?“, Trennen → „Arbeit beenden?“. null = aus.
     */
    val truckBluetooth: StateFlow<TruckBluetooth?> = _truckBluetooth.asStateFlow()

    private fun readTruckBluetooth(): TruckBluetooth? {
        val address = prefs.getString(KEY_TRUCK_BT_ADDRESS, null)?.takeIf { it.isNotBlank() } ?: return null
        return TruckBluetooth(address, prefs.getString(KEY_TRUCK_BT_NAME, "").orEmpty())
    }

    fun setTruckBluetooth(value: TruckBluetooth?) {
        prefs.edit().putString(KEY_TRUCK_BT_ADDRESS, value?.address).putString(KEY_TRUCK_BT_NAME, value?.name).apply()
        _truckBluetooth.value = value
    }

    /** Zuletzt geöffnete Ansicht: true = Karte, false = Fahrtenbuch. */
    var lastViewMap: Boolean
        get() = prefs.getBoolean(KEY_LAST_VIEW_MAP, false)
        set(value) = prefs.edit().putBoolean(KEY_LAST_VIEW_MAP, value).apply()

    /**
     * Wurden die vorhandenen Daten schon einmal auf Meilensteine geprüft? Beim ersten Mal werden
     * bereits erreichte Meilensteine still freigeschaltet (ohne Meldungen).
     */
    var milestonesInitialized: Boolean
        get() = prefs.getBoolean(KEY_MILESTONES_INIT, false)
        set(value) = prefs.edit().putBoolean(KEY_MILESTONES_INIT, value).apply()

    /** Wurde die Erklärung zu „Standort immer erlauben“ schon gezeigt? */
    var backgroundLocationExplained: Boolean
        get() = prefs.getBoolean(KEY_BACKGROUND_EXPLAINED, false)
        set(value) = prefs.edit().putBoolean(KEY_BACKGROUND_EXPLAINED, value).apply()

    /** Wurde die Erklärung zu den Berechtigungen (Standort, Benachrichtigungen) schon gezeigt? */
    var permissionsExplained: Boolean
        get() = prefs.getBoolean(KEY_PERMISSIONS_EXPLAINED, false)
        set(value) = prefs.edit().putBoolean(KEY_PERMISSIONS_EXPLAINED, value).apply()

    /** Zeitpunkt (epoch ms), zu dem die nächste Erinnerung fällig ist, und für welche Schicht. */
    var reminderDueAt: Long
        get() = prefs.getLong(KEY_REMINDER_DUE, 0L)
        set(value) = prefs.edit().putLong(KEY_REMINDER_DUE, value).apply()
    var reminderShiftId: Long
        get() = prefs.getLong(KEY_REMINDER_SHIFT, 0L)
        set(value) = prefs.edit().putLong(KEY_REMINDER_SHIFT, value).apply()

    /** Hinweis auf eine vor dem Update angelegte Sicherung, einmal anzeigen. */
    var pendingBackupNotice: String?
        get() = prefs.getString(KEY_BACKUP_NOTICE, null)
        set(value) = prefs.edit().putString(KEY_BACKUP_NOTICE, value).apply()

    companion object {
        /** Gemeinsame Einstellungen (werden mit dem anderen Gerät abgeglichen). */
        const val SHARED_NAME = "name"
        const val SHARED_REMINDER_HOURS = "reminderHours"
        const val SHARED_GPS = "gpsCountry"
        const val SHARED_CORRIDOR = "corridorMeters"
        const val SHARED_SHOW_OVERNIGHTS = "showOvernights"
        const val SHARED_FUEL = "fuelPer100Km"
        const val SHARED_RECORDING_DEVICE = "recordingDevice"
        val SHARED_KEYS = listOf(
            SHARED_NAME, SHARED_REMINDER_HOURS, SHARED_GPS, SHARED_CORRIDOR, SHARED_SHOW_OVERNIGHTS, SHARED_FUEL,
            SHARED_RECORDING_DEVICE,
        )
        private const val KEY_DEVICE_ID = "geraet_kennung"
        private const val KEY_RECORDING_DEVICE = "aufzeichnungsgeraet"
        private const val KEY_SYNC_URL = "abgleich_server"
        private const val KEY_SYNC_LAST_URL = "abgleich_server_zuletzt"
        private const val KEY_SYNC_EMAIL = "abgleich_email"
        private const val KEY_SYNC_USER = "abgleich_konto"
        private const val KEY_SYNC_TOKEN = "abgleich_token"
        private const val KEY_SYNC_CURSOR = "abgleich_position_"
        private const val KEY_SYNC_LAST_OK = "abgleich_zuletzt"
        const val MIN_HOURS = 1
        const val MAX_HOURS = 24
        private const val KEY_DRIVER = "fahrer_name"
        private const val KEY_REPORT_REMINDER = "abrechnung_erinnerung"
        private const val KEY_REPORT_REMINDER_LAST = "abrechnung_erinnerung_monat"
        private const val KEY_REMINDER = "erinnerung_an"
        private const val KEY_REMINDER_HOURS = "erinnerung_stunden"
        private const val KEY_GPS = "gps_land"
        private const val KEY_PERMISSIONS_EXPLAINED = "berechtigungen_erklaert"
        private const val KEY_REMINDER_DUE = "erinnerung_faellig"
        private const val KEY_REMINDER_SHIFT = "erinnerung_schicht"
        private const val KEY_BACKUP_NOTICE = "hinweis_sicherung"
        private const val KEY_TRACKING = "strecke_aufzeichnen"
        private const val KEY_SHOW_OVERNIGHTS = "karte_uebernachtungen"
        private const val KEY_LAST_VIEW_MAP = "ansicht_karte"
        private const val KEY_MILESTONES_INIT = "meilensteine_geprueft"
        private const val KEY_CORRIDOR = "karte_korridor_m"
        private const val KEY_BACKGROUND_EXPLAINED = "standort_immer_erklaert"
        private const val KEY_FUEL = "verbrauch_l_100km"
        private const val KEY_AUTO_BACKUP = "auto_backup_an"
        private const val KEY_AUTO_BACKUP_INTERVAL = "auto_backup_abstand"
        private const val KEY_AUTO_BACKUP_KEEP = "auto_backup_anzahl"
        private const val KEY_AUTO_BACKUP_FOLDER = "auto_backup_ordner"
        private const val KEY_AUTO_BACKUP_LAST = "auto_backup_zuletzt"
        private const val KEY_PLACES_IMPORTED = "uebernachtungsplaetze_uebernommen"
        private const val KEY_TRUCK_BT_ADDRESS = "lkw_bluetooth_adresse"
        private const val KEY_TRUCK_BT_NAME = "lkw_bluetooth_name"
    }
}
