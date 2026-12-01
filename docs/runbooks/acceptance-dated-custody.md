# Acceptance runbook — dated custody reconciliation (issue #484)

Bootstrap-only runbook for the `self-served-acceptance` runner. It boots the same `mysql` + `app` as the shared runbook and seeds one deterministic book so a dated custody snapshot has a known delta. The runner owns the browser; this file boots services only.

The app's ready probe re-applies [docs/acceptance/fixtures/dated-custody-484.sql](../acceptance/fixtures/dated-custody-484.sql) on every poll: ALUP11 has a buy before the snapshot date and a buy after it, plus an on-date close and a much later close. The host ports are 8310/8311/8312 — outside the projects' assigned 8100–8299 block — so this run never contends with a dev stack.

## mysql

| | |
|---|---|
| start | `docker compose up -d mysql` |
| ready | `docker compose exec mysql mysqladmin ping -h 127.0.0.1` |
| port  | `8312` |
| stop  | `docker compose down` |
| build | — |
| env   | `MYSQL_PORT=8312` |
| cwd   | `.` |

## app

| | |
|---|---|
| start | `docker compose up -d app` |
| ready | `docker compose exec -T mysql mysql -uroot portfolio < docs/acceptance/fixtures/dated-custody-484.sql && curl -fsS http://localhost:8310/health/internal` |
| port  | `8310` (API; web UI on `8311` for Browser intents) |
| stop  | `docker compose down` |
| build | `docker compose build app` |
| env   | `KTOR_PORT=8310` `WEB_HOST_PORT=8311` `MYSQL_PORT=8312` `CHAMEIDOR_TOKEN=dev-portfolio-fixture-token` |
| cwd   | `.` |

## Setup prose

- **Clean database**: run `docker compose down -v` before the first boot. The seed re-applies on the ready probe, but a named volume left by an earlier run can carry a custody import whose hash would resume instead of staging the fixture again.
- **Fixture**: the manifest uploads `backend/http-api/src/test/resources/acceptance/posicao-custodia-2020.xlsx` into the custody assistant (`/imports/assistant?object=POSITIONS`). The app applies it at `2020-02-28`; the committed snapshot reports ALUP11 at 150 against the through-date ledger of 100, so the apply opens one 50-unit missing-buy GAP dated `2020-02-28` and priced at the on-date close of 12 (the 2020-03-10 close of 99 must not be used).
- **Token injection**: create a gitignored `docker-compose.override.yml` at the repo root before starting, as the shared runbook describes:

  ```yaml
  services:
    app:
      environment:
        - CHAMEIDOR_TOKEN=${CHAMEIDOR_TOKEN}
  ```

  Remove it at teardown.
- **Port contention**: ports `8312` / `8310` / `8311` must be free.
- **chameidor**: not booted; no intent depends on scheduling.
