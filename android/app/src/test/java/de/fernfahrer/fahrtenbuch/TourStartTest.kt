package de.fernfahrer.fahrtenbuch

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.fernfahrer.fahrtenbuch.data.AppDatabase
import de.fernfahrer.fahrtenbuch.data.DayEntity
import de.fernfahrer.fahrtenbuch.data.Repository
import de.fernfahrer.fahrtenbuch.data.TourEntity
import de.fernfahrer.fahrtenbuch.data.TourStartResult
import de.fernfahrer.fahrtenbuch.domain.CountingRules
import de.fernfahrer.fahrtenbuch.domain.DayType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Tourbeginn nachträglich ändern. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TourStartTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: Repository

    private fun d(s: String) = LocalDate.parse(s)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = Repository(db, MutableStateFlow(CountingRules()))
    }

    @After
    fun tearDown() = db.close()

    private suspend fun day(date: String, start: Int = 0, end: Int = 1440, tourId: Long? = null) {
        db.dao().insertDay(DayEntity(date = d(date), startMinute = start, endMinute = end, countryCode = "DE", tourId = tourId))
    }

    private suspend fun typeOf(date: String) = repo.classifiedDaysNow().single { it.day.date == d(date) }.type

    @Test
    fun laufendeTourAufMontagVorverlegen() = runBlocking {
        // Alte Tour Do 3. bis Mo 7. (am Montag nachträglich beendet), Di–Do ohne Tour, neue Tour ab Fr 11.
        val old = db.dao().insertTour(TourEntity(ended = true))
        day("2026-12-03", start = 300, tourId = old)
        day("2026-12-04", end = 18 * 60, tourId = old)
        day("2026-12-07", start = 360, tourId = old)
        day("2026-12-08")
        day("2026-12-10", end = 21 * 60)
        val tour = db.dao().insertTour(TourEntity(ended = false))
        day("2026-12-11", tourId = tour)

        val result = repo.changeTourStart(tour, d("2026-12-07"), today = d("2026-12-11"))

        // Mo, Di, Do übernommen; Mi fehlte und wird ergänzt
        assertEquals(TourStartResult.Changed(added = 3, filled = 1, removed = 0), result)
        val tourDays = repo.getDaysOfTour(tour).map { it.date }.sorted()
        assertEquals((7..11).map { d("2026-12-%02d".format(it)) }, tourDays)
        // Alte Tour endet jetzt am Freitag
        assertEquals(listOf(d("2026-12-03"), d("2026-12-04")), repo.getDaysOfTour(old).map { it.date }.sorted())
        assertEquals(DayType.HALF, typeOf("2026-12-04")) // Rückreisetag der alten Tour
        assertEquals(DayType.HALF, typeOf("2026-12-07")) // Anreisetag der neuen Tour
        assertEquals(DayType.FULL, typeOf("2026-12-08"))
        assertEquals(DayType.FULL, typeOf("2026-12-10")) // mitten in der Tour
        assertEquals(DayType.FULL, typeOf("2026-12-11"))
    }

    @Test
    fun leereAlteTourWirdGeloescht() = runBlocking {
        val old = db.dao().insertTour(TourEntity(ended = true))
        day("2026-12-07", start = 360, tourId = old)
        val tour = db.dao().insertTour(TourEntity(ended = false))
        day("2026-12-08", tourId = tour)

        repo.changeTourStart(tour, d("2026-12-07"), today = d("2026-12-08"))

        assertNull(repo.getTour(old))
        assertEquals(2, repo.getDaysOfTour(tour).size)
    }

    @Test
    fun spaetererBeginnLoestTageAusDerTour() = runBlocking {
        val tour = db.dao().insertTour(TourEntity(ended = false))
        day("2026-12-04", start = 360, tourId = tour)
        day("2026-12-05", tourId = tour)
        day("2026-12-07", tourId = tour)

        val result = repo.changeTourStart(tour, d("2026-12-07"), today = d("2026-12-08"))

        assertEquals(TourStartResult.Changed(added = 0, filled = 0, removed = 2), result)
        assertEquals(listOf(d("2026-12-07")), repo.getDaysOfTour(tour).map { it.date })
        assertNull(repo.getDayByDate(d("2026-12-04"))!!.tourId) // Eintrag bleibt, nur ohne Tour
    }

    @Test
    fun beginnNachDemTourendeGehtNicht() = runBlocking {
        val tour = db.dao().insertTour(TourEntity(ended = true))
        day("2026-12-04", start = 360, tourId = tour)
        day("2026-12-05", end = 600, tourId = tour)

        assertEquals(TourStartResult.AfterEnd, repo.changeTourStart(tour, d("2026-12-06"), today = d("2026-12-11")))
        assertEquals(2, repo.getDaysOfTour(tour).size)
    }
}
