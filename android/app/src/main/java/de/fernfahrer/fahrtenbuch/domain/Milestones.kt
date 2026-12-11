package de.fernfahrer.fahrtenbuch.domain

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Meilensteine: welche erreicht sind (mit dem Datum, an dem das laut den Daten passiert ist) und
 * wie weit die offenen sind. Reine Logik ohne Android.
 */
object Milestones {

    enum class Group(val title: String) {
        KM("Kilometer laut GPS"),
        COUNTRIES("Länder"),
        NIGHTS("Übernachtungen im LKW"),
        TOURS("Touren"),
        BORDERS("Grenzübertritte"),
        WORK("Arbeit und Tage"),
    }

    /** Ein Meilenstein mit Stand. [achievedOn] = null: noch offen. */
    data class Status(
        val id: String,
        val group: Group,
        val title: String,
        /** Text für die Meldung beim Erreichen. */
        val message: String,
        val current: Long,
        val target: Long,
        val achievedOn: LocalDate?,
    ) {
        val achieved: Boolean get() = achievedOn != null
        val progress: Float get() = if (target <= 0) 1f else (current.toFloat() / target).coerceIn(0f, 1f)
    }

    /** Daten, aus denen die Meilensteine berechnet werden. */
    data class Input(
        /** GPS-Strecke: (Datum, Meter) je Streckenstück. */
        val gpsDistances: List<Pair<LocalDate, Double>>,
        /** Land → erstes Datum, an dem es befahren wurde (GPS-Strecke oder erfasster Tag). */
        val countriesFirstSeen: Map<String, LocalDate>,
        /** Daten aller Übernachtungen im LKW. */
        val overnightDates: List<LocalDate>,
        /** Touren: (erster Tag, letzter Tag). */
        val tours: List<Pair<LocalDate, LocalDate>>,
        /** Datum jedes Grenzübertritts (aus der Länder-Reihenfolge der erfassten Tage), aufsteigend. */
        val borderCrossings: List<LocalDate> = emptyList(),
        /** Arbeitsminuten je Kalendertag (Schichten an Mitternacht geteilt). */
        val workMinutes: List<Pair<LocalDate, Int>> = emptyList(),
        /** Daten aller vollen Tage unterwegs (gesetzliche Regel). */
        val fullDays: List<LocalDate> = emptyList(),
        /** Gefahrene km je Tag (größerer Wert aus Tacho und GPS-Strecke). */
        val dayDistances: List<Pair<LocalDate, Int>> = emptyList(),
    )

    val KM_STEPS = listOf(1_000L, 5_000L, 10_000L, 25_000L, 50_000L, 100_000L, 150_000L, 250_000L, 500_000L, 1_000_000L)
    val NIGHT_STEPS = listOf(10L, 50L, 100L, 250L, 500L, 1_000L)
    val COUNTRY_STEPS = listOf(5L, 10L, 20L, 25L, 30L)
    const val LONG_TOUR_DAYS = 5L
    /** Lange Touren am Stück (Tage), zusätzlich zur ersten Tour mit 5 Tagen. */
    val TOUR_DAY_STEPS = listOf(10L, 14L, 21L)
    /** Anzahl Touren gesamt. */
    val TOUR_COUNT_STEPS = listOf(10L, 50L, 100L)
    val BORDER_STEPS = listOf(10L, 50L, 100L)
    val WORK_HOUR_STEPS = listOf(100L, 500L, 1_000L, 5_000L)
    val FULL_DAY_STEPS = listOf(50L, 100L, 200L, 365L)
    /** Größte Tagesstrecke: erstmals so viele km an einem Tag. */
    val DAY_KM_STEPS = listOf(600L, 800L)

    /** Die 27 Mitgliedsländer der EU (ISO-Codes). */
    val EU_COUNTRIES = setOf(
        "AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "FI", "FR", "DE", "GR", "HU", "IE",
        "IT", "LV", "LT", "LU", "MT", "NL", "PL", "PT", "RO", "SK", "SI", "ES", "SE",
    )

    /** „1.000 km“, ab einer Million „1 Mio. km“. */
    private fun kmLabel(step: Long) =
        if (step >= 1_000_000L && step % 1_000_000L == 0L) "${step / 1_000_000L} Mio. km" else "${Format.number(step.toInt())} km"

    /** Datum, an dem der [n]-te Eintrag erreicht ist (Liste aufsteigend sortiert). */
    private fun nth(sorted: List<LocalDate>, n: Long): LocalDate? = sorted.getOrNull(n.toInt() - 1)

    fun evaluate(input: Input, countryLabel: (String) -> String = { it }): List<Status> = buildList {
        // Kilometer laut GPS: Datum, an dem die Summe die Schwelle überschreitet
        val dist = input.gpsDistances.sortedBy { it.first }
        val totalKm = dist.sumOf { it.second } / 1000.0
        for (step in KM_STEPS) {
            var sum = 0.0
            var date: LocalDate? = null
            for ((d, m) in dist) {
                sum += m
                if (sum / 1000.0 >= step) {
                    date = d
                    break
                }
            }
            add(
                Status(
                    "km_$step", Group.KM, kmLabel(step),
                    "${kmLabel(step)} laut GPS gefahren!", totalKm.toLong(), step, date,
                ),
            )
        }

        // Länder: jedes neue Land einzeln, dazu Stufen
        val countries = input.countriesFirstSeen.entries.sortedWith(compareBy({ it.value }, { it.key }))
        for ((code, date) in countries) {
            val label = countryLabel(code)
            add(Status("land_$code", Group.COUNTRIES, label, "Neues Land befahren: $label", 1, 1, date))
        }
        for (step in COUNTRY_STEPS) {
            val date = countries.getOrNull(step.toInt() - 1)?.value
            add(
                Status(
                    "laender_$step", Group.COUNTRIES, "$step Länder", "$step Länder befahren!",
                    countries.size.toLong(), step, date,
                ),
            )
        }

        // Alle EU-Länder
        val euSeen = countries.filter { it.key in EU_COUNTRIES }
        add(
            Status(
                "eu_alle", Group.COUNTRIES, "Alle EU-Länder", "Alle ${EU_COUNTRIES.size} EU-Länder befahren!",
                euSeen.size.toLong(), EU_COUNTRIES.size.toLong(),
                if (euSeen.size == EU_COUNTRIES.size) euSeen.maxOf { it.value } else null,
            ),
        )

        // Übernachtungen
        val nights = input.overnightDates.distinct().sorted()
        for (step in NIGHT_STEPS) {
            add(
                Status(
                    "naechte_$step", Group.NIGHTS, "$step Übernachtungen", "$step Übernachtungen im LKW!",
                    nights.size.toLong(), step, nights.getOrNull(step.toInt() - 1),
                ),
            )
        }

        // Erste Tour mit mindestens 5 Tagen, danach 10/14/21 Tage am Stück
        fun length(t: Pair<LocalDate, LocalDate>) = ChronoUnit.DAYS.between(t.first, t.second) + 1
        val longest = input.tours.maxOfOrNull { length(it) } ?: 0
        fun firstTourWith(days: Long) = input.tours
            .filter { length(it) >= days }
            .minOfOrNull { (s, _) -> s.plusDays(days - 1) }
        add(
            Status(
                "tour_5", Group.TOURS, "Erste Tour mit 5 Tagen", "Erste Tour mit 5 Tagen oder mehr!",
                longest, LONG_TOUR_DAYS, firstTourWith(LONG_TOUR_DAYS),
            ),
        )
        for (step in TOUR_DAY_STEPS) {
            add(
                Status(
                    "tour_$step", Group.TOURS, "Tour mit $step Tagen am Stück", "$step Tage am Stück unterwegs!",
                    longest, step, firstTourWith(step),
                ),
            )
        }
        val tourStarts = input.tours.map { it.first }.sorted()
        for (step in TOUR_COUNT_STEPS) {
            add(
                Status(
                    "touren_$step", Group.TOURS, "$step Touren", "$step Touren gefahren!",
                    tourStarts.size.toLong(), step, nth(tourStarts, step),
                ),
            )
        }

        // Grenzübertritte
        val crossings = input.borderCrossings.sorted()
        for (step in BORDER_STEPS) {
            add(
                Status(
                    "grenzen_$step", Group.BORDERS, "$step Grenzübertritte", "$step Grenzübertritte!",
                    crossings.size.toLong(), step, nth(crossings, step),
                ),
            )
        }

        // Arbeitsstunden gesamt: Datum, an dem die Summe die Schwelle erreicht
        val work = input.workMinutes.filter { it.second > 0 }.sortedBy { it.first }
        val totalHours = work.sumOf { it.second } / 60L
        for (step in WORK_HOUR_STEPS) {
            var sum = 0L
            val date = work.firstOrNull { (_, m) -> sum += m; sum >= step * 60 }?.first
            add(
                Status(
                    "arbeit_$step", Group.WORK, "${Format.number(step.toInt())} Arbeitsstunden",
                    "${Format.number(step.toInt())} Stunden gearbeitet!", totalHours, step, date,
                ),
            )
        }

        // Volle Tage unterwegs
        val full = input.fullDays.distinct().sorted()
        for (step in FULL_DAY_STEPS) {
            add(
                Status(
                    "volle_$step", Group.WORK, "$step volle Tage unterwegs", "$step volle Tage unterwegs!",
                    full.size.toLong(), step, nth(full, step),
                ),
            )
        }

        // Größte Tagesstrecke
        val dayKm = input.dayDistances.groupBy({ it.first }, { it.second }).mapValues { it.value.max() }.toSortedMap()
        val maxKm = dayKm.values.maxOrNull()?.toLong() ?: 0L
        for (step in DAY_KM_STEPS) {
            add(
                Status(
                    "tageskm_$step", Group.WORK, "$step km an einem Tag", "Erstmals $step km an einem Tag gefahren!",
                    maxKm, step, dayKm.entries.firstOrNull { it.value >= step }?.key,
                ),
            )
        }
    }
}
