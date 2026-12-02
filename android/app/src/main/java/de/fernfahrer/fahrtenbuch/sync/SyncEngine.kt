package de.fernfahrer.fahrtenbuch.sync

/** Speicher auf dem Gerät (Room) aus Sicht des Abgleichs. */
interface SyncLocal {
    /** Vorgemerkte Änderungen, älteste zuerst. */
    suspend fun pending(limit: Int): List<PendingChange>

    /** Hochgeladene Änderungen abhaken (nur, wenn sie seitdem nicht erneut geändert wurden). */
    suspend fun confirmPushed(changes: List<PendingChange>)

    /** Einträge von der NAS übernehmen (nach [SyncRules.decide]); gibt die Zahl der Änderungen zurück. */
    suspend fun apply(collection: String, records: List<SyncRecord>): Int

    /** Nach dem Abholen: Doppeltes auflösen (zwei laufende Schichten, zwei offene Touren). */
    suspend fun normalize(): Int

    fun cursor(collection: String): SyncCursor?
    fun setCursor(collection: String, cursor: SyncCursor)
}

/** Die NAS (PocketBase) aus Sicht des Abgleichs. */
interface SyncRemote {
    /** Einträge mit (updated, id) > [after], sortiert nach updated, id; höchstens [limit]. */
    suspend fun pull(collection: String, after: SyncCursor?, limit: Int): List<SyncRecord>

    /** Einträge anlegen oder ersetzen (je Tabelle + Schlüssel genau einer). */
    suspend fun push(records: List<SyncRecord>)

    /** Liegt auf der NAS schon irgendein Eintrag (auch gelöschte)? */
    suspend fun hasData(): Boolean =
        SyncCollections.ORDER.any { pull(it, null, 1).isNotEmpty() }
}

/** Zustand eines Eintrags auf dem Gerät, wenn ein Eintrag von der NAS kommt. */
data class LocalState(
    /** Aktueller Inhalt; null = gibt es auf dem Gerät nicht (mehr). */
    val current: org.json.JSONObject?,
    /** Auf dem Gerät geändert und noch nicht hochgeladen. */
    val pending: Boolean,
    /** War schon einmal mit der NAS abgeglichen. */
    val known: Boolean,
)

/** Was mit einem Eintrag von der NAS geschieht. */
enum class ApplyAction { SKIP, UPSERT, DELETE, DELETE_AND_DROP_PENDING }

/**
 * Regeln, wenn ein Eintrag von der NAS kommt:
 * - gleicher Inhalt → nichts tun
 * - auf dem Gerät nicht geändert → übernehmen (bzw. löschen, wenn Grabstein)
 * - auf beiden Seiten geändert → **letzte Änderung gewinnt** (Server-Zeit): die Änderung dieses
 *   Geräts wird gleich danach hochgeladen und ist damit die neueste
 * - Ausnahme Grabstein: Wurde ein schon abgeglichener Eintrag auf dem anderen Gerät gelöscht, bleibt
 *   er gelöscht (Gelöschtes kommt nicht zurück). Nur ein auf diesem Gerät **neu angelegter** Eintrag mit
 *   gleichem Schlüssel (z. B. ein Tag für dasselbe Datum) überlebt.
 */
object SyncRules {
    fun decide(remote: SyncRecord, local: LocalState): ApplyAction {
        if (remote.deleted) {
            if (local.current == null) return ApplyAction.SKIP
            if (!local.pending) return ApplyAction.DELETE
            return if (local.known) ApplyAction.DELETE_AND_DROP_PENDING else ApplyAction.SKIP
        }
        if (local.pending) return ApplyAction.SKIP
        if (SyncJson.same(local.current, remote.data)) return ApplyAction.SKIP
        return ApplyAction.UPSERT
    }
}

/** Ergebnis eines Abgleichs. */
data class SyncOutcome(val received: Int, val sent: Int, val failed: Int)

/**
 * Ablauf eines Abgleichs: erst alle Änderungen von der NAS abholen und übernehmen, dann Doppeltes
 * auflösen, dann die eigenen Änderungen hochladen. Jeder Schritt ist wiederholbar: Bricht der
 * Abgleich ab (kein Netz), wird beim nächsten Mal dort weitergemacht – vorgemerkte Änderungen werden
 * erst nach erfolgreichem Hochladen abgehakt, die Leseposition erst nach dem Übernehmen gespeichert.
 */
class SyncEngine(
    private val local: SyncLocal,
    private val remote: SyncRemote,
    private val pageSize: (String) -> Int = { if (it == SyncCollections.TRACKS) 100 else 500 },
    private val pushBatch: Int = 50,
) {
    suspend fun sync(): SyncOutcome {
        val received = pullAll() + local.normalize()
        val (sent, failed) = pushAll()
        return SyncOutcome(received, sent, failed)
    }

    /** Holt alle Änderungen seit dem letzten Mal (mit kurzer Überlappung) und übernimmt sie. */
    suspend fun pullAll(): Int {
        var changed = 0
        for (collection in SyncCollections.ORDER) {
            val stored = local.cursor(collection)
            // Überlappung: Einträge, die kurz vor dem letzten Abholen gespeichert, aber erst danach
            // sichtbar wurden, werden so nicht übersehen. Doppelt Geholtes ändert nichts.
            var after = stored?.let { SyncCursor(SyncJson.minusSeconds(it.updated, OVERLAP_SECONDS), "") }
            var newest = stored
            while (true) {
                val page = remote.pull(collection, after, pageSize(collection))
                if (page.isEmpty()) break
                changed += local.apply(collection, page)
                val last = page.last()
                val lastCursor = SyncCursor(last.updated, last.id)
                if (newest == null || compare(lastCursor, newest) > 0) {
                    newest = lastCursor
                    local.setCursor(collection, lastCursor)
                }
                if (page.size < pageSize(collection)) break
                after = lastCursor
            }
        }
        return changed
    }

    /** Lädt alle vorgemerkten Änderungen hoch. Gibt (hochgeladen, fehlgeschlagen) zurück. */
    suspend fun pushAll(): Pair<Int, Int> {
        var sent = 0
        val failedKeys = mutableSetOf<Pair<String, String>>()
        repeat(MAX_PUSH_ROUNDS) {
            val batch = local.pending(pushBatch + failedKeys.size)
                .filter { (it.collection to it.key) !in failedKeys }
                .sortedWith(compareBy({ SyncCollections.rank(it.collection) }, { it.seq }))
                .take(pushBatch)
            if (batch.isEmpty()) return sent to failedKeys.size
            try {
                remote.push(batch.map { it.toRecord() })
                local.confirmPushed(batch)
                sent += batch.size
            } catch (e: SyncException.Rejected) {
                // Ein einzelner Eintrag wird abgelehnt: einzeln versuchen, damit der Rest ankommt.
                for (change in batch) {
                    try {
                        remote.push(listOf(change.toRecord()))
                        local.confirmPushed(listOf(change))
                        sent++
                    } catch (single: SyncException.Rejected) {
                        failedKeys += change.collection to change.key
                    }
                }
            }
        }
        return sent to failedKeys.size
    }

    private fun PendingChange.toRecord() =
        SyncRecord(collection, key, deleted = data == null, data = data ?: org.json.JSONObject())

    private fun compare(a: SyncCursor, b: SyncCursor): Int {
        val ta = SyncJson.parseTime(a.updated)
        val tb = SyncJson.parseTime(b.updated)
        val byTime = if (ta != null && tb != null) ta.compareTo(tb) else a.updated.compareTo(b.updated)
        return if (byTime != 0) byTime else a.id.compareTo(b.id)
    }

    companion object {
        const val OVERLAP_SECONDS = 120L
        /** Höchstens so viele Runden pro Abgleich (bei laufender Aufzeichnung kommt ständig Neues). */
        const val MAX_PUSH_ROUNDS = 200
    }
}
