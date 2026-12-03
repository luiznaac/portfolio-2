---
source: brapi.dev v2 API live responses (2026-12-02) with the app's deployed token; brapi stocks/dividends v2 docs; the repo's BrapiCorporateActionGateway, CorporateActionSyncService and CorporateActionCalculator; the real B3 portal Movimentação layout
branch: research/brapi-corporate-action-values
date: 2026-12-02
---

# Do bonus/split values come from brapi or the B3 export?

Context: the A3 Movimentação review queue parks quantity/cash corporate actions the export cannot fully describe. The engine's `BONUS_SHARES` needs a `ratio` (extra shares per prior share) **and** a positive `declaredValuePerShare` (capitalised value per prior share); `SPLIT` needs only the ratio. Can brapi supply either, so the owner does not hand-enter them, and is now the time to subscribe?

## Verdict

brapi supplies the **ratio** (as a factor) for splits and bonuses, but it does **not** supply the bonus `declaredValuePerShare`, its stock-action history is **incomplete**, and its stock actions carry **no ex-date**, so the app's sync currently parks them instead of applying them. Do not subscribe for the declared value: the B3 export already carries the granted quantity, so the ratio is derivable on the owner's machine, and the declared value of a reserve-funded bonus is zero — a code fix, not market data.

## Live probe (2026-12-02)

`GET https://brapi.dev/api/v2/stocks/dividends?symbols=…&startDate=…&endDate=…&includeRaw=true` with the app's deployed `BRAPI_TOKEN` returned **HTTP 200** with `results[].data.stockDividends` and `results[].data.cashDividends`, so the token already reaches the Pro-gated feed — a new subscription is not what is blocking.

Public probe tickers (already used in the repo's real-layout test / public market):

- `ITSA4` → `BONIFICACAO` factor `1.02` (approved 2025-12-15, lastDatePrior 2025-12-18), `1.05` (2024-11-11), `1.05` (2023-11-22). No 2021 or 2022 bonus in the response — coverage is not complete across the window.
- `B3SA3` → `DESDOBRAMENTO` factor `3` ("3 para 1", approved 2021-05-10, lastDatePrior 2021-05-14).
- `ORVR3` → `DESDOBRAMENTO` factor `4` ("4 para 1", approved 2026-08-10, lastDatePrior 2026-08-10).

A `stockDividends` entry has exactly: `assetIssued`, `factor`, `completeFactor`, `approvedOn`, `isinCode`, `label`, `lastDatePrior`, `exDate: null`, `remarks`. There is **no declared-value field**.

## What that means

- **Factor convention matches the engine.** `completeFactor` reads "N para 1"; brapi's `factor` is new shares per old. The engine's `ratioOf` already maps `SPLIT -> factor`, `BONUS_SHARES -> factor - 1`, `REVERSE_SPLIT -> 1/factor`.
- **No ex-date.** `exDate` is null on every probe; only `approvedOn` (approval) and `lastDatePrior` (last day *with* the right) are present. The gateway maps `exDate` straight through and `CorporateActionCreation.needsReview()` parks any event with a null ex-date, so every brapi stock action is parked, and its natural key `(ticker, kind, null, ordinal)` never matches the B3 row's dated key — A5 cannot enrich the parked B3 splits/bonuses as written. `BrapiCorporateActionGatewayTest` already pins `exDate == null`.
- **The B3 export carries the missing number.** A `Bonificação em Ativos` / `Desdobro` row prints the **granted quantity** (new shares issued): a split whose brapi factor is 3 prints the old holding's 2× as the row quantity. So bonus `ratio = granted / positionBefore(exDate)` and split `ratio = 1 + granted / positionBefore(exDate)`, cross-checkable against brapi's factor where brapi has the event.
- **The declared value is usually zero.** A bonus funded by capitalising reserves gives the holder shares at no cost, so the correct `declaredValuePerShare` is `0` (average price = prior cost / new quantity), which `CorporateActionCalculator.bonusShares()` already computes when the value is zero. The blocker is `needsReview()`'s `declaredValuePerShare.isPositive()` gate, which rejects `0` and leaves a zero-cost bonus unresolvable through the form — a small code fix. Only a bonus the issuer declared at a real capitalised value would need the issuer notice, and brapi does not carry it.

## Recommendation

1. Do not buy a brapi plan for the bonus declared value — it is not there; allow `0` in the engine instead.
2. Derive the bonus and split ratios from the B3 export's granted quantity against the app's position before each ex-date; use brapi's factor only as a cross-check (incomplete and undated).
3. If brapi is wanted at all, use it for A5's pre-2019-11 gap and renames — but first fix the stock-action mapping to use a real ex-date (`lastDatePrior` + 1 trading day, or a match on `approvedOn`) and to match the B3 row by ticker+kind+date, or A5 parks every split/bonus and cannot enrich the B3 row.

## Sources

- Live brapi v2 responses, 2026-12-02 (Pro endpoint, HTTP 200).
- brapi.dev docs: stocks/dividends v2 (`stockDividends`: `label`, `factor`, `completeFactor`, `approvedOn`, `lastDatePrior`, `exDate`).
- Repo: `backend/gateway/.../BrapiCorporateActionGateway.kt`; `backend/usecase/.../CorporateActionSyncService.kt` (`toCreation`, `ratioOf`, the "carries no capitalised per-share value" comment); `CorporateActionCalculator.bonusShares`; `CorporateActionCreation.needsReview`; `BrapiCorporateActionGatewayTest`.
