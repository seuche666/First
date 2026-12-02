package de.fernfahrer.fahrtenbuch.sync

import androidx.room.withTransaction
import de.fernfahrer.fahrtenbuch.data.AppDatabase
import de.fernfahrer.fahrtenbuch.data.OvernightPlaceEntity
import de.fernfahrer.fahrtenbuch.data.SyncIdEntity
import de.fernfahrer.fahrtenbuch.data.SyncKnownEntity
import de.fernfahrer.fahrtenbuch.data.SyncSchema
import de.fernfahrer.fahrtenbuch.data.TourEntity
import java.time.LocalDate
import org.json.JSONObject

/** Gemeinsame Einstellungen (Name, Verbrauch …), die abgeglichen werden. */
interface SharedSettingsStore {
    fun keys(): List<String>

    /** Wert als `{"value": …}`; null = nicht gesetzt. */
    fun read(key: String): JSONObject?

    /** Wert von der NAS übernehmen (ohne ihn erneut vorzumerken). */
    fun write(key: String, data: JSONObject)
}

/** Lesepositionen je Tabelle (gerätebezogen, z. B. in SharedPreferences). */
interface CursorStore {
    fun get(collection: String): SyncCursor?
    fun set(collection: String, cursor: SyncCursor?)
}

/**
 * Verbindet den Abgleich mit der Room-Datenbank: liest vorgemerkte Änderungen, übernimmt Einträge
 * von der NAS (ohne sie erneut vorzumerken) und löst Doppeltes auf.
 */
class RoomSyncStore(
    private val db: AppDatabase,
    private val settings: SharedSettingsStore,
    private val cursors: CursorStore,
) : SyncLocal {
    private val sync = db.syncDao()
    private val dao = db.dao()
    private val stops = db.stopDao()
    private val trackDao = db.trackDao()
    private val expenses = db.expenseDao()

    /** Eine Tabelle aus Sicht des Abgleichs. */
    private abstract inner class Table(val tbl: String, val collection: String) {
        abstract suspend fun read(key: String): JSONObject?
        abstract suspend fun write(key: String, data: JSONObject)
        abstract suspend fun remove(key: String)
        abstract suspend fun keys(): List<String>
    }

    /** Tabelle mit fortlaufender Id; Schlüssel = Kennung aus `sync_ids`. */
    private abstract inner class UuidTable<T>(tbl: String, collection: String) : Table(tbl, collection) {
        abstract suspend fun get(id: Long): T?
        abstract fun toJson(row: T): JSONObject
        abstract suspend fun insert(data: JSONObject): Long
        abstract suspend fun update(id: Long, data: JSONObject)
        abstract suspend fun delete(id: Long)
        abstract suspend fun allIds(): List<Long>

        override suspend fun read(key: String): JSONObject? =
            sync.localIdOf(tbl, key)?.let { get(it) }?.let(::toJson)

        override suspend fun write(key: String, data: JSONObject) {
            val id = sync.localIdOf(tbl, key)
            if (id != null && get(id) != null) {
                update(id, data)
            } else {
                val newId = insert(data)
                sync.putId(SyncIdEntity(tbl, newId, key))
            }
        }

        override suspend fun remove(key: String) {
            sync.localIdOf(tbl, key)?.let { delete(it) }
        }

        override suspend fun keys(): List<String> {
            val ids = allIds().toSet()
            return sync.idsOf(tbl).filter { it.localId in ids }.map { it.syncId }
        }
    }

    private val tours = object : UuidTable<TourEntity>("tours", SyncCollections.TOURS) {
        override suspend fun get(id: Long) = dao.getTour(id)
        override fun toJson(row: TourEntity) = SyncMapping.tour(row)
        override suspend fun insert(data: JSONObject) = dao.insertTour(SyncMapping.tour(data, 0))
        override suspend fun update(id: Long, data: JSONObject) = dao.updateTour(SyncMapping.tour(data, id))
        override suspend fun delete(id: Long) = dao.deleteTour(id)
        override suspend fun allIds() = dao.getAllTours().map { it.id }
    }

    private val shifts = object : UuidTable<de.fernfahrer.fahrtenbuch.data.WorkShiftEntity>("work_shifts", SyncCollections.SHIFTS) {
        override suspend fun get(id: Long) = dao.getShift(id)
        override fun toJson(row: de.fernfahrer.fahrtenbuch.data.WorkShiftEntity) = SyncMapping.shift(row)
        override suspend fun insert(data: JSONObject) = dao.insertShift(SyncMapping.shift(data, 0))
        override suspend fun update(id: Long, data: JSONObject) = dao.updateShift(SyncMapping.shift(data, id))
        override suspend fun delete(id: Long) = dao.deleteShift(id)
        override suspend fun allIds() = dao.getAllShifts().map { it.id }
    }

    private val tracks = object : UuidTable<de.fernfahrer.fahrtenbuch.data.TrackChunkEntity>("track_chunks", SyncCollections.TRACKS) {
        override suspend fun get(id: Long) = trackDao.getChunks(listOf(id)).firstOrNull()
        override fun toJson(row: de.fernfahrer.fahrtenbuch.data.TrackChunkEntity) = SyncMapping.track(row)
        override suspend fun insert(data: JSONObject) = trackDao.insert(SyncMapping.track(data, 0))
        override suspend fun update(id: Long, data: JSONObject) {
            trackDao.update(SyncMapping.track(data, id))
        }
        override suspend fun delete(id: Long) = trackDao.deleteById(id)
        override suspend fun allIds() = trackDao.allIds()
    }

    private val places = object : UuidTable<OvernightPlaceEntity>("overnight_places", SyncCollections.PLACES) {
        override suspend fun get(id: Long) = stops.getPlace(id)
        override fun toJson(row: OvernightPlaceEntity) = SyncMapping.place(row)
        override suspend fun insert(data: JSONObject) = stops.insertPlace(SyncMapping.place(data, 0))
        override suspend fun update(id: Long, data: JSONObject) = stops.updatePlace(SyncMapping.place(data, id))
        override suspend fun delete(id: Long) = stops.deletePlace(id)
        override suspend fun allIds() = stops.getAllPlaces().map { it.id }
    }

    private val stays = object : UuidTable<de.fernfahrer.fahrtenbuch.data.OvernightStayEntity>("overnight_stays", SyncCollections.STAYS) {
        override suspend fun get(id: Long) = stops.getStay(id)
        override fun toJson(row: de.fernfahrer.fahrtenbuch.data.OvernightStayEntity): JSONObject =
            throw UnsupportedOperationException()

        override suspend fun read(key: String): JSONObject? {
            val stay = sync.localIdOf(tbl, key)?.let { stops.getStay(it) } ?: return null
            val placeKey = sync.syncIdOf(places.tbl, stay.placeId) ?: return null
            return SyncMapping.stay(stay, placeKey)
        }

        override suspend fun insert(data: JSONObject) =
            stops.insertStay(SyncMapping.stay(data, 0, placeFor(data)))

        override suspend fun update(id: Long, data: JSONObject) {
            stops.updateStay(SyncMapping.stay(data, id, placeFor(data)))
        }

        override suspend fun delete(id: Long) = stops.deleteStay(id)
        override suspend fun allIds() = stops.getAllStays().map { it.id }

        /** Platz der Übernachtung; fehlt er (noch), wird ein vorläufiger angelegt. */
        private suspend fun placeFor(data: JSONObject): Long {
            val key = data.getString("place")
            sync.localIdOf(places.tbl, key)?.let { if (stops.getPlace(it) != null) return it }
            val id = stops.insertPlace(OvernightPlaceEntity(latE5 = data.getInt("latE5"), lonE5 = data.getInt("lonE5")))
            sync.putId(SyncIdEntity(places.tbl, id, key))
            return id
        }
    }

    private val days = object : Table("days", SyncCollections.DAYS) {
        override suspend fun read(key: String): JSONObject? {
            val day = dao.getDayByDate(LocalDate.parse(key)) ?: return null
            val tourKey = day.tourId?.let { sync.syncIdOf(tours.tbl, it) }
            return SyncMapping.day(day, tourKey)
        }

        override suspend fun write(key: String, data: JSONObject) {
            val date = LocalDate.parse(key)
            val existing = dao.getDayByDate(date)
            val tourId = data.optString("tour").takeIf { data.has("tour") && !data.isNull("tour") && it.isNotEmpty() }
                ?.let { tourFor(it) }
            val day = SyncMapping.day(data, date, existing?.id ?: 0, tourId)
            if (existing != null) dao.updateDay(day) else dao.insertDay(day)
        }

        override suspend fun remove(key: String) {
            dao.getDayByDate(LocalDate.parse(key))?.let { dao.deleteDay(it) }
        }

        override suspend fun keys() = dao.getAllDays().map { it.date.toString() }

        /** Tour eines Tages; fehlt sie (noch), wird eine vorläufige angelegt. */
        private suspend fun tourFor(key: String): Long {
            sync.localIdOf(tours.tbl, key)?.let { if (dao.getTour(it) != null) return it }
            val id = dao.insertTour(TourEntity(ended = true))
            sync.putId(SyncIdEntity(tours.tbl, id, key))
            return id
        }
    }

    private val expenseYears = object : Table("expense_years", SyncCollections.EXPENSE_YEARS) {
        override suspend fun read(key: String) = expenses.getYear(key.toInt())?.let(SyncMapping::expenseYear)
        override suspend fun write(key: String, data: JSONObject) = expenses.upsertYear(SyncMapping.expenseYear(data, key.toInt()))
        override suspend fun remove(key: String) = expenses.deleteYear(key.toInt())
        override suspend fun keys() = expenses.getAllYears().map { it.year.toString() }
    }

    private val expenseRates = object : Table("expense_rates", SyncCollections.EXPENSE_RATES) {
        private fun split(key: String) = key.substringBefore(':').toInt() to key.substringAfter(':')
        override suspend fun read(key: String): JSONObject? {
            val (year, code) = split(key)
            return expenses.getRates(year).firstOrNull { it.countryCode == code }?.let(SyncMapping::expenseRate)
        }
        override suspend fun write(key: String, data: JSONObject) {
            val (year, code) = split(key)
            expenses.upsertRate(SyncMapping.expenseRate(data, year, code))
        }
        override suspend fun remove(key: String) {
            val (year, code) = split(key)
            expenses.deleteRate(year, code)
        }
        override suspend fun keys() = expenses.getAllRates().map { SyncMapping.rateKey(it.year, it.countryCode) }
    }

    private val milestones = object : Table("milestones", SyncCollections.MILESTONES) {
        override suspend fun read(key: String) = stops.getMilestone(key)?.let(SyncMapping::milestone)
        override suspend fun write(key: String, data: JSONObject) = stops.upsertMilestone(SyncMapping.milestone(data, key))
        override suspend fun remove(key: String) = stops.deleteMilestone(key)
        override suspend fun keys() = stops.getAllMilestones().map { it.id }
    }

    private val sharedSettings = object : Table(SETTINGS_TBL, SyncCollections.SETTINGS) {
        override suspend fun read(key: String) = settings.read(key)
        override suspend fun write(key: String, data: JSONObject) = settings.write(key, data)
        override suspend fun remove(key: String) = Unit
        override suspend fun keys() = settings.keys().filter { settings.read(it) != null }
    }

    private val tables: List<Table> = listOf(
        sharedSettings, milestones, expenseYears, expenseRates, tours, days, shifts, places, stays, tracks,
    )
    private val byTbl = tables.associateBy { it.tbl }
    private val byCollection = tables.associateBy { it.collection }

    override suspend fun pending(limit: Int): List<PendingChange> = db.withTransaction {
        sync.pending(limit).mapNotNull { p ->
            val table = byTbl[p.tbl] ?: return@mapNotNull null
            PendingChange(table.collection, p.key, p.seq, table.read(p.key))
        }
    }

    override suspend fun confirmPushed(changes: List<PendingChange>) = db.withTransaction {
        for (c in changes) {
            val tbl = byCollection.getValue(c.collection).tbl
            sync.removePending(tbl, c.key, c.seq)
        }
        sync.addKnown(changes.map { SyncKnownEntity(byCollection.getValue(it.collection).tbl, it.key) })
    }

    override suspend fun apply(collection: String, records: List<SyncRecord>): Int {
        val table = byCollection[collection] ?: return 0
        var changed = 0
        db.withTransaction {
            sync.beginApplying()
            try {
                for (r in records) {
                    val state = LocalState(
                        current = table.read(r.key),
                        pending = sync.pendingSeq(table.tbl, r.key) != null,
                        known = sync.isKnown(table.tbl, r.key) > 0,
                    )
                    when (SyncRules.decide(r, state)) {
                        ApplyAction.SKIP -> Unit
                        ApplyAction.UPSERT -> { table.write(r.key, r.data); changed++ }
                        ApplyAction.DELETE -> { table.remove(r.key); changed++ }
                        ApplyAction.DELETE_AND_DROP_PENDING -> {
                            table.remove(r.key)
                            sync.dropPending(table.tbl, r.key)
                            changed++
                        }
                    }
                }
                sync.addKnown(records.map { SyncKnownEntity(table.tbl, it.key) })
            } finally {
                sync.endApplying()
            }
        }
        return changed
    }

    /**
     * Doppeltes nach dem Abholen auflösen (beide Geräte waren offline):
     * - mehrere laufende Arbeitszeiten → die mit dem **früheren Beginn** bleibt; fehlende Start-km
     *   werden von der anderen übernommen, die andere wird gelöscht
     * - mehrere offene Touren → die mit dem frühesten Tag bleibt, die Tage der anderen kommen dazu
     * Beide Geräte entscheiden gleich (Reihenfolge nach Beginn, dann Kennung). Die Änderungen werden
     * wie normale Änderungen hochgeladen.
     */
    override suspend fun normalize(): Int = db.withTransaction {
        var changes = 0
        val running = dao.getAllShifts().filter { it.running }
        if (running.size > 1) {
            val keyed = running.map { it to (sync.syncIdOf(shifts.tbl, it.id) ?: "") }
            val sorted = keyed.sortedWith(
                compareBy({ it.first.startDate }, { it.first.startMinute ?: Int.MAX_VALUE }, { it.second }),
            )
            var keep = sorted.first().first
            for ((other, _) in sorted.drop(1)) {
                if (keep.kmStart == null && other.kmStart != null) keep = keep.copy(kmStart = other.kmStart)
                dao.deleteShift(other.id)
                changes++
            }
            dao.updateShift(keep)
        }
        val open = dao.getAllTours().filter { !it.ended }
        if (open.size > 1) {
            val keyed = open.map { t ->
                Triple(t, dao.getDaysOfTour(t.id).minOfOrNull { it.date } ?: LocalDate.MAX, sync.syncIdOf(tours.tbl, t.id) ?: "")
            }
            val sorted = keyed.sortedWith(compareBy({ it.second }, { it.third }))
            val keep = sorted.first().first
            for ((other, _, _) in sorted.drop(1)) {
                for (day in dao.getDaysOfTour(other.id)) dao.updateDay(day.copy(tourId = keep.id))
                dao.deleteTour(other.id)
                changes++
            }
        }
        changes
    }

    override fun cursor(collection: String) = cursors.get(collection)
    override fun setCursor(collection: String, cursor: SyncCursor) = cursors.set(collection, cursor)

    // ---------------------------------------------------------------------------------------------
    // Erster Abgleich, Abmelden
    // ---------------------------------------------------------------------------------------------

    /** Zahl der noch nicht hochgeladenen Änderungen. */
    suspend fun pendingCount(): Int = sync.pendingCount()

    /** Eine geänderte gemeinsame Einstellung vormerken. */
    suspend fun markSettingChanged(key: String) = sync.markPending(SETTINGS_TBL, key)

    /** Gibt es auf dem Gerät eigene Daten (mehr als die automatisch angelegte leere Spesentabelle)? */
    suspend fun hasOwnData(): Boolean =
        dao.getAllDays().isNotEmpty() || dao.getAllShifts().isNotEmpty() || trackDao.count() > 0 ||
            stops.countPlaces() > 0 || expenses.getAllRates().isNotEmpty() ||
            expenses.getAllYears().any { it.overnightCents != null }

    /**
     * Erster Abgleich mit leerer NAS: alles auf dem Gerät zum Hochladen vormerken (statt nur der
     * Änderungen seit dem Update).
     */
    suspend fun queueEverything() = db.withTransaction {
        sync.clearPending()
        sync.clearKnown()
        db.openHelper.writableDatabase.let { SyncSchema.assignMissingIds(it) }
        for (table in tables) for (key in table.keys()) sync.markPending(table.tbl, key)
        SyncCollections.ORDER.forEach { cursors.set(it, null) }
    }

    /**
     * Daten auf diesem Gerät durch die der NAS ersetzen (vorher wurde gesichert): alles löschen,
     * ohne Grabsteine vorzumerken, Lesepositionen zurücksetzen. Danach holt der Abgleich alles neu.
     * Alte Standorte (bis Version 5) bleiben, sie werden nicht abgeglichen.
     */
    suspend fun clearForReplace() = db.withTransaction {
        sync.beginApplying()
        try {
            db.trackDao().deleteAll()
            stops.deleteAllStays()
            stops.deleteAllPlaces()
            stops.deleteAllMilestones()
            dao.deleteAllShifts()
            dao.deleteAllDays()
            dao.deleteAllTours()
            expenses.deleteAllRates()
            expenses.deleteAllYears()
        } finally {
            sync.endApplying()
        }
        sync.clearPending()
        sync.clearKnown()
        SyncCollections.ORDER.forEach { cursors.set(it, null) }
    }

    /** Abmelden: Lesepositionen vergessen (vorgemerkte Änderungen bleiben erhalten). */
    suspend fun forgetServer() {
        sync.clearKnown()
        SyncCollections.ORDER.forEach { cursors.set(it, null) }
    }

    companion object {
        const val SETTINGS_TBL = "settings"
    }
}
