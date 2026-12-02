package de.fernfahrer.fahrtenbuch.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * Tabellen für den Abgleich mit der eigenen NAS (ab Datenbank-Version 9). Sie werden ausschließlich
 * über Trigger ([SyncSchema]) und den Abgleich ([RoomSyncStore]) gefüllt; die übrigen Tabellen und
 * Entitäten bleiben unverändert.
 */

/**
 * Eindeutige Kennung (UUID ohne Bindestriche) eines Eintrags in Tabellen mit fortlaufender Room-Id
 * (Touren, Schichten, Strecken, Übernachtungsplätze, Übernachtungen). Tage, Spesentabellen und
 * Meilensteine haben einen natürlichen Schlüssel (Datum, Jahr, Land, Kennung) und brauchen keinen.
 */
@Entity(
    tableName = "sync_ids",
    primaryKeys = ["tbl", "localId"],
    indices = [Index(value = ["tbl", "syncId"], unique = true)],
)
data class SyncIdEntity(val tbl: String, val localId: Long, val syncId: String)

/**
 * Noch nicht hochgeladene Änderung (Tabelle + Schlüssel). Der aktuelle Inhalt wird beim Hochladen
 * gelesen; gibt es den Eintrag nicht mehr, wird ein Grabstein hochgeladen. [seq] steigt bei jeder
 * erneuten Änderung, damit eine während des Hochladens geänderte Zeile nicht verloren geht.
 */
@Entity(tableName = "sync_outbox", primaryKeys = ["tbl", "key"])
data class SyncOutboxEntity(val tbl: String, val key: String, val seq: Long)

/** Einträge, die schon einmal mit der NAS abgeglichen wurden (für die Grabstein-Regel). */
@Entity(tableName = "sync_known", primaryKeys = ["tbl", "key"])
data class SyncKnownEntity(val tbl: String, val key: String)

/**
 * Solange hier eine Zeile steht (nur innerhalb einer Transaktion des Abgleichs), merken sich die
 * Trigger keine Änderungen – Daten von der NAS werden so nicht gleich wieder hochgeladen.
 */
@Entity(tableName = "sync_applying")
data class SyncApplyingEntity(@PrimaryKey val id: Int = 1)
