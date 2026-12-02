package de.fernfahrer.fahrtenbuch.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import de.fernfahrer.fahrtenbuch.FahrtenbuchApp
import de.fernfahrer.fahrtenbuch.data.SyncAccount
import de.fernfahrer.fahrtenbuch.sync.SyncException
import de.fernfahrer.fahrtenbuch.sync.SyncManager
import de.fernfahrer.fahrtenbuch.sync.SyncSetup
import de.fernfahrer.fahrtenbuch.sync.SyncState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Abschnitt „Abgleich“ in den Einstellungen: Anmelden, erster Abgleich, Status. */
class SyncViewModel(private val manager: SyncManager, lastServer: String) : ViewModel() {
    val account: StateFlow<SyncAccount?> = manager.account
    val state: StateFlow<SyncState> = manager.state
    val pending: Flow<Int> = manager.pendingCount

    val address = MutableStateFlow(lastServer)
    val email = MutableStateFlow("")
    val password = MutableStateFlow("")

    private val _busy = MutableStateFlow<String?>(null)
    /** Text, solange etwas läuft (z. B. „Melde an …“); null = nichts. */
    val busy: StateFlow<String?> = _busy.asStateFlow()

    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    /** Ergebnis der letzten Aktion (Text, ist Fehler). */
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()

    private val _confirm = MutableStateFlow<SyncSetup.Plan?>(null)
    /** Erster Abgleich wartet auf Bestätigung. */
    val confirm: StateFlow<SyncSetup.Plan?> = _confirm.asStateFlow()

    private fun run(text: String, block: suspend () -> Unit) {
        if (_busy.value != null) return
        _busy.value = text
        _message.value = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: SyncException) {
                _message.value = e.message.orEmpty() to true
            } catch (e: Exception) {
                _message.value = "Fehler: ${e.localizedMessage ?: e.javaClass.simpleName}" to true
            } finally {
                _busy.value = null
            }
        }
    }

    fun test() = run("Prüfe die Verbindung …") {
        val url = manager.testServer(address.value)
        address.value = url
        _message.value = "Verbindung in Ordnung – die Fahrtenbuch-PocketBase antwortet." to false
    }

    fun login() = run("Melde an …") {
        if (email.value.isBlank() || password.value.isEmpty()) throw SyncException.LoginFailed("Bitte E-Mail und Passwort eingeben.")
        val plan = manager.beginSetup(address.value, email.value, password.value)
        _confirm.value = plan
    }

    fun confirmSetup() {
        val plan = _confirm.value ?: return
        _confirm.value = null
        run(if (plan == SyncSetup.Plan.UPLOAD_ALL) "Sichere und lade hoch …" else "Sichere und hole die Daten …") {
            val text = manager.finishSetup(plan)
            password.value = ""
            _message.value = text to false
        }
    }

    fun cancelSetup() {
        _confirm.value = null
        manager.cancelSetup()
    }

    fun syncNow() = run("Gleiche ab …") {
        val s = manager.syncNow()
        if (s is SyncState.Ok) _message.value = null
    }

    fun logout() {
        manager.logout()
        _message.value = "Abgemeldet. Die Daten bleiben auf diesem Gerät, es wird nicht mehr abgeglichen." to false
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as FahrtenbuchApp
                SyncViewModel(app.sync, app.settings.lastSyncServer)
            }
        }
    }
}
