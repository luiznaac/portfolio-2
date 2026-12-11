---
source: research
branch: research/brapi-data-catalog
date: 2026-12-11
---

# brapi.dev paid API — data catalog (snapshot before the paid month ends)

What a Pro subscription exposes, so the app can snapshot useful data before the paid month ends.

## Plans & limits

| Tier | Price | Req/month | Assets/req | History depth | Concurrency |
| --- | --- | --- | --- | --- | --- |
| Gratuito | R$0 | 1.000 | 1 | ~3 months | 1 |
| Startup | R$99,99/mês (annual) | 150k | 10 | ≤1 year | 4 |
| Pro | R$116,66/mês (annual, R$1.399,90/ano) | 500k | 20 | >10 years | 16 |
| Business | — | 10M | 100 | >10 years (1-min bars: 1 month) | 32 |

- No per-second/minute cap for authenticated keys; a 429 comes only from the monthly quota or the concurrency cap (header `X-Brapi-Concurrency-Limit`). Quota resets on the billing date, not day 1. Responses carry `RateLimit-Limit/Remaining/Reset`; on 429 honor `Retry-After`.
- **Bulk full-history CSV** (daily-prices, cash-dividends, stock-dividends; ~4M-row gzip) is gated to Pro **annual** + Business — **monthly Pro does not include it**. It is a whole-B3 snapshot in ~1 link + 1 download.
- Pro unlocks FIIs, Tesouro Direto, debêntures, opções, futuros and quarterly fundamentals.

Sources: https://brapi.dev/pricing · https://brapi.dev/docs/authentication · https://brapi.dev/faq/quais-as-limitacoes · https://brapi.dev/docs/arquivos-completos

## Price & history

- **Quote** `GET /api/v2/stocks/quote?symbols=A,B` → `results[].data` with shortName, longName, currency, regularMarketPrice, regularMarketDayHigh/Low/DayRange, regularMarketChange, regularMarketChangePercent, regularMarketTime, marketCap, regularMarketVolume, regularMarketPreviousClose, regularMarketOpen, fiftyTwoWeekRange/Low/High, logourl. V1 `GET /api/quote/{tickers}` is the flat form with optional inline history.
- **History** `GET /api/v2/stocks/historical?symbols=…&range=…&interval=…` or `startDate=YYYY-MM-DD&endDate=…&sortOrder=asc|desc&includeRaw=true`. Defaults `range=1mo`, `interval=1d`. `range` ∈ 1d,2d,5d,7d,1mo,3mo,6mo,1y,2y,5y,10y,ytd,max; `interval` ∈ 1m,2m,5m,15m,30m,60m,90m,1h,1d,5d,1wk,1mo,3mo. A range above the plan limit errors.
- Each point: `date` (unix sec), open, high, low, close, volume, **adjustedClose**; plus rawOpen/rawHigh/rawLow/rawClose on daily intervals with `includeRaw` (Pro). `adjustedClose` is corporate-action adjusted (proventos, splits, grupamentos) — **use it for daily returns**; `close` may be unadjusted.
- Depth by plan: Free ≤3 months, Startup ≤1 year, Pro/Business >10 years (no absolute max beyond the plan).
- **FII history** `GET /api/v2/fii/historical?symbols=&startDate=&endDate=` (no range/interval; default last 12 months; Pro; sandbox only MXRF11/HGLG11). Each symbol carries its own series in `historicalDataPrice`.
- **Indices** share the endpoints: `^BVSP` has full OHLC; IFIX/IFIX.SA and B3 codes (IDIV, SMLL, IBXX) are close-only (open/high/low/volume null, no intraday). Composition `GET /api/v2/indexes/composition` (Pro).
- V1 `GET /api/quote/list` is token-free, up to 2,000 assets: stock, name, close, change (**percentage**), volume, market_cap, logo, sector, subsector, type, subType.
- All plans serve **delayed data (≥15 min)**.

Sources: https://brapi.dev/docs/acoes/cotacao · https://brapi.dev/docs/acoes/historico · https://brapi.dev/docs/acoes/list · https://brapi.dev/docs/fiis/historico · https://brapi.dev/docs/acoes/migracao-v2

## Corporate actions & income

- **Renames** `GET /api/v2/tickers/renames` (symbols, search, startDate, endDate) → oldSymbol, newSymbol, canonicalSymbol (latest), effectiveDate, conversionRatio. Token-free, newest-first. (The app already consumes this.)
- **Stock dividends** `GET /api/v2/stocks/dividends` (symbols req., startDate, endDate, sortBy, sortOrder, includeRaw) → `results[].data.{cashDividends[], stockDividends[], subscriptions[]}`. `cashDividends.label` = DIVIDENDO|JCP; `rate` is split-adjusted, `rawRate` unadjusted (Pro via includeRaw). `stockDividends.label` = DESDOBRAMENTO|GRUPAMENTO|BONIFICAÇÃO. Splits/groupings/bonuses/subscription rights ride in this payload — there is no separate feed. An FII ticker here returns HTTP 400.
- **FII dividends** `GET /api/v2/fii/dividends` (symbols req., startDate, endDate, sortBy, sortOrder; no includeRaw — rawRate always present) → `label` = RENDIMENTO|AMORTIZAÇÃO; `rate` adjusted, `rawRate` unadjusted. Default lookback 12 months when startDate omitted; no endDate → open-ended incl. announced future payments. Pro; sandbox only MXRF11/HGLG11. (The app already consumes this.)

Sources: https://brapi.dev/docs/tickers/renomes · https://brapi.dev/docs/acoes/dividendos · https://brapi.dev/docs/fiis/dividendos

## Fundamentals (Pro)

- Endpoints under `/api/v2/stocks/{profile,statistics,financial-data,balance-sheet,income-statement,cash-flow,value-added,shares,shareholders,ownership-network,screener,earnings-calendar,insider-transactions}` and `/api/v2/revenue-sources`; common params symbols, period, startDate, endDate, `mode=current|history`. Startup = annual statements (recent years); Pro = quarterly + annual since 2009.
- Key stats: priceEarnings (P/L), priceToBook (P/VP), yield (DY), enterpriseValue, bookValue. financial-data: returnOnEquity, returnOnInvestedCapital, returnOnAssets, margins, totalDebt, netDebt, enterpriseToEbitda, enterpriseToEbit. marketCap from the quote; sector/subsector from quote/list.
- **FII indicators** `GET /api/v2/fii/indicators` (symbols) → price, navPerShare, priceToNav (P/VP), dividendYield12m, dividendYield1m, monthlyReturn, totalInvestors, sharesOutstanding, equity, totalAssets, segmentType, asOfDate. History `GET /api/v2/fii/indicators/history` monthly since Sept 2016, default last 12 months. Pro.
- **FII properties** `GET /api/v2/fii/properties` (symbols req., referenceDate, sortBy, sortOrder, allVersions) → per-property vacancyRate, delinquencyRate, revenueShare, leasedRate, area; `summary.vacancyRate` is area-weighted; fractions are decimals. Pro.
- Also `/api/v2/fii/list` (segment/sector/management/mandate), `/api/v2/fii/{reports,annual-reports,financials,portfolio,portfolio/history,properties/history}`, and `/api/v2/funds/*` (dividends, indicators, screener, holdings, exposure).
- Public helpers: `/api/v2/dictionary` (field name/unit/formula per category), `/api/v2/tickers/resolve`, `/api/v2/tickers/coverage`.

Sources: https://brapi.dev/docs/acoes/perfil · https://brapi.dev/docs/acoes/estatisticas · https://brapi.dev/docs/acoes/dados-financeiros · https://brapi.dev/docs/fiis/indicadores · https://brapi.dev/docs/fiis/indicadores-historico · https://brapi.dev/docs/fiis/imoveis · https://brapi.dev/api/v2/dictionary?category=fii

## Other asset classes (Startup+; Tesouro Pro)

- **Crypto** `/api/v2/crypto` (marketCap always 0).
- **Currency** `/api/v2/currency` — PTAX (bidPrice, askPrice, high, low, bidVariation, percentageChange).
- **Macro** `/api/v2/macro` — 15 BCB series only: interest (selic, selicovernight, cdi, tr), inflation (ipca, ipca12m, inpc, igpm, igpdi), activity (ibcbr, pibmensal), labor (desemprego), monetary (m1, m4), external (reservas). No US prime/fed-funds or US macro.
- **Tesouro Direto** `/api/v2/treasury/*` (Pro; refreshed once daily).

Sources: https://brapi.dev/docs/criptomoedas · https://brapi.dev/docs/moedas · https://brapi.dev/docs/macro · https://brapi.dev/docs/macro/available · https://brapi.dev/docs/tesouro-direto

## Licensing / terms

- Terms grant a limited, non-exclusive, non-transferable, revocable licence within plan limits and forbid: resale/redistribution/sublicensing of the data; a proxy/mirror/wrapper offering a competing or public service; exceeding plan limits. They are **silent on internal local caching/storage** — no explicit ban, no explicit blessing; derived-data/retention is unaddressed.
- **Before persisting, obtain written confirmation from brapi support** that internal (non-redistributed) local snapshotting is permitted.

Source: https://brapi.dev/legal/terms-of-use

## Snapshot volume estimate

- At Pro's 20 assets/request: full daily history for 200–500 tickers ≈ 10–25 requests (`/api/v2/stocks/historical?symbols=…&range=max&interval=1d`); +dividends ≈ 10–25 more.
- Whole-B3 bulk CSV = 1 link + 1 download (Pro annual / Business only).

## Open gaps / next steps

- The stocks-dividends default lookback is not stated on its page (only start/end filtering); depth is plan-bounded.
- The exact per-field JSON schema for statistics/financial-data is best pulled from `https://brapi.dev/openapi.json` or a token-backed sample call; the v2 pages expose a generic `data` object.
- Confirm the app's actual plan tier — the known ~3-month clamp is the **Free** cap (Startup lifts to 1 year, Pro to >10 years).

## Sources

- https://brapi.dev/pricing
- https://brapi.dev/docs/authentication
- https://brapi.dev/faq/quais-as-limitacoes
- https://brapi.dev/docs/arquivos-completos
- https://brapi.dev/docs/acoes/cotacao
- https://brapi.dev/docs/acoes/historico
- https://brapi.dev/docs/acoes/list
- https://brapi.dev/docs/fiis/historico
- https://brapi.dev/docs/acoes/migracao-v2
- https://brapi.dev/docs/tickers/renomes
- https://brapi.dev/docs/acoes/dividendos
- https://brapi.dev/docs/fiis/dividendos
- https://brapi.dev/docs/acoes/perfil
- https://brapi.dev/docs/acoes/estatisticas
- https://brapi.dev/docs/acoes/dados-financeiros
- https://brapi.dev/docs/fiis/indicadores
- https://brapi.dev/docs/fiis/indicadores-historico
- https://brapi.dev/docs/fiis/imoveis
- https://brapi.dev/api/v2/dictionary?category=fii
- https://brapi.dev/docs/criptomoedas
- https://brapi.dev/docs/moedas
- https://brapi.dev/docs/macro
- https://brapi.dev/docs/macro/available
- https://brapi.dev/docs/tesouro-direto
- https://brapi.dev/legal/terms-of-use
