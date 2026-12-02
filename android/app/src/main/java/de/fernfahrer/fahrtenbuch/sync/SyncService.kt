package de.fernfahrer.fahrtenbuch.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import de.fernfahrer.fahrtenbuch.FahrtenbuchApp
import de.fernfahrer.fahrtenbuch.MainActivity
import de.fernfahrer.fahrtenbuch.R
import de.fernfahrer.fahrtenbuch.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Ruhiger Vordergrund-Dienst auf dem Aufzeichnungsgerät (Tablet im LKW, am Strom): hält die
 * Live-Verbindung zur NAS, damit „Arbeit beginnen/beenden“ auf dem Handy die Aufzeichnung samt
 * Grenz-Erkennung hier innerhalb von Sekunden startet bzw. stoppt. Kommt das Netz zurück (z. B.
 * Handy-Hotspot), wird sofort nachgeholt. Kein GPS – das macht nur der [de.fernfahrer.fahrtenbuch.work.TrackingService].
 */
class SyncService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var live: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel(this)
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(),
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Vordergrund-Dienst nicht erlaubt", e)
            stopSelf()
            return START_NOT_STICKY
        }
        val app = application as FahrtenbuchApp
        if (!shouldRun(app.settings)) {
            // z. B. vom System neu gestartet, obwohl inzwischen abgemeldet
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = app.sync
        if (live?.isActive != true) live = scope.launch { manager.runLive() }
        if (networkCallback == null) {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    manager.syncSoon(NETWORK_DELAY_MS)
                }
            }
            try {
                cm?.registerDefaultNetworkCallback(cb)
                networkCallback = cb
            } catch (e: Exception) {
                Log.w(TAG, "Netz-Überwachung nicht möglich", e)
            }
        }
        manager.syncSoon(0)
        return START_STICKY
    }

    override fun onDestroy() {
        networkCallback?.let {
            runCatching { (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it) }
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("Abgleich mit der NAS")
        .setContentText("Dieses Gerät zeichnet auf und wartet auf „Arbeit beginnen“ vom Handy.")
        .setOngoing(true)
        .setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setContentIntent(
            PendingIntent.getActivity(
                this, 0,
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        .build()

    companion object {
        private const val TAG = "SyncService"
        const val CHANNEL_ID = "abgleich"
        private const val NOTIFICATION_ID = 4712
        private const val NETWORK_DELAY_MS = 3_000L

        /** Wurde der Dienst in diesem Prozess gestartet? */
        @Volatile private var requested = false

        /** Läuft nur auf dem Aufzeichnungsgerät und nur mit eingerichtetem Abgleich. */
        fun shouldRun(settings: Settings): Boolean =
            settings.syncAccount.value != null && settings.map.value.trackingEnabled

        /** Dienst passend zu Anmeldung und Aufzeichnungsgerät starten oder beenden. */
        fun update(context: Context, settings: Settings) {
            try {
                if (shouldRun(settings)) {
                    ContextCompat.startForegroundService(context, Intent(context, SyncService::class.java))
                    requested = true
                } else if (requested) {
                    context.stopService(Intent(context, SyncService::class.java))
                    requested = false
                }
            } catch (e: Exception) {
                // Android erlaubt den Start aus dem Hintergrund nicht immer; beim nächsten Öffnen erneut.
                Log.w(TAG, "Start nicht erlaubt", e)
            }
        }

        fun createChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val channel = NotificationChannel(CHANNEL_ID, "Abgleich mit der NAS", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Zeigt an, dass das Aufzeichnungsgerät auf Änderungen vom anderen Gerät wartet."
                setShowBadge(false)
            }
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }
}
