# AGENTS.md — portfolio-2 backend (Gradle root project name: `portfolio`)

Development guidelines for anyone (human, agent, or tool) working in `backend/`. This is the most mature and actively developed project in the `luiznaac` personal family — treat its conventions as the reference implementation of the shared Ktor+Spring+Exposed architecture; when [chameidor](https://github.com/luiznaac/chameidor/blob/master/AGENTS.md) and this repo disagree on a convention, this one is more likely to be the up-to-date version.

> This repo is a monorepo: `backend/` (this Gradle project) + `frontend/` (a React SPA that consumes the HTTP API — see [../frontend/AGENTS.md](../frontend/AGENTS.md)). The repo root holds the combined `Dockerfile`/`docker-compose.yml`, the `deploy/` templates and a script-only `package.json` task runner. **Cross-cutting rule:** `frontend/src/api/types.ts` is a hand-maintained mirror of the DTOs the controllers in `http-api/.../controller/` serialize (Jackson `SNAKE_CASE`, see `usecase/.../configuration/JsonMapper.kt`). Change a request/response shape on one side and update the other in the same commit. The domain-exception error body is pinned by the shared fixture `contracts/error-response.json` instead, asserted by `DomainExceptionContractTest`.

## Code map

- [`docs/code-map.md`](../docs/code-map.md)

## What this service does

portfolio-2 tracks and consolidates a personal investment portfolio, focused on the Brazilian fixed-income market:

- **Bonds** (`Bond`/`BondOrder`) — fixed and floating-rate securities, their orders, statements, and calculated positions/yield over time.
- **Checking accounts** — balances and movements, consolidated the same way as bonds.
- **Brazilian index rates** (CDI/SELIC) fetched from the Central Bank of Brazil (BACEN) API via `BacenGateway`, used to price floating-rate bonds.
- **Tax calculation** — Brazilian IOF (financial transaction tax, front-loaded and decaying with holding time) and Renda (income tax, bracket depends on holding time), via `IOFIncidenceCalculator`/`RendaIncidenceCalculator`.
- **Reporting** — generates XLSX/PDF statements and uploads them.
- **Scheduling** — registers its own periodic consolidation/reporting jobs with **[chameidor](https://github.com/luiznaac/chameidor/blob/master/AGENTS.md)** (a separate service in this same family) via `ChameidorGateway`, instead of running its own scheduler.

## Architecture

Same layered multi-module shape and wiring model as chameidor — read [chameidor/AGENTS.md](https://github.com/luiznaac/chameidor/blob/master/AGENTS.md)'s "Runtime wiring model" first if you haven't; it is not repeated in full here. Summary:

```
application  →  http-api  →  usecase  ←  persistence
                  gateway  →  usecase
```

- **`usecase`** — all domain logic and models, organized **by business feature, not by technical layer** (see "Design principles" below). Depends on nothing but Kotlin/`kotlinx-*`/Spring DI annotations.
- **`persistence`** — Exposed-backed implementations of the `usecase` repository interfaces (bond, checking account, index), plus `TransactionService`.
- **`gateway`** — outbound integrations: `BacenGateway` (BACEN index rates API), `ChameidorGateway` (registers scheduled jobs with chameidor), plus health checks for both.
- **`http-api`** — Ktor routes as `@Component` classes implementing `ControllerTemplate` (`BondController`, `BondOrderController`, `CheckingAccountController`, `ConsolidationController`, `IndexController`, `IndexValueController`, `UploadController`, `HealthController`), plus `PdfConverter`/`XlsxConverter` for report generation.
- **`application`** — composition root (`Boot.kt`), `application.yaml`.
- **`integrationTest`** — full-stack tests against a Testcontainers MySQL container and a probed-free app port.

## Design principles

- **Package by feature, not by layer.** Inside `usecase`, every business concept — `bond/`, `checkingaccount/`, `index/`, `tax/`, `upload/`, `consolidation/`, `schedule/` — is its own package, and each one has its own `model/`, `repository/`, and/or `gateway/` sub-packages as needed. **When adding a new domain concept, create a new top-level package under `usecase/` following this shape rather than adding to `commons/` or spreading files across existing packages.** `commons/` is for genuinely cross-cutting helpers only (see `CommonExtensions.kt`/`CommonDefinitions.kt`).
- **Interfaces live in `usecase`, implementations live where the technology is.** `IBondRepository`/`ICheckingAccountRepository`/`IIndexRepository`/`IIndexValueRepository` are in `usecase`, implemented against Exposed in `persistence`. `IScheduleGateway` is in `usecase`, implemented by `ChameidorGateway` in `gateway`. Follow this for any new port. `ITransactionTemplate` (in `usecase/configuration`) abstracts "run this in a DB transaction" so usecase-level services can compose multi-repository operations without importing Exposed.
- **Complex calculations get their own class, separate from orchestration.** e.g. `BondCalculator` (pure calculation) is distinct from `BondConsolidationService` (orchestrates fetching data + calling the calculator + persisting results) and `BondConsolidator`/ `BondContributionConsolidator` (aggregation logic). Keep this separation for new calculation-heavy features — it keeps the math independently unit-testable from the wiring.
- **Money and rates are `BigDecimal`, always.** Never use `Double`/`Float` for anything bond/tax/currency-related. Be deliberate about scale/rounding — see existing tests (`BondCalculatorTest`, `IOFIncidenceCalculatorTest`, `RendaIncidenceCalculatorTest`) for the expected precision handling before adding new calculations.
- **Model "creation" separately from the persisted entity** when the two shapes differ (e.g. `BondCreation` vs. `Bond`, `IndexValueCreation` vs. `IndexValue`, `CheckingAccountMovementCreation`) — this mirrors chameidor's `TaskCreation` pattern.
- Domain-specific "context" and "result" model objects (`BondCalculationContext`/ `BondCalculationResult`, `BondConsolidationContext`, `CheckingAccountConsolidationContext`) are used to pass structured intermediate state through multi-step calculations instead of long parameter lists — follow this shape for new multi-step domain logic.
- **Model variants as algebraic data types, never as sentinel values.** When a value can be one of several kinds, that is a `sealed class`/`sealed interface` with a `data class` per case, and callers branch on it with an exhaustive `when` — never a sign convention, a magic number, a nullable field that is only set for "some" cases, or a boolean pair. `Bond`, `BondOrder`, `BondOrderStatement`, `CorporateAction`, `TaxIncidence` and `Trade` all follow this. Concretely: `Trade` is `Trade.Buy`/`Trade.Sell` with a always-positive `quantity`, *not* one signed number — the sign convention silently made "quantity zero" a sell and forced every consumer to re-derive the direction. If the database column is still a single signed value, the repository is the one place that translates (see `TradeTable.toModel`).
- **A `*Creation` model never carries an owner id it doesn't own.** When the parent is addressed by the URL path (`POST /listed-assets/{listed_asset_id}/trades`), the id is a **parameter** of the service and repository call — `tradeService.create(assetId, creation)` — and is absent from the data class. Do not add `val assetId: Int = 0` "because the controller overwrites it anyway": the default is a lie the type system then enforces nowhere, `0` is a valid-looking id, and every caller has to remember the `copy(...)`. `TradeCreation`, `CorporateActionCreation`, `AttributionSliceCreation` and `StrategyWeightCreation` all follow the parameter form.
- **Separate commands from queries.** A `GET` handler must not write. `OrderPlanService.computePlan()` is the pure read behind `GET /month/current/orders?phase=<ideals|candidates|funding>` (the funding pass is `FundingCalculator`, a pure cascade over the NEUTRO slices, outside-strategy positions and largest surpluses), safe for previews and for any other service to call. Persisting a plan is a separate write that lands as `refreshPlan()` with the order-lifecycle slice on its own route — never a `GET` side effect; until then the calculation stays in memory. A close or reconcile step calls the service directly, never a read endpoint. Multi-repository writes go inside `transaction.execute { }` so a partial failure can't leave two tables disagreeing.
- **Format-specific parsing is a Strategy, chosen at runtime, and lives outside `usecase`.** Broker file layouts vary by broker and even by desk, so each layout is its own `@Component` implementing `IImportParser` (`http-api/.../import/IImportParser.kt`): `shouldExecute(fileName, content): Boolean` claims a file, `parse(fileName, content): List<ImportRowPayload>` turns it into staged rows. `ImportParserResolver` injects the `List<IImportParser>` and picks the first that claims the file (`firstOrNull { it.shouldExecute(...) }`); a file no layout recognises is rejected loudly — the resolver raises `UnsupportedImportFileException` (a 4xx canonical error body) and nothing is staged, rather than recording a silently empty import. Adding a layout is adding a class. The domain service receives the already-parsed rows (`ImportService.stage`) and never sees bytes, a file, or a `Content-Type`.
- **A ticker normalises to a canonical key at the domain boundary.** `String.normalizedTicker()` (`usecase/catalog/model/TickerNormalization.kt`) uppercases and strips the fractional-market suffix: a fractional-market ticker (`ALUP11F`, "Mercado Fracionário") is the same paper as its round-lot form (`ALUP11`), and B3's class code is always numeric, so a trailing `F` is unambiguous. Every ticker crossing the domain boundary goes through it first.
- **A renamed paper resolves to its canonical ticker before any read groups it.** `TickerAliasResolver` (`usecase/tickeralias/`) follows the `ticker_alias` chain (old code → replacement) to the latest code, rejects a cycle, and returns the alias set a repository read must query. Repositories keep the raw rows; positions, trades, tax, performance, allocation, orders, gaps, income, quotes and corporate actions key their book on the canonical code, while a stored Trade keeps the imported code as provenance.

## How to implement a new feature

Same shape as chameidor (model in `usecase` → port → service → Exposed persistence → Ktor controller, no manual registration), with two portfolio-2-specific additions: create the feature as its own top-level `usecase` package (see "Design principles"), and register it with `ProductConsolidator`/`ConsolidationService` in `consolidation/` if it should participate in overall portfolio consolidation (`ProductType` is the existing extension point for this). Reuse `testFixtures` helpers (`BasicHelpers.kt`, `BondConsolidationHelpers.kt`, `TaxHelpers.kt`) instead of hand-rolling test data. Full generic walkthrough: salgadinhos' `kotlin-hexagonal-feature` skill. New `*Table.kt`/`*Entity.kt`: copy the import block from an existing file (e.g. `CheckingAccountTable.kt`) verbatim — `varchar`/`decimal` are member functions, so they stay out of the imports — then add only the table-specific columns.

## Code style

Same Detekt setup as chameidor: `config/detekt/{config,format}.yml`, `maxIssues: 0`, `autoCorrect: true`, `MaximumLineLength: 120`, trailing commas mandatory, no wildcard imports, `allWarningsAsErrors = true`. Run `./gradlew detekt --no-daemon` before finishing a change.

**The codebase is written in English.** Identifiers, enum constants, comments, KDoc, log lines, exception messages, test names, commit messages and branch names — all English, with no exceptions for domain jargon. Brazilian financial concepts get their English name plus a one-line gloss where the translation isn't obvious (`FixedIncomeSubClass.FLOATING_RATE`, "IRRF withheld at source"); where there genuinely is no English term, keep the Portuguese one and say so in a comment (`JCP` — *Juros sobre Capital Próprio*). Two things are deliberately **not** translated:

- **External data.** Strings that must match something outside this repo stay verbatim — B3's column headers (`"Tipo de Movimentação"`), regexes matching Portuguese PDF text, broker labels. They're data, not prose.
- **Frontend UI copy.** `frontend/` renders in pt-BR for its user. Enum *keys* crossing the API are English and the pt-BR label lives in `frontend/src/i18n/`, never in the enum itself.

Renaming an enum whose values are persisted as strings (an Exposed `enumerationByName`, or a `varchar` read back through `valueOf`) needs a data migration rewriting the stored rows — see `V9__rename_enum_values_to_english.sql`.

**Comments earn their place.** Explain *why* — a non-obvious rule, a deliberate simplification, a trap the next reader would fall into. Don't restate the code, don't number-reference an external planning document that won't be in the reader's hands, and don't leave "this is a guess" scaffolding lying around once it's verified.

## Coding standards

- [`CODING_STANDARDS.md`](CODING_STANDARDS.md) — "the language-idiom rules the tooling does not enforce"

## Observability

- [`docs/observability.md`](docs/observability.md) — the logging & metrics contract (OTLP, no traces), the request-correlation and redaction rules, the metric catalog, this lane's wiring map and the verification ladder. A diff that emits or configures telemetry is reviewed against it.

## Testing

Kotest `StringSpec`, MockK, `kotest-extensions-spring`. Reuse `testFixtures` builders rather than hand-rolling fixture objects per test. Existing unit test coverage worth using as a style reference: `BondCalculatorTest`, `BondConsolidationServiceTest`, `BondContributionConsolidatorTest`, `YieldRateServiceTest`, `CheckingAccountConsolidatorTest`, `IndexValueServiceTest`, `TaxServiceTest`, `IOFIncidenceCalculatorTest`, `RendaIncidenceCalculatorTest`.

**Import tests have two patterns, and neither needs a workbook library:**

- **HTTP-level import specs** upload the committed two-row B3 Negociação fixture, `http-api/src/test/resources/b3-negociacao.xlsx` — the same bytes `B3NegotiationParserTest` pins. Read it through `helpers/B3Fixtures.kt`'s `b3NegociacaoFixture()` (Gradle runs this module's tests from `backend/integrationTest`, so the sibling resource resolves one directory up); `ImportResumeTest` shows the multipart upload.
- **When the rows must hit exact situations** (a duplicate, a missing date, a specific ticker), skip the file and stage typed rows through `ImportService`: `getBean<ImportService>().stage(ImportSource.B3_TRADES, fileName, hash, listOf(ImportRowPayload(...)))`, then `review`/`apply`. `ImportService` is the seam, so staged rows reach the same situations the upload would. `PositionProjectionTest` and `TradeReconciliationTest` use this pattern.

**Never add Apache POI to `integrationTest`.** Adding it in the [issue #302](https://github.com/luiznaac/portfolio-2/issues/302) session pushed the Kotlin test compile into `Not enough memory to run compilation` on CI, costing two backend runs and a full test rewrite. The `:integrationTest:noApachePoi` task fails the build before `compileTestKotlin` when `org.apache.poi` reaches this module's compile classpath; the two patterns above cover every import-test need without it.

Two speeds of verification, two lanes:

```bash
npm run be:unit                    # unit lane — `unitTest`: every module except :integrationTest; no Docker
npm run be:integration             # integration lane — :integrationTest; needs Docker
./gradlew test --no-daemon         # every test (both lanes)
./gradlew testCoverageReport --no-daemon  # aggregated JaCoCo report
```

The unit lane is the `unitTest` task — the same one the `test (backend, unit)` pre-commit hook runs — so committing never needs Docker; the integration lane stays in CI (`./gradlew clean build`, Docker present). The harness takes its own ports: one `MySQLContainer` per test JVM (mapped host port), an OS-probed free app port published as the `ktor.port` system property, and a dynamic WireMock port — so two concurrent runs, or a run beside the dev stack, do not contend. `HarnessContractTest` pins that contract. `:integrationTest:dockerPreflight` probes the daemon before any spec starts and fails in seconds with a message that says how to proceed, instead of leaving an opaque Testcontainers error to be found in the HTML report.

The integration lane pins docker-java's `api.version` to `1.44` on the `:integrationTest` test task (`integrationTest/build.gradle.kts`), so it needs **Docker 25 or newer** and no host env var beyond a reachable daemon. Testcontainers 1.21.3 / docker-java 3.4.2 negotiate a 1.32 default that Docker 29 rejects — 29.9 reports a 1.40 minimum, 29.0–29.2 a 1.44 one — failing before any spec with `Could not find a valid Docker environment`. 1.44 is the highest API every Docker 25+ daemon and every Docker 29.x accept; if a future daemon raises its minimum above 1.44, bump it there and rerun the lane.

Run check commands with `--no-daemon` — the `npm` scripts already do. A Gradle daemon left behind by a failed build inherits the shell's output pipe and keeps the command from returning: that is how a Docker-less `test` appeared to hang for over an hour after its output file already held the failure.

## Database migrations

The schema is versioned SQL under `persistence/src/main/resources/db/migration/V*.sql` — there is no more `mysql/init.sql`. Two tools, each doing one half of the job:

- **Exposed's migration module** (`persistence/.../migration/MigrationScripts.kt`) *generates* the SQL by diffing `allTables` (every `Table` object, defined in the same file) against a live database. It never applies anything.
- **Flyway** (`persistence/.../migration/Migrator.kt`) *applies* those `V*.sql` files. It runs as a standalone `main()` — packaged as a second start script, `bin/migrate`, alongside `bin/application` (see `application/build.gradle.kts`) — invoked from `deploy/entrypoint.sh` before the app starts. Not from the Spring context: `KtorConfig` blocks the main thread for the process's entire lifetime (`ktor.wait: true`), so nothing hooked into Spring's lifecycle would run before the server starts accepting requests anyway. A failed migration aborts the container instead of serving traffic against a stale schema.

**Before touching `V1` (or adding a new baseline) or debugging a schema mismatch against production, read [`../docs/migrations.md`](../docs/migrations.md)** — the baseline only covers the 7 tables production had when migrations were introduced, and there's a specific, easy-to-violate rule for what a baseline version may and may not describe.

Changing a table: edit the `Table` object, then `./gradlew :persistence:generateMigrationScript -Pname=V5__add_something` (review the generated SQL — mechanical, won't detect a rename), then `./gradlew :persistence:migrate` locally. Full steps: salgadinhos' `kotlin-db-migration` skill.

`integrationTest/.../tests/MigrationSchemaTest.kt` is the guard: `MySqlContainerExtension` migrates its MySQL container to head before any spec runs, and this test asserts `MigrationUtils.statementsRequiredForDatabaseMigration(*allTables)` is empty against the container's mapped port. If a `Table` changes without a matching migration (or vice versa), this test fails.

## Configuration

`application/src/main/resources/application.yaml`:

| Key | Source | Notes |
|---|---|---|
| `ktor.port` / `ktor.wait` | `KTOR_PORT` / fixed | `${KTOR_PORT:8110}` (portfolio-2's api role) / `true`; the prod profile uses `${API_PORT:8080}` |
| `mysql.host` / `mysql.user` / `mysql.password` | `MYSQL_HOST` / `MYSQL_USER` / `MYSQL_PASSWORD` | required |
| `mysql.port` | `MYSQL_PORT` | `${MYSQL_PORT:8112}` (portfolio-2's mysql role); `DatabaseConfig`, `Migrator` and `MysqlEnv` share the fallback |
| `gateways.bacen.host` | fixed | `https://api.bcb.gov.br` |
| `gateways.chameidor.host` | fixed (overridable) | `http://localhost:8100` locally — chameidor's **API** role (its web role only proxies `/api/`, so `/tasks/one-time` would hit the SPA fallback); chameidor must be running separately for scheduling to work end-to-end |
| `gateways.chameidor.token` | `CHAMEIDOR_TOKEN` | required — portfolio's Bearer token in chameidor's external_systems registry (dev fixture: `dev-portfolio-fixture-token`) |
| `gateways.cotahist.host` | fixed | `https://bvmf.bmfbovespa.com.br` — B3 COTAHIST daily file (ticker catalog + EOD quotes) |
| `gateways.sgs.host` | fixed (overridable) | `https://api.bcb.gov.br` — BCB SGS benchmark series for the rate indexes (CDI 12, IPCA 433); `application-test.yaml` points it at WireMock |
| `gateways.brapi.host` | `GATEWAYS_BRAPI_HOST` | `${GATEWAYS_BRAPI_HOST:https://brapi.dev}` — live IBOV history and the one-off corporate-action/income sync; unset it points at the live paid provider, set it to a stub (e.g. `http://brapi-stub:8787`) for acceptance. The free plan clamps history to three months, so the benchmark store falls through to Yahoo |
| `gateways.brapi.token` | `GATEWAYS_BRAPI_TOKEN` / `BRAPI_TOKEN` | optional for boot — a paid token lifts brapi's three-month clamp and is required by `POST /corporate-actions/sync`, which fails loudly (502) when it is absent or rejected; the `GATEWAYS_` name lets a stub run supply a fixture token |
| `gateways.yahoo.host` | fixed (overridable) | `https://query1.finance.yahoo.com` — IBOV fallback (`^BVSP`) for the years brapi cannot serve |
| `app-own-host` | fixed | `localhost:8110` — the host portfolio-2 tells chameidor to call back when registering a scheduled job |
| `telemetry.service-name` | `OTEL_SERVICE_NAME` | defaults to `portfolio`; the `service.name` resource attribute and the custom meter scope |
| `telemetry.endpoint` | `OTEL_EXPORTER_OTLP_ENDPOINT` | dev defaults to `http://localhost:4318`; **required under the prod profile — a missing value fails the boot** |
| `telemetry.console` | `TELEMETRY_CONSOLE` | dev-only offline switch (`true` swaps both exporters for console exporters); rejected in prod |

The other telemetry env vars (`OTEL_*`, `SERVICE_VERSION`, `LOG_LEVEL`) are the standard contract, read directly from the environment by `TelemetrySettings` rather than remapped through app config keys — see [docs/observability.md](docs/observability.md) §2 "Configuration".

`application-prod.yaml` is the image's profile (the Dockerfile pins `SPRING_PROFILES_ACTIVE=prod`): it overrides `ktor.port` with `${API_PORT:8080}` and `app-own-host` with `portfolio:${API_PORT:8080}`. `API_PORT` is the one container-side API-port knob — nginx's `/api` proxy and the image healthcheck read it too, so the app and the proxy can never disagree. `KTOR_PORT` is the host-dev override only; the image never sets it.

## Build, run, deploy

```bash
./gradlew clean build --no-daemon
./gradlew test --no-daemon
./gradlew testCoverageReport --no-daemon
```

Local dev: `docker compose -f backend/docker-compose.yml up -d mysql` from the repo root (or `npm run db`) — MySQL only, database `portfolio`, empty, published on `8112` — run `./gradlew :persistence:migrate` (or `npm run db:migrate`) to bring it to head, see "Database migrations" above — then run via the IntelliJ config in `backend/.run/` with `MYSQL_HOST=localhost`, `MYSQL_USER=root`, `MYSQL_PASSWORD=`. The app listens on `8110` (`KTOR_PORT`); see the repo README for the full four-row block. If you need scheduled-job registration to actually fire, also run chameidor locally on its API role (`8100`) and set `CHAMEIDOR_TOKEN` to the token registered for `portfolio` in chameidor (`dev-portfolio-fixture-token` against a local chameidor).

Docker: the repo-root `Dockerfile` is a multi-stage build (frontend SPA → `gradle:8.14-jdk21` backend distribution → `eclipse-temurin:21-jre-jammy` runtime) that ships backend + built SPA in one image: `supervisord` runs the JVM app (`API_PORT`/8080) and `nginx` (`deploy/nginx.conf.template` — serves the SPA on `WEB_PORT`/8081, reverse-proxies `/api` → `API_PORT`). `API_PORT` is the single API-port authority inside the image: the prod profile's `ktor.port` and `app-own-host`, nginx's proxy target and the healthcheck all derive from it. The repo-root `docker-compose.yml` adds MySQL for full-stack runs; `backend/docker-compose.yml` is the MySQL-only file used by plain backend dev (the integration lane starts its own Testcontainers MySQL, not this compose file).

## Git & CI

- Remote: `git@github.com:luiznaac/portfolio-2.git`.
- **Dependabot is active** — expect `dependabot/gradle/...` branches with auto-merged PRs; don't manually bump a dependency Dependabot already has a PR open for.
- Commits: short, imperative (`"consolidate in transaction"`, `"Fixed rate calculation"`). Feature branches are named after the domain concept (`bond-full-redemption`, `checking-account`, `yield-service`).

Telemetry deploy gate: the prod profile requires `OTEL_EXPORTER_OTLP_ENDPOINT`, so an image carrying this wiring must not deploy until the host Collector and per-service env exist ([environments#96](https://github.com/luiznaac/environments/issues/96)). The deploy then sets `SPRING_PROFILES_ACTIVE=prod`, `OTEL_EXPORTER_OTLP_ENDPOINT`, `OTEL_SERVICE_NAME` and `SERVICE_VERSION`; `deploy/supervisord.conf` gives the API program `stopwaitsecs=20` for the shutdown flush.

## Related repositories

Uses [chameidor](https://github.com/luiznaac/chameidor/blob/master/AGENTS.md) as its scheduling backend and was generated from the same [environments/kotlin](https://github.com/luiznaac/environments/blob/master/AGENTS.md) template. If you introduce a new cross-cutting convention here that should also apply to chameidor or the template, call it out explicitly rather than letting the three silently drift apart.
