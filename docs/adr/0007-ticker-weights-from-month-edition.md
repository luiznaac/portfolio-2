# A report strategy's ticker weights come from its exact-month Edition

A Report Strategy plans its tickers from the **Edition whose `referenceMonth` exactly equals the
month being planned** (ACTIVE only). For month M, a strategy's ticker leaves are the entries of that
Edition with `weight > 0`; a strategy with no ACTIVE Edition for M contributes no leaves, so it plans
nothing and its attributed units stay outside the close slice. The month's owner-authored Target chain
keeps only the rungs a human manages against Capital — class, Report Strategy share and RF sub-class
share. Ticker targets are removed end to end: the domain `Targets` model, the `PUT
/month/current/targets` payload, the `TICKER` level and its rows in the `target` table, and the Plano
/ Mês step-2 "Tickers por estratégia" rung.

The Edition is already the month-stamped per-ticker source: it stores each ticker's weight and its
"não operar" (NEUTRO) flag, and activation already lets the reviewer override both. Keeping a second,
hand-maintained copy of those weights on the month's Target chain meant mirroring every Edition weight
by hand (64 rows for Aug/26 across five strategies), and a Report Strategy with no mirrored tickers
planned nothing at all.

One dedicated **effective-chain seam** (`EffectiveTargetChainService`) composes the month's
owner-authored `Targets` with the month's Editions into the `TargetChain`. `AllocationService`,
`OrderPlanService` and `MonthlyCloseService` all consume that one chain, so the allocation ticker
rung, the order-plan candidates and the close slice always agree. Edition tickers are canonicalised
exactly as Target tickers were — the fractional-market `F` suffix stripped, ticker aliases resolved,
duplicates merged per strategy — and Rights are still excluded.

NEUTRO ("não operar") is read from the **same exact-month Edition**, replacing the previous
latest-active-overall read the plan used. A zero-weight Edition Entry produces no leaf, so the ticker
is Outside Strategy for placement and for the close slice.

**Considered options**: **keep the month ticker rung and derive it from the Edition at read time**
(the owner still sees and could edit a second copy that would then drift); **let the owner override a
derived ticker weight on the month** (the Edition is the reviewed source of truth and already carries
the overrides, so a month-level override would be a third, unreviewed copy); **read the latest active
Edition regardless of month** (a month planned before its Edition is promoted would silently plan
against last month's weights, and a stale Edition would leak across a month boundary); **keep a
`TICKER` level for historical rows** (the feature was never exercised — there is no data to
preserve).

The decision is reversible at the seam: the derivation lives in `EffectiveTargetChainService` and the
consumers receive a `TargetChain`, so reintroducing a month-level ticker source would change that
seam and its tests, not the arithmetic of the allocation tree, the order plan or the close.
