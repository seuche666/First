package de.fernfahrer.fahrtenbuch.domain

import de.fernfahrer.fahrtenbuch.data.TrackChunkMeta
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Stellt die Eingabe für [Milestones] aus erfassten Tagen und GPS-Strecken zusammen. */
object MilestoneInputs {
    fun from(
        days: List<ClassifiedDay>,
        meta: List<TrackChunkMeta>,
        zone: ZoneId = ZoneId.systemDefault(),
        workByDate: Map<LocalDate, List<WorkPortion>> = emptyMap(),
    ): Milestones.Input {
        fun dateOf(sec: Long) = Instant.ofEpochSecond(sec).atZone(zone).toLocalDate()
        val countries = HashMap<String, LocalDate>()
        fun seen(code: String, d: LocalDate) {
            if (code.isBlank()) return
            val prev = countries[code]
            if (prev == null || d < prev) countries[code] = d
        }
        meta.forEach { m -> m.countries.split(',').forEach { seen(it, dateOf(m.startTime)) } }
        days.forEach { seen(it.day.countryCode, it.day.date) }
        return Milestones.Input(
            gpsDistances = meta.map { dateOf(it.startTime) to it.lengthMeters },
            countriesFirstSeen = countries,
            overnightDates = days.filter { it.overnight }.map { it.day.date },
            tours = days.filter { it.day.tourId != null }.groupBy { it.day.tourId }.values
                .map { list -> list.minOf { it.day.date } to list.maxOf { it.day.date } },
            borderCrossings = borderCrossings(days),
            workMinutes = workByDate.map { (d, p) -> d to WorkSplitter.minutes(p) },
            fullDays = days.filter { it.type == DayType.FULL }.map { it.day.date },
            dayDistances = days.mapNotNull { d -> d.day.distanceKm?.let { d.day.date to it } } +
                meta.groupBy { dateOf(it.startTime) }.map { (d, list) -> d to (list.sumOf { it.lengthMeters } / 1000).toInt() },
        )
    }

    /**
     * Grenzübertritte aus der Länder-Reihenfolge der Tage: jeder Wechsel des Landes innerhalb eines Tages
     * und vom letzten Land eines Tages zum ersten des nächsten erfassten Tages. Datum = Tag des Wechsels.
     */
    fun borderCrossings(days: List<ClassifiedDay>): List<LocalDate> {
        val result = ArrayList<LocalDate>()
        var last: String? = null
        for (d in days.sortedBy { it.day.date }) {
            for (code in d.day.countryRoute) {
                if (code.isBlank()) continue
                if (last != null && code != last) result += d.day.date
                last = code
            }
        }
        return result
    }
}
