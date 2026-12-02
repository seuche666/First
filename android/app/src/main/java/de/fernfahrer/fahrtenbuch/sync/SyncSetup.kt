package de.fernfahrer.fahrtenbuch.sync

import de.fernfahrer.fahrtenbuch.data.Settings

/**
 * Erster Abgleich nach dem Anmelden:
 * - NAS leer → dieses Gerät sichert und lädt alles hoch ([uploadAll]); zeichnet es auf, wird es das
 *   Aufzeichnungsgerät, und seine Erinnerungen gehen aus (sie kommen auf dem Handy).
 * - NAS hat Daten → Daten dieses Geräts werden durch die der NAS ersetzt ([replaceWithRemote]); hat
 *   das Gerät eigene Daten, wird vorher gefragt und gesichert. Die NAS wird nie blind überschrieben.
 */
class SyncSetup(
    private val store: RoomSyncStore,
    private val settings: Settings,
    /** Sicherung (JSON) anlegen; gibt den Dateinamen zurück. Wirft bei Fehler – dann wird abgebrochen. */
    private val backup: suspend (reason: String) -> String?,
) {
    enum class Plan {
        /** NAS leer: alles hochladen. */
        UPLOAD_ALL,
        /** NAS hat Daten, Gerät ist leer: einfach holen. */
        DOWNLOAD,
        /** NAS hat Daten, Gerät auch: fragen, ob die Daten hier ersetzt werden sollen. */
        ASK_REPLACE,
    }

    suspend fun plan(remote: SyncRemote): Plan = when {
        !remote.hasData() -> Plan.UPLOAD_ALL
        store.hasOwnData() -> Plan.ASK_REPLACE
        else -> Plan.DOWNLOAD
    }

    /** Gibt den Namen der angelegten Sicherung zurück (null = nichts zu sichern). */
    suspend fun uploadAll(): String? {
        val file = if (store.hasOwnData()) backup("vor-erstem-Abgleich") else null
        settings.claimRecordingIfEnabled()
        if (settings.map.value.trackingEnabled) {
            settings.setWorkSettings(settings.work.value.copy(reminderEnabled = false))
            settings.setReportReminder(false)
        }
        store.queueEverything()
        return file
    }

    /** Gibt den Namen der angelegten Sicherung zurück (null = nichts zu sichern). */
    suspend fun replaceWithRemote(): String? {
        val file = if (store.hasOwnData()) backup("vor-Ersetzen-durch-NAS") else null
        store.clearForReplace()
        return file
    }
}
