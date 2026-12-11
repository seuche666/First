package de.fernfahrer.fahrtenbuch.data

/** Ergebnis von [Repository.startWork]. */
sealed interface StartResult {
    data class Started(val shift: WorkShiftEntity, val dayCreated: Boolean) : StartResult
    data class AlreadyRunning(val shift: WorkShiftEntity) : StartResult
}

/** Ergebnis von [Repository.endTour]. */
sealed interface EndTourResult {
    /** Tour beendet; [endedShift] ist die dabei mit beendete Arbeitszeit (falls eine lief). */
    data class Ended(val endedShift: WorkShiftEntity?, val filledDays: Int) : EndTourResult
    data object NoActiveTour : EndTourResult
}

/** Ergebnis von [Repository.changeTourStart]. */
sealed interface TourStartResult {
    /**
     * Tourbeginn geändert. [added] = Tage, die neu zur Tour gehören (vorhandene Einträge, auch aus einer
     * anderen Tour), [filled] = neu angelegte Tage (00:00–24:00), [removed] = Tage, die nicht mehr dazugehören.
     */
    data class Changed(val added: Int, val filled: Int, val removed: Int) : TourStartResult
    data object Unchanged : TourStartResult
    data object NoTour : TourStartResult
    /** Der neue Beginn liegt nach dem letzten Tag der Tour (bzw. bei laufender Tour nach heute). */
    data object AfterEnd : TourStartResult
}
