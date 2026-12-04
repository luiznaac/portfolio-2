---
source: luiznaac/portfolio-2#482
branch: research/gap-diagnosis-2026-12-04
date: 2026-12-04
---

# Research: custody-gap diagnosis — MXRF11 and RDOR3

- **Ticket:** [luiznaac/portfolio-2#482](https://github.com/luiznaac/portfolio-2/issues/482) — real-data go-live
- **Date:** 2026-12-04
- **Branch:** `research/gap-diagnosis-2026-12-04`
- **Question:** During A8 (dated custody reconciliation) two held tickers diverge from the snapshot — MXRF11 and RDOR3. Is the delta missing import data, or a corporate event the app mishandles?

## Answer (short)

**Both are corporate-event handling defects, not missing import data.**

- **MXRF11** — three B3 Movimentação rows typed `Atualização` carried a **non-zero granted quantity**. The app persisted each grant (`corporate_action.granted_quantity`) but, because the kind is `OTHER`/"Atualização", applied them as **no-effect statements**. The quantity credits never entered the position. The grants sum exactly to the custody delta. The rows and their quantities *are* in the DB; the ledger just never applied them.
- **RDOR3** — the SulAmérica→Rede D'Or conversion was applied **twice**: once as the brapi `TICKER_CHANGE` `SULA11 → RDOR3` (conversionRatio `0.765234`, ex 2022-12-26, APPLIED) and again as the B3 `INCORPORATION` `RDOR3 ← SULA11` (ex 2022-12-27, APPLIED). Each application floors, so the book is scaled twice and ends below the true single-conversion count. The custody snapshot matches the single application.

## Evidence

### RDOR3 — one event, two applied rows

- `corporate_action` holds both: `TICKER_CHANGE SULA11→RDOR3 2022-12-26 ratio 0.765234 BRAPI APPLIED` and `INCORPORATION RDOR3←SULA11 2022-12-27 ratio ~0.765259 B3_MOVEMENTS APPLIED`.
- The brapi payload captured in A5 confirms `{"oldSymbol":"SULA11","newSymbol":"RDOR3","effectiveDate":"2022-12-26","conversionRatio":0.765234}` — brapi models the same incorporation as a *rename with a conversion ratio*.
- Public record: for each **SULA11 unit**, **0.765234** RDOR3 ON share; for each SULA3/SULA4, **0.255078**. Consummated 2022-12-26 (new RDOR3 traded from 26/12/2022). Sources below.
- Because the two rows are different `kind`s on different `ex_date`s, the natural-key dedup never merges them, and both scale the paper in the replay.
- COTAHIST closes corroborate a single ~0.765 conversion rather than a further split: SULA11 last close ≈ R$ 22.25 (2022-12-23), RDOR3 ≈ R$ 29.58 (2022-12-29).

### MXRF11 — `Atualização` rows with a grant, applied as no-ops

- Three `corporate_action` rows: `kind=OTHER`, `raw_type=Atualização`, `source=B3_MOVEMENTS`, `status=APPLIED`, each carrying a positive `granted_quantity`.
- `settle()` only scales for `isQuantityEvent` kinds; `OTHER` is not one, so the grant is stored and ignored. A8 reconciliation then reports the accumulated shortfall as a divergence (the grants sum to it).
- Public record: MXRF11's only *pure* quantity-changing event on record is a **1:10 desdobramento on 2017-05-17** — before the ledger window (2018+) — so the 2020/2021/2023 credits are not a split the app missed. The ticker has a long series of **emissões/subscrições** (5ª–12ª); the credit dates line up with subscription allocations.
- brapi's captured payload has **no MXRF11 event at all** (no rename, no stock dividend, no fund event): the sync's funds coverage did not return this FII. So brapi is not a corroborating source here — the authoritative signal is the B3 Movimentação grant the app stored.

## Root causes and fix direction

1. **Cross-source duplicate conversion (RDOR3).** The same real-world conversion is represented as a brapi rename-with-ratio and a B3 incorporation, and both apply. Fix: recognise a brapi rename with `conversionRatio` and a B3 `INCORPORATION` (or `CONVERSION`) of the same source→survivor as **one event** — B3 is authoritative, the brapi row must not scale. Then repair the already-double-scaled position to the single conversion.
2. **`OTHER`/`Atualização` grant dropped (MXRF11).** A non-zero `granted_quantity` on an `OTHER` row is a real quantity credit, not a pure restatement. Fix: either treat it as a quantity event (apply the grant), or park it for a human decision instead of acknowledging it with no effect. If the credit is a **paid subscription**, the cost/cash leg must also be recorded — zero-cost scaling alone would understate average price.

**PII note:** this note deliberately omits every holder-specific quantity, delta, average price, DARF and carry figure; it reports the mechanism and the rows' shape only.

## Sources

- brapi payload captured in the A5 sync (`brapi_sync.raw_payload`, endpoint `tickers/renames`) — conversionRatio `0.765234` for SULA11→RDOR3.
- COTAHIST closes (stored quotes) around 2022-12-26 for SULA11 and RDOR3.
- XP homologação — "Incorporaç��o | Rede D'Or incorpora Sul América (SULA3/4/11)": 0.255078 RDOR3 per SULA3/SULA4, 0.765234 RDOR3 per SULA11 unit. https://xpisupport1639484071.zendesk.com/hc/pt-br/articles/48594407848731
- SulAmérica / Rede D'Or Fato Relevante (consumação, 2022-12-20): final substitution ratio 0.255078 (0.765234 per unit), new RDOR3 traded from 2022-12-26. https://api.mziq.com/mzfilemanager/v2/d/e8c6cbd2-1c84-422b-ae5f-a166e084bf7e/9e4459e0-c763-54bb-bff6-c6596fed425b
- etf1 — MXRF11 event history: one quantity event, DESDOBRAMENTO factor 900 (1:10-netted) data-com 2017-05-17. https://etf1.com.br/fii/MXRF11/rendimentos
- fiinolongoprazo — MXRF11 emissions (5ª 2020 … 12ª 2026) with dates and per-cota prices. https://fiinolongoprazo.com.br/fundos/MXRF11/emissoes
