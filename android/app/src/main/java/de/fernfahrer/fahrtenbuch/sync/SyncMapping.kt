package de.fernfahrer.fahrtenbuch.sync

import de.fernfahrer.fahrtenbuch.data.DayEntity
import de.fernfahrer.fahrtenbuch.data.ExpenseRateEntity
import de.fernfahrer.fahrtenbuch.data.ExpenseYearEntity
import de.fernfahrer.fahrtenbuch.data.MilestoneEntity
import de.fernfahrer.fahrtenbuch.data.OvernightPlaceEntity
import de.fernfahrer.fahrtenbuch.data.OvernightStayEntity
import de.fernfahrer.fahrtenbuch.data.TourEntity
import de.fernfahrer.fahrtenbuch.data.TrackChunkEntity
import de.fernfahrer.fahrtenbuch.data.TrackChunks
import de.fernfahrer.fahrtenbuch.data.WorkShiftEntity
import de.fernfahrer.fahrtenbuch.domain.DayType
import java.time.LocalDate
import java.util.Base64
import org.json.JSONObject

/**
 * Inhalt der Einträge auf der NAS (Feld `data`). Verweise auf andere Einträge stehen als Schlüssel
 * darin (`tour`, `place`), nie als Room-Id – die Ids sind auf jedem Gerät anders.
 */
object SyncMapping {
    fun tour(t: TourEntity): JSONObject = JSONObject().put("ended", t.ended)

    fun tour(o: JSONObject, id: Long): TourEntity = TourEntity(id = id, ended = o.optBoolean("ended", false))

    fun day(d: DayEntity, tourKey: String?): JSONObject = JSONObject()
        .put("date", d.date.toString())
        .put("startMinute", d.startMinute)
        .put("endMinute", d.endMinute)
        .put("countryCode", d.countryCode)
        .put("countries", d.countries)
        .put("kmStart", d.kmStart.n())
        .put("kmEnd", d.kmEnd.n())
        .put("note", d.note)
        .put("tour", tourKey.n())
        .put("dayTypeOverride", d.dayTypeOverride?.name.n())
        .put("workStartMinute", d.legacyWorkStartMinute.n())
        .put("workEndMinute", d.legacyWorkEndMinute.n())
        .put("countryManual", d.countryManual)
        .put("overnightOverride", d.overnightOverride.n())
        .put("kmInterpolated", d.kmInterpolated)
        .put("timesAuto", d.timesAuto)
        .put("travelText", d.travelText.n())

    fun day(o: JSONObject, date: LocalDate, id: Long, tourId: Long?): DayEntity = DayEntity(
        id = id,
        date = date,
        startMinute = o.getInt("startMinute").coerceIn(0, 1439),
        endMinute = o.getInt("endMinute").coerceIn(1, 1440),
        countryCode = o.getString("countryCode"),
        countries = o.optString("countries", ""),
        kmStart = o.intOrNull("kmStart"),
        kmEnd = o.intOrNull("kmEnd"),
        note = o.optString("note", ""),
        tourId = tourId,
        dayTypeOverride = o.stringOrNull("dayTypeOverride")?.let { v -> DayType.entries.firstOrNull { it.name == v } },
        legacyWorkStartMinute = o.intOrNull("workStartMinute"),
        legacyWorkEndMinute = o.intOrNull("workEndMinute"),
        countryManual = o.optBoolean("countryManual", false),
        overnightOverride = o.boolOrNull("overnightOverride"),
        kmInterpolated = o.optBoolean("kmInterpolated", false),
        timesAuto = o.optBoolean("timesAuto", false),
        travelText = o.stringOrNull("travelText"),
    )

    fun shift(s: WorkShiftEntity): JSONObject = JSONObject()
        .put("startDate", s.startDate.toString())
        .put("startMinute", s.startMinute.n())
        .put("endDate", s.endDate?.toString().n())
        .put("endMinute", s.endMinute.n())
        .put("running", s.running)
        .put("kmStart", s.kmStart.n())
        .put("kmEnd", s.kmEnd.n())

    fun shift(o: JSONObject, id: Long): WorkShiftEntity = WorkShiftEntity(
        id = id,
        startDate = LocalDate.parse(o.getString("startDate")),
        startMinute = o.intOrNull("startMinute"),
        endDate = o.stringOrNull("endDate")?.let(LocalDate::parse),
        endMinute = o.intOrNull("endMinute"),
        running = o.optBoolean("running", false),
        kmStart = o.intOrNull("kmStart"),
        kmEnd = o.intOrNull("kmEnd"),
    )

    fun track(t: TrackChunkEntity): JSONObject = JSONObject()
        .put("trackId", t.trackId)
        .put("seq", t.seq)
        .put("countries", t.countries)
        .put("points", Base64.getEncoder().encodeToString(t.data))

    /** Begrenzung, Länge, Zeiten und Anzahl werden aus den Punkten neu berechnet (wie bei der Sicherung). */
    fun track(o: JSONObject, id: Long): TrackChunkEntity = TrackChunks.rebuild(
        TrackChunkEntity(
            id = id,
            trackId = o.getLong("trackId"),
            seq = o.getInt("seq"),
            startTime = 0, endTime = 0, pointCount = 0,
            minLatE5 = 0, minLonE5 = 0, maxLatE5 = 0, maxLonE5 = 0, lengthMeters = 0.0,
            countries = o.optString("countries", ""),
            data = Base64.getDecoder().decode(o.getString("points")),
        ),
    )

    fun place(p: OvernightPlaceEntity): JSONObject = JSONObject()
        .put("latE5", p.latE5)
        .put("lonE5", p.lonE5)
        .put("countryCode", p.countryCode.n())
        .put("name", p.name)
        .put("rating", p.rating)
        .put("shower", p.shower)
        .put("toilet", p.toilet)
        .put("food", p.food)
        .put("secure", p.secure)
        .put("quiet", p.quiet)
        .put("note", p.note)

    fun place(o: JSONObject, id: Long): OvernightPlaceEntity = OvernightPlaceEntity(
        id = id,
        latE5 = o.getInt("latE5"),
        lonE5 = o.getInt("lonE5"),
        countryCode = o.stringOrNull("countryCode"),
        name = o.optString("name", ""),
        rating = o.optInt("rating", 0).coerceIn(0, 5),
        shower = o.optBoolean("shower", false),
        toilet = o.optBoolean("toilet", false),
        food = o.optBoolean("food", false),
        secure = o.optBoolean("secure", false),
        quiet = o.optBoolean("quiet", false),
        note = o.optString("note", ""),
    )

    fun stay(s: OvernightStayEntity, placeKey: String): JSONObject = JSONObject()
        .put("place", placeKey)
        .put("date", s.date.toString())
        .put("minute", s.minute)
        .put("latE5", s.latE5)
        .put("lonE5", s.lonE5)

    fun stay(o: JSONObject, id: Long, placeId: Long): OvernightStayEntity = OvernightStayEntity(
        id = id,
        placeId = placeId,
        date = LocalDate.parse(o.getString("date")),
        minute = o.optInt("minute", 0).coerceIn(0, 1440),
        latE5 = o.getInt("latE5"),
        lonE5 = o.getInt("lonE5"),
    )

    fun expenseYear(y: ExpenseYearEntity): JSONObject = JSONObject().put("overnightCents", y.overnightCents.n())

    fun expenseYear(o: JSONObject, year: Int) = ExpenseYearEntity(year, o.longOrNull("overnightCents"))

    fun expenseRate(r: ExpenseRateEntity): JSONObject = JSONObject()
        .put("fullDayCents", r.fullDayCents.n())
        .put("partialDayCents", r.partialDayCents.n())

    fun expenseRate(o: JSONObject, year: Int, code: String) =
        ExpenseRateEntity(year, code, o.longOrNull("fullDayCents"), o.longOrNull("partialDayCents"))

    fun rateKey(year: Int, code: String) = "$year:$code"

    fun milestone(m: MilestoneEntity): JSONObject = JSONObject().put("achievedOn", m.achievedOn.toString())

    fun milestone(o: JSONObject, id: String) = MilestoneEntity(id, LocalDate.parse(o.getString("achievedOn")))

    private fun Any?.n(): Any = this ?: JSONObject.NULL
    private fun JSONObject.isMissing(k: String) = !has(k) || isNull(k)
    fun JSONObject.intOrNull(k: String): Int? = if (isMissing(k)) null else getInt(k)
    fun JSONObject.longOrNull(k: String): Long? = if (isMissing(k)) null else getLong(k)
    fun JSONObject.stringOrNull(k: String): String? = if (isMissing(k)) null else getString(k)
    fun JSONObject.boolOrNull(k: String): Boolean? = if (isMissing(k)) null else getBoolean(k)
}
