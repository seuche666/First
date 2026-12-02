# Fahrtenbuch auf Tablet + Handy abgleichen (über die eigene NAS)

Stand 02.12.2026 · alle Punkte vom Nutzer entschieden (geplant im claude.ai-Projekt).

## Ziel
Das Fahrtenbuch läuft auf **Tablet und Handy** mit denselben Daten. Das Tablet hängt im LKW am Strom und zeichnet die Strecke auf, das Handy ist immer dabei. Was man auf einem Gerät einträgt, steht danach auch auf dem anderen.

## Entscheidungen
- **Auf beiden Geräten geht alles:** Arbeit beginnen/beenden, km, Touren, Tage bearbeiten, Übernachtungsplätze, Spesentabelle, Reisekostenabrechnung, Auswertung, Karte.
- **Abgleich über die eigene NAS** (Synology, Container Manager) mit einer **eigenen PocketBase nur fürs Fahrtenbuch** – getrennt von der PocketBase der anderen App des Nutzers (entschieden 02.12.):
  - Ordner auf der NAS **`/docker/fahrtenbuch/`** (`pb_data`, `pb_migrations`), eigener Container `fahrtenbuch`, Port **8091** auf der NAS (`ports: "8091:8090"`; die andere App nutzt 8090). Die Vorlage `server/docker-compose.yml` liegt im Repo (Image wie bei der anderen App: `ghcr.io/muchobien/pocketbase:latest`, `--migrationsDir=/pb_migrations`, `restart: unless-stopped`).
  - Erreichbar **nur über Tailscale** (`http://100.x.x.x:8091` bzw. `*.ts.net:8091`). Kein Google, keine fremde Cloud.
  - In dieser PocketBase gibt es nur **ein Konto** (das des Nutzers). Der Nutzer legt beim ersten Start im Dashboard (`/_/`) den Admin an und danach in `users` sein Konto.
  - Server-Adresse und Login (E-Mail + Passwort) gibt der Nutzer **in der App** ein („Abgleich“, Standard-Port 8091). **Keine Adressen, Passwörter oder Tokens im Code.** Das Repository ist **öffentlich**.
  - Klartext-HTTP nur zu Tailscale-Adressen (100.64.0.0/10, `*.ts.net`) – ein Schutz im HTTP-Client verhindert alle anderen Ziele. Die OSM-Kartenkacheln (osmdroid) bleiben wie bisher.
  - Tabellen per Migration im Repo unter `server/pb_migrations/` (JS-Format für PocketBase ≥ 0.23 mit Rückgängig-Teil). Jede Zeile hat trotzdem `owner` (Relation → users); API-Regeln: nur der Besitzer (`owner = @request.auth.id`).
- **Offline zuerst:** Jedes Gerät behält seine Room-Datenbank und arbeitet ohne Verbindung normal weiter. Änderungen werden gemerkt und **sobald Verbindung da ist** hochgeladen; danach wird geholt, was das andere Gerät geändert hat. Abgleich beim Öffnen, nach jeder Änderung (sobald online), bei Netz-Rückkehr und live, solange eine Verbindung besteht.
- **Gleichzeitig offline dasselbe geändert:** **letzte Änderung gewinnt** (je Eintrag, Server-Zeit). Gelöschtes wird als gelöscht gemerkt („Grabstein“), damit es nicht vom anderen Gerät zurückkommt.
- **Nichts doppelt zählen:** Tage, Schichten, Touren, Übernachtungen dürfen durch den Abgleich nie doppelt entstehen (z. B. zwei „heute“-Tage, zwei offene Schichten). Eindeutige Kennungen je Eintrag (z. B. UUID) statt der bisherigen fortlaufenden Room-Ids für den Abgleich.
- **GPS-Strecke nur auf dem Tablet.** In den Einstellungen pro Gerät: „Dieses Gerät zeichnet die Strecke auf“ (beim ersten Einrichten: das Gerät mit den bisherigen Daten = an, das zweite = aus). Immer höchstens **ein** Aufzeichnungsgerät: Wird es woanders eingeschaltet, geht es auf dem anderen aus (nach dem Abgleich).
  - Die Strecke (`track_chunks`) wird hochgeladen und erscheint auch auf dem Handy auf der Karte (Nebel, Statistik, Meilensteine).
  - **Arbeit am Handy begonnen:** Das Tablet muss davon erfahren und die Aufzeichnung (und Grenz-Erkennung) starten. Der Nutzer hat beim Fahren den **Handy-Hotspot an**, das Tablet ist also meist online. Dafür hält das Aufzeichnungsgerät eine **Live-Verbindung** zur NAS (PocketBase-Realtime/SSE) in einem ruhigen Vordergrund-Dienst (Tablet hängt am Strom), damit es Arbeitsbeginn/-ende innerhalb von Sekunden mitbekommt und `TrackingControl.sync()` auslöst. Ist es gerade offline, holt es das nach, sobald es wieder Netz hat.
  - Land per GPS beim Arbeitsbeginn: auf dem Gerät, auf dem getippt wurde (einzelne Abfrage wie bisher).
- **Automatisches Backup** (JSON in einen Ordner): **wird nicht mehr gebraucht**, die NAS wird gesichert. Funktion bleibt erhalten, ist aber standardmäßig aus; die manuelle Sicherung/Wiederherstellung und `PreMigrationBackup` bleiben unverändert.
- **Erster Start des Abgleichs:**
  - Gerät mit den bisherigen Daten (Tablet): vorher automatisch eine Sicherung (JSON, wie `PreMigrationBackup`), dann alles hochladen.
  - Zweites Gerät (Handy): hat es eigene Daten, freundlich fragen („Daten auf diesem Gerät durch die Daten von der NAS ersetzen? Vorher wird gesichert.“), dann holen.
  - Ist auf der NAS schon etwas, wird nie blind überschrieben.
- **Erinnerungen** („Arbeit läuft seit 15 Std.“, Abrechnung am 1.) richten sich nach dem abgeglichenen Stand; „Arbeit beenden“ aus der Benachrichtigung geht auf beiden Geräten.
- **Was abgeglichen wird:** Tage (`days`), Touren, Arbeitsschichten, Strecke, Übernachtungsplätze + einzelne Übernachtungen, Spesentabellen (Jahre + Länderbeträge), gemeinsame Einstellungen (Name, Dieselverbrauch, Arbeitszeit-/Karteneinstellungen, soweit nicht gerätebezogen). Gerätebezogen bleibt: Aufzeichnungsgerät, Berechtigungen, Akku, Backup-Ordner. Meilensteine werden aus den Daten berechnet; „schon gemeldet“ soll nicht auf beiden Geräten doppelt feiern (abgleichen oder pro Gerät still nachziehen).
- **Anzeige:** In den Einstellungen Abschnitt „Abgleich“: Status („Abgeglichen vor 2 Min.“, „Offline – 3 Änderungen warten“, „NAS nicht erreichbar – ist Tailscale an?“), Knopf „Jetzt abgleichen“, Abmelden. Fehlermeldungen auf Deutsch und verständlich. Ohne eingerichteten Abgleich läuft die App **genau wie bisher** (nur lokal).

## Für den Nutzer (NAS)
- In der File Station `/docker/fahrtenbuch/` mit `pb_data` und `pb_migrations` anlegen, Migrationsdatei aus `server/pb_migrations/` nach `/docker/fahrtenbuch/pb_migrations/`.
- Container Manager → neues Projekt „fahrtenbuch“, Pfad `/docker/fahrtenbuch`, Inhalt von `server/docker-compose.yml` → erstellen/starten, Protokoll prüfen.
- Dashboard `http://<Tailscale-IP der NAS>:8091/_/` öffnen: Admin anlegen, dann in `users` das eigene Konto.
- Die andere PocketBase (`/docker/pocketbase`, Port 8090) wird **nicht** angefasst.
- Tailscale auf dem Tablet installieren und anmelden.
- Hyper Backup: `/docker/fahrtenbuch` mit sichern.

## Nachträglich geklärt (02.12.2026)
- **Zwei offene Schichten** (beide Geräte offline „Arbeit beginnen“): der **frühere Beginn zählt**, die andere Schicht wird verworfen; fehlende Start-km werden von der verworfenen übernommen.
- **Anmeldung:** Passwort **verschlüsselt im Android-Schlüsselspeicher** des Geräts; läuft die Anmeldung ab, meldet sich die App selbst wieder an.
- **Erinnerungen** („Arbeit läuft seit 15 Std.“, Abrechnung am 1.): Schalter **je Gerät**, auf dem Aufzeichnungsgerät (Tablet) beim Einrichten aus; die Stundenzahl wird abgeglichen.
- **Lieferung:** ein PR, eine neue Version.
- Von Claude festgelegt: Tage werden über ihr **Datum** erkannt (nie zwei Tage für ein Datum); erreichte **Meilensteine werden abgeglichen** (gefeiert nur dort, wo zuerst bemerkt); erlaubt sind `100.64.0.0/10`, `*.ts.net` und kurze MagicDNS-Namen, die auf `100.64.0.0/10` zeigen (HTTP oder HTTPS); der bisherige Schalter „Aufzeichnung“ wird zu „Dieses Gerät zeichnet die Strecke auf“ (gerätebezogen).
