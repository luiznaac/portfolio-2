# Acceptance runbook — report era Aug–Nov/26 ([issue #488](https://github.com/luiznaac/portfolio-2/issues/488))

Bootstrap-only runbook for the `self-served-acceptance` runner. It boots `mysql` and the combined `app` image, then runs one data-preparation step that replays the monthly ritual over the app's real HTTP edge. The runner owns the browser; this file boots services and freezes the deterministic report era only.

The run proves the legacy→report boundary over the synthetic dataset: the five XP Report Strategies take four Editions each (Aug–Nov/26), diffed on import and active once promoted; the order engine proposes the Aug/26 handoff that moves the legacy bucket units into the report slices to match the Aug Editions; Aug, Sep and Oct are frozen into Snapshots and Nov/26 is left open with its plan; and the performance read runs continuously from the computed legacy era into the snapshots.

Host ports are 8510 (API) / 8511 (web) / 8512 (mysql) — outside the projects' assigned 8100–8299 block, so this run never contends with a dev stack.

## mysql

| | |
|---|---|
| start | `MYSQL_PORT=8512 docker compose up -d mysql` |
| ready | `docker compose exec mysql mysqladmin ping -h 127.0.0.1` |
| port  | `8512` |
| stop  | `docker compose down` |
| build | — |
| env   | `MYSQL_PORT=8512` |
| cwd   | `.` |

## app

| | |
|---|---|
| start | `KTOR_PORT=8510 WEB_HOST_PORT=8511 docker compose up -d app` |
| ready | `curl -fsS http://localhost:8510/health/internal` |
| port  | `8510` (API; web UI on `8511` for Browser intents) |
| stop  | `docker compose down` |
| build | `docker compose build app` |
| env   | `CHAMEIDOR_TOKEN=dev-portfolio-fixture-token` `MYSQL_PORT=8512` |
| cwd   | `.` |

## report-era

| | |
|---|---|
| start | `bash tools/acceptance/report-era-488.sh` |
| ready | `test -f /tmp/report-era-488.done` |
| port  | `8510` |
| stop  | `rm -f /tmp/report-era-488.done` |
| build | — |
| env   | — |
| cwd   | `.` |

## Setup prose

- **Clean database**: run `docker compose down -v` before the first boot. The report-era step re-applies its phase-1 seed (which clears the book, imports and months) before importing, so a re-run starts clean; a named volume left by an earlier run would otherwise carry prior rows the seed does not fully reset.

- **Compose override** — the repo-root `docker-compose.yml` `app` service does not reference `CHAMEIDOR_TOKEN`, and `docker compose` does not forward host env into containers, so create a gitignored `docker-compose.override.yml` at the repo root before booting:

  ```yaml
  services:
    app:
      environment:
        - CHAMEIDOR_TOKEN=${CHAMEIDOR_TOKEN}
  ```

  Remove it at teardown.

- **Seed (phase 1)**: `docs/acceptance/fixtures/report-era-488.sql` resets the book and seeds the legacy pre-report era — the catalog classification, custody (every report ticker held just above its Aug target, so the handoff leaves a deliberate leftover), the Jan/26 adoption ledger the computed performance era replays, the two Manual buckets that own every unit, the five Report Strategies, and an open Aug/26 month whose class/strategy chain names them; the Aug ticker leaves come from the Editions the next step imports and promotes. Ações average 40, FIIs average 100; the Capital is R$ 120.000.

- **Editions**: `tools/acceptance/report-era-488.sh` imports each of the five strategies' XP reports for Aug, Sep, Oct and Nov/26 through `POST /strategies/{id}/editions/import` — the same multipart route the import assistant's XP variant calls — then promotes the staged entries through `POST /strategies/{id}/editions`, so each Edition goes `ACTIVE` with its diff against the previous active one.

- **Aug handoff**: the step calls `POST /orders/plan/refresh` on the open Aug month, so the order engine proposes the bucket→report Attribution Transfers shaped by the Aug Editions, and approves every `PENDING` proposal through `POST /orders/transfers/{id}/approve`. The bucket-sourced moves never auto-approve, whatever their amount, so each one is a human decision the step records.

- **Deviation — the close is seeded, not driven**: `docs/acceptance/fixtures/report-era-close-488.sql` freezes the ritual's history. Aug, Sep and Oct become `CLOSED` months with their immutable Snapshots and their Capital/Targets chains; Nov/26 stays `OPEN` carrying the Nov target chain. Each Snapshot freezes the book the ritual leaves — holdings, the attribution slices the Aug handoff wrote, the class totals and the per-strategy slices — and the final guard reconciles them. The seed is applied by the step rather than through `POST /month/current/close` because the close only accepts the current calendar month and Aug–Nov/26 are in the past when this run executes; driving a live close would need a fake clock the app does not expose. The close action itself stays covered by the `MonthlyCloseTest` integration suite, and the harness still exercises every other ritual step live (editions, Aug targets, the plan refresh and its transfers).

- **Book held constant**: the synthetic run executes no trades between Aug and Nov, so custody is unchanged across the three closed months — the monthly editions' effect is the reviewed diff and the proposed plan, not a spent trade. The Aug–Nov Editions still evolve across the run, and the guard ties the Aug plan's derived leaves (at handoff) and the Nov open month's plan to their Editions.

- **Fixtures** (no second copy under `docs/`; each is pinned by `XpReportEraFixturesTest`): `backend/http-api/src/test/resources/acceptance/xp-{top-acoes,top-dividendos,top-small-caps,top-dividendos-plus,fundamentalista-fii}-2026-{08,09,10,11}.pdf`.

- **Token injection / ports**: `CHAMEIDOR_TOKEN` is supplied by the `app` section's `env` through the override; ports `8510`/`8511`/`8512` must be free — stop any local dev stack first.

- **chameidor**: not booted; no intent depends on scheduling.
