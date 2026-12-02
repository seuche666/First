package de.fernfahrer.fahrtenbuch.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Zustand des Abgleichs für die Anzeige. */
sealed interface SyncState {
    /** Abgleich nicht eingerichtet – App arbeitet nur lokal. */
    data object Off : SyncState
    data object Running : SyncState
    /** Zuletzt erfolgreich um [atMillis]. */
    data class Ok(val atMillis: Long, val failed: Int = 0) : SyncState
    /** Fehlgeschlagen ([message] auf Deutsch); [lastOkMillis] = letzter Erfolg oder 0. */
    data class Failed(val message: String, val lastOkMillis: Long, val loginProblem: Boolean = false) : SyncState
}

/**
 * Führt Abgleiche nacheinander aus (nie zwei gleichzeitig) und meldet danach, ob sich Daten
 * geändert haben (→ Aufzeichnung/Erinnerung anpassen). Ohne Android-Abhängigkeiten außer Room.
 */
class SyncRunner(
    private val store: SyncLocal,
    /** NAS-Zugang; null = Abgleich nicht eingerichtet. */
    private val remote: () -> SyncRemote?,
    /** Nach einem Abgleich, der Daten auf diesem Gerät geändert hat. */
    private val afterChange: suspend () -> Unit = {},
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow<SyncState>(SyncState.Off)
    val state: StateFlow<SyncState> = _state.asStateFlow()

    private var lastOk = 0L

    fun reset(lastOkMillis: Long = 0L) {
        lastOk = lastOkMillis
        _state.value = if (remote() == null) SyncState.Off else SyncState.Ok(lastOkMillis)
    }

    /** Einmal abgleichen. Gibt null zurück, wenn nicht eingerichtet; wirft keine Fehler. */
    suspend fun sync(): SyncOutcome? = mutex.withLock {
        val r = remote() ?: run { _state.value = SyncState.Off; return null }
        _state.value = SyncState.Running
        try {
            val outcome = SyncEngine(store, r).sync()
            lastOk = nowMillis()
            _state.value = SyncState.Ok(lastOk, outcome.failed)
            if (outcome.received > 0) afterChange()
            outcome
        } catch (e: SyncException) {
            _state.value = SyncState.Failed(e.message.orEmpty(), lastOk, e is SyncException.LoginFailed)
            null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.value = SyncState.Failed("Abgleich fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}", lastOk)
            null
        }
    }
}
