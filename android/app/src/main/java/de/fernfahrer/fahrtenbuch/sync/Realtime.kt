package de.fernfahrer.fahrtenbuch.sync

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

/**
 * Live-Verbindung zur NAS (PocketBase-Realtime, Server-Sent Events): meldet über [onChange] jede
 * Änderung in den Fahrtenbuch-Tabellen – z. B. „Arbeit beginnen“ auf dem Handy. Bricht die
 * Verbindung ab (kein Netz, Tailscale aus), wird nach einer Pause neu verbunden.
 */
class RealtimeListener(
    private val client: PocketBaseClient,
    private val token: suspend () -> String,
    private val onConnected: suspend () -> Unit,
    /** [device] = Gerät, das die Änderung hochgeladen hat (eigene Änderungen können ignoriert werden). */
    private val onChange: suspend (collection: String, device: String) -> Unit,
    private val onError: (Throwable) -> Unit = {},
) {
    /** Läuft, bis die Coroutine beendet wird. */
    suspend fun run() {
        var pause = MIN_PAUSE_MS
        while (coroutineContext.isActive) {
            try {
                listenOnce { pause = MIN_PAUSE_MS }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onError(e)
            }
            delay(pause)
            pause = (pause * 2).coerceAtMost(MAX_PAUSE_MS)
        }
    }

    /** Eine Verbindung bis zu ihrem Ende (sichtbar für Tests). */
    internal suspend fun listenOnce(connected: () -> Unit = {}) = coroutineScope {
        val call = client.streamingHttp.newCall(client.realtimeRequest())
        // Wird die Verbindung nicht mehr gebraucht (App im Hintergrund), das blockierende Lesen abbrechen.
        val watcher = launch {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) {
                call.execute().use { r ->
                    if (!r.isSuccessful) throw IOException("Live-Verbindung: ${r.code}")
                    val source = r.body?.source() ?: throw IOException("Live-Verbindung ohne Inhalt")
                    var event = ""
                    val data = StringBuilder()
                    while (true) {
                        ensureActive()
                        val line = source.readUtf8Line() ?: break
                        when {
                            line.startsWith("event:") -> event = line.removePrefix("event:").trim()
                            line.startsWith("data:") -> data.append(line.removePrefix("data:").trim())
                            line.isEmpty() -> {
                                handle(event, data.toString(), connected)
                                event = ""
                                data.setLength(0)
                            }
                        }
                    }
                }
            }
        } catch (e: TailscaleGuard.Blocked) {
            throw SyncException.NotTailscale(e.host)
        } finally {
            watcher.cancel()
        }
    }

    private suspend fun handle(event: String, data: String, connected: () -> Unit) {
        if (event.isEmpty()) return
        if (event == "PB_CONNECT") {
            val clientId = JSONObject(data).getString("clientId")
            try {
                client.subscribe(clientId, token())
            } catch (e: PocketBaseClient.Unauthorized) {
                throw SyncException.LoginFailed("Anmeldung abgelaufen")
            }
            connected()
            onConnected()
        } else {
            val device = runCatching { JSONObject(data).optJSONObject("record")?.optString("device").orEmpty() }
                .getOrDefault("")
            onChange(event.substringBefore('/'), device)
        }
    }

    companion object {
        const val MIN_PAUSE_MS = 5_000L
        const val MAX_PAUSE_MS = 120_000L
    }
}
