package de.fernfahrer.fahrtenbuch.data

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Trigger für den Abgleich: Jede Änderung an abgeglichenen Tabellen wird – egal über welchen Weg sie
 * geschrieben wird – in `sync_outbox` vorgemerkt. Neue Zeilen in Tabellen mit fortlaufender Id
 * erhalten dabei eine zufällige Kennung in `sync_ids`. Während der Abgleich Daten von der NAS
 * einträgt (Zeile in `sync_applying`), wird nichts vorgemerkt.
 *
 * Trigger gehören nicht zum Room-Schema; sie werden in der Migration 8 → 9, beim Anlegen und bei
 * jedem Öffnen der Datenbank (falls fehlend) erzeugt.
 */
object SyncSchema {
    /** Tabellen mit fortlaufender Room-Id → Kennung über `sync_ids`. */
    val UUID_TABLES = listOf("tours", "work_shifts", "track_chunks", "overnight_places", "overnight_stays")

    /** Tabellen mit natürlichem Schlüssel und der SQL-Formel für den Schlüssel einer Zeile (X = NEW/OLD). */
    val NATURAL_KEYS = mapOf(
        "days" to "X.date",
        "expense_years" to "CAST(X.year AS TEXT)",
        "expense_rates" to "CAST(X.year AS TEXT) || ':' || X.countryCode",
        "milestones" to "X.id",
    )

    private const val NOT_APPLYING = "NOT EXISTS (SELECT 1 FROM sync_applying)"
    private const val NEXT_SEQ = "(SELECT IFNULL(MAX(seq), 0) + 1 FROM sync_outbox)"

    /** Neue zufällige Kennung (32 Hex-Zeichen). */
    private const val RANDOM_ID = "lower(hex(randomblob(16)))"

    /*
     * Hinweis: In Triggern gilt die Konfliktregel des auslösenden Befehls (Room nutzt „OR ABORT“),
     * nicht „OR IGNORE/REPLACE“ im Trigger. Deshalb wird hier nur mit WHERE NOT EXISTS / UPDATE gearbeitet.
     */
    fun statements(): List<String> {
        val list = mutableListOf<String>()
        /** Schlüssel [keySql] in `sync_outbox` vormerken (neue, höhere Nummer, falls schon vorgemerkt). */
        fun mark(t: String, keySql: String) =
            "UPDATE sync_outbox SET seq = $NEXT_SEQ WHERE tbl = '$t' AND `key` = $keySql AND $NOT_APPLYING; " +
                "INSERT INTO sync_outbox (tbl, `key`, seq) SELECT '$t', $keySql, $NEXT_SEQ " +
                "WHERE $keySql IS NOT NULL AND $NOT_APPLYING " +
                "AND NOT EXISTS (SELECT 1 FROM sync_outbox WHERE tbl = '$t' AND `key` = $keySql);"
        for (t in UUID_TABLES) {
            val assignId = "INSERT INTO sync_ids (tbl, localId, syncId) SELECT '$t', NEW.id, $RANDOM_ID " +
                "WHERE $NOT_APPLYING AND NOT EXISTS (SELECT 1 FROM sync_ids WHERE tbl = '$t' AND localId = NEW.id);"
            fun idOf(row: String) = "(SELECT syncId FROM sync_ids WHERE tbl = '$t' AND localId = $row.id)"
            list += "CREATE TRIGGER IF NOT EXISTS sync_${t}_insert AFTER INSERT ON `$t` BEGIN $assignId ${mark(t, idOf("NEW"))} END"
            list += "CREATE TRIGGER IF NOT EXISTS sync_${t}_update AFTER UPDATE ON `$t` BEGIN $assignId ${mark(t, idOf("NEW"))} END"
            list += "CREATE TRIGGER IF NOT EXISTS sync_${t}_delete AFTER DELETE ON `$t` BEGIN ${mark(t, idOf("OLD"))} " +
                "DELETE FROM sync_ids WHERE tbl = '$t' AND localId = OLD.id; END"
        }
        for ((t, formula) in NATURAL_KEYS) {
            fun key(row: String) = "(" + formula.replace("X.", "$row.") + ")"
            list += "CREATE TRIGGER IF NOT EXISTS sync_${t}_insert AFTER INSERT ON `$t` BEGIN ${mark(t, key("NEW"))} END"
            // Ändert sich der Schlüssel (z. B. Datum eines Tages), wird auch der alte vorgemerkt (→ Grabstein).
            list += "CREATE TRIGGER IF NOT EXISTS sync_${t}_update AFTER UPDATE ON `$t` BEGIN ${mark(t, key("NEW"))} " +
                "${mark(t, key("OLD"))} END"
            list += "CREATE TRIGGER IF NOT EXISTS sync_${t}_delete AFTER DELETE ON `$t` BEGIN ${mark(t, key("OLD"))} END"
        }
        return list
    }

    /** Legt fehlende Trigger an. */
    fun createTriggers(db: SupportSQLiteDatabase) {
        statements().forEach(db::execSQL)
    }

    /** Vergibt Kennungen für bestehende Zeilen ohne Kennung (Migration, Sicherheitsnetz). */
    fun assignMissingIds(db: SupportSQLiteDatabase) {
        for (t in UUID_TABLES) {
            db.execSQL(
                "INSERT OR IGNORE INTO sync_ids (tbl, localId, syncId) SELECT '$t', id, $RANDOM_ID FROM `$t` " +
                    "WHERE id NOT IN (SELECT localId FROM sync_ids WHERE tbl = '$t')",
            )
        }
    }
}
