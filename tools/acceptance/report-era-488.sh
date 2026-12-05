#!/usr/bin/env bash
# The report-era acceptance's bootstrap driver ([issue #488](https://github.com/luiznaac/portfolio-2/issues/488)).
#
# It replays the monthly ritual over the running app's real HTTP endpoints: it seeds the legacy
# pre-report book and an open Aug/26 month, imports and promotes the five XP Editions for Aug–Nov/26,
# runs the order engine's refresh so it proposes the Aug legacy→report handoff, approves those
# transfers, then freezes Aug/Sep/Oct into Snapshots and opens Nov/26 with its plan. Two guard passes
# (the pure-check module, over HTTP) fail the step non-zero on any mismatch, so a silent failure fails
# the stack boot instead of the manifest.
#
# Deterministic and self-resetting: it re-applies the phase-1 seed (which clears the book, imports and
# months) before importing, so a re-run after a partial failure starts clean. The phase-2 close seed
# only runs once the handoff guard is green.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

API="http://localhost:8510"
FIXTURES="backend/http-api/src/test/resources/acceptance"
SEED="docs/acceptance/fixtures/report-era-488.sql"
CLOSE="docs/acceptance/fixtures/report-era-close-488.sql"
MARKER="/tmp/report-era-488.done"

rm -f "$MARKER"

wait_for_health() {
  for _ in $(seq 1 90); do
    if curl -fsS "$API/health/internal" >/dev/null 2>&1; then return 0; fi
    sleep 1
  done
  echo "app did not become healthy at $API" >&2
  return 1
}

# One strategy → its XP fixture slug. The five ids match the phase-1 seed.
STRATEGIES=(
  "9411 top-acoes"
  "9412 top-dividendos"
  "9413 top-small-caps"
  "9414 top-dividendos-plus"
  "9415 fundamentalista-fii"
)
MONTHS=("2026-08" "2026-09" "2026-10" "2026-11")

# Stage one report as an Edition, then promote the staged entries: the review-and-confirm ritual.
import_and_activate() {
  local strategy_id="$1" slug="$2" month="$3"
  local file="$FIXTURES/xp-$slug-$month.pdf"
  local staged body
  staged="$(mktemp)"
  body="$(mktemp)"
  curl -fsS -X POST "$API/strategies/$strategy_id/editions/import" -F "file=@$file" -o "$staged"
  python3 - "$month" "$staged" >"$body" <<'PY'
import json
import sys

month, path = sys.argv[1], sys.argv[2]
staged = json.load(open(path, encoding="utf-8"))
json.dump({"reference_month": month, "entries": staged["edition"]["entries"]}, sys.stdout)
PY
  curl -fsS -X POST "$API/strategies/$strategy_id/editions" \
    -H "Content-Type: application/json" --data-binary @"$body" >/dev/null
  rm -f "$staged" "$body"
}

wait_for_health

echo "seeding the legacy pre-report book and the open Aug month"
docker compose exec -T mysql mysql --default-character-set=utf8mb4 -uroot portfolio < "$SEED"

echo "importing and promoting four Editions per strategy"
for strategy in "${STRATEGIES[@]}"; do
  read -r strategy_id slug <<<"$strategy"
  for month in "${MONTHS[@]}"; do
    import_and_activate "$strategy_id" "$slug" "$month"
    echo "  $slug $month active"
  done
done

echo "running the engine's Aug handoff and approving its transfers"
plan="$(mktemp)"
curl -fsS -X POST "$API/orders/plan/refresh" -o "$plan"
mapfile -t transfer_ids < <(python3 - "$plan" <<'PY'
import json
import sys

plan = json.load(open(sys.argv[1], encoding="utf-8"))
print("\n".join(str(t["id"]) for t in plan["transfers"] if t["status"] == "PENDING"))
PY
)
rm -f "$plan"
if [ "${#transfer_ids[@]}" -eq 0 ]; then
  echo "the engine proposed no Aug transfers — the handoff cannot run" >&2
  exit 1
fi
for transfer_id in "${transfer_ids[@]}"; do
  curl -fsS -X POST "$API/orders/transfers/$transfer_id/approve" >/dev/null
done
echo "  approved ${#transfer_ids[@]} legacy→report transfers"

echo "guard-checking the Aug handoff"
node tools/acceptance/report-era-guard.mjs --phase handoff --api "$API"

echo "freezing Aug/Sep/Oct and opening Nov"
docker compose exec -T mysql mysql --default-character-set=utf8mb4 -uroot portfolio < "$CLOSE"

echo "guard-checking the report era"
node tools/acceptance/report-era-guard.mjs --phase final --api "$API"

touch "$MARKER"
echo "report era complete"
