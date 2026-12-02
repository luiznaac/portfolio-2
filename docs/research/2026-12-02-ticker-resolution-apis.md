---
source: brapi.dev official docs/OpenAPI and live API responses; B3 Cadastro de Instrumentos, listed-companies proxy, COTAHIST layout and market-data policy; CVM open data; Yahoo Finance public search; bolsai docs; Status Invest/Investidor10 public endpoints
branch: research/ticker-resolution-apis
date: 2026-12-02
---

# Resolving broker-note descriptions to B3 tickers with a market-data API

Context: the real Rico nota prints abbreviated asset descriptions (`FII KINEA RI`, `FII MAXI REN`, `FII VINCILOG`, `BC FFII`, `ITAUSA PN`, …). The import review asks the owner to confirm each distinct description once, which writes a per-institution broker alias. The question is whether brapi or another API can resolve those descriptions automatically instead.

## Verdict

No public API is a drop-in resolver. The usable path is a local resolver: cache the full instrument universe, normalize the broker shorthand, score name/ticker candidates, and keep the broker alias confirmation as the source of truth. brapi can supply the universe; it cannot map the shorthand alone.

## brapi.dev

- Search endpoints: `GET /api/v2/tickers?search=…&type=…&subType=…&page=…&limit=…` (and the legacy `GET /api/quote/list`) — free-text search over instrument names and tickers.
- Response fields: `symbol`, `name`, `longName`, `assetType` (`stock|fund|bdr`), `subType` (`stock|unit|fii|etf|fi-infra|fi-agro|fip|fidc|bdr`), `sector`, `subsector`, `isActive`.
- Coverage (live counts on 2026-12-02): 770 stocks, 328 FIIs, 263 ETFs, 884 BDRs, 12 units.
- Search is a contiguous normalized substring, not fuzzy or token-AND. `KINEA RI`, `MALLS BP`, `VINCI SC`, `VINCILOG`, `BC FFII`, `ITAUSA PN`, `ALUPAR UNT`, `M.DIASBRANCO ON` all return 0. `KINEA` / `KINEA REND` return KNCR11/KNRI11; `MAXI REN` returns MXRF11; `XP MALLS` returns XPML11; `MAUA` returns MCRE11/MCCI11/MCLO11; `VINCI LOGISTICA` returns VILG11; `VINCI SHOPPING` returns VISC11; `ITAUSA` returns ITSA3/ITSA4; `ALUPAR` returns ALUP11/ALUP4; `DIASBRANCO` returns MDIA3.
- `GET /api/v2/tickers/resolve`, `/renames` and `/coverage` map tickers to current/old tickers, not names.
- Auth/quota: search/list work without a token (sandbox 20 req/min/IP); paid plans run 1k–10M requests/month. Terms prohibit resale/mirroring but allow application use on paid plans.
- Reference: <https://brapi.dev/docs/tickers>, <https://brapi.dev/docs/acoes/list>, <https://brapi.dev/pricing>, <https://brapi.dev/legal/terms-of-use>.

## B3 and CVM

- The authoritative ticker+name catalogue is B3's `InstrumentsConsolidatedFile` CSV (`TckrSymb`, `CrpnNm`, `ISIN`, `SpcfctnCd`, `SgmtNm`), published before open/after close through `arquivos.b3.com.br`. It is a bulk file, not a stable live API; in the observed window the instruments file was absent for dates after 2026-11-12.
- The keyless listados proxy (`sistemaswebb3-listados.b3.com.br/.../GetInitialCompanies/...`) is issuer-level (stocks, units, BDRs), not FII/ETF quotas.
- CVM open data (`cad_fi.csv`) supplies fund names and CNPJ but no ticker; COTAHIST's `NOMRES` is a 12-character truncated name, too short for names like `M.DIASBRANCO` or `VINCI SHOPPING`.
- B3's developer APIs are B2B/OAuth; market data is governed by its commercial policy, and the COTAHIST page expressly forbids automated collection. Use an offline seed, not scraping.
- Reference: <https://developers.b3.com.br/>, <https://arquivos.b3.com.br/>, <https://dados.cvm.gov.br/dataset/fi-cad>.

## Third-party

- Yahoo `v1/finance/search?q=…` (public, undocumented) resolves 6 of 11 fragments exactly: `KINEA RI` → KNCR11, `MAXI REN` → MXRF11, `XP MALLS` → XPML11, `VINCI SC` → VISC11, `ITAUSA PN` → ITSA4, `ALUPAR UNT` → ALUP11. It misses `MALLS BP`, `VINCILOG`, `BC FFII`, `M.DIASBRANCO ON`, and `MAUA` is ambiguous. `KINEA RI` is itself ambiguous: KNCR11 is "Kinea Rendimentos", KNRI11 is "Kinea Renda Imobiliária". It covers stocks, FIIs, ETFs, units and BDRs, but it is undocumented and its terms restrict redistribution.
- bolsai (`X-API-Key`, free 200 req/day) documents `/companies?search=` for company names; its `/fiis` list has no text-search parameter.
- Status Invest exposes an undocumented bulk JSON, not a search; Investidor10's search endpoint ignores its query parameter; b3api is dead.
- Reference: <https://query1.finance.yahoo.com/v1/finance/search?q=KINEA+RI>, <https://usebolsai.com/docs>, <https://statusinvest.com.br/category/advancedsearchresult>.

## Recommendation

1. Keep the per-institution broker alias confirmation as the source of truth. It is the only 100% accurate mapping for broker shorthand and it survives later notes.
2. If auto-resolution is wanted later, build it locally: cache brapi `/api/v2/tickers?limit=2000` with both `name` and `longName`, normalize the broker description (strip class/markers, expand shorthand such as `RI` → RENDA IMOBILIARIA, `SC` → SHOPPING CENTERS, `LOG` → LOGISTICA), score candidates by token overlap plus `assetType`/`subType`, and present the top candidates for one-click confirmation. Never apply a match below a high confidence threshold.
3. Do not add a live B3 scrape or an unofficial Yahoo dependency to this path.
