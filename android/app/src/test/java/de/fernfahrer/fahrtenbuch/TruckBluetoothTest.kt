package de.fernfahrer.fahrtenbuch

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import de.fernfahrer.fahrtenbuch.data.TruckBluetooth
import de.fernfahrer.fahrtenbuch.work.TruckBluetoothReceiver
import de.fernfahrer.fahrtenbuch.work.TruckBluetoothRules
import de.fernfahrer.fahrtenbuch.work.TruckBluetoothRules.Action
import de.fernfahrer.fahrtenbuch.work.TruckBluetoothRules.Event
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.LocalDateTime

/** Erinnerung über das LKW-Bluetooth: Regeln, Meldungen beim Verbinden/Trennen, Antippen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TruckBluetoothTest {
    private val app = ApplicationProvider.getApplicationContext<FahrtenbuchApp>()
    private val notifications get() = shadowOf(app.getSystemService(NotificationManager::class.java))
    private val truck = "AA:BB:CC:DD:EE:01"
    private val other = "AA:BB:CC:DD:EE:02"

    @Before
    fun setUp() {
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.BLUETOOTH_CONNECT)
        app.settings.setTruckBluetooth(TruckBluetooth(truck, "LKW"))
    }

    @After
    fun tearDown() {
        app.settings.setTruckBluetooth(null)
    }

    private fun send(action: String, address: String) {
        val device = app.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(address)
        TruckBluetoothReceiver().onReceive(app, Intent(action).putExtra(BluetoothDevice.EXTRA_DEVICE, device))
        // Der Empfänger arbeitet im Hintergrund weiter
        repeat(40) {
            Thread.sleep(25)
            ShadowLooper.idleMainLooper()
        }
    }

    private fun titles() = notifications.allNotifications.map { shadowOf(it).contentTitle.toString() }

    @Test
    fun regeln() {
        assertEquals(Action.ASK_START, TruckBluetoothRules.decide(Event.CONNECTED, workRunning = false))
        assertEquals(Action.CLEAR, TruckBluetoothRules.decide(Event.CONNECTED, workRunning = true))
        assertEquals(Action.ASK_END, TruckBluetoothRules.decide(Event.DISCONNECTED, workRunning = true))
        assertEquals(Action.CLEAR, TruckBluetoothRules.decide(Event.DISCONNECTED, workRunning = false))

        val off = LocalDateTime.of(2026, 12, 11, 15, 0)
        assertEquals(off, TruckBluetoothRules.effectiveTime(off, off.plusMinutes(20)))
        assertEquals(off.plusHours(2), TruckBluetoothRules.effectiveTime(off, off.plusHours(2)))
        assertEquals(off, TruckBluetoothRules.effectiveTime(null, off))
    }

    @Test
    fun verbindenOhneArbeitFragtNachArbeitsbeginn() {
        send(BluetoothDevice.ACTION_ACL_CONNECTED, truck)
        assertEquals(listOf("LKW verbunden – Arbeit beginnen?"), titles())
        val n = notifications.allNotifications.single()
        assertEquals(listOf("Arbeit beginnen"), n.actions.map { it.title.toString() })
    }

    @Test
    fun anderesGeraetWirdIgnoriert() {
        send(BluetoothDevice.ACTION_ACL_CONNECTED, other)
        assertTrue(titles().isEmpty())
    }

    @Test
    fun trennenBeiLaufenderArbeitFragtUndLaeuftNochSchliesst() {
        runBlocking { app.repository.startWork(LocalDateTime.now().minusHours(3)) }
        send(BluetoothDevice.ACTION_ACL_DISCONNECTED, truck)
        assertEquals(listOf("LKW aus – läuft die Arbeit noch?"), titles())
        assertEquals(listOf("Läuft noch", "Arbeit beenden"), notifications.allNotifications.single().actions.map { it.title.toString() })

        // „Läuft noch“: Meldung weg, Arbeit läuft weiter
        TruckBluetoothReceiver().onReceive(app, Intent(TruckBluetoothReceiver.ACTION_STILL_WORKING))
        assertTrue(titles().isEmpty())
        assertTrue(runBlocking { app.repository.getRunningShift() } != null)

        // LKW wieder an, während die Arbeit läuft: keine neue Frage
        send(BluetoothDevice.ACTION_ACL_CONNECTED, truck)
        assertTrue(titles().isEmpty())
    }

    @Test
    fun arbeitBeginnenAusDerMeldungNimmtDieUhrzeitDesVerbindens() {
        val connectedAt = System.currentTimeMillis() - 10 * 60_000
        val intent = Intent(app, MainActivity::class.java)
            .setAction(MainActivity.ACTION_START_WORK)
            .putExtra(MainActivity.EXTRA_AT, connectedAt)
        Robolectric.buildActivity(MainActivity::class.java, intent).create()
        val at = app.startWorkRequests.value
        val expected = de.fernfahrer.fahrtenbuch.work.epochToLocal(connectedAt)
        assertEquals(expected, at)
    }
}
