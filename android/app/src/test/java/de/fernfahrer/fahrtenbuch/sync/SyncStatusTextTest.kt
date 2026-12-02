package de.fernfahrer.fahrtenbuch.sync

import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncStatusTextTest {
    private val now = java.time.Instant.parse("2026-12-02T10:00:00Z").toEpochMilli()
    private val utc = ZoneOffset.UTC

    @Test
    fun abgeglichenVorZweiMinuten() {
        val s = SyncStatusText.describe(SyncState.Ok(now - 2 * 60_000), 0, now, utc)
        assertEquals("Abgeglichen vor 2 Min.", s.title)
        assertFalse(s.problem)
    }

    @Test
    fun offlineMitWartendenAenderungen() {
        val s = SyncStatusText.describe(SyncState.Failed(SyncException.Unreachable().message!!, now - 3_600_000), 3, now, utc)
        assertEquals("Offline – 3 Änderungen warten", s.title)
        assertTrue(s.detail!!.startsWith("NAS nicht erreichbar – ist Tailscale an?"))
        assertTrue(s.detail!!.contains("vor 1 Std."))
        assertTrue(s.problem)
    }

    @Test
    fun zeitangaben() {
        assertEquals("gerade eben", SyncStatusText.ago(now - 10_000, now, utc))
        assertEquals("vor 59 Min.", SyncStatusText.ago(now - 59 * 60_000, now, utc))
        assertEquals("vor 5 Std.", SyncStatusText.ago(now - 5 * 3_600_000, now, utc))
        assertEquals("am 30.11.2026", SyncStatusText.ago(now - 2 * 86_400_000, now, utc))
    }

    @Test
    fun anmeldefehlerUndEineAenderung() {
        val s = SyncStatusText.describe(SyncState.Failed("Anmeldung abgelaufen – bitte neu anmelden.", 0, true), 1, now, utc)
        assertEquals("Abgleich fehlgeschlagen", s.title)
        assertEquals("1 Änderung wartet", SyncStatusText.describe(SyncState.Ok(now), 1, now, utc).title.substringAfter(" – "))
    }
}
