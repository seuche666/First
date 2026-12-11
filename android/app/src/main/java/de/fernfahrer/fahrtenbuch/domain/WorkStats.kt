package de.fernfahrer.fahrtenbuch.domain

import de.fernfahrer.fahrtenbuch.data.WorkShiftEntity
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime

/** Arbeitszeit-Übersicht eines Zeitraums (Kartenseite, nur zur Information, ohne Pausenabzug). */
data class WorkSummary(
    val period: Period,
    /** Summe der Arbeitsminuten im Zeitraum (Schichten über Mitternacht anteilig). */
    val totalMinutes: Int,
    /** Tage mit Arbeitszeit. */
    val workDays: Int,
    /** Längste Schicht, die im Zeitraum begonnen hat (Minuten, über Mitternacht am Stück); 0 = keine. */
    val longestShiftMinutes: Int,
    /** Beginn der längsten Schicht. */
    val longestShiftStart: LocalDateTime?,
    /** Summe im vorigen Zeitraum; null bei „Gesamt“. */
    val previousMinutes: Int?,
    /** Balken in Stunden (Woche → Tage, Monat → Wochen, Jahr → Monate, Gesamt → Jahre). */
    val bars: List<ChartBar>,
) {
    /** Durchschnitt pro Arbeitstag in Minuten. */
    val averageMinutes: Int get() = if (workDays == 0) 0 else totalMinutes / workDays

    /** Unterschied zum Vorzeitraum in Minuten; null bei „Gesamt“. */
    val differenceMinutes: Int? get() = previousMinutes?.let { totalMinutes - it }
}

/** Rechnet die Arbeitszeit je Zeitraum aus den Schichten aus. Reine Logik ohne Android. */
object WorkStats {

    fun summarize(shifts: List<WorkShiftEntity>, period: Period, now: LocalDateTime): WorkSummary {
        val byDate = WorkSplitter.byDate(shifts, now).mapValues { WorkSplitter.minutes(it.value) }
        fun sumIn(p: Period) = byDate.filterKeys { p.contains(it) }.values.sum()

        val inPeriod = byDate.filter { (d, m) -> period.contains(d) && m > 0 }
        val longest = shifts.mapNotNull { s ->
            val start = s.start ?: return@mapNotNull null
            if (!period.contains(start.toLocalDate())) return@mapNotNull null
            val end = if (s.running) now else s.end ?: return@mapNotNull null
            if (!end.isAfter(start)) return@mapNotNull null
            start to Duration.between(start, end).toMinutes().toInt()
        }.maxByOrNull { it.second }

        // Balken in ganzen Stunden (gerundet), damit das Diagramm lesbar bleibt
        val bars = Stats.periodBars(period, inPeriod.keys) { filter ->
            val minutes = inPeriod.filterKeys(filter).values.sum()
            (minutes + 30) / 60
        }
        return WorkSummary(
            period = period,
            totalMinutes = inPeriod.values.sum(),
            workDays = inPeriod.size,
            longestShiftMinutes = longest?.second ?: 0,
            longestShiftStart = longest?.first,
            previousMinutes = if (period.type == PeriodType.ALL) null else sumIn(period.previous()),
            bars = bars,
        )
    }

    /** Vergleich als Text, z. B. „6:00 Std. mehr als letzte Woche“. */
    fun comparisonText(summary: WorkSummary): String? {
        val diff = summary.differenceMinutes ?: return null
        val last = when (summary.period.type) {
            PeriodType.WEEK -> "letzte Woche"
            PeriodType.MONTH -> "im Vormonat"
            PeriodType.YEAR -> "im Vorjahr"
            PeriodType.ALL -> return null
        }
        val than = when (summary.period.type) {
            PeriodType.WEEK -> "als letzte Woche"
            PeriodType.MONTH -> "als im Vormonat"
            else -> "als im Vorjahr"
        }
        return when {
            diff > 0 -> "${Format.duration(diff)} mehr $than"
            diff < 0 -> "${Format.duration(-diff)} weniger $than"
            summary.totalMinutes == 0 -> null
            else -> "genauso viel wie $last"
        }
    }
}
