package de.fernfahrer.fahrtenbuch.sync

import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** NAS-Client gegen einen nachgebauten Server (ohne Android). Keine echten Adressen oder Zugangsdaten. */
class PocketBaseClientTest {
    private val server = MockWebServer()
    private lateinit var client: PocketBaseClient

    @Before
    fun setUp() {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        // Nur im Test: nachgebauter Server auf 127.0.0.1 erlaubt
        client = PocketBaseClient(server.url("/").toString().trimEnd('/'), TailscaleGuard(allowLoopback = true))
    }

    @After
    fun tearDown() = server.shutdown()

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setBody(body)
        .addHeader("Content-Type", "application/json")

    private inline fun <reified T : Throwable> expect(block: () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return e
            throw AssertionError("Erwartet ${T::class.simpleName}, war ${e::class.simpleName}: ${e.message}", e)
        }
        fail("Erwartet ${T::class.simpleName}")
        throw IllegalStateException()
    }

    @Test
    fun anmeldenLiefertTokenUndKonto() = runBlocking {
        server.enqueue(json(200, """{"token":"tok-123","record":{"id":"abc123def456ghi"}}"""))
        val login = client.login("fahrer@example.com", "geheim")
        assertEquals("tok-123", login.token)
        assertEquals("abc123def456ghi", login.userId)
        val req = server.takeRequest()
        assertEquals("/api/collections/users/auth-with-password", req.path)
        val body = JSONObject(req.body.readUtf8())
        assertEquals("fahrer@example.com", body.getString("identity"))
    }

    @Test
    fun falschesPasswortGibtVerstaendlichenFehler() {
        server.enqueue(json(400, """{"status":400,"message":"Failed to authenticate.","data":{}}"""))
        val e = expect<SyncException.LoginFailed> { runBlocking { client.login("a@example.com", "falsch") } }
        assertTrue(e.message!!.contains("Passwort"))
    }

    @Test
    fun nichtErreichbarMeldetTailscaleHinweis() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        val e = expect<SyncException.Unreachable> { runBlocking { client.check() } }
        assertEquals("NAS nicht erreichbar – ist Tailscale an?", e.message)
        // Server ganz aus
        server.shutdown()
        expect<SyncException.Unreachable> { runBlocking { client.check() } }
    }

    @Test
    fun fehlendeMigrationGibt404Hinweis() {
        server.enqueue(json(200, """{"message":"API is healthy.","code":200}"""))
        server.enqueue(json(404, """{"data":{},"message":"Missing collection context.","status":404}"""))
        val e = expect<SyncException.MissingTables> { runBlocking { client.check() } }
        assertTrue(e.message!!.contains("pb_migrations"))
    }

    @Test
    fun testenErfolgreich() = runBlocking {
        server.enqueue(json(200, """{"message":"API is healthy.","code":200}"""))
        server.enqueue(json(200, """{"items":[],"page":1,"perPage":1,"totalItems":-1,"totalPages":-1}"""))
        client.check()
        assertEquals("/api/health", server.takeRequest().path)
    }

    @Test
    fun abgelaufeneAnmeldungWirdErneuertUndWiederholt() = runBlocking {
        server.enqueue(json(401, """{"status":401,"message":"The request requires valid record authorization token.","data":{}}"""))
        server.enqueue(json(200, """{"items":[{"id":"r1","key":"2026-12-01","deleted":false,"data":{"km":5},"updated":"2026-12-02 10:00:00.123Z"}]}"""))
        var renewed = 0
        val auth = object : AuthSession {
            override val userId = "u1"
            override var token = "alt"
            override suspend fun renew(): String { renewed++; token = "neu"; return token }
        }
        val remote = PocketBaseRemote(client, auth, "handy")
        val records = remote.pull(SyncCollections.DAYS, SyncCursor("2026-12-01 00:00:00.000Z", "abc"), 500)
        assertEquals(1, renewed)
        assertEquals(5, records.single().data.getInt("km"))
        assertEquals("alt", server.takeRequest().getHeader("Authorization"))
        val second = server.takeRequest()
        assertEquals("neu", second.getHeader("Authorization"))
        val filter = second.requestUrl!!.queryParameter("filter")!!
        assertTrue(filter, filter.contains("updated > \"2026-12-01 00:00:00.000Z\""))
        assertEquals("updated,id", second.requestUrl!!.queryParameter("sort"))
    }

    @Test
    fun hochladenAlsBatchMitFesterId() = runBlocking {
        server.enqueue(json(200, """[{"status":200,"body":{}}]"""))
        client.upsert(
            listOf(SyncRecord(SyncCollections.SHIFTS, "k1", false, JSONObject().put("running", true))),
            userId = "u1", device = "tablet", token = "t",
        )
        val req = server.takeRequest()
        assertEquals("/api/batch", req.path)
        val body = JSONObject(req.body.readUtf8()).getJSONArray("requests").getJSONObject(0)
        assertEquals("PUT", body.getString("method"))
        assertEquals("/api/collections/fb_shifts/records", body.getString("url"))
        val rec = body.getJSONObject("body")
        assertEquals(PocketBaseClient.recordId("u1", SyncCollections.SHIFTS, "k1"), rec.getString("id"))
        assertEquals("u1", rec.getString("owner"))
        assertTrue(rec.getJSONObject("data").getBoolean("running"))
    }

    @Test
    fun abgelehnterEintragWirdGemeldet() {
        server.enqueue(json(400, """{"data":{"requests":{"0":{"code":"batch_request_failed","response":{"status":400,"message":"too big"}}}},"message":"Batch transaction failed.","status":400}"""))
        expect<SyncException.Rejected> {
            runBlocking {
                client.upsert(listOf(SyncRecord(SyncCollections.DAYS, "x", false, JSONObject())), "u1", "d", "t")
            }
        }
    }

    @Test
    fun festeIdIstGueltigFuerPocketBase() {
        val id = PocketBaseClient.recordId("abc", SyncCollections.DAYS, "2026-12-01")
        assertTrue(id.matches(Regex("[a-z0-9]{15}")))
        assertEquals(id, PocketBaseClient.recordId("abc", SyncCollections.DAYS, "2026-12-01"))
        assertFalse(id == PocketBaseClient.recordId("abc", SyncCollections.DAYS, "2026-12-02"))
        assertFalse(id == PocketBaseClient.recordId("xyz", SyncCollections.DAYS, "2026-12-01"))
    }

    // ---------- Nur Tailscale-Adressen ----------

    @Test
    fun ohneTestfreigabeIstLocalhostGesperrt() {
        val strict = PocketBaseClient(server.url("/").toString().trimEnd('/'))
        server.enqueue(json(200, "{}"))
        val e = expect<SyncException.NotTailscale> { runBlocking { strict.check() } }
        assertTrue(e.message!!.contains("Tailscale"))
        assertEquals("keine Anfrage ging hinaus", 0, server.requestCount)
    }

    @Test
    fun fremdeAdressenWerdenGesperrt() {
        for (address in listOf("http://192.168.1.20:8091", "http://8.8.8.8:8091", "http://100.128.0.1:8091", "http://[2001:db8::1]:8091")) {
            val c = PocketBaseClient(address)
            expect<SyncException.NotTailscale> { runBlocking { c.check() } }
        }
    }

    @Test
    fun tailscaleBereicheUndNamen() {
        val guard = TailscaleGuard(resolver = { host ->
            when (host) {
                "nas.tail1234.ts.net", "nas" -> listOf(InetAddress.getByName("100.101.102.103"))
                "boese.ts.net" -> listOf(InetAddress.getByName("203.0.113.5"))
                "gemischt" -> listOf(InetAddress.getByName("203.0.113.5"), InetAddress.getByName("100.64.0.9"))
                else -> listOf(InetAddress.getByName("192.168.0.10"))
            }
        })
        assertTrue(guard.isAllowed(InetAddress.getByName("100.64.0.1")))
        assertTrue(guard.isAllowed(InetAddress.getByName("100.127.255.254")))
        assertFalse(guard.isAllowed(InetAddress.getByName("100.63.255.255")))
        assertFalse(guard.isAllowed(InetAddress.getByName("100.128.0.0")))
        assertFalse(guard.isAllowed(InetAddress.getByName("127.0.0.1")))
        assertTrue(guard.isAllowed(InetAddress.getByName("fd7a:115c:a1e0::1")))
        assertFalse(guard.isAllowed(InetAddress.getByName("fd7a:115c:a1e1::1")))
        assertEquals(listOf(InetAddress.getByName("100.101.102.103")), guard.lookup("nas.tail1234.ts.net"))
        assertEquals(listOf(InetAddress.getByName("100.101.102.103")), guard.lookup("nas"))
        assertEquals("nur die Tailscale-Adresse", listOf(InetAddress.getByName("100.64.0.9")), guard.lookup("gemischt"))
        expect<TailscaleGuard.Blocked> { guard.lookup("boese.ts.net") }
        expect<TailscaleGuard.Blocked> { guard.lookup("router.fritz.box") }
    }

    @Test
    fun adresseWirdVereinheitlicht() {
        assertEquals("http://100.101.102.103:8091", TailscaleGuard.normalizeAddress("100.101.102.103"))
        assertEquals("http://100.101.102.103:8091", TailscaleGuard.normalizeAddress(" http://100.101.102.103/ "))
        assertEquals("http://100.101.102.103:9000", TailscaleGuard.normalizeAddress("100.101.102.103:9000"))
        assertEquals("https://nas.tail1234.ts.net:8091", TailscaleGuard.normalizeAddress("https://nas.tail1234.ts.net"))
        assertEquals("http://nas:8091", TailscaleGuard.normalizeAddress("nas"))
        assertNull(TailscaleGuard.normalizeAddress(""))
        assertNull(TailscaleGuard.normalizeAddress("ftp://nas"))
    }

    @Test
    fun liveVerbindungMeldetAenderungen() = runBlocking {
        server.enqueue(
            MockResponse().addHeader("Content-Type", "text/event-stream").setBody(
                "id:x\nevent:PB_CONNECT\ndata:{\"clientId\":\"c1\"}\n\n" +
                    "id:y\nevent:fb_shifts/*\ndata:{\"action\":\"create\",\"record\":{\"device\":\"handy\"}}\n\n",
            ),
        )
        server.enqueue(json(204, ""))
        val changes = mutableListOf<String>()
        var connected = 0
        val listener = RealtimeListener(client, token = { "t" }, onConnected = { connected++ }, onChange = { c, d -> changes += "$c:$d" })
        // Einmal verbinden (run() würde nach dem Ende neu verbinden)
        listener.listenOnce()
        assertEquals(1, connected)
        assertEquals(listOf("fb_shifts:handy"), changes)
        assertEquals("/api/realtime", server.takeRequest(1, TimeUnit.SECONDS)!!.path)
        val sub = server.takeRequest(1, TimeUnit.SECONDS)!!
        val subs = JSONObject(sub.body.readUtf8())
        assertEquals("c1", subs.getString("clientId"))
        assertTrue(subs.getJSONArray("subscriptions").toString().contains("fb_shifts/*"))
        assertEquals("t", sub.getHeader("Authorization"))
    }
}
