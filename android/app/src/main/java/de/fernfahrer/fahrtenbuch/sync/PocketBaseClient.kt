package de.fernfahrer.fahrtenbuch.sync

import java.io.IOException
import java.math.BigInteger
import java.net.Proxy
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Spricht mit der eigenen PocketBase (ab v0.23) auf der NAS. Alle Anfragen gehen durch die
 * [TailscaleGuard]-Sperre. Fehler werden als [SyncException] mit deutschem Text gemeldet.
 */
class PocketBaseClient(
    baseUrl: String,
    private val guard: TailscaleGuard = TailscaleGuard(),
    http: OkHttpClient? = null,
) {
    private val base: HttpUrl = baseUrl.toHttpUrlOrNull() ?: throw SyncException.BadAddress()

    private val http: OkHttpClient = (http ?: OkHttpClient()).newBuilder()
        .proxy(Proxy.NO_PROXY)
        .dns(guard)
        .addInterceptor(guard)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Für die Live-Verbindung: lange Lesezeit (PocketBase meldet sich spätestens alle paar Minuten). */
    val streamingHttp: OkHttpClient = this.http.newBuilder().readTimeout(6, TimeUnit.MINUTES).build()

    data class Login(val token: String, val userId: String)

    /** Läuft unter der Adresse eine PocketBase mit den Fahrtenbuch-Tabellen? */
    suspend fun check() {
        val health = call(get(url("api", "health")), null)
        if (!health.isSuccessful) throw SyncException.NotPocketBase()
        val probe = call(get(url("api", "collections", SyncCollections.DAYS, "records").newBuilder()
            .addQueryParameter("perPage", "1").addQueryParameter("skipTotal", "1").build()), null)
        when {
            probe.code == 404 -> throw SyncException.MissingTables()
            !probe.isSuccessful -> throw SyncException.Server(probe.code)
        }
    }

    suspend fun login(email: String, password: String): Login {
        val body = JSONObject().put("identity", email).put("password", password)
        return call(post(url("api", "collections", "users", "auth-with-password"), body), null).let { r ->
            when {
                r.code == 400 || r.code == 401 || r.code == 403 -> throw SyncException.LoginFailed()
                r.code == 404 -> throw SyncException.NotPocketBase()
                !r.isSuccessful -> throw SyncException.Server(r.code)
            }
            parseLogin(r)
        }
    }

    /** Anmeldung verlängern; null, wenn sie abgelaufen ist. */
    suspend fun refresh(token: String): Login? =
        call(post(url("api", "collections", "users", "auth-refresh"), JSONObject()), token).let { r ->
            when {
                r.code == 401 || r.code == 403 || r.code == 404 -> null
                !r.isSuccessful -> throw SyncException.Server(r.code)
                else -> parseLogin(r)
            }
        }

    private fun parseLogin(r: HttpResult): Login {
        val json = JSONObject(r.body)
        return Login(json.getString("token"), json.getJSONObject("record").getString("id"))
    }

    /** Einträge einer Tabelle nach (updated, id) > [after], sortiert. */
    suspend fun list(collection: String, after: SyncCursor?, limit: Int, token: String): List<SyncRecord> {
        val builder = url("api", "collections", collection, "records").newBuilder()
            .addQueryParameter("perPage", limit.toString())
            .addQueryParameter("skipTotal", "1")
            .addQueryParameter("sort", "updated,id")
        if (after != null) {
            val u = quote(after.updated)
            builder.addQueryParameter(
                "filter",
                if (after.id.isEmpty()) "updated >= $u" else "(updated > $u || (updated = $u && id > ${quote(after.id)}))",
            )
        }
        return call(get(builder.build()), token).let { r ->
            ensureOk(r)
            val items = JSONObject(r.body).getJSONArray("items")
            (0 until items.length()).map { i ->
                val o = items.getJSONObject(i)
                SyncRecord(
                    collection = collection,
                    key = o.getString("key"),
                    deleted = o.optBoolean("deleted", false),
                    data = o.optJSONObject("data") ?: JSONObject(),
                    updated = o.optString("updated"),
                    id = o.getString("id"),
                    device = o.optString("device"),
                )
            }
        }
    }

    /** Einträge anlegen oder ersetzen – alle zusammen oder keiner (Batch-API). */
    suspend fun upsert(records: List<SyncRecord>, userId: String, device: String, token: String) {
        if (records.isEmpty()) return
        val requests = JSONArray()
        for (rec in records) {
            requests.put(
                JSONObject()
                    .put("method", "PUT")
                    .put("url", "/api/collections/${rec.collection}/records")
                    .put(
                        "body",
                        JSONObject()
                            .put("id", recordId(userId, rec.collection, rec.key))
                            .put("owner", userId)
                            .put("key", rec.key)
                            .put("deleted", rec.deleted)
                            .put("device", device)
                            // Grabsteine ohne Inhalt (spart Platz, z. B. bei Strecken)
                            .put("data", if (rec.deleted) JSONObject() else rec.data),
                    ),
            )
        }
        call(post(url("api", "batch"), JSONObject().put("requests", requests)), token).let { r ->
            if (r.code == 400) {
                val text = r.body
                if (text.contains("\"status\":404")) throw SyncException.MissingTables()
                throw SyncException.Rejected(text.take(300))
            }
            if (r.code == 403 && records.isNotEmpty()) {
                // Batch-API ausgeschaltet → Migration fehlt oder wurde geändert
                throw SyncException.MissingTables()
            }
            ensureOk(r)
        }
    }

    /** Baut eine Anfrage für die Live-Verbindung (Server-Sent Events). */
    fun realtimeRequest(): Request = Request.Builder().url(url("api", "realtime"))
        .header("Accept", "text/event-stream").build()

    /** Abonniert die Änderungen aller Fahrtenbuch-Tabellen für die Live-Verbindung [clientId]. */
    suspend fun subscribe(clientId: String, token: String) {
        val subs = JSONArray().apply { SyncCollections.ORDER.forEach { put("$it/*") } }
        call(post(url("api", "realtime"), JSONObject().put("clientId", clientId).put("subscriptions", subs)), token)
            .let { ensureOk(it) }
    }

    // ---------------------------------------------------------------------------------------------

    private fun url(vararg segments: String): HttpUrl =
        base.newBuilder().apply { segments.forEach { addPathSegment(it) } }.build()

    private fun get(url: HttpUrl) = Request.Builder().url(url).get()

    private fun post(url: HttpUrl, body: JSONObject) =
        Request.Builder().url(url).post(body.toString().toRequestBody(JSON))

    /** Antwort des Servers – Code und vollständig gelesener Text. */
    class HttpResult(val code: Int, val body: String) {
        val isSuccessful: Boolean get() = code in 200..299
    }

    /**
     * Führt die Anfrage aus und liest die Antwort **vollständig im IO-Thread** (auch Body und Schließen):
     * Netzwerkzugriff im Hauptthread würde Android mit NetworkOnMainThreadException abbrechen.
     */
    private suspend fun call(builder: Request.Builder, token: String?): HttpResult = withContext(Dispatchers.IO) {
        if (token != null) builder.header("Authorization", token)
        try {
            http.newCall(builder.build()).execute().use { r -> HttpResult(r.code, r.body?.string().orEmpty()) }
        } catch (e: TailscaleGuard.Blocked) {
            throw SyncException.NotTailscale(e.host)
        } catch (e: IOException) {
            throw SyncException.Unreachable(e)
        }
    }

    private fun ensureOk(r: HttpResult) {
        when {
            r.isSuccessful -> Unit
            r.code == 401 || r.code == 403 -> throw Unauthorized()
            r.code == 404 -> throw SyncException.MissingTables()
            else -> throw SyncException.Server(r.code)
        }
    }

    /** Anmeldung abgelaufen (wird intern mit neuer Anmeldung wiederholt). */
    class Unauthorized : IOException("401")

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        private fun quote(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        /**
         * Datensatz-Id in PocketBase (15 Zeichen a–z, 0–9), fest aus Konto, Tabelle und Schlüssel
         * berechnet: So ersetzt jedes Gerät denselben Datensatz, und es entsteht nie ein zweiter.
         */
        fun recordId(userId: String, collection: String, key: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest("$userId/$collection/$key".toByteArray())
            return BigInteger(1, digest).toString(36).padStart(15, '0').take(15)
        }
    }
}
