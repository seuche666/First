package de.fernfahrer.fahrtenbuch.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.fernfahrer.fahrtenbuch.data.DayEntity
import de.fernfahrer.fahrtenbuch.data.ExpenseRateEntity
import de.fernfahrer.fahrtenbuch.data.MapSettings
import de.fernfahrer.fahrtenbuch.data.TrackChunks
import de.fernfahrer.fahrtenbuch.domain.Classifier
import de.fernfahrer.fahrtenbuch.domain.CountingRules
import de.fernfahrer.fahrtenbuch.domain.EuroCalc
import de.fernfahrer.fahrtenbuch.domain.geo.TrackCodec
import de.fernfahrer.fahrtenbuch.domain.geo.TrackPoint
import de.fernfahrer.fahrtenbuch.export.TravelReportSource
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Zwei simulierte Geräte (Tablet zeichnet auf, Handy ist immer dabei) mit echter Datenbank gegen die
 * nachgebaute NAS. Die Live-Verbindung des Tablets wird durch [FakeRemote.onChange] nachgebildet.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TwoDeviceSyncTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = FakeRemote()
    private val mon = LocalDate.of(2026, 11, 9)
    private var now: LocalDateTime = mon.atTime(6, 0)
    private lateinit var tablet: TestDevice
    private lateinit var phone: TestDevice

    @Before
    fun setUp() {
        tablet = TestDevice(context, "tablet", server) { now }
        phone = TestDevice(context, "handy", server) { now }
    }

    @After
    fun tearDown() {
        tablet.close()
        phone.close()
    }

    /** Einrichten wie in der Anleitung: erst das Tablet mit den Daten, dann das Handy. */
    private fun setUpBoth(): Unit = runBlocking {
        val tabletSetup = SyncSetup(tablet.store, tablet.settings) { "sicherung-tablet.json" }
        assertEquals(SyncSetup.Plan.UPLOAD_ALL, tabletSetup.plan(server))
        tabletSetup.uploadAll()
        tablet.sync()
        val phoneSetup = SyncSetup(phone.store, phone.settings) { "sicherung-handy.json" }
        val plan = phoneSetup.plan(server)
        assertTrue(plan == SyncSetup.Plan.DOWNLOAD || plan == SyncSetup.Plan.ASK_REPLACE)
        phoneSetup.replaceWithRemote()
        phone.sync()
    }

    /** Live-Verbindung des Tablets: Jede Änderung auf der NAS löst dort sofort einen Abgleich aus. */
    private fun tabletListensLive() {
        server.onChange = { records -> if (records.any { it.device != "tablet" }) tablet.runner.sync() }
    }

    @Test
    fun arbeitAmHandyBeginnenStartetAufzeichnungAufDemTablet() = runBlocking {
        setUpBoth()
        assertTrue("Tablet ist Aufzeichnungsgerät", tablet.settings.map.value.trackingEnabled)
        assertFalse("Handy zeichnet nicht auf", phone.settings.map.value.trackingEnabled)
        assertFalse("Erinnerung auf dem Tablet aus", tablet.settings.work.value.reminderEnabled)
        tabletListensLive()

        now = mon.atTime(6, 0)
        phone.work.startWork(now)
        assertFalse("Handy zeichnet nie auf", phone.recording)
        phone.sync() // nach der Änderung hochladen → Live-Verbindung → Tablet gleicht ab
        assertTrue("Tablet startet die Aufzeichnung", tablet.recording)
        assertNotNull(tablet.repo.getRunningShift())

        now = mon.atTime(17, 30)
        phone.work.endWork(now, km = 100_650)
        phone.sync()
        assertFalse("Tablet stoppt die Aufzeichnung", tablet.recording)
        assertNull(tablet.repo.getRunningShift())
        assertEquals(100_650, tablet.repo.getAllShifts().single().kmEnd)
    }

    @Test
    fun streckeVomTabletErscheintAufDemHandy() = runBlocking {
        setUpBoth()
        val points = (0 until 30).map { TrackPoint.of(50.0 + it * 0.001, 9.0, 1_762_675_200L + it * 30) }
        val id = tablet.tracks.save(TrackChunks.build(0, 1_762_675_200_000L, 0, points, listOf("DE")))
        tablet.sync()
        phone.sync()
        val chunk = phone.tracks.allChunks().single()
        assertEquals(points, TrackCodec.decode(chunk.data).toList())
        assertEquals(30, chunk.pointCount)
        // Weiter aufgezeichnet (gleiches Stück wird erweitert) → Handy hat danach das längere Stück
        val more = points + (30 until 40).map { TrackPoint.of(50.0 + it * 0.001, 9.0, 1_762_675_200L + it * 30) }
        tablet.tracks.save(TrackChunks.build(id, 1_762_675_200_000L, 0, more, listOf("DE")))
        tablet.sync(); phone.sync()
        assertEquals(40, phone.tracks.allChunks().single().pointCount)
        // „Alle Strecken löschen“ auf dem Handy → auch auf dem Tablet weg
        phone.tracks.deleteAll()
        phone.sync(); tablet.sync()
        assertEquals(0, tablet.tracks.count())
    }

    @Test
    fun uebernachtungsplatzUndSpesentabelleKommenAufBeidenGeraetenAn() = runBlocking {
        setUpBoth()
        tablet.repo.addOvernightStay(mon, 18 * 60, 5_055_000, 967_000, "DE")
        phone.expenses.setOvernight(2026, 800)
        phone.expenses.saveRate(ExpenseRateEntity(2026, "AT", 3500, 2300))
        tablet.sync(); phone.sync(); tablet.sync()

        val place = phone.repo.getOvernightPlaces().single()
        assertEquals(5_055_000, place.place.latE5)
        assertEquals(1, place.count)
        assertEquals(800L, tablet.expenses.getYear(2026)!!.overnightCents)
        assertEquals(3500L, tablet.expenses.getRates(2026).single().fullDayCents)

        // Notiz am Handy, zweite Übernachtung am Tablet am selben Platz
        phone.repo.updateOvernightPlace(place.place.copy(name = "Autohof Fulda", rating = 4))
        tablet.repo.addOvernightStay(mon.plusDays(1), 19 * 60, 5_055_010, 967_010, "DE")
        phone.sync(); tablet.sync(); phone.sync()
        for (d in listOf(phone, tablet)) {
            val p = d.repo.getOvernightPlaces().single()
            assertEquals("Autohof Fulda", p.place.name)
            assertEquals(2, p.count)
        }
        // Platz am Tablet gelöscht → auch auf dem Handy weg (mit seinen Übernachtungen)
        tablet.repo.deleteOvernightPlace(tablet.repo.getOvernightPlaces().single().place.id)
        tablet.sync(); phone.sync()
        assertTrue(phone.repo.getOvernightPlaces().isEmpty())
        assertTrue(phone.db.stopDao().getAllStays().isEmpty())
    }

    @Test
    fun beideOfflineArbeitBegonnenFruehererBeginnZaehlt() = runBlocking {
        setUpBoth()
        tablet.settings.setMapSettings(MapSettings(trackingEnabled = true))
        tablet.work.startWork(mon.atTime(5, 30))
        phone.work.startWork(mon.atTime(6, 15))
        phone.sync(); tablet.sync(); phone.sync()
        for (d in listOf(phone, tablet)) {
            val shifts = d.repo.getAllShifts()
            assertEquals("nur eine Schicht", 1, shifts.size)
            assertTrue(shifts.single().running)
            assertEquals(5 * 60 + 30, shifts.single().startMinute)
            assertEquals("nur ein Tag für das Datum", 1, d.repo.getAllDays().count { it.date == mon })
        }
        assertEquals(1, server.live(SyncCollections.SHIFTS).size)
        assertEquals(1, server.live(SyncCollections.DAYS).size)
    }

    @Test
    fun geloeschterTagKommtNichtZurueckUndDatumAendernErsetztDenAlten() = runBlocking {
        setUpBoth()
        val tue = mon.plusDays(1)
        phone.repo.saveDay(DayEntity(date = mon, startMinute = 300, endMinute = 1440, countryCode = "DE"), false, false, false)
        phone.repo.saveDay(DayEntity(date = tue, startMinute = 0, endMinute = 900, countryCode = "AT"), false, false, false)
        phone.sync(); tablet.sync()
        assertEquals(2, tablet.repo.getAllDays().size)

        // Tablet ändert den Dienstag offline, Handy löscht ihn → bleibt gelöscht
        val tabletTue = tablet.repo.getDayByDate(tue)!!
        tablet.repo.saveDay(tabletTue.copy(note = "Tablet"), false, false, false)
        phone.repo.deleteDay(phone.repo.getDayByDate(tue)!!)
        phone.sync(); tablet.sync(); phone.sync()
        assertNull(tablet.repo.getDayByDate(tue))
        assertNull(phone.repo.getDayByDate(tue))

        // Datum eines Tages ändern → alter Tag verschwindet auf dem anderen Gerät, neuer kommt an
        val wed = mon.plusDays(2)
        phone.repo.saveDay(phone.repo.getDayByDate(mon)!!.copy(date = wed), false, false, false)
        phone.sync(); tablet.sync()
        assertEquals(listOf(wed), tablet.repo.getAllDays().map { it.date })
    }

    @Test
    fun auswertungEuroUndAbrechnungSindAufBeidenGeraetenGleich() = runBlocking {
        // Daten auf dem Tablet wie bisher (vor dem Abgleich) erfassen
        tablet.repo.saveDay(DayEntity(date = mon, startMinute = 360, endMinute = 1440, countryCode = "DE"), true, false, false)
        tablet.work.startWork(mon.atTime(6, 0))
        now = mon.atTime(18, 0)
        tablet.work.endWork(now, km = 100_500)
        now = mon.plusDays(1).atTime(6, 0)
        tablet.work.startWork(now)
        tablet.repo.applyDetectedCountry(mon.plusDays(1), "AT")
        now = mon.plusDays(2).atTime(15, 0)
        tablet.work.endTour(now, km = 101_400)
        tablet.repo.saveDay(DayEntity(date = mon.plusDays(5), startMinute = 300, endMinute = 700, countryCode = "DE"), false, false, false)
        tablet.expenses.setOvernight(2026, 800)
        tablet.expenses.saveRate(ExpenseRateEntity(2026, "DE", 1400, 1400))
        tablet.expenses.saveRate(ExpenseRateEntity(2026, "AT", 3500, 2300))
        tablet.settings.setDriverName("Max Muster")

        fun summary(d: TestDevice) = runBlocking {
            val classified = Classifier.classifyAll(d.repo.getAllDays(), d.repo.getAllTours(), CountingRules())
            val book = d.expenses.getBook()
            val report = TravelReportSource(d.repo, d.expenses, d.tracks, placeLocator = { null })
                .build(YearMonth.of(2026, 11), d.settings.driverName.value, now = mon.plusDays(20).atTime(12, 0))
            Triple(
                classified.map { listOf(it.day.date, it.type, it.country, it.overnight) }.sortedBy { it[0].toString() },
                EuroCalc.summarize(classified, book).toString(),
                report.rows.map { listOf(it.date, it.mealCents, it.overnightCents, it.text) } + listOf(report.totalCents, report.name),
            )
        }
        val before = summary(tablet)
        setUpBoth()
        assertEquals("Tablet unverändert durch den Abgleich", before, summary(tablet))
        assertEquals("Handy rechnet gleich", before, summary(phone))
        assertEquals("Max Muster", phone.settings.driverName.value)
    }

    @Test
    fun aufzeichnungsgeraetIstImmerNurEins() = runBlocking {
        setUpBoth()
        tabletListensLive()
        // Am Handy „Dieses Gerät zeichnet die Strecke auf“ einschalten → Tablet aus
        phone.settings.setMapSettings(phone.settings.map.value.copy(trackingEnabled = true))
        phone.sync()
        assertFalse(tablet.settings.map.value.trackingEnabled)
        assertTrue(phone.settings.map.value.trackingEnabled)
        // und wieder zurück
        server.onChange = null
        tablet.settings.setMapSettings(tablet.settings.map.value.copy(trackingEnabled = true))
        tablet.sync(); phone.sync()
        assertTrue(tablet.settings.map.value.trackingEnabled)
        assertFalse(phone.settings.map.value.trackingEnabled)
    }

    @Test
    fun zweitesGeraetMitEigenenDatenWirdNachFrageErsetztUndNasBleibt() = runBlocking {
        tablet.repo.saveDay(DayEntity(date = mon, startMinute = 300, endMinute = 1440, countryCode = "DE"), false, false, false)
        phone.repo.saveDay(DayEntity(date = mon.plusDays(3), startMinute = 300, endMinute = 1440, countryCode = "FR"), false, false, false)
        val tabletSetup = SyncSetup(tablet.store, tablet.settings) { "a" }
        tabletSetup.uploadAll(); tablet.sync()
        var backups = 0
        val phoneSetup = SyncSetup(phone.store, phone.settings) { backups++; "b" }
        assertEquals(SyncSetup.Plan.ASK_REPLACE, phoneSetup.plan(server))
        assertEquals("b", phoneSetup.replaceWithRemote())
        assertEquals("vorher gesichert", 1, backups)
        phone.sync()
        assertEquals(listOf(mon), phone.repo.getAllDays().map { it.date })
        // Die NAS wurde nicht überschrieben, kein Grabstein für das Tablet
        assertEquals(listOf(mon.toString()), server.live(SyncCollections.DAYS).map { it.key })
        tablet.sync()
        assertEquals(listOf(mon), tablet.repo.getAllDays().map { it.date })
    }
}
