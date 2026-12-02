package de.fernfahrer.fahrtenbuch.sync

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONObject

/**
 * Ein Eintrag, wie er auf der NAS liegt: Tabelle ([collection]), Schlüssel ([key], z. B. Datum eines
 * Tages oder Kennung einer Schicht), Inhalt als JSON und ob er gelöscht wurde (Grabstein).
 * [updated] ist die Server-Zeit der letzten Änderung, [id] die Datensatz-Id in PocketBase.
 */
data class SyncRecord(
    val collection: String,
    val key: String,
    val deleted: Boolean,
    val data: JSONObject,
    val updated: String = "",
    val id: String = "",
    val device: String = "",
)

/** Noch nicht hochgeladene Änderung; [data] = null bedeutet gelöscht. */
data class PendingChange(val collection: String, val key: String, val seq: Long, val data: JSONObject?)

/** Position beim Abholen der Änderungen einer Tabelle (Server-Zeit + Id des letzten Eintrags). */
data class SyncCursor(val updated: String, val id: String)

/** Tabellen auf der NAS – in der Reihenfolge, in der sie abgeholt und hochgeladen werden. */
object SyncCollections {
    const val SETTINGS = "fb_settings"
    const val MILESTONES = "fb_milestones"
    const val EXPENSE_YEARS = "fb_expense_years"
    const val EXPENSE_RATES = "fb_expense_rates"
    const val TOURS = "fb_tours"
    const val DAYS = "fb_days"
    const val SHIFTS = "fb_shifts"
    const val PLACES = "fb_places"
    const val STAYS = "fb_stays"
    const val TRACKS = "fb_tracks"

    /**
     * Meilensteine vor den Daten (damit ein schon gefeierter Meilenstein nicht noch einmal gefeiert
     * wird), Touren vor Tagen, Plätze vor Übernachtungen, Strecken zuletzt (am größten).
     */
    val ORDER = listOf(SETTINGS, MILESTONES, EXPENSE_YEARS, EXPENSE_RATES, TOURS, DAYS, SHIFTS, PLACES, STAYS, TRACKS)

    fun rank(collection: String): Int = ORDER.indexOf(collection).let { if (it < 0) ORDER.size else it }
}

/** Vergleich und Zeitrechnung für den Abgleich. */
object SyncJson {
    /** Gleicher Inhalt (Reihenfolge der Felder egal, 5 == 5.0)? */
    fun same(a: JSONObject?, b: JSONObject?): Boolean =
        if (a == null || b == null) a == null && b == null else canonical(a) == canonical(b)

    fun canonical(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> value.keys().asSequence().sorted()
            .joinToString(",", "{", "}") { k -> JSONObject.quote(k) + ":" + canonical(value.opt(k)) }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.opt(it)) }
        is Number -> {
            val d = value.toDouble()
            if (d == Math.floor(d) && !d.isInfinite() && Math.abs(d) < 1e15) d.toLong().toString() else d.toString()
        }
        is String -> JSONObject.quote(value)
        else -> value.toString()
    }

    private val PB_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    /** PocketBase-Zeit („2026-12-02 10:00:00.123Z“) als Instant; null bei unbekanntem Format. */
    fun parseTime(text: String): Instant? = runCatching { Instant.from(PB_TIME.parse(text)) }.getOrNull()
        ?: runCatching { Instant.parse(text.replace(' ', 'T')) }.getOrNull()

    fun formatTime(instant: Instant): String = PB_TIME.format(instant)

    /** [text] minus [seconds] (für die Überlappung beim Abholen). */
    fun minusSeconds(text: String, seconds: Long): String =
        parseTime(text)?.let { formatTime(it.minusSeconds(seconds)) } ?: text
}
