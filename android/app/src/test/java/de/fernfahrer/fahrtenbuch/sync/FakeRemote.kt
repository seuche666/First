package de.fernfahrer.fahrtenbuch.sync

import java.time.Instant

/**
 * Nachgebaute NAS im Speicher: speichert je Tabelle + Schlüssel genau einen Eintrag mit Server-Zeit
 * (jede Änderung eine Millisekunde später), wie PocketBase mit der festen Datensatz-Id.
 */
class FakeRemote(private val userId: String = "user1") : SyncRemote {
    private val records = linkedMapOf<Pair<String, String>, SyncRecord>()
    private var clock = Instant.parse("2026-12-01T08:00:00Z")

    /** Nächster Aufruf von push/pull schlägt fehl (Netz weg). */
    var failNext = 0
    /** Wird nach jedem erfolgreichen Hochladen aufgerufen (wie die Live-Verbindung). */
    var onChange: (suspend (List<SyncRecord>) -> Unit)? = null

    val all: List<SyncRecord> get() = records.values.toList()
    fun get(collection: String, key: String) = records[collection to key]
    fun live(collection: String) = records.values.filter { it.collection == collection && !it.deleted }

    override suspend fun pull(collection: String, after: SyncCursor?, limit: Int): List<SyncRecord> {
        failIfWanted()
        return records.values.filter { it.collection == collection }
            .filter { r ->
                if (after == null) true else {
                    val t = SyncJson.parseTime(r.updated)!!
                    val a = SyncJson.parseTime(after.updated)!!
                    if (after.id.isEmpty()) !t.isBefore(a) else t.isAfter(a) || (t == a && r.id > after.id)
                }
            }
            .sortedWith(compareBy({ SyncJson.parseTime(it.updated) }, { it.id }))
            .take(limit)
    }

    override suspend fun push(records: List<SyncRecord>) {
        failIfWanted()
        val stored = records.map { r ->
            clock = clock.plusMillis(1)
            r.copy(
                data = if (r.deleted) org.json.JSONObject() else org.json.JSONObject(r.data.toString()),
                updated = SyncJson.formatTime(clock),
                id = PocketBaseClient.recordId(userId, r.collection, r.key),
                device = r.device,
            ).also { this.records[r.collection to r.key] = it }
        }
        onChange?.invoke(stored)
    }

    private fun failIfWanted() {
        if (failNext > 0) {
            failNext--
            throw SyncException.Unreachable()
        }
    }
}
