package de.fernfahrer.fahrtenbuch

import de.fernfahrer.fahrtenbuch.data.DayEntity
import de.fernfahrer.fahrtenbuch.data.TourEntity
import de.fernfahrer.fahrtenbuch.domain.Classifier
import de.fernfahrer.fahrtenbuch.domain.CountingRules
import de.fernfahrer.fahrtenbuch.domain.DayType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ClassificationTest {
    private fun day(
        id: Long, date: String, start: Int = 0, end: Int = 1440, tour: Long? = null,
        country: String = "DE", override: DayType? = null,
    ) = DayEntity(
        id = id, date = LocalDate.parse(date), startMinute = start, endMinute = end,
        countryCode = country, tourId = tour, dayTypeOverride = override,
    )

    @Test
    fun eintaegigeFahrtUeber8StundenIstHalberTag() {
        val d = day(1, "2026-03-02", start = 6 * 60, end = 14 * 60 + 1)
        assertEquals(DayType.HALF, Classifier.classifyAll(listOf(d), emptyList()).single().type)
    }

    @Test
    fun eintaegigeFahrtGenau8StundenZaehltNicht() {
        val d = day(1, "2026-03-02", start = 6 * 60, end = 14 * 60)
        assertEquals(DayType.NONE, Classifier.classifyAll(listOf(d), emptyList()).single().type)
    }

    @Test
    fun beendeteTourHatAnUndAbreiseHalbUndMitteVoll() {
        val tour = TourEntity(id = 7, ended = true)
        val days = listOf(
            day(1, "2026-03-02", start = 5 * 60, tour = 7),
            day(2, "2026-03-03", tour = 7, country = "AT"),
            day(3, "2026-03-04", tour = 7, country = "IT"),
            day(4, "2026-03-05", end = 17 * 60, tour = 7),
        )
        val types = Classifier.classifyAll(days, listOf(tour)).associate { it.day.id to it.type }
        assertEquals(DayType.HALF, types[1])
        assertEquals(DayType.FULL, types[2])
        assertEquals(DayType.FULL, types[3])
        assertEquals(DayType.HALF, types[4])
    }

    @Test
    fun laufendeTourLetzterTagIstVoll() {
        val tour = TourEntity(id = 1, ended = false)
        val days = listOf(day(1, "2026-03-02", start = 600, tour = 1), day(2, "2026-03-03", tour = 1))
        val types = Classifier.classifyAll(days, listOf(tour)).associate { it.day.id to it.type }
        assertEquals(DayType.HALF, types[1])
        assertEquals(DayType.FULL, types[2])
    }

    @Test
    fun tourAmSelbenTagBeendetZaehltWieEintaegigeFahrt() {
        val tour = TourEntity(id = 1, ended = true)
        val short = day(1, "2026-03-02", start = 8 * 60, end = 12 * 60, tour = 1)
        assertEquals(DayType.NONE, Classifier.classifyAll(listOf(short), listOf(tour)).single().type)
    }

    @Test
    fun manuelleEinordnungHatVorrang() {
        val d = day(1, "2026-03-02", start = 6 * 60, end = 18 * 60, override = DayType.FULL)
        val c = Classifier.classifyAll(listOf(d), emptyList()).single()
        assertEquals(DayType.HALF, c.autoType)
        assertEquals(DayType.FULL, c.type)
        assertEquals(true, c.isManual)
    }

    // ---------- Abwesenheitszeiten des Tages (z. B. nachgetragen ohne Tour) ----------

    @Test
    fun ganzerTagOhneTourIstVoll() {
        val d = day(1, "2026-12-08", start = 0, end = 1440)
        val c = Classifier.classifyAll(listOf(d), emptyList()).single()
        assertEquals(DayType.FULL, c.type)
    }

    @Test
    fun ganzerTagNachVergessenemTourbeginnIstVoll() {
        // Alte Tour am Montag nachträglich beendet, danach keine neue Tour: Di 00:00–24:00 zählt voll.
        val tour = TourEntity(id = 3, ended = true)
        val days = listOf(
            day(1, "2026-12-04", start = 0, end = 18 * 60, tour = 3),
            day(2, "2026-12-07", start = 6 * 60, end = 1440, tour = 3),
            day(3, "2026-12-08", start = 0, end = 1440),
            day(4, "2026-12-09", start = 0, end = 1440),
            day(5, "2026-12-10", start = 0, end = 21 * 60 + 23),
        )
        val types = Classifier.classifyAll(days, listOf(tour)).associate { it.day.id to it.type }
        assertEquals(DayType.HALF, types[2])
        assertEquals(DayType.FULL, types[3])
        assertEquals(DayType.FULL, types[4])
        assertEquals(DayType.HALF, types[5])
    }

    @Test
    fun ganzerTagAmTourendeIstVoll() {
        val tour = TourEntity(id = 1, ended = true)
        val days = listOf(day(1, "2026-03-02", start = 600, tour = 1), day(2, "2026-03-03", tour = 1))
        val types = Classifier.classifyAll(days, listOf(tour)).associate { it.day.id to it.type }
        assertEquals(DayType.HALF, types[1])
        assertEquals(DayType.FULL, types[2])
    }

    @Test
    fun anUndAbreiseOhneTourSindHalbAuchUnter8Stunden() {
        val anreise = day(1, "2026-03-02", start = 20 * 60, end = 1440)
        val abreise = day(2, "2026-03-03", start = 0, end = 5 * 60)
        val types = Classifier.classifyAll(listOf(anreise, abreise), emptyList()).associate { it.day.id to it.type }
        assertEquals(DayType.HALF, types[1])
        assertEquals(DayType.HALF, types[2])
    }

    @Test
    fun eintaegigeTourMitUebernachtungIstHalb() {
        val tour = TourEntity(id = 1, ended = true)
        val d = day(1, "2026-03-02", start = 20 * 60, end = 1440, tour = 1)
        assertEquals(DayType.HALF, Classifier.classifyAll(listOf(d), listOf(tour)).single().type)
    }

    // ---------- Firmenregel: eintägige Fahrten bis 8 Stunden als halber Tag ----------

    private val firmenregel = CountingRules(shortSingleDayAsHalf = true)

    @Test
    fun firmenregelMachtKurzeEintaegigeFahrtZumHalbenTag() {
        val d = day(1, "2026-03-02", start = 8 * 60, end = 12 * 60)
        val c = Classifier.classifyAll(listOf(d), emptyList(), firmenregel).single()
        assertEquals(DayType.HALF, c.type)
        assertTrue(c.byCompanyRule)
        assertTrue(c.reason.contains("Firmenregel"))
        assertTrue(c.reason.contains("Finanzamt"))
    }

    @Test
    fun firmenregelGiltAuchBeiGenau8Stunden() {
        val d = day(1, "2026-03-02", start = 6 * 60, end = 14 * 60)
        val c = Classifier.classifyAll(listOf(d), emptyList(), firmenregel).single()
        assertEquals(DayType.HALF, c.type)
        assertTrue(c.byCompanyRule)
    }

    @Test
    fun ueber8StundenIstKeineFirmenregel() {
        val d = day(1, "2026-03-02", start = 6 * 60, end = 15 * 60)
        val c = Classifier.classifyAll(listOf(d), emptyList(), firmenregel).single()
        assertEquals(DayType.HALF, c.type)
        assertFalse(c.byCompanyRule)
    }

    @Test
    fun firmenregelAendertTourtageNicht() {
        val tour = TourEntity(id = 1, ended = true)
        val days = listOf(
            day(1, "2026-03-02", start = 23 * 60, tour = 1),
            day(2, "2026-03-03", tour = 1),
            day(3, "2026-03-04", end = 60, tour = 1),
        )
        val c = Classifier.classifyAll(days, listOf(tour), firmenregel)
        assertEquals(listOf(DayType.HALF, DayType.FULL, DayType.HALF), c.map { it.type })
        assertTrue(c.none { it.byCompanyRule })
    }

    @Test
    fun manuelleEinordnungIstKeineFirmenregel() {
        val d = day(1, "2026-03-02", start = 8 * 60, end = 10 * 60, override = DayType.NONE)
        val c = Classifier.classifyAll(listOf(d), emptyList(), firmenregel).single()
        assertEquals(DayType.NONE, c.type)
        assertFalse(c.byCompanyRule)
        assertTrue(c.fullReason.startsWith("Manuell geändert"))
    }

    // ---------- Übernachtung im LKW ----------

    @Test
    fun uebernachtungAutomatischBeiTourAusserAmRueckreisetag() {
        val tour = TourEntity(id = 1, ended = true)
        val days = listOf(
            day(1, "2026-03-02", start = 300, tour = 1),
            day(2, "2026-03-03", tour = 1),
            day(3, "2026-03-04", end = 900, tour = 1),
            day(4, "2026-03-06", start = 300, end = 1000),
        )
        val c = Classifier.classifyAll(days, listOf(tour)).associate { it.day.id to it.overnight }
        assertEquals(true, c[1])
        assertEquals(true, c[2])
        assertEquals(false, c[3])
        assertEquals(false, c[4])
    }

    @Test
    fun laufendeTourHeuteMitUebernachtung() {
        val tour = TourEntity(id = 1, ended = false)
        val c = Classifier.classifyAll(listOf(day(1, "2026-03-02", start = 300, tour = 1)), listOf(tour)).single()
        assertTrue(c.overnight)
    }

    @Test
    fun uebernachtungVonHandHatVorrang() {
        val tour = TourEntity(id = 1, ended = false)
        val abgewaehlt = day(1, "2026-03-02", start = 300, tour = 1).copy(overnightOverride = false)
        assertFalse(Classifier.classifyAll(listOf(abgewaehlt), listOf(tour)).single().overnight)
        val eintaegig = day(2, "2026-03-05", start = 300, end = 1000).copy(overnightOverride = true)
        assertTrue(Classifier.classifyAll(listOf(eintaegig), emptyList()).single().overnight)
    }
}
