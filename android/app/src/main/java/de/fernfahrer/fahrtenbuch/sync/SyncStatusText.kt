package de.fernfahrer.fahrtenbuch.sync

import de.fernfahrer.fahrtenbuch.domain.Format
import java.time.Instant
import java.time.ZoneId

/** Statuszeile des Abgleichs, z. B. „Abgeglichen vor 2 Min.“ oder „Offline – 3 Änderungen warten“. */
object SyncStatusText {
    data class Status(val title: String, val detail: String?, val problem: Boolean)

    fun describe(state: SyncState, pending: Int, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Status {
        val waiting = when (pending) {
            0 -> null
            1 -> "1 Änderung wartet"
            else -> "$pending Änderungen warten"
        }
        return when (state) {
            SyncState.Off -> Status("Nicht eingerichtet – alle Daten bleiben nur auf diesem Gerät.", null, false)
            SyncState.Running -> Status("Gleiche ab …", null, false)
            is SyncState.Ok -> {
                val ago = if (state.atMillis > 0) "Abgeglichen ${ago(state.atMillis, nowMillis, zone)}" else "Noch nicht abgeglichen"
                val failed = if (state.failed > 0) "${state.failed} Einträge wurden von der NAS abgelehnt." else null
                Status(if (waiting != null) "$ago – $waiting" else ago, failed, state.failed > 0)
            }
            is SyncState.Failed -> {
                val offline = state.message.startsWith("NAS nicht erreichbar")
                val title = when {
                    offline && waiting != null -> "Offline – $waiting"
                    offline -> "Offline"
                    else -> "Abgleich fehlgeschlagen"
                }
                val last = if (state.lastOkMillis > 0) " Zuletzt abgeglichen ${ago(state.lastOkMillis, nowMillis, zone)}." else ""
                Status(title, state.message + last, true)
            }
        }
    }

    /** „gerade eben“, „vor 2 Min.“, „vor 3 Std.“, sonst „am 01.12.2026“. */
    fun ago(thenMillis: Long, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val minutes = ((nowMillis - thenMillis) / 60_000).coerceAtLeast(0)
        return when {
            minutes < 1 -> "gerade eben"
            minutes < 60 -> "vor $minutes Min."
            minutes < 24 * 60 -> "vor ${minutes / 60} Std."
            else -> "am " + Format.date(Instant.ofEpochMilli(thenMillis).atZone(zone).toLocalDate())
        }
    }
}
