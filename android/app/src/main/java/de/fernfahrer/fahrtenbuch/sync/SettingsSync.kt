package de.fernfahrer.fahrtenbuch.sync

import de.fernfahrer.fahrtenbuch.data.Settings
import org.json.JSONObject

/**
 * Gemeinsame Einstellungen für den Abgleich: Name, Stunden bis zur Erinnerung, GPS-Land,
 * Kartenkorridor, Übernachtungsplätze zeigen, Dieselverbrauch und welches Gerät aufzeichnet.
 * Gerätebezogen bleiben: Aufzeichnung an/aus (folgt dem Aufzeichnungsgerät), Erinnerungen an/aus,
 * Berechtigungen, Akku, automatisches Backup.
 */
class SettingsSyncAdapter(
    private val settings: Settings,
    /** Ein anderes Gerät zeichnet jetzt auf (Aufzeichnung hier wurde ausgeschaltet). */
    private val onRecordingMoved: () -> Unit = {},
) : SharedSettingsStore {
    override fun keys(): List<String> = Settings.SHARED_KEYS

    override fun read(key: String): JSONObject? =
        settings.sharedValue(key)?.let { JSONObject().put("value", it) }

    override fun write(key: String, data: JSONObject) {
        val value = data.opt("value").takeUnless { it == JSONObject.NULL }
        if (key == Settings.SHARED_RECORDING_DEVICE) {
            if (settings.applyRecordingDevice(value as? String ?: "")) onRecordingMoved()
        } else {
            settings.applyShared(key, value)
        }
    }
}

/** Lesepositionen in den Einstellungen des Geräts. */
class SettingsCursorStore(private val settings: Settings) : CursorStore {
    override fun get(collection: String): SyncCursor? = settings.syncCursor(collection)?.let {
        SyncCursor(it.substringBefore('|'), it.substringAfter('|', ""))
    }

    override fun set(collection: String, cursor: SyncCursor?) {
        settings.setSyncCursor(collection, cursor?.let { "${it.updated}|${it.id}" })
    }
}
