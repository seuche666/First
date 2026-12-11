package de.fernfahrer.fahrtenbuch.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.fernfahrer.fahrtenbuch.data.WorkShiftEntity
import de.fernfahrer.fahrtenbuch.domain.Format
import de.fernfahrer.fahrtenbuch.domain.Period
import de.fernfahrer.fahrtenbuch.domain.PeriodType
import de.fernfahrer.fahrtenbuch.domain.WorkStats
import de.fernfahrer.fahrtenbuch.ui.components.StatTile
import de.fernfahrer.fahrtenbuch.ui.stats.BarChart
import de.fernfahrer.fahrtenbuch.ui.stats.PeriodSelector
import java.time.LocalDate
import java.time.LocalDateTime

/** Überschrift des Diagramms je Zeitraum. */
private fun chartTitle(type: PeriodType) = when (type) {
    PeriodType.WEEK -> "Stunden pro Tag"
    PeriodType.MONTH -> "Stunden pro Woche"
    PeriodType.YEAR -> "Stunden pro Monat"
    PeriodType.ALL -> "Stunden pro Jahr"
}

/**
 * Arbeitszeit-Übersicht auf der Kartenseite: Summe, Arbeitstage, Durchschnitt, längste Schicht und
 * Vergleich zum Vorzeitraum, dazu ein Balkendiagramm. Nur zur Information (ohne Pausenabzug).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkSheet(shifts: List<WorkShiftEntity>, now: LocalDateTime, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        WorkOverview(shifts, now, Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 32.dp))
    }
}

/** Inhalt der Arbeitszeit-Übersicht (Zeitraum-Auswahl, Kennzahlen, Diagramm). */
@Composable
internal fun WorkOverview(shifts: List<WorkShiftEntity>, now: LocalDateTime, modifier: Modifier = Modifier) {
    var type by rememberSaveable { mutableStateOf(PeriodType.WEEK) }
    var anchor by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    val period = Period(type, LocalDate.parse(anchor))
    val summary = remember(shifts, period, now) { WorkStats.summarize(shifts, period, now) }

    run {
        Column(modifier) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Schedule, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Arbeitszeit", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Nur zur Information, Pausen nicht abgezogen",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            PeriodSelector(period) {
                type = it.type
                anchor = it.anchor.toString()
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile(
                    Format.duration(summary.totalMinutes).removeSuffix(" Std."), "Std. gesamt", Modifier.weight(1f),
                    container = MaterialTheme.colorScheme.primaryContainer,
                    content = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                StatTile(summary.workDays.toString(), if (summary.workDays == 1) "Arbeitstag" else "Arbeitstage", Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile(Format.duration(summary.averageMinutes).removeSuffix(" Std."), "Std. pro Arbeitstag", Modifier.weight(1f))
                StatTile(
                    Format.duration(summary.longestShiftMinutes).removeSuffix(" Std."),
                    summary.longestShiftStart?.let { "Std. längste Schicht (${Format.shortDate(it.toLocalDate())})" }
                        ?: "Std. längste Schicht",
                    Modifier.weight(1f),
                )
            }
            WorkStats.comparisonText(summary)?.let {
                Spacer(Modifier.height(12.dp))
                Text(it, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(20.dp))
            Text(chartTitle(period.type), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            BarChart(summary.bars, unit = "Std.")
        }
    }
}
