# Private real-data acceptance — owner-run go-live ([issue #490](https://github.com/luiznaac/portfolio-2/issues/490))

The procedure the owner runs on their own machine with their real files to take the app live on the
listed-asset portfolio: reconstruct the book from 2018 to today, adopt the 2026 XP reports, and run
the monthly ritual from the first planned month. It follows the steps the synthetic acceptance proved
— the reconstruction ([#487](https://github.com/luiznaac/portfolio-2/issues/487)) and the report era
([#488](https://github.com/luiznaac/portfolio-2/issues/488)) — substituting the real exports for the
committed fixtures.

**PII stays on your machine.** The real Notas, B3 exports, XP reports and DARFs never leave it: do
not paste their bytes, a screenshot of a populated screen, or a raw line from your real book — a
ticker you actually hold with its quantity, price or DARF amount — into an issue, a commit or a
shared session. (The INTER ghost below is the spec's own already-public example, not a disclosure of
your book.) When something fails, report it with the PII-safe shape in
[§7](#7-report-a-failure-pii-safe) — layout shapes and counts only.

## Synthetic acceptance → this procedure

| Synthetic step | Runbook | Real inputs it stands in for |
|---|---|---|
| Rico Notas → B3 Negociação → Movimentação → Proventos → brapi sync → dated snapshots | [`acceptance-reconstruct.md`](acceptance-reconstruct.md), [`tools/acceptance/reconstruct-487.sh`](../../tools/acceptance/reconstruct-487.sh) | your 2018→today exports |
| Five report strategies, four Editions each, Aug handoff, Aug/Sep/Oct close, Nov open | [`acceptance-report-era.md`](acceptance-report-era.md), [`tools/acceptance/report-era-488.sh`](../../tools/acceptance/report-era-488.sh) | your Aug–Nov/26 XP reports, Capital, weights |

## 1. Prepare these inputs (once)

Gather every file and figure below before you start; the run is one sequence and re-imports are
hash-deduplicated, but a missing input forces a stop and a re-derivation.

**Files**

- **Rico Notas**, 2018-04-02 → 2021-05-07 (trades) — one PDF (or the exported note set).
- **B3 Negociação**, 2021-05-10 → today (trades) — one whole-window `.xlsx` (the "Negociação" /
  "Negócios" export). Upload it through the web UI, not the API port: nginx raises the upload limit
  to 25 MB on `/api/` for exactly this file ([#483](https://github.com/luiznaac/portfolio-2/issues/483)).
- **B3 Movimentação**, 2019-11-12 → today (corporate actions) — one `.xlsx`.
- **B3 Proventos**, 2019-11-12 → today (income) — one `.xlsx`.
- **B3 Posição**, one custody snapshot per export from 2019-11-01 onward — each workbook carries its
  date in the `Posição de carteira em DD/MM/YYYY` title. Keep every snapshot; you apply each at its
  own date.
- **XP reports**, Aug–Nov/26 for the five strategies — Top Ações, Top Dividendos, Top Small Caps,
  Top Dividendos Plus (Ações) and Fundamentalista FII (FIIs): four monthly PDFs each, twenty in all.

**Figures and decisions**

- **INTER ghost** — the INTER (`INTER BANCO`) sale from the Notas has no recorded buy. Supply the
  **IPO date and IPO unit price**: they become a dated **OPENING** buy, never a custody GAP (no
  snapshot exists before 2019-11-01 to catch it).
- **Carry-bucket openings** — the accumulated swing, day-trade and FII losses you carry *into* the
  window, and the month they stood at. These are the pre-window starting balances the tax roll uses.
- **Prior DARFs**, month by month across the window — the realized result, the carry, and the tax you
  actually filed. They are the acceptance reference for the tax read.
- **Capital and weights** for Aug, Sep, Oct and Nov/26 — the money each month plans against, and the
  class, strategy and RF sub-class weight shares; ticker weights come from the month's Edition.
- **Strategy names** — accept the five XP product names above, or choose your own five (four Ações
  report strategies and one FIIs report strategy).
- **Pre-2018-04-02 holdings** — confirm whether you held anything before the Notas window. If you
  did, it is adopted as an OPENING (the same mechanism as the INTER buy), because no export reaches it.

**Out of scope** — subscription rights (direitos) and their separate 15% tax book, and Renda Fixa.
Leave those rows and files out.

**Start from an empty database.** The go-live must build the book from nothing; a reused MySQL volume
carries prior imports and re-uploads resume instead of staging. Tear any dev stack down first.

## 2. Boot the app on your machine

From the repo root, the combined image serves the SPA on `8111` and proxies the API on `8110`:

```bash
docker compose down -v          # start clean
docker compose up --build       # mysql + app; the app self-migrates on boot
```

`CHAMEIDOR_TOKEN` is required at boot. The real run also needs the **real brapi token** for A5's paid
sync and the benchmark backfill — unlike the acceptance runs, do **not** point the app at a brapi
stub. Supply both through a gitignored `docker-compose.override.yml` at the repo root (`BRAPI_TOKEN`
is the token `application.yaml` reads; the host defaults to `https://brapi.dev`):

```yaml
services:
  app:
    environment:
      - CHAMEIDOR_TOKEN=${CHAMEIDOR_TOKEN}
      - BRAPI_TOKEN=${BRAPI_TOKEN}
```

Open `http://localhost:8111` in the browser.

## 3. Phase A — reconstruct the book (do once)

Run this before the first month you intend to plan. The order matters: B3 lands before the brapi
sync so a B3 corporate action keeps its natural key and brapi cannot overwrite it, and every
corporate action and income lands before the snapshots so reconciliation sees the whole book.

**A1 · Rico Notas (trades).** Importações → upload `/imports` (`Enviar arquivo`), choose the trades
destination and the **Rico — nota de corretagem (pdf)** layout. Review the staged rows; for every
asset description no alias resolves, confirm the ticker once (the answer is remembered as a broker
asset alias, so later notes resolve themselves). Apply.

**A2 · B3 Negociação (trades).** Same assistant, the **B3 — negociação (xlsx)** layout, the
whole-window workbook through the web UI. Review and apply. The negócios book is now continuous from
the end of the Notas.

**A3 · B3 Movimentação (corporate actions).** Importações · Ações corporativas → `Importar
movimentações`: upload the Movimentação workbook. Quantity events floor to whole shares (B3 credits
whole shares only), so the sub-share remainder of a bonificação/desdobro/incorporação never enters
custody; its value is already in Caixa because the position value dropped by the fraction. The
`Fração em Ativos` debit and `Leilão de Fração` credit are the statements of that flooring, so the
parser skips them rather than booking a second quantity or cash movement. A listed-asset `Resgate` is
a whole-share disposal and is booked automatically as a **SELL** — the position leaves and the
proceeds land in Caixa — so it is not acknowledged. Resolve the grant events first so their quantities
floor (and the fraction value lands in Caixa).

Review the `Fila de revisão` and resolve each remaining event by supplying what the export lacked:

- **Incorporação** — the export names only the surviving ticker. Supply the **source code** (the
  ticker converted in) in `Código de origem`; the engine derives the ratio, moves the source
  position into the surviving code carrying its cost basis, and retires the source. If the source
  code has no position before the event, enter the source holding first (it is the cost basis).
- **Atualização with a quantity** — a real credit: a subscription or bonificação. Apply it as
  **Crédito de cotas** on the same code; when it was a paid subscription, enter the cost per cota so
  the average price carries the basis. Never acknowledge it as a no-effect statement. If it is
  actually a class conversion to a new code, switch to **Conversão de classe** and supply the origin
  code instead.
- **Genuinely informational `OTHER`** (an RF, an unknown label, or an `Atualização` with no
  quantity or cash) — acknowledge it as handled; it clears with no ledger effect. A grant-less
  `Atualização` under a code with no prior ledger history is the only signal of a **rename** the
  export never states — enter that ticker change (or correct the source holding) rather than
  acknowledging it.

Out-of-scope rows (Renda Fixa products, broker transfers, transferred-income pairs and subscription
rights) are skipped by the parser and never reach the queue.

**A4 · B3 Proventos (income).** Análise · Proventos → `Importar proventos` → upload the Proventos
workbook. The ledger is the month's income movements.

**A5 · One-off brapi sync (whole window).** Importações · Ações corporativas → `Sincronizar brapi`.
Run it **once** against the whole window (the sync has no date filter by design). It fills the
corporate actions and income the B3 exports do not reach — everything before 2019-11-12 — and B3 wins
on the same natural key, so it never overwrites a B3 row. This spends the paid brapi quota; confirm
the sync report shows the pre-2019-11 actions/income and no B3 row was replaced.

**Ancestor renames apply automatically.** brapi reports each paper's full rename chain, so most of the
renames it returns name an old code that was never traded and is in neither the catalog nor the
ledger. A rename writes the identity edge whenever it names the new code, so the sync applies it (it
is not queued) and a trade entered later under the old code canonicalises to the new one. A rename
still parked after the sync names **no** new code: open the review queue and enter its new code —
never acknowledge it as no-effect, and never fabricate a defunct old code into the catalog (a refresh
only brings in active codes; the rename's identity lives in its alias edge, not a catalog row). On a
book that already carries parked ancestor renames from an earlier build, run the one-off heal — it
re-applies every parked rename that already has its target, calls no brapi, and is safe to re-run:

```sh
curl -fsS -X POST "http://localhost:8110/corporate-actions/resettle-renames"
```

It reports `healed` and `remaining`; anything `remaining` names no target and is cleared by entering
its new code in the review queue.

**A6 · Classify and price.** Run `Atualizar catálogo e cotações` — on Ativos · Cotações, or as the
header action of the "Dados da carteira" panel on Carteira · Alocação — so every held ticker is
classified (BDI → class) and priced. Then drive that panel to zero: resolve any remaining `sem
classe` with `Classificar sem classe` (Ativos · Posições) and confirm no held position reads `sem
cotação`. The plan refuses to open while an `unclassified-positions` or `unpriced-positions` gate
remains. This refresh only brings in **active** codes — it will never add a defunct old code a parked
rename named, which is why a rename is cleared through the review queue (A5), not by refreshing.

**A7 · INTER ghost (dated OPENING).** Ativos · Negócios → `Reconstruir histórico` → **1 · Adoção**.
The INTER ticker shows whichever way the imported sales left it; set its **Data** to the IPO date and
its **Preço unitário** to the IPO price (or `Adicionar ticker` if it is not listed). `Salvar adoção`
writes one dated **OPENING** buy, so the INTER sale never drives the position negative and the
average price and tax stay correct. It is deliberately not a custody GAP.

**A8 · Reconcile every custody snapshot at its own date.** Do them **oldest → newest**. Ativos ·
Posições → `Importar custódia →`: upload one B3 Posição workbook, set **Data da posição** to the
snapshot's printed `Posição de carteira em DD/MM/YYYY`, review the `Divergências` panel, and apply.
A divergence does not block the apply: a missing buy opens a GAP priced at that day's market close, a
missing sale opens an unpriced GAP with its realized result pending, and a matched ticker reads
`confere`. GAPs are dated with the snapshot's date and retire automatically when the true trade or
quantity event arrives.

**A9 · Seed the carry-bucket openings (one-time).** The three loss buckets have no UI screen — they are
adopted once, directly on your local MySQL, with the carried loss each bucket showed at the close you
adopt through (your prior DARF / support worksheet). `as_of_period` is that close: the roll skips every
month up to and including it, because those results are already in the balance, and starts the month
after. Keep the real numbers on your machine — never paste or commit them.

```bash
docker compose exec -T mysql mysql -uroot portfolio <<'SQL'
DELETE FROM tax_carry_bucket;
INSERT INTO tax_carry_bucket (kind, opening_balance, as_of_period, created_at) VALUES
  ('SWING',     <swing_loss>,     '<YYYY-MM>', NOW()),
  ('DAY_TRADE', <day_trade_loss>, '<YYYY-MM>', NOW()),
  ('FII',       <fii_loss>,       '<YYYY-MM>', NOW());
SQL
```

Set `<YYYY-MM>` to the month before the first month you will compare a DARF for — e.g. `2018-04` if
your first tracked sale month is `2018-05` — and the three balances to the loss carried into that
month (a positive magnitude; zero when there was none).

## 4. Phase A success checks

Checks 1–3 and the meter/realized line of check 4 are the exact behaviours the reconstruction
acceptance drives; check 4 then extends the same tax read to your filed DARFs and check 5 extends its
continuity check to XIRR. Any miss is a stop, reported PII-safe (§7).

1. **Positions and average price match each snapshot at its date.** For each snapshot date, read the
   book as it stood that day — `http://localhost:8110/positions?as_of=YYYY-MM-DD` (the API, on your
   machine) — and compare **both** quantity and average price to the snapshot. Every snapshot ticker
   is `confere`, or the only divergences are the known pre-window custody you accepted in A7.
2. **A known missing record surfaces as a dated GAP and is retired.** A missing buy you know about
   appears on Ativos · Lacunas dated at its snapshot with a market price; when the matching true
   trade lands (from a later import) its status flips to `REPLACED`.
3. **Renames group under the canonical ticker while the ledger keeps the original code.** Ativos ·
   Negócios · ledger shows the current ticker with the original code as provenance — the read groups
   under the canonical code, the row keeps the one that traded.
4. **Monthly swing realized results and carry match your prior DARFs.** The app computes a *swing*
   DARF — the R$20k exemption meter plus the swing tax — which is what the synthetic proves. On your
   data bring Análise · Impostos up per swing month and check the meter's gross sales, the swing
   realized result, the DARF and the closing SWING carry against the DARF you filed; a divergence is a
   missing record — fix the ledger (A1–A9) before trusting the tax. The open month's harvest panel
   shows a 20% FII *estimate* (a historical month shows only the FII realized rows), and the day-trade
   guard flags same-day round trips; the app computes neither tax, so read them qualitatively, not as a
   filed-DARF match, and expect them to differ without it meaning a missing record.
5. **Performance is continuous.** Análise · Performance (the synthetic's continuity check) runs the
   computed legacy era to the last snapshot with no gap, and its XIRR is present across the
   legacy→report boundary.

## 5. Phase B — set up the report era (do once, before the first report month)

**Create the five report strategies.** Estratégias · Todas → `Nova estratégia`, kind `Com relatório`,
one per XP product (four Ações + one FIIs). Keep the XP names or rename them.

**Create the two manual buckets.** `Nova estratégia`, kind `Manual`, once per class: a `Legado Ações`
(Ações) bucket and a `Legado FIIs` (FIIs) bucket. A class holds at most one manual bucket.

**Attribute the legacy units to the buckets.** Creating a bucket touches no holding yet. On Carteira ·
Alocação run `Atribuir posições fora da estratégia ao legado`: the preview groups every unattributed
unit under its class's bucket and lists anything it skips (unpriced or unclassified rows — resolve
those in A6 first). Apply. Every pre-report unit now sits in its bucket until the Aug handoff moves the
target units to the report slices; leftover units stay in the bucket under the existing rules.

**Backfill the benchmark series (one-off).** A fresh database stores no series, and the UI's
`Atualizar benchmarks` (`POST /benchmarks/refresh`) re-checks the stored span — on an empty store it
fetches only a trailing window. Fill it once over the whole window with the runbook/curl action — IBOV
from brapi/Yahoo, CDI and IPCA from BCB SGS:

```bash
curl -s -X POST 'http://localhost:8110/benchmarks/backfill?from=2018-01-01'
```

It needs the real brapi token from §2. The "Dados da carteira" panel on Carteira · Alocação then shows
each index's freshness, the series itself renders on Análise · Performance, and `Atualizar benchmarks`
re-checks the stored span later.

## 6. Phase B — the monthly ritual (run each month, in that month)

Repeat for the first planned month (Aug/26) and each month after it. The month tool is Plano / Mês ·
Mês atual; its six-step rail is `Capital do mês` → `Cadeia de alvos` → `Plano calculado` → `Ordens
executadas` → `Transferência decidida` → `Mês fechado`. The Editions are a setup action that feeds
the plan, so do them between the targets and the plan refresh.

1. **Capital do mês** (step 1) — the month's Capital (and floor/aportes if any).
2. **Cadeia de alvos** (step 2) — the class, strategy and RF sub-class weight shares only; ticker
   weights come from the month's Edition, promoted in step 3.
3. **Editions** — Estratégias → a report strategy → `Edições` → `Importar relatório` (assistant
   `STRATEGY_EDITION`): upload that month's XP PDF, review the diff against the previous active
   Edition (entered/exited/changed weights, target-price and rating changes, a `deixa de não operar`
   alert), then `Promover a ativa`. Five imports per month — four Ações + one FIIs.
4. **Plano calculado** (step 3) — `POST /orders/plan/refresh` builds the month's plan (BUYs, funding
   SELLs, transfers) against the Editions and targets. In Aug/26 it also proposes the bucket → report
   handoff, shaped by the Aug Editions.
5. **Ordens executadas** (step 4) — review the proposed orders, execute the ones you take, and record
   each trade. The step summarises executed / partial / unexecuted orders.
6. **Transferência decidida** (step 5) — Plano / Mês · Transferências: `Aprovar` (or reject) each
   pending transfer. This is where the Aug/26 handoff is decided: bucket-sourced moves never
   auto-approve, whatever their amount — each is your decision. After it, each report slice equals
   its Aug target and the bucket keeps custody − moved.
7. **Mês fechado** (step 6) — `POST /month/current/close`. It refuses (`409 pending-transfers`) while
   any transfer is still pending; decide them all first, then retry. Aug, Sep and Oct each close into
   an immutable Snapshot; **leave the current month open** as the live month.
8. **Check continuity** — after each close, Análise · Performance joins the computed era to the
   snapshot with no gap.

**Timing and the historical close.** The close accepts the calendar month or any past month still
inside the period window. A past month closes into an immutable Snapshot valued **as of its last
day** — holdings from the dated ledger replay through month-end, listed assets at the last stored
close on or before that date, and the RF book at its last dated point up to it — never against today's
book. The plan is valued the same way: for a historical month steps 3–4 (`Plano calculado` →
`Ordens executadas`, `GET /month/current/orders` at every phase) read positions, prices, funding and
Attribution as of month-end, so the orders the month shows are that month's, not today's. Months close
in chronological order (a close at or before the latest closed month is refused with `409
month-close-out-of-order`), and opening is the same ritual in order: the opener offers the month after
the last close first, so after a close the next month is one click away.

If the setup finishes after a report month has passed, open and close the report months in order —
Aug, then Sep, then Oct — and leave Nov/26 open as the live month. Each historical close values the
month at its own end, so the Snapshots reproduce what the book held then. The synthetic run still
establishes its Aug–Oct Snapshots with a seed that hardcodes its own book; that remains a synthetic
path, not a substitute for closing your real book through the ritual.

## 7. Report a failure (PII-safe)

A failure is reported by **shape and count**, never by a raw value. Layout shapes, row counts, error
codes and HTTP/domain codes are safe; any concrete number tied to a holding — a ticker, quantity,
unit or average price, a DARF amount, a carry balance, an account name — is PII. If a value is
genuinely needed to debug, keep it on your machine and say so; it is never sent.

Use this template (open a follow-up issue with it, or hand it to the maintainer):

```
Step:        <A7 · INTER opening | B6 · Aug handoff | ...>
Surface:     <Importações · Negócios | Ativos · Posições | Análise · Impostos | ...>
File family: <Rico Notas | B3 Negociação | B3 Movimentação | B3 Proventos | B3 Posição | XP report>
Layout:      headers seen = [ ...names... ]; expected = [ ...names... ]
Rows:        total=<n> staged=<n> applied=<n> errored=<n> skipped=<n>
Errors:      <error-code>=<count>, <error-code>=<count>
Domain error: <code> (HTTP <status>)
Expected:    <a shape/count statement, e.g. "six snapshot rows, every one 'confere'">
Screen:      <page/tab> — describe the widget, not the values it shows
```

What each line is allowed to carry:

- **Layout** — the column/header names the export has and the ones the parser expects. Names, not
  cell contents.
- **Rows / Errors** — the counts, and the importer's error codes with their per-code counts. Never
  the offending row's values.
- **Domain error** — the app's own error code and HTTP status (e.g. `month-close-out-of-order`,
  `pending-transfers`), never the request or response body.
- **Expected** — a relational statement ("every snapshot row matches", "no pending transfer"), not
  the values you compared.

A parse/layout mismatch on a real export is the one genuinely new risk (the parsers are pinned on
synthetic bytes): report its shape and treat it as a follow-up, do not hand-edit the file.

## 8. When a check fails

- **A file is not claimed / the wrong columns** — the parser did not recognise the layout. Stop and
  report the shape (§7); a new real layout is a follow-up, not something to fix by editing bytes.
- **A row errors** — it is staged with an error and skipped on apply. Read the error code, report the
  per-code counts, and either fix the source export or accept the skip.
- **A snapshot diverges** — a real difference is a missing record. A missing buy is a GAP you price
  at the day's close; a missing sale is a GAP left pending until its record arrives. A wrong average
  price usually means a corporate action did not apply — check the Ações corporativas review queue.
- **A holding is unclassified or unpriced** — classify or refresh it (A6); the plan gate refuses
  until the book is clean.
- **The close refuses with a pending transfer** — approve or reject every proposal on Transferências,
  then close again.
- **The close refuses with `month-close-out-of-order` (409)** — the month is not later than the
  latest closed one. Close the months in order; a past month inside the window closes as of its last
  day (see §6).
- **An open is refused with `month-still-open` / `month-backdated-while-live` / `month-open-before-last-close`**
  — close the still-open month first (a past open month is kept, never discarded), or open the month
  after the last close (the opener offers it by default).

## 9. Scope

Listed assets only: Ações (STOCK, ETF, UNIT, BDR) and FIIs (FII). Subscription rights and Renda Fixa
are out. Custody is not reconciled before 2019-11-01 (no snapshot exists). The brapi sync is one-off —
there is no scheduler; chameidor need not run.
