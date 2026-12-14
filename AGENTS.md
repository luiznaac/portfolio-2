# AGENTS.md — portfolio-2 monorepo

Development guidelines for anyone (human, agent, or tool) working in this repository.

Two projects, one repo:

- **`backend/`** — the Ktor + Spring + Exposed service (Gradle multi-module, root project name `portfolio`). All backend commands run from `backend/` (`cd backend && ./gradlew <task>`); the root `npm run be:*`/`db:*` scripts make that `cd` for you. Architecture, conventions and rules for evolving it are in [backend/AGENTS.md](backend/AGENTS.md) — read that before touching `backend/`.
- **`frontend/`** — the React 19 + Vite + TypeScript + Tailwind v4 SPA. Commands run from `frontend/` (`npm --prefix frontend run <script>`). Details in [frontend/AGENTS.md](frontend/AGENTS.md). The product runs on the six-object IA (Carteira, Estratégias, Ativos, Importações, Plano / Mês, Análise) with the scaffold's health-check slice kept reachable off-nav at `/health`; its hand-mirrored `src/api/types.ts` tracks every backend edge DTO.

## Code map

- [`docs/code-map.md`](docs/code-map.md)

## Documentation

- [Family documentation standard](https://github.com/luiznaac/salgadinhos/blob/master/docs/salgadinhos/documentation-standard.md)
- [`refresh-docs` skill](https://github.com/luiznaac/salgadinhos/blob/master/skills/refresh-docs/SKILL.md)
- Run `refresh-docs audit` when a change hits the standard's change-kind matrix.

## Shared contracts

Repo-root `contracts/` holds JSON fixtures that are the cross-cutting source of truth for the backend tests. `contracts/error-response.json` is the canonical domain-exception body: the backend's `DomainExceptionContractTest` asserts the API serialises exactly it, so a shape change edits the fixture once.

## Tooling

Root `package.json` holds script shims only (`npm run be:unit`, `npm run be:integration`, `npm run be:check`, `npm run fe:build`, `npm run check`, `npm run db`, `npm run db:migrate`, `npm run db:generate -- -Pname=V5__x`, `npm run up`). It has no dependencies and is not a real package; the `be:*` and `db:*` scripts run Gradle through `scripts/backend-gradle.mjs`, which picks `gradlew.bat` or `./gradlew` for the host, so they work under cmd/PowerShell as well as a POSIX shell. `be:unit` is the Docker-free `unitTest` lane the pre-commit hook also runs; `be:integration` is the Docker-backed one, and `be:check` runs both plus `detekt` with the daemon off. `.pre-commit-config.yaml` lives at the root and scopes hooks by path (`^backend/`, `^frontend/`), and carries `no-commit-to-branch` — the git/PR conventions are enforced there, not merely stated (see `salgadinhos/global/AGENTS.md`).

## Config & secrets

The env-driven settings are `mysql.*` and `gateways.chameidor.token`, wired into `application.yaml`; the full list with per-variable notes is in [backend/AGENTS.md](backend/AGENTS.md) §Configuration. Locally the IntelliJ run config `backend/.run/BootKt.run.xml` and `docker compose up` supply them — the app does not read `.env` yet. The versioned [`.env.example`](.env.example) is the reference for the vars and their dev fixtures; `.env` is gitignored so real values stay out of git.

`MYSQL_*` and `CHAMEIDOR_TOKEN` are required (no default), so a missing value fails the boot. The fixtures are `MYSQL_*` = `localhost` / `root` / empty and `CHAMEIDOR_TOKEN=dev-portfolio-fixture-token`; the single secrets doc is `docs/salgadinhos/secrets.md` in the salgadinhos repo.

## Docker

One image (repo-root `Dockerfile`, multi-stage) ships backend + frontend together: `supervisord` runs the JVM app (`API_PORT`/8080) and `nginx` (`deploy/nginx.conf.template` — serves the built SPA on `WEB_PORT`/8081 and reverse-proxies `/api` → the app). No DB in the image. On the host, portfolio-2's committed port block publishes api `8110` / web `8111` / mysql `8112` (frontend-dev `8113` via `npm run dev`); the container-internal sides stay `8080`/`8081`/`3306`. `API_PORT` is the one container-side API-port knob — nginx, the healthcheck and the prod profile's `ktor.port`/`app-own-host` all read it, so the app and the proxy cannot disagree. The `/api` location raises nginx's `client_max_body_size` to `25m` so a whole-window B3 workbook uploads through the SPA without a 413 (the default 1m is far below a multi-year export); the direct API port keeps no such cap, and the rest of the proxy config is unweakened. The block is recorded in `.salgadinhos/ports.json` and tabled in the README. Repo-root `docker-compose.yml` adds MySQL for full-stack / DB-only local runs; `backend/docker-compose.yml` is the MySQL-only file for plain backend dev, and the `integrationTest` module starts its own Testcontainers MySQL on the same image and database — keep the MySQL definitions in sync. The schema comes from `backend/persistence/src/main/resources/db/migration/V*.sql`, applied by Flyway (`bin/migrate` in the image) from `deploy/entrypoint.sh` before the app starts — see [backend/AGENTS.md](backend/AGENTS.md).

`.github/workflows/ci.yml` pins every action by full commit SHA with a version comment (Dependabot proposes pin bumps) and runs `backend` (Gradle `clean build`) and `frontend` (`npm ci && npm run check && npm run build`) jobs on every push to master and every PR. `.github/workflows/docker-publish.yml` (same full-SHA pinning) builds the repo-root `Dockerfile` with `push: false` on pull requests and publishes `luiznaac/portfolio` only on a deliberate `v*` release tag — immutable semver, major.minor and short-SHA tags, with `latest` moving only on a release — so a merge to `master` never publishes. Releases are cut on an explicit maintainer instruction through the family's [`create-release`](https://github.com/luiznaac/salgadinhos/blob/master/skills/create-release/SKILL.md) flow, which ships its own `release.sh`; the curated history lives on the [Releases page](https://github.com/luiznaac/portfolio-2/releases).

## User-facing surface declaration

Surfaces: **HTTP + Browser**; and a **CLI** (`bin/snapshot`, the one-off brapi raw archive — operator-only, inert).

Run story: combined Docker image — `docker compose up --build` at the repo root (`mysql` + `app`), run in the acceptance session; `CHAMEIDOR_TOKEN` injected as the dev fixture via a gitignored `docker-compose.override.yml`; chameidor is not booted.

CLI run story: `bin/snapshot --out <dir>` with `GATEWAYS_BRAPI_HOST` and `GATEWAYS_BRAPI_TOKEN`/`BRAPI_TOKEN` in the environment. It writes gzipped raw files and `manifest.json` under `--out` only — never the database or the ledger — so it cannot touch the book. Its acceptance is the Docker-free unit lane (`npm run be:unit`, which pins planning, resume, retry, failure recording, the report, the gateway request shape and the gzip/sha256 round-trip against a fake source and a temp-directory store) plus the real no-`--out` exit check; no HTTP or browser surface is involved. Its operator runbook is [`docs/runbooks/brapi-archive.md`](docs/runbooks/brapi-archive.md), and `node tools/acceptance/snapshot-archive.mjs --run …` proves a full plan offline against the committed fixtures.

Runbook: [`docs/runbooks/acceptance.md`](docs/runbooks/acceptance.md).

Dependency-smoke manifest: [`docs/acceptance/dependency-smoke.json`](docs/acceptance/dependency-smoke.json) — the committed import → positions/portfolio regression gate, run against the runbook above on a clean volume with the `CHAMEIDOR_TOKEN` override.
