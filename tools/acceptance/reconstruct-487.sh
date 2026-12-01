#!/usr/bin/env bash
# The reconstruct-2018-to-today acceptance's bootstrap driver (issue #487).
#
# It replays the owner's go-live import order against the running app's real HTTP endpoints — the
# same multipart routes the import assistant and the income/corporate-action pages call — then runs
# the one-off brapi sync against the local stub and applies both dated custody snapshots. It is the
# runbook's data-preparation step, not a service: the manifest that follows reads the book back over
# the HTTP and Browser surfaces.
#
# Deterministic and self-resetting: it re-applies the seed SQL (which clears the ledger, imports and
# gaps) before importing, so a re-run after a partial failure starts from a clean book. A final
# check guards every reconstruction criterion the book can prove — each snapshot's positions and
# average prices, the dated GAP the true trade retires, the canonical read that keeps the original
# code, and the deterministic month's realized result and exemption meter — and exits non-zero on a
# mismatch, so a silent reconstruction failure fails the stack boot instead of the manifest.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

API="http://localhost:8410"
FIXTURES="backend/http-api/src/test/resources/acceptance"
SEED="docs/acceptance/fixtures/reconstruct-487.sql"
MARKER="/tmp/reconstruct-487.done"

rm -f "$MARKER"

id_of() { python3 -c 'import sys,json; print(json.load(sys.stdin)["id"])'; }

wait_for_health() {
  for _ in $(seq 1 90); do
    if curl -fsS "$API/health/internal" >/dev/null 2>&1; then return 0; fi
    sleep 1
  done
  echo "app did not become healthy at $API" >&2
  return 1
}

# Stage one upload, review it (optionally against a snapshot date), and apply it.
# $1 source, $2 destination object, $3 file, $4 optional review query (e.g. as_of=2019-11-01).
apply_import() {
  local source="$1" destination="$2" file="$3" review_query="${4:-}" id
  id="$(curl -fsS -X POST "$API/imports" \
    -F "source=$source" -F "destination_object=$destination" -F "file=@$file" | id_of)"
  curl -fsS -X POST "$API/imports/$id/review${review_query:+?$review_query}" >/dev/null
  curl -fsS -X POST "$API/imports/$id/apply" >/dev/null
  echo "  applied $source import $id ($(basename "$file")${review_query:+, $review_query})"
}

wait_for_health

echo "seeding the deterministic book"
docker compose exec -T mysql mysql --default-character-set=utf8mb4 -uroot portfolio < "$SEED"

echo "importing the full window"
apply_import RICO_NOTES TRADES "$FIXTURES/rico-nota-2018-2021.pdf"
apply_import B3_TRADES TRADES "$FIXTURES/b3-negociacao-2021-2026.xlsx"
curl -fsS -X POST "$API/corporate-actions/import" -F "file=@$FIXTURES/b3-movimentacao-2019-2026.xlsx" >/dev/null
echo "  imported B3 Movimentação (corporate actions + income)"
curl -fsS -X POST "$API/income/import" -F "file=@$FIXTURES/b3-proventos-2019-2026.xlsx" >/dev/null
echo "  imported B3 Proventos (income)"

echo "running the one-off brapi sync against the local stub"
curl -fsS -X POST "$API/corporate-actions/sync" >/dev/null

echo "applying the dated custody snapshots"
apply_import B3_POSITION POSITIONS "$FIXTURES/posicao-custodia-2019-11.xlsx" as_of=2019-11-01
apply_import B3_POSITION POSITIONS "$FIXTURES/posicao-custodia-2026-11.xlsx" as_of=2026-11-30

echo "guard-checking the reconstructed book"
python3 - "$API" <<'PY'
import json
import sys
import urllib.request

api = sys.argv[1]

def get(path):
    with urllib.request.urlopen(f"{api}{path}") as response:
        return json.load(response)

def near(actual, expected, tolerance=1e-6):
    return actual is not None and abs(float(actual) - expected) <= tolerance

failures = []

# AC1: each snapshot's positions AND average prices through its own date.
snapshots = {
    "2019-11-01": {
        "PETR4": (800, 27.0875),
        "VALE3": (500, 50.07),
        "ITSA4": (1000, 11.4),
        "HGLG11": (120, 148),
        "KNCR11": (90, 99.5),
        "XPML11": (60, 104.2),
    },
    "2026-11-30": {
        "PETR4": (1000, None), "VALE3": (600, None), "ITUB4": (500, None),
        "B3SA3": (400, None), "WEGE3": (200, None), "CXSE3": (300, None),
        "MCCI11": (100, None), "KNCR11": (150, None), "BTLG11": (80, None),
        "HGLG11": (70, None), "XPML11": (50, None), "RBRR11": (60, None),
    },
}
for as_of, expected in snapshots.items():
    book = {position["ticker"]: position for position in get(f"/positions?as_of={as_of}")}
    for ticker, (quantity, average_price) in expected.items():
        position = book.get(ticker)
        if position is None or not near(position["quantity"], quantity):
            failures.append(f"{as_of} {ticker}: expected quantity {quantity}, got {position and position['quantity']}")
        elif average_price is not None and not near(position["average_price"], average_price):
            failures.append(f"{as_of} {ticker}: expected average {average_price}, got {position['average_price']}")

# AC2: the known missing sale is dated, then retired by the matching true trade; the snapshot
# surfaced dated missing buys.
gaps = get("/gaps")
retired = [gap for gap in gaps if gap["ticker"] == "VALE3" and gap["date"] == "2024-08-01" and near(gap["quantity"], 30)]
if not retired or retired[0]["status"] != "REPLACED":
    failures.append(f"seeded VALE3 2024-08-01 GAP not retired: {retired}")
if not any(
    gap["ticker"] == "PETR4" and gap["date"] == "2019-11-01"
    and gap["status"] == "OPEN" and "unit_price" in gap and near(gap["quantity"], 700)
    for gap in gaps
):
    failures.append("no dated PETR4 missing-buy GAP at 2019-11-01")

# AC3: the rename canonicalises the read while the ledger keeps the original code.
ledger = [row for row in get("/trades/ledger?ticker=INBR32")["rows"] if row["date"] == "2018-03-05"]
if not ledger or ledger[0]["ticker"] != "INBR32" or ledger[0].get("original_ticker") != "BIDI11":
    failures.append(f"rename provenance wrong: {ledger}")

# AC4: the deterministic month's realized result and exemption meter.
tax = get("/tax/2024-09")
meter = tax["meter"]
if not (
    near(meter["gross_sales"], 1830) and meter["exceeded"] is False
    and near(meter["realized_gain"], 1380) and near(meter["tax"], 0)
):
    failures.append(f"2024-09 meter wrong: {meter}")
swing = next((row for row in tax["realized"] if row["kind"] == "SWING"), None)
if swing is None or not near(swing["result"], 1380):
    failures.append(f"2024-09 SWING realized wrong: {swing}")

if failures:
    print("reconstruction guard failed:", *failures, sep="\n  ", file=sys.stderr)
    sys.exit(1)
print("  positions, average prices, dated GAP retirement, rename provenance and tax all hold")
PY

touch "$MARKER"
echo "reconstruction complete"
