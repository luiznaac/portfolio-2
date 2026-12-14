# Runbook — brapi raw archive (`bin/snapshot`)

The operator procedure for the one-off brapi raw archive ([issue #575](https://github.com/luiznaac/portfolio-2/issues/575), sub-issue of [#562](https://github.com/luiznaac/portfolio-2/issues/562)). `bin/snapshot` walks the full brapi plan — the stock/FII catalog and quote snapshot, the daily price and dividend series, the five index codes' daily history and the four composable ones' composition (IFIX has none), the ticker renames, the two fundamentals families, the FII analytics, the Tesouro Direto curves and the two verified funds — and stores each endpoint's raw response as a gzipped file plus a self-describing `manifest.json` under the `--out` directory you name.

It is a CLI only: it reads no database and writes no ledger row, so it can never touch the book. The archive is an external, durable copy of the paid brapi history the app does not persist itself. The seam it crosses is the usecase [`snapshot`](../code-map.md) module (`BrapiSnapshotService` + `SnapshotPlanner`) over its two ports (`IBrapiSnapshotSource`, `IArchiveStore`); the CLI wiring is `backend/application/src/main/kotlin/dev/agner/portfolio/application/Snapshot.kt`.

## Licensing — read before you archive

brapi Pro data is **licensed to you for your own use**, not for redistribution. The `--out` archive is your private copy:

- **Keep it outside the repository.** The CLI refuses to run without `--out` for exactly this reason; never point `--out` inside the working tree, and never commit the archive or paste its raw bytes into an issue, a PR or a shared session.
- **Do not redistribute** the archived payloads. The committed `contracts/brapi/*.json` fixtures are pinned request shapes and verified discovery responses, not a redistribution of the feed; the archive is separate and stays on your machine.

## Prerequisites

- Java 21 (`java -version`).
- A brapi Pro token for a live run (`GATEWAYS_BRAPI_TOKEN` or `BRAPI_TOKEN`). The stub run below needs no real token.
- Build the CLI distribution once:

  ```bash
  cd backend && ./gradlew --no-daemon :application:installDist
  ```

  This writes `backend/application/build/install/application/bin/snapshot`.

## Environment keys

| Key | Required | Meaning |
|---|---|---|
| `--out <dir>` | yes | The archive root. Every gzipped file and `manifest.json` is written under it; the run fails loudly if it is omitted. |
| `GATEWAYS_BRAPI_HOST` | no | brapi base URL. Defaults to `https://brapi.dev`; point it at the local stub for an offline run. |
| `GATEWAYS_BRAPI_TOKEN` | yes¹ | The Pro token. Wins over `BRAPI_TOKEN` when both are set. |
| `BRAPI_TOKEN` | yes¹ | Fallback token source when `GATEWAYS_BRAPI_TOKEN` is unset. |

¹ One of the two token keys must be present and non-blank, or the run exits `2` with a usage error before fetching anything.

## Full-plan run against the local stub (offline)

The stub serves the whole plan from the committed fixtures, so a full run reaches no paid provider and still produces a real archive with zero failed chunks. One command starts the stub, runs the CLI against it, captures the report and verifies the archive:

```bash
OUT=/path/outside/the/repo/brapi-archive          # absolute, outside the working tree
node tools/acceptance/snapshot-archive.mjs \
  --run \
  --binary backend/application/build/install/application/bin/snapshot \
  --out "$OUT"
```

Expected shape (counts depend on the fixture universe, not on the date):

```
snapshot: universe stocks=2 fiis=3 indexes=^BVSP,IFIX,IDIV,SMLL,IBXX treasury=3 funds=2/2
snapshot: chunks planned=41 fetched=41 skipped=0 failed=0 bytes=51059 duration=687ms
report: planned=41 fetched=41 skipped=0 failed=0 bytes=51059
archive: chunks=41 payload=51059B gzip=17479B
archive: VERIFIED
```

`archive: VERIFIED` means the report's planned/fetched/failed counts match the manifest's chunk set, every stored gzip's sha256 and size match its manifest entry, and the report's raw-byte total equals the decompressed payload. Any disagreement prints `archive: FAILED` with one line per problem and exits `1`.

## Full-plan run against the live Pro token

```bash
cd backend && ./gradlew --no-daemon :application:installDist && cd ..
OUT=/path/outside/the/repo/brapi-archive
GATEWAYS_BRAPI_TOKEN=... \
  backend/application/build/install/application/bin/snapshot --out "$OUT" | tee "$OUT/report.txt"
node tools/acceptance/snapshot-archive.mjs --verify --out "$OUT" --report "$OUT/report.txt"
```

The live run takes far longer than the stub (the market-history, fundamentals and FII-analytics windows are large), so `tee` the report into the archive and verify afterwards.

From the built Docker image, run it as a throwaway container against a durable bind mount, passing the token by environment (never on the command line):

```bash
docker compose build app
read -rs -p "BRAPI token: " GATEWAYS_BRAPI_TOKEN; echo; export GATEWAYS_BRAPI_TOKEN
docker compose run --rm --no-deps --user "$(id -u):$(id -g)" \
  --entrypoint /opt/app/application-1.0/bin/snapshot \
  -e GATEWAYS_BRAPI_TOKEN -e GATEWAYS_BRAPI_HOST=https://brapi.dev \
  -v /path/outside/repo:/archive app --out /archive | tee /path/outside/repo/report.txt
```

Running as your uid keeps `manifest.json` readable by the host user (the container's root default leaves it mode `600` root-owned, which blocks `--verify`). A plan change (new or changed request shapes) keys new chunks, so run it into a fresh `--out` — the manifest keeps older `FAILED` entries, and `--verify` treats any `FAILED` entry as a problem.

## Resume

The archive is resumable and idempotent. Each chunk's key is a SHA-256 over its dataset, endpoint and canonical params, so a re-run against the same `--out` **skips every chunk a prior run already stored** and issues no fetch for it:

```
snapshot: chunks planned=41 fetched=0 skipped=41 failed=0 bytes=0 duration=204ms
```

- An interrupted run leaves the completed chunks recorded in `manifest.json`; re-run the same command and it continues from the gap.
- A **same-day** re-run keys identically because the run date rides each chunk's params. A run on a **later day** widens the market-history window and plans the new day's chunks alongside the stored ones — nothing is lost, and the earlier storage is reused where the key is unchanged.
- A chunk that failed after its retry budget is recorded with `status: FAILED`; a re-run retries only those.

## Re-verify sha256

`manifest.json` records, per chunk, the `sha256` and gzip `bytes` of the stored file. Re-verify at any time — after a backup copy, a move, or a suspected corruption — with the same tool:

```bash
node tools/acceptance/snapshot-archive.mjs --verify --out "$OUT"
```

Without `--report` it checks every stored file against its manifest entry (sha256, gzip size, and that no chunk is `FAILED`); with `--report` it also reconciles the run report's counts and byte total. To spot-check one file by hand, compare its hash to the entry:

```bash
sha256sum "$OUT/stock-prices/<key>.json.gz"   # must equal the entry's sha256 in manifest.json
```

## Backup

The archive is the durable copy of a paid history, so back it up off the machine that ran it:

- Copy the whole `--out` tree (the `.json.gz` files and `manifest.json`) to your backup target — object storage, an external disk, an encrypted vault.
- **Re-verify after the copy** (`--verify`) so a truncated transfer is caught: the sha256 in the manifest is the integrity contract.
- The gzip files are readable without the app — `gunzip` any chunk to inspect the raw brapi response — so the backup stands alone.

## Exit codes

| Code | Meaning |
|---|---|
| `0` | Every planned chunk is stored; no failed chunk. |
| `1` | At least one chunk stayed failed after its retry budget, or the binary hit an unexpected error. The report names each failed dataset/endpoint/params. |
| `2` | Usage error — a missing `--out` or a missing brapi token; nothing was fetched. |

## Troubleshooting

- **`snapshot failed: ...` with a 429** — brapi rate-limited a request; the service honours `Retry-After` and retries up to its budget. If it still fails, re-run: resume retries only the gap.
- **A failed chunk in the report** — the manifest lists it as `FAILED` with its error; the endpoint, dataset and params in the report name exactly which request did not land. Re-run to retry it.
- **`archive: FAILED ... missing its stored file`** — a manifest entry points at a file no longer on disk (a partial move or delete). Re-run against the same `--out`: the missing chunk is re-fetched.
