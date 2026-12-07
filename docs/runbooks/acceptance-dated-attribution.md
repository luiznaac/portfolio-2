# Acceptance runbook — dated attribution as-of read ([issue #547](https://github.com/luiznaac/portfolio-2/issues/547))

Bootstrap-only runbook for the `self-served-acceptance` runner. It boots the same `mysql` + `app` as
the shared runbook and seeds one deterministic book so a backdated close has a known attribution. The
runner drives the real close endpoint; this file boots services only.

The app's ready probe re-applies
[docs/acceptance/fixtures/dated-attribution-547.sql](../acceptance/fixtures/dated-attribution-547.sql)
on every poll: PETR4 is held 50 units through Aug/26, today's attribution slice is 100 because a 2:1
split landed on 2026-09-15, and Aug/26 is the open month. Closing it must freeze the as-of slice (50),
not today's (100). Host ports are 8410/8411/8412 — outside the projects' assigned 8100–8299 block —
so this run never contends with a dev stack.

## mysql

| | |
|---|---|
| start | `MYSQL_PORT=8412 docker compose up -d mysql` |
| ready | `docker compose exec mysql mysqladmin ping -h 127.0.0.1` |
| port  | `8412` |
| stop  | `docker compose down` |
| build | — |
| env   | `MYSQL_PORT=8412` |
| cwd   | `.` |

## app

| | |
|---|---|
| start | `KTOR_PORT=8410 WEB_HOST_PORT=8411 MYSQL_PORT=8412 docker compose up -d app` |
| ready | `docker compose exec -T mysql mysql -uroot portfolio < docs/acceptance/fixtures/dated-attribution-547.sql && curl -fsS http://localhost:8410/health/internal` |
| port  | `8410` (API; web UI on `8411` for Browser intents) |
| stop  | `docker compose down` |
| build | `docker compose build app` |
| env   | `CHAMEIDOR_TOKEN=dev-portfolio-fixture-token` `KTOR_PORT=8410` `WEB_HOST_PORT=8411` `MYSQL_PORT=8412` |
| cwd   | `.` |

## Setup prose

- **Clean database**: run `docker compose down -v` before the first boot. The seed re-applies on the
  ready probe, but a named volume left by an earlier run can carry a snapshot or a corporate action
  the idempotent deletes do not cover.
- **Seed**: the fixture clears month 9701 and PETR4's book, then seeds the catalog class, one manual
  strategy, a 2026-08-01 buy of 50 PETR4 @ R$ 40, an Aug close, today's 100-unit attribution slice and
  an APPLIED 2:1 split dated 2026-09-15. Month 9701 is Aug/26 `OPEN` with a 100% Ações target.
- **What the close proves**: `POST /month/current/close` drives the real ritual on the historical
  open month. Holdings replay the ledger through `2026-08-31` (50 units, split excluded); the
  attribution read must reverse the post-month split back to 50 so the frozen Snapshot stays within
  those holdings. Before the fix the Snapshot froze today's 100.
- **Token injection**: create a gitignored `docker-compose.override.yml` at the repo root before
  starting, as the shared runbook describes:

  ```yaml
  services:
    app:
      environment:
        - CHAMEIDOR_TOKEN=${CHAMEIDOR_TOKEN}
  ```

  Remove it at teardown.
- **Port contention**: ports `8412` / `8410` / `8411` must be free.
- **chameidor**: not booted; no intent depends on scheduling.
