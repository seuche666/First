package de.fernfahrer.fahrtenbuch.sync

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.fernfahrer.fahrtenbuch.data.AppDatabase
import de.fernfahrer.fahrtenbuch.data.DayEntity
import de.fernfahrer.fahrtenbuch.data.Repository
import de.fernfahrer.fahrtenbuch.data.Settings
import de.fernfahrer.fahrtenbuch.data.WorkSettings
import de.fernfahrer.fahrtenbuch.location.LocationProvider
import de.fernfahrer.fahrtenbuch.work.ReminderScheduler
import de.fernfahrer.fahrtenbuch.work.WorkController
import java.io.IOException
import java.net.InetAddress
import java.time.Instant
import java.time.LocalDate
import java.util.Collections
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Einrichten und „Jetzt abgleichen“ werden – wie aus dem SyncViewModel (viewModelScope = Hauptthread) –
 * im Hauptthread gestartet. Android bricht jeden Netzwerkzugriff im Hauptthread mit
 * NetworkOnMainThreadException ab; Robolectric tut das nicht. Deshalb meldet hier ein OkHttp-EventListener
 * jeden Netzwerkschritt (Verbinden, Senden, **Antwort lesen**) mit seinem Thread, und keiner darf der
 * Hauptthread sein.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainThreadSyncTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = MockWebServer()
    private lateinit var db: AppDatabase
    private lateinit var reminders: ReminderScheduler

    /** Netzwerkschritte, die im Hauptthread liefen. */
    private val onMain = Collections.synchronizedList(mutableListOf<String>())
    private val bodyReads = Collections.synchronizedList(mutableListOf<String>())

    private val watcher = object : EventListener() {
        private fun check(step: String) {
            if (Thread.currentThread() === Looper.getMainLooper().thread) onMain += step
        }
        override fun callStart(call: Call) = check("Start ${call.request().url.encodedPath}")
        override fun connectStart(call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy) =
            check("Verbinden")
        override fun requestHeadersStart(call: Call) = check("Senden ${call.request().url.encodedPath}")
        override fun responseHeadersStart(call: Call) = check("Antwortkopf ${call.request().url.encodedPath}")
        override fun responseBodyStart(call: Call) {
            bodyReads += call.request().url.encodedPath
            check("Antwort lesen ${call.request().url.encodedPath}")
        }
        override fun responseBodyEnd(call: Call, byteCount: Long) = check("Antwort fertig ${call.request().url.encodedPath}")
        override fun callEnd(call: Call) = check("Ende ${call.request().url.encodedPath}")
        override fun callFailed(call: Call, ioe: IOException) = check("Fehler ${call.request().url.encodedPath}")
    }

    /** Sehr kleine PocketBase: Anmelden, Liste, Batch-Upsert (speichert die Einträge). */
    private val stored = Collections.synchronizedMap(linkedMapOf<String, JSONObject>())
    private var clock = Instant.parse("2026-12-03T08:00:00Z")

    private val pocketBase = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl!!.encodedPath
            fun json(body: String) = MockResponse().setResponseCode(200).setBody(body).addHeader("Content-Type", "application/json")
            return when {
                path == "/api/health" -> json("""{"message":"API is healthy.","code":200}""")
                path == "/api/collections/users/auth-with-password" ->
                    json("""{"token":"test-token","record":{"id":"testkonto00001"}}""")
                path == "/api/batch" -> {
                    val requests = JSONObject(request.body.readUtf8()).getJSONArray("requests")
                    synchronized(stored) {
                        for (i in 0 until requests.length()) {
                            val r = requests.getJSONObject(i)
                            val body = r.getJSONObject("body")
                            clock = clock.plusMillis(1)
                            body.put("updated", SyncJson.formatTime(clock))
                            stored[r.getString("url") + "|" + body.getString("id")] = body
                        }
                    }
                    json("[]")
                }
                path.startsWith("/api/collections/") && path.endsWith("/records") -> {
                    val collection = path.removePrefix("/api/collections/").removeSuffix("/records")
                    val items = JSONArray()
                    synchronized(stored) {
                        stored.filterKeys { it.startsWith("/api/collections/$collection/records|") }.values.forEach { items.put(it) }
                    }
                    json(JSONObject().put("items", items).toString())
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private lateinit var manager: SyncManager
    private lateinit var repo: Repository

    @Before
    fun setUp() {
        server.dispatcher = pocketBase
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(AppDatabase.SYNC_CALLBACK).build()
        val settings = Settings(context, "test_hauptthread").apply {
            setWorkSettings(WorkSettings(reminderEnabled = false, reminderHours = 15, gpsEnabled = false))
        }
        repo = Repository(db, settings.rules)
        reminders = ReminderScheduler(context, settings)
        val work = WorkController(repo, settings, reminders, LocationProvider(context))
        val http = OkHttpClient.Builder().eventListener(watcher).build()
        manager = SyncManager(
            context, db, settings, work,
            backupData = { repo.exportData() },
            secrets = object : SecretStore {
                var pw: String? = null
                override fun savePassword(password: String) { pw = password }
                override fun password() = pw
                override fun clear() { pw = null }
            },
            clientFactory = { PocketBaseClient(it, TailscaleGuard(allowLoopback = true), http) },
        )
    }

    @After
    fun tearDown() {
        reminders.cancel()
        db.close()
        server.shutdown()
    }

    @Test
    fun einrichtenUndJetztAbgleichenVomHauptthread() = runBlocking {
        assertSame("Test läuft im Hauptthread", Looper.getMainLooper().thread, Thread.currentThread())
        repo.saveDay(DayEntity(date = LocalDate.of(2026, 12, 1), startMinute = 300, endMinute = 1440, countryCode = "DE"), false, false, false)

        val address = "127.0.0.1:${server.port}"
        assertEquals("http://127.0.0.1:${server.port}", manager.testServer(address))
        val plan = manager.beginSetup(address, "fahrer@example.com", "geheim")
        assertEquals(SyncSetup.Plan.UPLOAD_ALL, plan)
        manager.finishSetup(plan)
        val state = manager.syncNow()

        assertTrue("Abgleich erfolgreich: $state", state is SyncState.Ok)
        assertTrue("Tag ist auf dem Server", stored.keys.any { it.startsWith("/api/collections/fb_days/records|") })
        assertTrue("Owner gesetzt", stored.values.all { it.getString("owner") == "testkonto00001" })
        assertTrue("Antworten wurden gelesen", bodyReads.isNotEmpty())
        assertTrue("Netzwerk im Hauptthread: $onMain", onMain.isEmpty())
    }

    @Test
    fun clientLiestAntwortenNieImHauptthread() = runBlocking {
        val client = PocketBaseClient(
            "http://127.0.0.1:${server.port}", TailscaleGuard(allowLoopback = true),
            OkHttpClient.Builder().eventListener(watcher).build(),
        )
        client.check()
        val login = client.login("fahrer@example.com", "geheim")
        client.refresh(login.token)
        client.upsert(listOf(SyncRecord(SyncCollections.DAYS, "2026-12-02", false, JSONObject().put("km", 1))), login.userId, "handy", login.token)
        assertEquals(1, client.list(SyncCollections.DAYS, null, 10, login.token).size)
        assertTrue(bodyReads.size >= 5)
        assertTrue("Netzwerk im Hauptthread: $onMain", onMain.isEmpty())
    }
}
