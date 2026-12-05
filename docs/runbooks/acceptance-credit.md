# Acceptance runbook — #522 quantity credit

Ticket-scoped bootstrap-only runbook for the `self-served-acceptance` runner. It boots `mysql` +
`app`, then seeds two held FIIs (MXRF11, HGLG11) each with one parked quantity-bearing `Atualização`
row: MXRF11 is the browser credit path (a free bonificação), HGLG11 the HTTP paid-subscription path.
The runner owns the browser; this runbook boots services only.

The app needs `CHAMEIDOR_TOKEN` on boot (chameidor is not started). The gitignored
`docker-compose.override.yml` forwards it, and the `env` row below supplies the dev fixture.

## mysql

| | |
|---|---|
| start | `docker compose up -d mysql` |
| ready | `docker compose exec mysql mysqladmin ping -h 127.0.0.1` |
| port  | `8112` |
| stop  | `docker compose down` |
| build | — |
| env   | — |
| cwd   | `.` |

## app

| | |
|---|---|
| start | `docker compose up -d app` |
| ready | `curl -fsS http://localhost:8110/health/internal && docker compose exec -T mysql mysql --default-character-set=utf8mb4 -uroot portfolio < docs/acceptance/fixtures/credit-acceptance.sql` |
| port  | `8110` |
| stop  | `docker compose down` |
| build | `docker compose build app` |
| env   | `CHAMEIDOR_TOKEN=dev-portfolio-fixture-token` |
| cwd   | `.` |
