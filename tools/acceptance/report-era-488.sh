#!/usr/bin/env bash
# The report-era acceptance's bootstrap driver ([issue #488](https://github.com/luiznaac/portfolio-2/issues/488)),
# extended by [issue #503](https://github.com/luiznaac/portfolio-2/issues/503) to drive the real close.
#
# It replays the monthly ritual over the running app's real HTTP endpoints: it seeds the legacy
# pre-report book and an open Aug/26 month, imports and promotes the five XP Editions for Aug–Nov/26,
# runs the order engine's refresh so it proposes the Aug legacy→report handoff, and approves those
# transfers. It then closes the report era the way the owner does — Aug, Sep and Oct each close into
# an immutable Snapshot through `POST /month/current/close` (open and targeted in order), and Nov/26 is
# opened and left live. Two guard passes (the pure-check module, over HTTP) fail the step non-zero on
# any mismatch, so a silent failure fails the stack boot instead of the manifest.
#
# Deterministic and self-resetting: it re-applies the phase-1 seed (which clears the book, imports and
# months) before importing, so a re-run after a partial failure starts clean.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

API="http://localhost:8510"
FIXTURES="backend/http-api/src/test/resources/acceptance"
SEED="docs/acceptance/fixtures/report-era-488.sql"
MARKER="/tmp/report-era-488.done"

rm -f "$MARKER"

# Set when a close is refused by the pending-transfer gate; the run fails if the ritual never trips it,
# because "a close attempted with a still-pending transfer confirms the 409 gate" is an acceptance
# criterion, not an incidental side effect.
SAW_409=0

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

# The chain every report-era month plans against: Ações 60 + FIIs 30 of Capital, the four Ações report
# strategies summing to their class and the single FII strategy at 100. The Aug month carries this
# chain from the phase-1 seed; the months the driver opens set it through the real targets route, so
# the closed months keep the same Capital-and-Targets chain the performance read expects.
TARGETS='{"classes":[{"asset_class":"ACOES","percentage":60},{"asset_class":"FIIS","percentage":30}],"strategies":[{"strategy_id":9411,"percentage":30},{"strategy_id":9412,"percentage":30},{"strategy_id":9413,"percentage":25},{"strategy_id":9414,"percentage":15},{"strategy_id":9415,"percentage":100}],"sub_classes":[]}'

put_targets() {
  curl -fsS -X PUT "$API/month/current/targets" -H "Content-Type: application/json" \
    --data-binary "$TARGETS" >/dev/null
}

# Opens a month and sets its target chain. The driver picks a fixed Capital per month so the run is
# deterministic; the Aug month already carries its Capital from the seed.
open_month() {
  local period="$1" capital="$2"
  curl -fsS -X POST "$API/month" -H "Content-Type: application/json" \
    --data-binary "{\"period\":\"$period\",\"capital\":$capital,\"floor\":0,\"aportes\":0}" >/dev/null
  put_targets
  echo "  opened $period at Capital $capital"
}

pending_transfer_ids() {
  curl -fsS "$API/orders" | python3 -c 'import json,sys
data = json.load(sys.stdin)
print("\n".join(str(t["id"]) for t in data["transfers"] if t["status"] == "PENDING"))'
}

# Closes the open month through the real route. The close refreshes the plan first, so a freshly
# proposed bucket→report transfer that is still pending refuses the close with 409 — the gate this run
# proves. The driver then rejects every pending transfer (the custody is untouched; the book stays
# where the ritual left it) and retries: the next refresh drops the rejected moves, so the retry
# closes. Bounded, so a stuck inbox fails loudly instead of looping.
close_open_month() {
  local label="$1" body code ids id
  for _ in $(seq 1 5); do
    body="$(mktemp)"
    code="$(curl -s -o "$body" -w '%{http_code}' -X POST "$API/month/current/close")"
    if [ "$code" = "200" ]; then
      echo "  closed $label"
      rm -f "$body"
      return 0
    fi
    if [ "$code" != "409" ]; then
      echo "close $label answered $code:" >&2
      cat "$body" >&2
      rm -f "$body"
      return 1
    fi
    echo "  $label close refused 409 (pending transfers) — deciding the inbox and retrying"
    SAW_409=1
    mapfile -t ids < <(pending_transfer_ids)
    if [ "${#ids[@]}" -eq 0 ]; then
      echo "  $label: 409 but the inbox reports no pending transfer" >&2
      rm -f "$body"
      return 1
    fi
    for id in "${ids[@]}"; do
      curl -fsS -X POST "$API/orders/transfers/$id/reject" >/dev/null
    done
    rm -f "$body"
  done
  echo "close $label did not settle after 5 attempts" >&2
  return 1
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

echo "driving the closes in order — Aug, Sep, Oct — and opening Nov"
close_open_month "2026-08"
open_month "2026-09" 122000
close_open_month "2026-09"
open_month "2026-10" 125000
close_open_month "2026-10"
open_month "2026-11" 120000

if [ "$SAW_409" != "1" ]; then
  echo "the 409 pending-transfers gate was never exercised — no close was refused" >&2
  exit 1
fi

echo "guard-checking the report era"
node tools/acceptance/report-era-guard.mjs --phase final --api "$API"

touch "$MARKER"
echo "report era complete"
