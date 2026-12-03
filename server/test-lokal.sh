#!/usr/bin/env bash
# Prüft die Migration gegen eine echte, lokale PocketBase (nur zum Entwickeln, nicht für die NAS):
#   1. Migration hin, zurück, wieder hin
#   2. Regeln: ein fremdes Konto sieht nichts und kann nichts überschreiben
#   3. kompletter Abgleich mit zwei simulierten Geräten (RealPocketBaseTest)
#   4. jeder hochgeladene Eintrag hat owner = Konto, Dashboard zeigt die E-Mail
# Voraussetzung: Go. Aufruf aus dem Repository-Wurzelordner: server/test-lokal.sh
# Es werden nur zufällige Test-Konten auf 127.0.0.1 angelegt – keine echten Zugangsdaten.
set -euo pipefail
PB_VERSION="${PB_VERSION:-v0.40.6}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"
PORT=18091
trap 'kill $PB_PID 2>/dev/null || true; rm -rf "$WORK"' EXIT

GOBIN="$WORK/bin" CGO_ENABLED=0 go install "github.com/pocketbase/pocketbase/examples/base@$PB_VERSION"
PB="$WORK/bin/base"
MIG="$ROOT/server/pb_migrations"
DATA="$WORK/pb_data"

echo "== Migration hin / zurück / hin"
"$PB" migrate up --dir="$DATA" --migrationsDir="$MIG"
echo y | "$PB" migrate down 1 --dir="$DATA" --migrationsDir="$MIG"
"$PB" migrate up --dir="$DATA" --migrationsDir="$MIG"

"$PB" serve --dir="$DATA" --migrationsDir="$MIG" --http="127.0.0.1:$PORT" >"$WORK/serve.log" 2>&1 &
PB_PID=$!
sleep 2
C="curl -sS --noproxy 127.0.0.1"
U="http://127.0.0.1:$PORT"
PW_ADMIN="$(head -c 12 /dev/urandom | base64 | tr -dc a-zA-Z0-9)Aa1"
PW_A="$(head -c 12 /dev/urandom | base64 | tr -dc a-zA-Z0-9)Aa1"
PW_B="$(head -c 12 /dev/urandom | base64 | tr -dc a-zA-Z0-9)Aa1"
"$PB" superuser upsert admin@example.com "$PW_ADMIN" --dir="$DATA" >/dev/null
ADM=$($C -X POST "$U/api/collections/_superusers/auth-with-password" -H 'Content-Type: application/json' \
  -d "{\"identity\":\"admin@example.com\",\"password\":\"$PW_ADMIN\"}" | python3 -c 'import sys,json;print(json.load(sys.stdin)["token"])')
for pair in "a:$PW_A" "b:$PW_B"; do
  u="${pair%%:*}"; p="${pair#*:}"
  $C -X POST "$U/api/collections/users/records" -H "Authorization: $ADM" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$u@example.com\",\"password\":\"$p\",\"passwordConfirm\":\"$p\"}" >/dev/null
done

echo "== Regeln: fremdes Konto"
login() { $C -X POST "$U/api/collections/users/auth-with-password" -H 'Content-Type: application/json' -d "{\"identity\":\"$1\",\"password\":\"$2\"}"; }
A=$(login a@example.com "$PW_A"); AT=$(echo "$A" | python3 -c 'import sys,json;print(json.load(sys.stdin)["token"])')
AID=$(echo "$A" | python3 -c 'import sys,json;print(json.load(sys.stdin)["record"]["id"])')
BT=$(login b@example.com "$PW_B" | python3 -c 'import sys,json;print(json.load(sys.stdin)["token"])')
REC="{\"requests\":[{\"method\":\"PUT\",\"url\":\"/api/collections/fb_days/records\",\"body\":{\"id\":\"regeltest000001\",\"owner\":\"$AID\",\"key\":\"2026-01-01\",\"deleted\":false,\"data\":{}}}]}"
$C -X POST "$U/api/batch" -H "Authorization: $AT" -H 'Content-Type: application/json' -d "$REC" | grep -q '"status":200'
$C "$U/api/collections/fb_days/records" -H "Authorization: $BT" | grep -q '"items":\[\]' || { echo "FEHLER: fremdes Konto sieht Daten"; exit 1; }
$C "$U/api/collections/fb_days/records/regeltest000001" -H "Authorization: $BT" | grep -q '"status":404' || { echo "FEHLER: fremdes Konto liest Eintrag"; exit 1; }
$C -X POST "$U/api/batch" -H "Authorization: $BT" -H 'Content-Type: application/json' -d "$REC" | grep -q '"status":400' || { echo "FEHLER: fremdes Konto überschreibt"; exit 1; }
$C "$U/api/collections/fb_days/records" | grep -q '"items":\[\]' || { echo "FEHLER: ohne Anmeldung sichtbar"; exit 1; }
# Eintrag mit fremdem Besitzer anlegen ist verboten
$C -X POST "$U/api/collections/fb_days/records" -H "Authorization: $BT" -H 'Content-Type: application/json' \
  -d "{\"owner\":\"$AID\",\"key\":\"x\",\"data\":{}}" | grep -q '"status":400' || { echo "FEHLER: fremder Besitzer"; exit 1; }
$C -X DELETE "$U/api/collections/fb_days/records/regeltest000001" -H "Authorization: $AT" >/dev/null
echo "Regeln in Ordnung"

echo "== Abgleich mit zwei Geräten"
cd "$ROOT/android"
FB_PB_URL="$U" FB_PB_USER_A=a@example.com FB_PB_PASS_A="$PW_A" FB_PB_USER_B=b@example.com FB_PB_PASS_B="$PW_B" \
  ./gradlew testDebugUnitTest --tests '*RealPocketBaseTest' -q
grep -h "<testsuite" app/build/test-results/testDebugUnitTest/TEST-*RealPocketBaseTest.xml | grep -q 'skipped="0" failures="0" errors="0"' \
  || { echo "FEHLER: RealPocketBaseTest"; exit 1; }
echo "== Owner: jeder Eintrag gehört einem Konto, das Konto des Fahrers liest seine Einträge"
BID=$(login b@example.com "$PW_B" | python3 -c 'import sys,json;print(json.load(sys.stdin)["record"]["id"])')
for c in fb_settings fb_milestones fb_expense_years fb_expense_rates fb_tours fb_days fb_shifts fb_places fb_stays fb_tracks; do
  $C "$U/api/collections/$c/records?perPage=500" -H "Authorization: $ADM" | AID="$AID" BID="$BID" C="$c" python3 -c '
import sys, json, os
items = json.load(sys.stdin)["items"]
bad = [i["id"] for i in items if i.get("owner") not in (os.environ["AID"], os.environ["BID"])]
if bad: sys.exit("FEHLER: " + os.environ["C"] + " ohne gültigen owner: " + ",".join(bad))
print(os.environ["C"], len(items), "Einträge, owner gesetzt")'
done
# Dashboard-Anzeige: owner zeigt die E-Mail (Feld email ist „presentable“)
$C "$U/api/collections/users" -H "Authorization: $ADM" | python3 -c '
import sys, json
f = [x for x in json.load(sys.stdin)["fields"] if x["name"] == "email"][0]
sys.exit(0 if f.get("presentable") else "FEHLER: email nicht presentable")'
DAYS_A=$($C "$U/api/collections/fb_days/records" -H "Authorization: $AT" | python3 -c 'import sys,json;print(len(json.load(sys.stdin)["items"]))')
[ "$DAYS_A" -gt 0 ] || { echo "FEHLER: Konto A sieht seine Tage nicht"; exit 1; }
echo "Konto A liest $DAYS_A Tage über die Regel owner = @request.auth.id"
echo "Alles in Ordnung."
