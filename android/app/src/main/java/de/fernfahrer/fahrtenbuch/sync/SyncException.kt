package de.fernfahrer.fahrtenbuch.sync

/** Fehler beim Abgleich – [message] ist ein verständlicher deutscher Text für die Anzeige. */
sealed class SyncException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Keine Verbindung zur NAS (kein Netz, Tailscale aus, NAS aus). */
    class Unreachable(cause: Throwable? = null) :
        SyncException("NAS nicht erreichbar – ist Tailscale an?", cause)

    /** Adresse ist keine Tailscale-Adresse. */
    class NotTailscale(host: String) : SyncException(
        "„$host“ ist keine Tailscale-Adresse. Erlaubt sind nur 100.x.x.x oder Namen, die auf .ts.net enden.",
    )

    /** Adresse unvollständig oder falsch geschrieben. */
    class BadAddress : SyncException("Die Server-Adresse ist ungültig, z. B. http://100.101.102.103:8091")

    /** E-Mail/Passwort falsch oder Anmeldung abgelaufen. */
    class LoginFailed(message: String = "Anmeldung fehlgeschlagen – E-Mail oder Passwort falsch.") :
        SyncException(message)

    /** Nicht angemeldet. */
    class NotLoggedIn : SyncException("Nicht angemeldet.")

    /** Die Tabellen fehlen auf der NAS (Migrationsdatei nicht eingespielt). */
    class MissingTables : SyncException(
        "Auf der NAS fehlen die Fahrtenbuch-Tabellen. Liegt die Migrationsdatei im Ordner pb_migrations " +
            "und wurde der Container neu gestartet?",
    )

    /** Kein Fahrtenbuch-Server (z. B. falscher Port). */
    class NotPocketBase : SyncException("Unter dieser Adresse läuft keine PocketBase. Stimmt der Port (8091)?")

    /** Ein Eintrag wurde vom Server abgelehnt. */
    class Rejected(detail: String) : SyncException("Ein Eintrag wurde von der NAS abgelehnt: $detail")

    /** Sonstiger Serverfehler. */
    class Server(code: Int) : SyncException("Fehler auf der NAS (Code $code). Bitte später erneut versuchen.")
}
