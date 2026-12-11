package de.fernfahrer.fahrtenbuch.domain

import de.fernfahrer.fahrtenbuch.data.DayEntity
import de.fernfahrer.fahrtenbuch.data.TourEntity

/** Einordnung eines Tages für die Steuererklärung. */
enum class DayType(val label: String, val shortLabel: String) {
    FULL("Voller Tag", "Voll"),
    HALF("Halber Tag", "Halb"),
    NONE("Zählt nicht", "–"),
}

/** Einstellbare Zählregeln. */
data class CountingRules(
    /**
     * Firmenregel: Eine eintägige Fahrt zählt immer als halber Tag, auch bei 8 Stunden oder weniger.
     * Das Finanzamt verlangt dafür mehr als 8 Stunden Abwesenheit.
     */
    val shortSingleDayAsHalf: Boolean = false,
) {
    /** Beschreibung der aktiven Regel für Anzeige und Export. */
    val singleDayRuleText: String
        get() = if (shortSingleDayAsHalf) {
            "Firmenregel: eintägige Fahrten zählen immer als halber Tag, auch bei 8 Stunden oder weniger " +
                "(Finanzamt: erst bei mehr als 8 Stunden)"
        } else {
            "Gesetzliche Regel: eintägige Fahrten zählen erst bei mehr als 8 Stunden als halber Tag"
        }
}

/** Ergebnis der automatischen Einordnung. */
data class AutoClassification(
    val type: DayType,
    val reason: String,
    /** true, wenn der Tag nur wegen der Firmenregel als halber Tag zählt. */
    val companyRule: Boolean = false,
)

/** Ein Tag mit seiner automatischen und tatsächlich verwendeten Einordnung. */
data class ClassifiedDay(
    val day: DayEntity,
    /** Automatisch ermittelte Einordnung. */
    val autoType: DayType,
    /** Begründung der automatischen Einordnung, für die Anzeige. */
    val reason: String,
    /** Automatische Einordnung beruht auf der Firmenregel (eintägig, 8 Std. oder weniger). */
    val companyRule: Boolean = false,
    /** Automatischer Vorschlag „Übernachtung im LKW“ (jede Nacht einer mehrtägigen Tour). */
    val overnightAuto: Boolean = false,
) {
    /** Übernachtung im LKW in der Nacht nach diesem Tag (von Hand geändert oder automatisch). */
    val overnight: Boolean get() = day.overnightOverride ?: overnightAuto

    /** Das eine Land, für das der Tag zählt (Ausland hat Vorrang, siehe [DayCountries.countingCountry]). */
    val country: String get() = DayCountries.countingCountry(day)

    /** Verwendete Einordnung: manuelle Änderung oder automatisch. */
    val type: DayType get() = day.dayTypeOverride ?: autoType
    val isManual: Boolean get() = day.dayTypeOverride != null && day.dayTypeOverride != autoType

    /** Der Tag zählt (ohne manuelle Änderung) nur wegen der Firmenregel als halber Tag. */
    val byCompanyRule: Boolean get() = companyRule && !isManual

    /** Begründung inklusive Hinweis auf manuelle Änderung, für Anzeige und Export. */
    val fullReason: String
        get() = if (isManual) "Manuell geändert (automatisch wäre: ${autoType.label} – $reason)" else reason
}

object Classifier {
    /** Mehr als 8 Stunden Abwesenheit für einen halben Tag bei eintägigen Fahrten (gesetzliche Regel). */
    const val MIN_MINUTES_SINGLE_DAY = 8 * 60

    /** Ganzer Tag in Minuten (24:00). */
    private const val DAY_END = 24 * 60

    /**
     * Ordnet einen Tag automatisch ein.
     *
     * Die eigenen Abwesenheitszeiten des Tages gehen vor: 00:00–24:00 („Seit Vortag weg“ und
     * „Über Nacht weg“) ist immer ein voller Tag, auch ohne Tour (z. B. nach dem Nachtragen, wenn
     * „Tour beginnen“ vergessen wurde). Ohne Tour ist ein Tag mit nur einem der beiden
     * (An- oder Abreisetag mit Übernachtung) ein halber Tag, unabhängig von der Dauer.
     *
     * @param tourDays alle Tage der Tour, zu der der Tag gehört (inklusive des Tages selbst),
     *                 oder null, wenn der Tag zu keiner Tour gehört.
     * @param tourEnded ob die Tour bereits beendet ist.
     */
    fun autoType(
        day: DayEntity,
        tourDays: List<DayEntity>?,
        tourEnded: Boolean,
        rules: CountingRules = CountingRules(),
    ): AutoClassification {
        if (day.startMinute <= 0 && day.endMinute >= DAY_END) {
            return AutoClassification(DayType.FULL, "24 Stunden unterwegs (seit Vortag und über Nacht weg)")
        }
        if (tourDays.isNullOrEmpty()) return withoutTour(day, rules)

        val first = tourDays.minOf { it.date }
        val last = if (tourEnded) tourDays.maxOf { it.date } else null

        return when {
            tourEnded && first == last -> withoutTour(day, rules)
            day.date == first -> AutoClassification(DayType.HALF, "Anreisetag der Tour")
            day.date == last -> AutoClassification(DayType.HALF, "Rückreisetag der Tour")
            day.date.isBefore(first) || (last != null && day.date.isAfter(last)) -> withoutTour(day, rules)
            else -> AutoClassification(DayType.FULL, "24 Stunden unterwegs (Tag mitten in der Tour)")
        }
    }

    /** Tag ohne Tour: An-/Abreisetag laut Abwesenheitszeiten, sonst eintägige Fahrt. */
    private fun withoutTour(day: DayEntity, rules: CountingRules): AutoClassification = when {
        day.endMinute >= DAY_END && day.absenceMinutes > 0 ->
            AutoClassification(DayType.HALF, "Anreisetag (über Nacht weg)")
        day.startMinute <= 0 && day.absenceMinutes > 0 ->
            AutoClassification(DayType.HALF, "Rückreisetag (seit Vortag weg)")
        else -> singleDay(day, rules)
    }

    private fun singleDay(day: DayEntity, rules: CountingRules): AutoClassification = when {
        day.absenceMinutes > MIN_MINUTES_SINGLE_DAY ->
            AutoClassification(DayType.HALF, "Eintägige Fahrt über 8 Stunden")
        rules.shortSingleDayAsHalf -> AutoClassification(
            DayType.HALF,
            "Eintägige Fahrt bis 8 Stunden – halber Tag nach Firmenregel (Finanzamt: erst über 8 Stunden)",
            companyRule = true,
        )
        else -> AutoClassification(DayType.NONE, "Eintägige Fahrt bis 8 Stunden")
    }

    /**
     * Automatischer Vorschlag für „Übernachtung im LKW“: jeder Tag einer mehrtägigen Tour außer
     * dem Rückreisetag (bei laufender Tour also auch der heutige Tag).
     */
    fun overnightAuto(day: DayEntity, tourDays: List<DayEntity>?, tourEnded: Boolean): Boolean {
        if (day.tourId == null || tourDays.isNullOrEmpty()) return false
        if (!tourEnded) return true
        return day.date != tourDays.maxOf { it.date }
    }

    /** Ordnet alle Tage ein. */
    fun classifyAll(
        days: List<DayEntity>,
        tours: List<TourEntity>,
        rules: CountingRules = CountingRules(),
    ): List<ClassifiedDay> {
        val endedById = tours.associate { it.id to it.ended }
        val daysByTour = days.filter { it.tourId != null }.groupBy { it.tourId!! }
        return days.map { day ->
            val tourId = day.tourId
            val tourDays = tourId?.let { daysByTour[it] }
            val ended = tourId?.let { endedById[it] ?: true } ?: false
            val auto = if (tourId == null) {
                autoType(day, null, false, rules)
            } else {
                autoType(day, tourDays, ended, rules)
            }
            ClassifiedDay(day, auto.type, auto.reason, auto.companyRule, overnightAuto(day, tourDays, ended))
        }
    }
}
