# Archive brapi's paid data as raw files before the subscription lapses

The brapi Pro subscription is temporary (monthly, expiring 2026-01-03), and the app consumes only a
slice of what it exposes — renames, stock/FII dividends and IBOV history through the existing BRAPI
Sync. Most of the paid surface (full OHLCV + adjusted history, deep dividend history, fundamentals, FII
indicators and properties, non-IBOV index histories, Tesouro Direto, and two off-exchange investment
funds) has no home in the schema and may never get one. To buy optionality while the window is open,
we capture it losslessly now and promote it later only if a feature needs it.

We snapshot the whole B3 catalog plus two named funds — Trend Ouro FIF, CNPJ `22.963.439/0001-52`, and
Trend Pré-Fixado XP Seg Prev FIC FIRF RL, CNPJ `33.755.733/0001-95` — into an **external raw archive**:
gzipped files, one per (endpoint, request-batch), written under an explicit `--out` directory on the
owner's disk and indexed by a self-describing `manifest.json` (endpoint, params, path, sha256, status,
fetched_at), so the run is resumable and the archive is readable without any app code. Prices,
dividends, renames and fund NAV span 2018-01-01 onward; the core fundamentals carry their full
annual/quarterly history since 2009; the extended fundamentals are a current snapshot. **The snapshot
writes no database rows and adds no tables** — it is deliberately not the ledger. A new `bin/snapshot`
CLI start script (like `bin/migrate`) drives a snapshot service over new brapi gateway adapters; it
never mutates the book.

**Why raw files, not typed tables:** the schema should grow from a real feature's need, not from a
one-off grab; raw payloads preserve fields we have not modelled yet and let a future import be written
against the actual bytes. Files keep the image and the database lean, and the manifest makes the
archive self-describing. **Why not the existing BRAPI Sync:** that path applies corporate actions and
income to the ledger, while an archive must be inert and lossless, so it is a separate command with its
own semantics.

**Considered options:** *typed promotions now* (commits the schema to shapes no screen reads yet);
*store the payloads in the database* (ships in the image but bloats it for data nothing reads);
*archive macro, crypto and currency too* (macro duplicates the BCB SGS series, crypto/currency are
off-domain); *range=max for everything* (volume without need — history is bounded to 2018 except the
small fundamentals); *no archive* (the paid-only data is gone at expiry).

**Consequences:** the archive lives off-machine and off-git, so the owner must back it up — the
deliberate cost of not ballooning the repo, image or database. It is for internal, non-redistributed
use: brapi's terms forbid resale/redistribution and are silent on local caching, so no derived data is
published. A future feature reads the archive into typed tables through its own import; the new gateway
adapters are reusable by that feature.
