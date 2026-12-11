package de.fernfahrer.fahrtenbuch

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import de.fernfahrer.fahrtenbuch.ui.AppRoot
import de.fernfahrer.fahrtenbuch.ui.theme.FahrtenbuchTheme
import de.fernfahrer.fahrtenbuch.work.TruckBluetoothNotifier
import de.fernfahrer.fahrtenbuch.work.TruckBluetoothRules
import de.fernfahrer.fahrtenbuch.work.epochToLocal
import java.time.LocalDateTime
import java.time.YearMonth

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            FahrtenbuchTheme {
                AppRoot()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Abgleich beim Öffnen und live, solange die App sichtbar ist (falls eingerichtet)
        (application as FahrtenbuchApp).sync.setAppVisible(true)
    }

    override fun onStop() {
        (application as FahrtenbuchApp).sync.setAppVisible(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /**
     * „Arbeit beenden“ aus der Erinnerung: Zeitpunkt merken, die App fragt dann nach dem km-Stand.
     * „Arbeit beginnen“ aus der LKW-Bluetooth-Meldung: Arbeit ab dem Verbinden beginnen.
     */
    private fun handleIntent(intent: Intent?) {
        val app = application as FahrtenbuchApp
        // Bluetooth-Meldung: Uhrzeit des Verbindens/Trennens, wenn bald danach getippt
        val at = TruckBluetoothRules.effectiveTime(epochToLocal(intent?.getLongExtra(EXTRA_AT, 0L) ?: 0L), LocalDateTime.now())
        if (intent?.action == ACTION_END_WORK) {
            TruckBluetoothNotifier.cancel(this)
            app.endWorkRequests.value = at
            intent.action = null
        } else if (intent?.action == ACTION_START_WORK) {
            TruckBluetoothNotifier.cancel(this)
            app.startWorkRequests.value = at
            intent.action = null
        } else if (intent?.action == ACTION_OPEN_REPORT) {
            val month = intent.getStringExtra(EXTRA_MONTH)?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
            if (month != null) (application as FahrtenbuchApp).reportRequests.value = month
            intent.action = null
        }
    }

    companion object {
        const val ACTION_END_WORK = "de.fernfahrer.fahrtenbuch.ARBEIT_BEENDEN"
        const val ACTION_START_WORK = "de.fernfahrer.fahrtenbuch.ARBEIT_BEGINNEN"
        /** Zeitpunkt des Ereignisses (ms seit 1970), z. B. Trennen des LKW-Bluetooth. */
        const val EXTRA_AT = "zeitpunkt"
        const val ACTION_OPEN_REPORT = "de.fernfahrer.fahrtenbuch.ABRECHNUNG_OEFFNEN"
        const val EXTRA_MONTH = "monat"
    }
}
