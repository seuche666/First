package de.fernfahrer.fahrtenbuch

import de.fernfahrer.fahrtenbuch.data.DayEntity
import de.fernfahrer.fahrtenbuch.data.MilestoneEntity
import de.fernfahrer.fahrtenbuch.data.TourEntity
import de.fernfahrer.fahrtenbuch.data.WorkShiftEntity
import de.fernfahrer.fahrtenbuch.domain.Classifier
import de.fernfahrer.fahrtenbuch.domain.CountingRules
import de.fernfahrer.fahrtenbuch.domain.MilestoneInputs
import de.fernfahrer.fahrtenbuch.domain.MilestoneTracker
import de.fernfahrer.fahrtenbuch.domain.Milestones
import de.fernfahrer.fahrtenbuch.domain.Period
import de.fernfahrer.fahrtenbuch.domain.PeriodType
import de.fernfahrer.fahrtenbuch.domain.WorkStats
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Arbeitszeit-Übersicht (Kartenseite) und die erweiterten Meilensteine. */
class WorkStatsAndMilestonesTest {
    private val monday = LocalDate.parse("2026-12-07")

    private fun shift(id: Long, start: LocalDate, from: String, end: LocalDate, to: String) = WorkShiftEntity(
        id = id, startDate = start, startMinute = minutes(from), endDate = end, endMinute = minutes(to),
    )

    private fun minutes(t: String) = t.substringBefore(':').toInt() * 60 + t.substringAfter(':').toInt()

    @Test
    fun wocheMitSummeDurchschnittLaengsterSchichtUndVergleich() {
        val shifts = listOf(
            // Vorwoche: 8 Std.
            shift(1, monday.minusDays(3), "06:00", monday.minusDays(3), "14:00"),
            // Diese Woche: Mo 10 Std., Di 22:00 bis Mi 09:00 (11 Std. über Mitternacht), Fr 4 Std.
            shift(2, monday, "06:00", monday, "16:00"),
            shift(3, monday.plusDays(1), "22:00", monday.plusDays(2), "09:00"),
            shift(4, monday.plusDays(4), "08:00", monday.plusDays(4), "12:00"),
        )
        val now = LocalDateTime.of(2026, 12, 11, 20, 0)
        val sum = WorkStats.summarize(shifts, Period(PeriodType.WEEK, monday.plusDays(3)), now)

        assertEquals(25 * 60, sum.totalMinutes)
        assertEquals(4, sum.workDays) // Mo, Di (2 Std.), Mi (9 Std.), Fr
        assertEquals(25 * 60 / 4, sum.averageMinutes)
        assertEquals(11 * 60, sum.longestShiftMinutes)
        assertEquals(monday.plusDays(1), sum.longestShiftStart!!.toLocalDate())
        assertEquals(8 * 60, sum.previousMinutes)
        assertEquals("17:00 Std. mehr als letzte Woche", WorkStats.comparisonText(sum))
        // Balken je Tag in Stunden
        assertEquals(listOf(10, 2, 9, 0, 4, 0, 0), sum.bars.map { it.value })
    }

    @Test
    fun laufendeSchichtZaehltBisJetzt() {
        val running = WorkShiftEntity(id = 1, startDate = monday, startMinute = minutes("07:00"), endDate = null, endMinute = null, running = true)
        val sum = WorkStats.summarize(listOf(running), Period(PeriodType.MONTH, monday), LocalDateTime.of(monday, java.time.LocalTime.of(10, 30)))
        assertEquals(210, sum.totalMinutes)
        assertEquals(210, sum.longestShiftMinutes)
        assertEquals(1, sum.workDays)
    }

    @Test
    fun gesamtOhneVergleich() {
        val sum = WorkStats.summarize(listOf(shift(1, monday, "06:00", monday, "07:00")), Period(PeriodType.ALL, monday), LocalDateTime.now())
        assertNull(sum.previousMinutes)
        assertNull(WorkStats.comparisonText(sum))
    }

    // ---------- Meilensteine ----------

    private fun statusOf(list: List<Milestones.Status>, id: String) = list.single { it.id == id }

    @Test
    fun grenzuebertritteAusDenLaendernDerTage() {
        // Tag 1: DE → AT → IT, Tag 2: IT, Tag 3: AT (Wechsel über Nacht), Tag 4: AT → DE
        val days = listOf(
            DayEntity(1, monday, 300, 1440, "IT", countries = "DE,AT,IT"),
            DayEntity(2, monday.plusDays(1), 0, 1440, "IT", countries = "IT"),
            DayEntity(3, monday.plusDays(2), 0, 1440, "AT", countries = "AT"),
            DayEntity(4, monday.plusDays(3), 0, 900, "AT", countries = "AT,DE"),
        )
        val classified = Classifier.classifyAll(days, emptyList(), CountingRules())
        val crossings = MilestoneInputs.borderCrossings(classified)
        assertEquals(listOf(monday, monday, monday.plusDays(2), monday.plusDays(3)), crossings)
        val st = statusOf(Milestones.evaluate(MilestoneInputs.from(classified, emptyList())), "grenzen_10")
        assertEquals(4L, st.current)
        assertNull(st.achievedOn)
    }

    @Test
    fun erweiterteReihen() {
        // 12 Touren à 11 Tage → 10 Touren, Tour mit 10 Tagen, noch keine mit 14
        val tours = (0 until 12).map { i -> monday.plusDays(i * 20L) to monday.plusDays(i * 20L + 10) }
        val input = Milestones.Input(
            gpsDistances = listOf(monday to 160_000_000.0),
            countriesFirstSeen = Milestones.EU_COUNTRIES.associateWith { monday } + ("CH" to monday.plusDays(5)),
            overnightDates = (0 until 260).map { monday.plusDays(it.toLong()) },
            tours = tours,
            borderCrossings = List(50) { monday.plusDays(it.toLong()) },
        )
        val list = Milestones.evaluate(input)
        assertEquals(monday, statusOf(list, "km_150000").achievedOn)
        assertNull(statusOf(list, "km_250000").achievedOn)
        assertEquals("1 Mio. km", statusOf(list, "km_1000000").title)
        assertEquals(monday, statusOf(list, "eu_alle").achievedOn)
        assertEquals(monday, statusOf(list, "laender_25").achievedOn)
        assertEquals(28L, statusOf(list, "laender_30").current)
        assertNull(statusOf(list, "laender_30").achievedOn)
        assertEquals(monday.plusDays(249), statusOf(list, "naechte_250").achievedOn)
        assertEquals(monday.plusDays(9), statusOf(list, "tour_10").achievedOn)
        assertNull(statusOf(list, "tour_14").achievedOn)
        assertEquals(tours[9].first, statusOf(list, "touren_10").achievedOn)
        assertEquals(monday.plusDays(49), statusOf(list, "grenzen_50").achievedOn)
        assertNull(statusOf(list, "grenzen_100").achievedOn)
    }

    @Test
    fun nachUpdateAlteMeilensteineStillFreischalten() = runBlocking {
        val stored = ArrayList<MilestoneEntity>()
        val today = LocalDate.parse("2026-12-11")
        val tracker = MilestoneTracker({ stored.toList() }, { stored += it }, { true }, { }, today = { today })
        val old = Milestones.Status("grenzen_10", Milestones.Group.BORDERS, "", "", 10, 10, today.minusMonths(3))
        val fresh = Milestones.Status("grenzen_50", Milestones.Group.BORDERS, "", "", 50, 50, today)
        val shown = tracker.check(listOf(old, fresh))
        assertEquals(listOf("grenzen_50"), shown.map { it.id })
        assertTrue(stored.any { it.id == "grenzen_10" })
    }

    @Test
    fun arbeitsstundenVolleTageUndTagesstrecke() {
        // 11 Tage à 10 Std. Arbeit → 100 Std. am 10. Tag
        val work = (0 until 11).map { monday.plusDays(it.toLong()) to 600 }
        val input = Milestones.Input(
            gpsDistances = emptyList(),
            countriesFirstSeen = emptyMap(),
            overnightDates = emptyList(),
            tours = emptyList(),
            workMinutes = work,
            fullDays = (0 until 60).map { monday.plusDays(it.toLong()) },
            dayDistances = listOf(monday to 450, monday.plusDays(3) to 610, monday.plusDays(5) to 590),
        )
        val list = Milestones.evaluate(input)
        assertEquals(monday.plusDays(9), statusOf(list, "arbeit_100").achievedOn)
        assertEquals(110L, statusOf(list, "arbeit_500").current)
        assertEquals(monday.plusDays(49), statusOf(list, "volle_50").achievedOn)
        assertNull(statusOf(list, "volle_100").achievedOn)
        assertEquals(monday.plusDays(3), statusOf(list, "tageskm_600").achievedOn)
        assertNull(statusOf(list, "tageskm_800").achievedOn)
        assertEquals(610L, statusOf(list, "tageskm_800").current)
    }

    @Test
    fun eingabeAusTagenSchichtenUndGps() {
        // Tour über 3 Tage (mittlerer Tag voll), Tacho 300 km am ersten Tag, GPS 700 km am zweiten
        val days = listOf(
            DayEntity(1, monday, 300, 1440, "DE", kmStart = 1000, kmEnd = 1300, tourId = 1),
            DayEntity(2, monday.plusDays(1), 0, 1440, "DE", tourId = 1),
            DayEntity(3, monday.plusDays(2), 0, 900, "DE", tourId = 1),
        )
        val classified = Classifier.classifyAll(days, listOf(TourEntity(1, true)), CountingRules())
        val meta = listOf(
            de.fernfahrer.fahrtenbuch.data.TrackChunkMeta(1, 1, 0, monday.plusDays(1).atTime(8, 0).toEpochSecond(java.time.ZoneOffset.UTC), 10, 400_000.0, "DE"),
            de.fernfahrer.fahrtenbuch.data.TrackChunkMeta(2, 1, 1, monday.plusDays(1).atTime(14, 0).toEpochSecond(java.time.ZoneOffset.UTC), 10, 300_000.0, "DE"),
        )
        val work = de.fernfahrer.fahrtenbuch.domain.WorkSplitter.byDate(
            listOf(shift(1, monday, "22:00", monday.plusDays(1), "08:00")), LocalDateTime.now(),
        )
        val input = MilestoneInputs.from(classified, meta, java.time.ZoneOffset.UTC, work)
        assertEquals(listOf(monday.plusDays(1)), input.fullDays)
        assertEquals(setOf(monday to 120, monday.plusDays(1) to 480), input.workMinutes.toSet())
        assertTrue(input.dayDistances.contains(monday to 300))
        assertTrue(input.dayDistances.contains(monday.plusDays(1) to 700))
    }
}
