package de.fernfahrer.fahrtenbuch.work

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import de.fernfahrer.fahrtenbuch.FahrtenbuchApp
import de.fernfahrer.fahrtenbuch.MainActivity
import de.fernfahrer.fahrtenbuch.R
import de.fernfahrer.fahrtenbuch.data.TruckBluetooth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Erinnerung über das Bluetooth des LKW: Verbindet sich das Gerät mit dem gewählten LKW-Bluetooth und
 * es läuft keine Arbeit → „Arbeit beginnen?“. Wird die Verbindung getrennt, während die Arbeit läuft →
 * „Arbeit beenden?“ mit „Läuft noch“ (nichts passiert) und „Arbeit beenden“ (App öffnet sich mit der
 * km-Abfrage). Entscheidungen ohne Android in [decide] und [effectiveTime].
 */
object TruckBluetoothRules {
    enum class Event { CONNECTED, DISCONNECTED }

    enum class Action {
        /** Meldung „Arbeit beginnen?“ zeigen. */
        ASK_START,

        /** Meldung „Arbeit beenden?“ zeigen. */
        ASK_END,

        /** Offene Meldung entfernen (z. B. LKW wieder an, bevor man „Läuft noch“ getippt hat). */
        CLEAR,
    }

    fun decide(event: Event, workRunning: Boolean): Action = when (event) {
        Event.CONNECTED -> if (workRunning) Action.CLEAR else Action.ASK_START
        Event.DISCONNECTED -> if (workRunning) Action.ASK_END else Action.CLEAR
    }

    /** Wie lange nach dem Verbinden/Trennen noch dessen Uhrzeit eingetragen wird. */
    val MAX_DELAY: Duration = Duration.ofMinutes(60)

    /**
     * Uhrzeit für Arbeitsbeginn/-ende: der Moment des Verbindens bzw. Trennens, wenn die Meldung bald
     * danach angetippt wird; sonst (oder ohne Zeitpunkt) die Uhrzeit des Tippens.
     */
    fun effectiveTime(eventAt: LocalDateTime?, tappedAt: LocalDateTime): LocalDateTime =
        if (eventAt != null && !eventAt.isAfter(tappedAt) && Duration.between(eventAt, tappedAt) <= MAX_DELAY) eventAt else tappedAt
}

/** Empfängt Verbinden/Trennen von Bluetooth-Geräten und „Läuft noch“ aus der Meldung. */
class TruckBluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as FahrtenbuchApp
        if (intent.action == ACTION_STILL_WORKING) {
            TruckBluetoothNotifier.cancel(context)
            return
        }
        val event = when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> TruckBluetoothRules.Event.CONNECTED
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> TruckBluetoothRules.Event.DISCONNECTED
            else -> return
        }
        val truck = app.settings.truckBluetooth.value ?: return
        val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
        if (device?.address == null || !device.address.equals(truck.address, ignoreCase = true)) return

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val running = app.repository.getRunningShift() != null
                when (TruckBluetoothRules.decide(event, running)) {
                    TruckBluetoothRules.Action.ASK_START -> TruckBluetoothNotifier.askStart(context, System.currentTimeMillis())
                    TruckBluetoothRules.Action.ASK_END -> TruckBluetoothNotifier.askEnd(context, System.currentTimeMillis())
                    TruckBluetoothRules.Action.CLEAR -> TruckBluetoothNotifier.cancel(context)
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_STILL_WORKING = "de.fernfahrer.fahrtenbuch.LKW_LAEUFT_NOCH"
    }
}

/** Meldungen „Arbeit beginnen?“ / „Arbeit beenden?“ beim Verbinden/Trennen des LKW-Bluetooth. */
object TruckBluetoothNotifier {
    const val NOTIFICATION_ID = 4711

    private fun allowed(context: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun openApp(context: Context, action: String?, at: Long, requestCode: Int): PendingIntent = PendingIntent.getActivity(
        context, requestCode,
        Intent(context, MainActivity::class.java)
            .setAction(action)
            .putExtra(MainActivity.EXTRA_AT, at)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun askStart(context: Context, at: Long) {
        if (!allowed(context)) return
        ReminderScheduler.createChannel(context)
        val start = openApp(context, MainActivity.ACTION_START_WORK, at, 21)
        show(
            context,
            NotificationCompat.Builder(context, ReminderScheduler.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("LKW verbunden – Arbeit beginnen?")
                .setContentText("Es läuft noch keine Arbeitszeit.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setContentIntent(openApp(context, null, at, 20))
                .setAutoCancel(true)
                .addAction(0, "Arbeit beginnen", start)
                .build(),
        )
    }

    fun askEnd(context: Context, at: Long) {
        if (!allowed(context)) return
        ReminderScheduler.createChannel(context)
        val still = PendingIntent.getBroadcast(
            context, 22,
            Intent(context, TruckBluetoothReceiver::class.java).setAction(TruckBluetoothReceiver.ACTION_STILL_WORKING),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val end = openApp(context, MainActivity.ACTION_END_WORK, at, 23)
        show(
            context,
            NotificationCompat.Builder(context, ReminderScheduler.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("LKW aus – läuft die Arbeit noch?")
                .setContentText("„Arbeit beenden“ öffnet die App mit der km-Abfrage.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setContentIntent(openApp(context, null, at, 24))
                .setAutoCancel(true)
                .addAction(0, "Läuft noch", still)
                .addAction(0, "Arbeit beenden", end)
                .build(),
        )
    }

    private fun show(context: Context, notification: android.app.Notification) {
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            // Berechtigung wurde entzogen – nichts zu tun
        }
    }

    fun cancel(context: Context) = NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
}

/** Gekoppelte Bluetooth-Geräte zur Auswahl in den Einstellungen. */
object TruckBluetoothDevices {
    /** Braucht ab Android 12 die Berechtigung „Geräte in der Nähe“ (BLUETOOTH_CONNECT). */
    val permission: String? = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else null

    fun hasPermission(context: Context) =
        permission == null || ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** null = kein Bluetooth auf dem Gerät. */
    @SuppressLint("MissingPermission")
    fun bonded(context: Context): List<TruckBluetooth>? {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        if (!hasPermission(context)) return emptyList()
        return try {
            adapter.bondedDevices.orEmpty()
                .map { TruckBluetooth(it.address, it.name?.takeIf { n -> n.isNotBlank() } ?: it.address) }
                .sortedBy { it.name.lowercase() }
        } catch (e: SecurityException) {
            emptyList()
        }
    }
}

/** Zeitpunkt aus der Meldung (ms seit 1970) als lokale Uhrzeit. */
internal fun epochToLocal(ms: Long): LocalDateTime? =
    if (ms <= 0) null else LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault())
