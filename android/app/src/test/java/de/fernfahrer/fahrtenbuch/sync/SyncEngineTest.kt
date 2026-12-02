package de.fernfahrer.fahrtenbuch.sync

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Abgleich-Logik ohne Android: ein einfaches Gerät im Speicher gegen die nachgebaute NAS. */
class SyncEngineTest {

    /** Gerät im Speicher: Einträge je Tabelle + Schlüssel, vorgemerkte Änderungen, Lesepositionen. */
    private class MemoryDevice : SyncLocal {
        val rows = mutableMapOf<Pair<String, String>, JSONObject>()
        val outbox = mutableMapOf<Pair<String, String>, Long>()
        val known = mutableSetOf<Pair<String, String>>()
        val cursors = mutableMapOf<String, SyncCursor>()
        private var seq = 0L

        fun put(c: String, k: String, data: JSONObject) {
            rows[c to k] = data
            outbox[c to k] = ++seq
        }

        fun delete(c: String, k: String) {
            rows.remove(c to k)
            outbox[c to k] = ++seq
        }

        override suspend fun pending(limit: Int) = outbox.entries.sortedBy { it.value }.take(limit)
            .map { (k, s) -> PendingChange(k.first, k.second, s, rows[k]) }

        override suspend fun confirmPushed(changes: List<PendingChange>) {
            for (c in changes) {
                val k = c.collection to c.key
                if (outbox[k] == c.seq) outbox.remove(k)
                known += k
            }
        }

        override suspend fun apply(collection: String, records: List<SyncRecord>): Int {
            var n = 0
            for (r in records) {
                val k = collection to r.key
                when (SyncRules.decide(r, LocalState(rows[k], k in outbox, k in known))) {
                    ApplyAction.SKIP -> Unit
                    ApplyAction.UPSERT -> { rows[k] = r.data; n++ }
                    ApplyAction.DELETE -> { rows.remove(k); n++ }
                    ApplyAction.DELETE_AND_DROP_PENDING -> { rows.remove(k); outbox.remove(k); n++ }
                }
                known += k
            }
            return n
        }

        override suspend fun normalize() = 0
        override fun cursor(collection: String) = cursors[collection]
        override fun setCursor(collection: String, cursor: SyncCursor) { cursors[collection] = cursor }
    }

    private val server = FakeRemote()
    private val phone = MemoryDevice()
    private val tablet = MemoryDevice()
    private fun sync(d: MemoryDevice) = runBlocking { SyncEngine(d, server).sync() }
    private fun day(km: Int) = JSONObject().put("km", km)
    private val D = SyncCollections.DAYS

    @Test
    fun neuerEintragKommtAufDemAnderenGeraetAn() {
        phone.put(D, "2026-12-01", day(100))
        sync(phone)
        sync(tablet)
        assertEquals(100, tablet.rows[D to "2026-12-01"]!!.getInt("km"))
        assertTrue(phone.outbox.isEmpty())
        assertTrue("Übernommenes wird nicht wieder hochgeladen", tablet.outbox.isEmpty())
    }

    @Test
    fun geaendertUndGeloeschtKommtAn() {
        phone.put(D, "2026-12-01", day(100))
        sync(phone); sync(tablet)
        phone.put(D, "2026-12-01", day(150))
        sync(phone); sync(tablet)
        assertEquals(150, tablet.rows[D to "2026-12-01"]!!.getInt("km"))
        tablet.delete(D, "2026-12-01")
        sync(tablet); sync(phone)
        assertNull(phone.rows[D to "2026-12-01"])
        assertTrue(server.get(D, "2026-12-01")!!.deleted)
    }

    @Test
    fun gleichzeitigOfflineGeaendertLetzteAenderungGewinnt() {
        phone.put(D, "2026-12-01", day(100))
        sync(phone); sync(tablet)
        // beide offline
        phone.put(D, "2026-12-01", day(111))
        tablet.put(D, "2026-12-01", day(222))
        // Tablet kommt zuerst online, das Handy danach → Handy ist die letzte Änderung (Server-Zeit)
        sync(tablet)
        sync(phone)
        sync(tablet)
        assertEquals(111, server.get(D, "2026-12-01")!!.data.getInt("km"))
        assertEquals(111, tablet.rows[D to "2026-12-01"]!!.getInt("km"))
        assertEquals(111, phone.rows[D to "2026-12-01"]!!.getInt("km"))
    }

    @Test
    fun grabsteinVerhindertZurueckkommen() {
        phone.put(D, "2026-12-01", day(100))
        sync(phone); sync(tablet)
        phone.delete(D, "2026-12-01")
        // Tablet ändert offline denselben (schon abgeglichenen) Eintrag
        tablet.put(D, "2026-12-01", day(999))
        sync(phone)
        sync(tablet)
        sync(phone)
        assertNull("Gelöschtes kommt nicht zurück", tablet.rows[D to "2026-12-01"])
        assertNull(phone.rows[D to "2026-12-01"])
        assertTrue(server.get(D, "2026-12-01")!!.deleted)
        assertTrue(tablet.outbox.isEmpty())
    }

    @Test
    fun altesGeraetLaedtGeloeschtesNichtWiederHoch() {
        phone.put(D, "a", day(1)); phone.put(D, "b", day(2))
        sync(phone); sync(tablet)
        phone.delete(D, "a")
        sync(phone)
        // Tablet war lange offline, hat aber nichts geändert → lädt nichts hoch und löscht „a“
        sync(tablet)
        assertEquals(setOf("b"), tablet.rows.keys.map { it.second }.toSet())
        assertTrue(server.get(D, "a")!!.deleted)
    }

    @Test
    fun neuAngelegterEintragNachFremdemLoeschenBleibt() {
        // Handy löscht Tag „x“; das Tablet hat ihn nie gekannt und legt offline selbst „x“ an
        phone.put(D, "x", day(1))
        sync(phone)
        phone.delete(D, "x")
        sync(phone)
        tablet.put(D, "x", day(5))
        sync(tablet)
        assertEquals(5, tablet.rows[D to "x"]!!.getInt("km"))
        assertFalse(server.get(D, "x")!!.deleted)
        sync(phone)
        assertEquals(5, phone.rows[D to "x"]!!.getInt("km"))
    }

    @Test
    fun keineDoppeltenSchluessel() {
        // Beide legen offline denselben Tag an → ein Eintrag auf der NAS, gleicher Inhalt überall
        phone.put(D, "2026-12-02", day(10))
        tablet.put(D, "2026-12-02", day(20))
        sync(phone); sync(tablet); sync(phone)
        assertEquals(1, server.all.count { it.key == "2026-12-02" })
        assertEquals(phone.rows[D to "2026-12-02"]!!.getInt("km"), tablet.rows[D to "2026-12-02"]!!.getInt("km"))
    }

    @Test
    fun wiederaufnahmeNachAbbruch() {
        repeat(130) { phone.put(D, "k$it", day(it)) }
        // Netz bricht beim zweiten Hochladen ab
        val engine = SyncEngine(phone, server, pushBatch = 50)
        runBlocking {
            engine.pullAll()
            server.failNext = 0
            server.push(emptyList()) // nichts
        }
        server.failNext = 0
        runCatching {
            runBlocking {
                // erste Runde gelingt, dann Abbruch
                val first = phone.pending(50)
                server.push(first.map { SyncRecord(it.collection, it.key, false, it.data!!) })
                phone.confirmPushed(first)
                server.failNext = 1
                engine.pushAll()
            }
        }
        assertEquals(80, phone.outbox.size)
        // Später: alles kommt an, nichts doppelt
        sync(phone)
        assertTrue(phone.outbox.isEmpty())
        assertEquals(130, server.live(D).size)
        // Abholen bricht ab → nächster Versuch holt den Rest
        server.failNext = 1
        runCatching { sync(tablet) }
        sync(tablet)
        assertEquals(130, tablet.rows.size)
    }

    @Test
    fun waehrendDesHochladensGeaendertGehtNichtVerloren() {
        phone.put(D, "a", day(1))
        val changes = runBlocking { phone.pending(10) }
        phone.put(D, "a", day(2)) // Änderung während des Hochladens
        runBlocking {
            server.push(changes.map { SyncRecord(it.collection, it.key, false, it.data!!) })
            phone.confirmPushed(changes)
        }
        assertTrue("neue Änderung bleibt vorgemerkt", (D to "a") in phone.outbox)
        sync(phone)
        assertEquals(2, server.get(D, "a")!!.data.getInt("km"))
    }

    @Test
    fun vergleichIgnoriertReihenfolgeUndZahlformat() {
        assertTrue(SyncJson.same(JSONObject("""{"a":1,"b":2.0}"""), JSONObject("""{"b":2,"a":1}""")))
        assertFalse(SyncJson.same(JSONObject("""{"a":null}"""), JSONObject("""{"a":0}""")))
    }
}
