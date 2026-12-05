# Acceptance runbook — reconstruct 2018→today ([issue #487](https://github.com/luiznaac/portfolio-2/issues/487))

Bootstrap-only runbook for the `self-served-acceptance` runner. It boots `mysql`, a local **brapi stub** and the combined `app` image, then runs one data-preparation step that replays the go-live import order against the app's real HTTP endpoints. The runner owns the browser; this file boots services and prepares the deterministic book only.

The run proves the reconstruction over the synthetic dataset: the Rico Notas (2018–2021) and the B3 Negociação (2021–2026) build the ledger; B3 Movimentação and Proventos land the corporate actions and income; a real `POST /corporate-actions/sync` runs against the stub so the rename and the pre-2019-11-12 income enter and B3 keeps the shared split; the two dated B3 Posição snapshots are applied at their own dates. The manifest then reads the book back over the HTTP and Browser surfaces.

Host ports are 8410 (API) / 8411 (web) / 8412 (mysql) / 8413 (brapi stub) — outside the projects' assigned 8100–8299 block, so this run never contends with a dev stack.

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

## brapi-stub

| | |
|---|---|
| start | `docker compose up -d brapi-stub` |
| ready | `curl -fsS http://localhost:8413/health` |
| port  | `8413` |
| stop  | `docker compose down` |
| build | — |
| env   | — |
| cwd   | `.` |

## app

| | |
|---|---|
| start | `KTOR_PORT=8410 WEB_HOST_PORT=8411 docker compose up -d app` |
| ready | `curl -fsS http://localhost:8410/health/internal` |
| port  | `8410` (API; web UI on `8411` for Browser intents) |
| stop  | `docker compose down` |
| build | `docker compose build app` |
| env   | `CHAMEIDOR_TOKEN=dev-portfolio-fixture-token` `MYSQL_PORT=8412` |
| cwd   | `.` |

## reconstruct

| | |
|---|---|
| start | `bash tools/acceptance/reconstruct-487.sh` |
| ready | `test -f /tmp/reconstruct-487.done` |
| port  | `8410` |
| stop  | `rm -f /tmp/reconstruct-487.done` |
| build | — |
| env   | — |
| cwd   | `.` |

## Setup prose

- **Clean database**: run `docker compose down -v` before the first boot. A named volume left by an
  earlier run carries prior imports, and a re-upload of a file whose hash is already known resumes the
  old record instead of staging a fresh one. The reconstruct step re-applies the seed SQL (which
  clears the ledger, imports and gaps) before importing, so a re-run starts from a clean book.

- **Compose override** — the `brapi-stub` service and the app's brapi host/token are not in the
  committed `docker-compose.yml`, so create a gitignored `docker-compose.override.yml` at the repo
  root before booting. It runs the stub on the compose network (the app reaches it by service name)
  and points the app's brapi gateway at it, so `POST /corporate-actions/sync` is a real sync against
  the committed scenario contracts instead of a 502:

  ```yaml
  services:
    brapi-stub:
      image: node:22-alpine
      working_dir: /repo
      command: ["node", "tools/acceptance/brapi-stub.mjs", "--port", "8787"]
      volumes:
        - .:/repo:ro
      ports:
        - "8413:8787"
      restart: "no"
    app:
      environment:
        - CHAMEIDOR_TOKEN=${CHAMEIDOR_TOKEN}
        - GATEWAYS_BRAPI_HOST=http://brapi-stub:8787
        - GATEWAYS_BRAPI_TOKEN=brapi-acceptance-stub
  ```

  Remove the override file at teardown.

- **Simulating a rejected symbol**: the stub refuses a whole request when its `symbols` list names a
  ticker given to `--reject` (or `BRAPI_STUB_REJECT`), reproducing brapi's HTTP 400 for this
  scenario. For a ticket that must prove per-symbol isolation, add `"--reject", "BAD3"` to the stub
  command and seed a ledger containing that symbol; a batch that omits it still answers the contracts.

- **Reconstruction step**: `tools/acceptance/reconstruct-487.sh` replays the owner's import order over
  the app's own multipart endpoints — the routes the import assistant and the income/corporate-action
  pages call — in this order: Rico Notas → B3 Negociação → B3 Movimentação → B3 Proventos → brapi
  sync → the 2019-11 custody snapshot → the 2026-11 custody snapshot. The B3 Movimentação lands
  before the sync so the B3 VALE3 split keeps the natural key brapi restates (B3 wins). The step
  exits non-zero if either snapshot fails to reconcile, which fails the stack boot.

- **Seed**: `docs/acceptance/fixtures/reconstruct-487.sql` (applied by the reconstruct step) resets the
  ledger and import tables, classifies every ticker the fixtures touch, seeds the two Rico
  descriptions no committed alias covers (`PETROBRAS PN`, `VALE ON`), the closes the performance and
  dated-gap pricing reads need, and one known missing sale: a VALE3 SELL of 30 dated `2024-08-01`.
  The `b3-negociacao-2021-2026.xlsx` VALE3 sale of 30 is the true record that retires it.

- **Dated snapshots**: both custody exports carry their own date in the `Posição de carteira em
  DD/MM/YYYY` title; the reconstruct step passes it as the review's `as_of`, so the apply reconciles
  against the book through that day and dates every GAP it opens with it.

- **Fixtures** (no second copy under `docs/`; each is pinned by the parser tests):
  `backend/http-api/src/test/resources/acceptance/rico-nota-2018-2021.pdf`,
  `b3-negociacao-2021-2026.xlsx`, `b3-movimentacao-2019-2026.xlsx`, `b3-proventos-2019-2026.xlsx`,
  `posicao-custodia-2019-11.xlsx` and `posicao-custodia-2026-11.xlsx`.

- **Token injection / ports**: `CHAMEIDOR_TOKEN` is supplied by the `app` section's `env` through the
  override; ports `8410`/`8411`/`8412`/`8413` must be free — stop any local dev stack first.

- **chameidor**: not booted; no intent depends on scheduling.
