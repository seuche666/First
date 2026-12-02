package de.fernfahrer.fahrtenbuch.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.fernfahrer.fahrtenbuch.data.DayEntity
import de.fernfahrer.fahrtenbuch.data.ExpenseRateEntity
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Kompletter Abgleich zweier simulierter Geräte gegen eine **echte lokale PocketBase** mit der
 * Migration aus `server/pb_migrations`. Läuft nur, wenn die Umgebungsvariablen gesetzt sind
 * (siehe `server/test-lokal.sh`), sonst wird er übersprungen (z. B. im GitHub-Build).
 *
 * FB_PB_URL, FB_PB_USER_A/FB_PB_PASS_A (Konto des Fahrers), FB_PB_USER_B/FB_PB_PASS_B (fremdes Konto)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RealPocketBaseTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val url = System.getenv("FB_PB_URL")

    private fun remoteFor(user: String, pass: String, device: String): PocketBaseRemote = runBlocking {
        val client = PocketBaseClient(url!!, TailscaleGuard(allowLoopback = true))
        client.check()
        val login = client.login(user, pass)
        val auth = object : AuthSession {
            override val userId = login.userId
            override var token = login.token
            override suspend fun renew(): String = client.login(user, pass).token.also { token = it }
        }
        PocketBaseRemote(client, auth, device)
    }

    @Test
    fun zweiGeraeteUndFremdesKonto() = runBlocking {
        assumeTrue("Keine lokale PocketBase konfiguriert", url != null)
        val mon = LocalDate.of(2026, 11, 9)
        var now = mon.atTime(6, 0)
        val userA = System.getenv("FB_PB_USER_A")!!
        val passA = System.getenv("FB_PB_PASS_A")!!
        val tablet = TestDevice(context, "tablet", remoteFor(userA, passA, "tablet")) { now }
        val phone = TestDevice(context, "handy", remoteFor(userA, passA, "handy")) { now }
        val stranger = TestDevice(context, "fremd", remoteFor(System.getenv("FB_PB_USER_B")!!, System.getenv("FB_PB_PASS_B")!!, "fremd")) { now }
        try {
            // Tablet mit Daten zuerst
            tablet.repo.saveDay(DayEntity(date = mon.minusDays(3), startMinute = 300, endMinute = 1440, countryCode = "DE"), true, false, false)
            tablet.expenses.setOvernight(2026, 800)
            tablet.expenses.saveRate(ExpenseRateEntity(2026, "AT", 3500, 2300))
            val tabletSetup = SyncSetup(tablet.store, tablet.settings) { "a" }
            assertEquals(SyncSetup.Plan.UPLOAD_ALL, tabletSetup.plan(tablet.remoteForTest))
            tabletSetup.uploadAll()
            assertTrue(tablet.sync()!!.sent > 0)

            // Handy holt alles
            val phoneSetup = SyncSetup(phone.store, phone.settings) { "b" }
            assertEquals(SyncSetup.Plan.DOWNLOAD, phoneSetup.plan(phone.remoteForTest))
            phoneSetup.replaceWithRemote()
            phone.sync()
            assertEquals(1, phone.repo.getAllDays().size)
            assertEquals(3500L, phone.expenses.getRates(2026).single().fullDayCents)
            assertFalse(phone.settings.map.value.trackingEnabled)

            // Arbeit am Handy → Tablet zeichnet auf
            phone.work.startWork(now)
            phone.sync(); tablet.sync()
            assertTrue(tablet.recording)
            // Strecke + Übernachtungsplatz vom Tablet
            val points = (0 until 20).map { de.fernfahrer.fahrtenbuch.domain.geo.TrackPoint.of(50.0 + it * 0.001, 9.0, 1_762_675_200L + it * 30) }
            tablet.tracks.save(de.fernfahrer.fahrtenbuch.data.TrackChunks.build(0, 1L, 0, points, listOf("DE")))
            now = mon.atTime(18, 0)
            tablet.work.endWork(now, km = 100_500)
            tablet.repo.addOvernightStay(mon, 18 * 60, 5_055_000, 967_000, "DE")
            tablet.sync(); phone.sync()
            assertFalse(tablet.recording)
            assertEquals(20, phone.tracks.allChunks().single().pointCount)
            assertEquals(1, phone.repo.getOvernightPlaces().single().count)
            assertEquals(100_500, phone.repo.getAllShifts().single().kmEnd)

            // Löschen am Handy kommt am Tablet an und nicht zurück
            phone.repo.deleteDay(phone.repo.getDayByDate(mon.minusDays(3))!!)
            phone.sync(); tablet.sync(); phone.sync()
            assertTrue(tablet.repo.getDayByDate(mon.minusDays(3)) == null)

            // Fremdes Konto sieht nichts
            assertEquals(SyncSetup.Plan.UPLOAD_ALL, SyncSetup(stranger.store, stranger.settings) { null }.plan(stranger.remoteForTest))
            stranger.sync()
            assertTrue(stranger.repo.getAllDays().isEmpty())
            assertTrue(stranger.tracks.allChunks().isEmpty())
        } finally {
            tablet.close(); phone.close(); stranger.close()
        }
    }
}
