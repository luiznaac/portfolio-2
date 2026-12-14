package dev.agner.portfolio.usecase.snapshot

import dev.agner.portfolio.usecase.snapshot.model.SnapshotChunk
import dev.agner.portfolio.usecase.snapshot.model.SnapshotFund
import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse
import dev.agner.portfolio.usecase.snapshot.model.cnpjDigits
import kotlinx.datetime.LocalDate

// The dataset plan for the snapshot. Pure and deterministic: the same universe and run date always
// yield the same ordered chunks, so a re-run addresses exactly the chunks a prior run wrote. The plan
// covers the token-free stock list per asset type, the stock quote snapshot, the daily price and
// dividend series for stocks and FIIs, the five index codes' daily history and the four composable
// ones' composition (IFIX has none), the ticker renames, the
// fundamentals families — the core statements as a full history since the 2009 floor, the extended
// fundamentals as a current snapshot — the FII analytics (current indicators, the monthly indicator
// history and the per-property data), the discovered Tesouro Direto current curves and per-title rate
// history, and the six datasets of each verified off-exchange fund. A fund the screener did not cover
// is absent from the plan (kept only in the universe's surfaced status). The price, dividend and
// renames series ride the ledger era's 2018 window; the FII indicator history keeps its full series
// from September 2016 and the FII properties pin a quarter end.
class SnapshotPlanner(private val batchSize: Int = DEFAULT_BATCH_SIZE) {

    fun plan(universe: SnapshotUniverse, today: LocalDate): List<SnapshotChunk> = buildList {
        for (type in STOCK_LIST_TYPES) {
            add(
                SnapshotChunk(
                    dataset = STOCK_LIST_DATASET,
                    endpoint = STOCK_LIST_ENDPOINT,
                    params = mapOf(TYPE_PARAM to type),
                ),
            )
        }
        for (batch in universe.quoteSymbols.chunked(batchSize)) {
            add(SnapshotChunk(dataset = QUOTES_DATASET, endpoint = QUOTES_ENDPOINT, params = symbolParam(batch)))
        }
        // Stock history carries the daily interval and the raw OHLC plus adjusted close; stock
        // dividends carry the raw rates. FII history takes only the date window and FII dividends
        // take no raw flag, so both ride the window alone.
        addAll(symbolChunks(universe.stocks, STOCK_PRICES_DATASET, STOCK_PRICES_ENDPOINT, today, DAILY_PRICE_PARAMS))
        addAll(symbolChunks(universe.fiis, FII_PRICES_DATASET, FII_PRICES_ENDPOINT, today, emptyMap()))
        addAll(
            symbolChunks(universe.stocks, STOCK_DIVIDENDS_DATASET, STOCK_DIVIDENDS_ENDPOINT, today, RAW_PARAMS),
        )
        addAll(symbolChunks(universe.fiis, FII_DIVIDENDS_DATASET, FII_DIVIDENDS_ENDPOINT, today, emptyMap()))
        // The five index codes share the stock history endpoint for their daily series (`^BVSP` full
        // OHLC, the rest close-only), windowed and batched like the stock prices; the composition is
        // a single raw request for all five.
        addAll(symbolChunks(universe.indexes, INDEX_PRICES_DATASET, STOCK_PRICES_ENDPOINT, today, DAILY_PRICE_PARAMS))
        addAll(indexCompositionChunks(universe.indexes))
        add(SnapshotChunk(dataset = RENAMES_DATASET, endpoint = RENAMES_ENDPOINT, params = windowParams(today)))
        for (endpoint in CORE_FUNDAMENTALS) {
            addAll(
                batchedChunks(
                    universe.stocks,
                    fundamentalsDataset(endpoint),
                    endpoint,
                    mapOf(MODE_PARAM to HISTORY_MODE, START_DATE_PARAM to HISTORY_FLOOR),
                ),
            )
        }
        for (endpoint in EXTENDED_FUNDAMENTALS) {
            addAll(
                batchedChunks(
                    universe.stocks,
                    fundamentalsDataset(endpoint),
                    endpoint,
                    mapOf(MODE_PARAM to CURRENT_MODE),
                ),
            )
        }
        // The FII analytics for the discovered FII universe. The current indicators take the symbols
        // alone; the indicator history pins its full series from 2016-09-01 through the run day (the
        // endpoint defaults to only the last 12 months); the properties pin the most recent quarter
        // end, the documented reference-date domain.
        addAll(batchedChunks(universe.fiis, FII_INDICATORS_DATASET, FII_INDICATORS_ENDPOINT, emptyMap()))
        addAll(
            batchedChunks(
                universe.fiis,
                FII_INDICATOR_HISTORY_DATASET,
                FII_INDICATOR_HISTORY_ENDPOINT,
                mapOf(START_DATE_PARAM to FII_HISTORY_START_DATE, END_DATE_PARAM to today.toString()),
            ),
        )
        addAll(
            batchedChunks(
                universe.fiis,
                FII_PROPERTIES_DATASET,
                FII_PROPERTIES_ENDPOINT,
                mapOf(REFERENCE_DATE_PARAM to propertiesReferenceDate(today).toString()),
            ),
        )
        addAll(treasuryChunks(universe))
        for (fund in universe.archivedFunds) {
            addAll(fundChunks(fund))
        }
    }

    // The composable index codes' composition in one raw request (well under brapi's 20-symbol cap),
    // asking for a full holdings page so a single file captures each index's portfolio. brapi has no
    // composition for IFIX ("Índice sem composição"), so it is skipped while its history stays
    // archived; brapi's composition endpoint addresses ^BVSP by its B3 index code IBOV (the history
    // endpoint keeps the `^BVSP` ticker); the other codes already match. Skipped when discovery found
    // no composable index.
    private fun indexCompositionChunks(indexes: List<String>): List<SnapshotChunk> {
        val composable = indexes.filter { it in COMPOSABLE_INDEX_CODES }
        if (composable.isEmpty()) return emptyList()
        return listOf(
            SnapshotChunk(
                dataset = INDEX_COMPOSITION_DATASET,
                endpoint = INDEX_COMPOSITION_ENDPOINT,
                params = mapOf(
                    SYMBOLS_PARAM to composable.joinToString(separator = ",") { compositionCode(it) },
                    LIMIT_PARAM to INDEX_COMPOSITION_LIMIT,
                ),
            ),
        )
    }

    private fun compositionCode(index: String) = if (index == IBOV_HISTORY_CODE) IBOV_COMPOSITION_CODE else index

    // The current Tesouro Direto curves: the full title list with its latest rates/prices, then the
    // current indicators and the daily rate history per title, both batched 20 titles per request.
    // Bounded at 2018 like the rest of the archive era; skipped when discovery found no titles.
    private fun treasuryChunks(universe: SnapshotUniverse): List<SnapshotChunk> {
        if (universe.treasurySymbols.isEmpty()) return emptyList()
        return buildList {
            add(
                SnapshotChunk(
                    dataset = TREASURY_LIST_DATASET,
                    endpoint = TREASURY_LIST_ENDPOINT,
                    params = mapOf(LIMIT_PARAM to PAGE_LIMIT),
                ),
            )
            for (batch in universe.treasurySymbols.chunked(batchSize)) {
                val symbols = symbolParam(batch)
                add(
                    SnapshotChunk(
                        dataset = TREASURY_INDICATORS_DATASET,
                        endpoint = TREASURY_INDICATORS_ENDPOINT,
                        params = symbols,
                    ),
                )
                add(
                    SnapshotChunk(
                        dataset = TREASURY_HISTORY_DATASET,
                        endpoint = TREASURY_HISTORY_ENDPOINT,
                        params = symbols + (START_DATE_PARAM to HISTORY_START_DATE),
                    ),
                )
            }
        }
    }

    // The six datasets of one verified fund, addressed by the bare 14-digit CNPJ. NAV is bounded at
    // 2018; the paginated datasets ask for a full page in a single request (one file per request).
    private fun fundChunks(fund: SnapshotFund.Resolved): List<SnapshotChunk> {
        val cnpjs = mapOf(CNPJS_PARAM to fund.cnpjDigits)
        return listOf(
            SnapshotChunk(dataset = FUND_PROFILE_DATASET, endpoint = FUND_PROFILE_ENDPOINT, params = cnpjs),
            SnapshotChunk(dataset = FUND_INDICATORS_DATASET, endpoint = FUND_INDICATORS_ENDPOINT, params = cnpjs),
            SnapshotChunk(
                dataset = FUND_NAV_DATASET,
                endpoint = FUND_NAV_ENDPOINT,
                params = cnpjs + (START_DATE_PARAM to HISTORY_START_DATE) + (LIMIT_PARAM to PAGE_LIMIT),
            ),
            SnapshotChunk(
                dataset = FUND_PORTFOLIO_DATASET,
                endpoint = FUND_PORTFOLIO_ENDPOINT,
                params = cnpjs + (LIMIT_PARAM to PAGE_LIMIT),
            ),
            SnapshotChunk(
                dataset = FUND_HOLDINGS_DATASET,
                endpoint = FUND_HOLDINGS_ENDPOINT,
                params = cnpjs + (LIMIT_PARAM to FUND_PAGE_LIMIT),
            ),
            SnapshotChunk(
                dataset = FUND_EXPOSURE_DATASET,
                endpoint = FUND_EXPOSURE_ENDPOINT,
                params = mapOf(
                    POSITIONS_PARAM to "${fund.cnpjDigits}:$EXPOSURE_WEIGHT",
                    LIMIT_PARAM to FUND_PAGE_LIMIT,
                ),
            ),
        )
    }

    // One dataset's symbol-batched chunks: the batch's symbols, the ledger-era window and the
    // dataset's own extra params, all in the chunk params so a same-day re-run keys identically.
    private fun symbolChunks(
        symbols: List<String>,
        dataset: String,
        endpoint: String,
        today: LocalDate,
        extraParams: Map<String, String>,
    ): List<SnapshotChunk> = symbols.chunked(batchSize).map { batch ->
        SnapshotChunk(
            dataset = dataset,
            endpoint = endpoint,
            params = symbolParam(batch) + windowParams(today) + extraParams,
        )
    }

    // One dataset's symbol-batched chunks carrying only the dataset's own fixed params and no
    // default window — the shape the fundamentals and FII analytics endpoints take.
    private fun batchedChunks(
        symbols: List<String>,
        dataset: String,
        endpoint: String,
        fixedParams: Map<String, String>,
    ): List<SnapshotChunk> = symbols.chunked(batchSize).map { batch ->
        SnapshotChunk(dataset = dataset, endpoint = endpoint, params = symbolParam(batch) + fixedParams)
    }

    private fun symbolParam(batch: List<String>) = mapOf(SYMBOLS_PARAM to batch.joinToString(separator = ","))

    private fun windowParams(today: LocalDate) = mapOf(
        START_DATE_PARAM to HISTORY_START_DATE,
        END_DATE_PARAM to today.toString(),
    )

    private fun fundamentalsDataset(endpoint: String) = FUNDAMENTALS_DATASET_PREFIX + endpoint.substringAfterLast('/')

    // FII property reports are quarterly CVM informs keyed to a quarter end ("Fim do trimestre"), so
    // the reference date is pinned to the most recent quarter end on or before the run day rather
    // than an arbitrary calendar day the endpoint does not define.
    private fun propertiesReferenceDate(today: LocalDate): LocalDate {
        val quarterEnds = QUARTER_ENDS.map { (month, day) -> LocalDate(today.year, month, day) }
        return quarterEnds.lastOrNull { it <= today }
            ?: LocalDate(today.year - 1, QUARTER_ENDS.last().first, QUARTER_ENDS.last().second)
    }

    companion object {
        const val DEFAULT_BATCH_SIZE = 20
        const val PAGE_LIMIT = "1000"
        const val FUND_PAGE_LIMIT = "500"
        const val HISTORY_START_DATE = "2018-01-01"
        const val EXPOSURE_WEIGHT = "10000"
        const val STOCK_TYPE = "stock"
        val STOCK_LIST_TYPES: List<String> = listOf(STOCK_TYPE, "fund", "bdr")
        val COMPOSABLE_INDEX_CODES: List<String> = listOf("^BVSP", "IDIV", "SMLL", "IBXX")

        const val STOCK_LIST_DATASET = "stock-list"
        const val STOCK_LIST_ENDPOINT = "api/quote/list"
        const val QUOTES_DATASET = "quotes"
        const val QUOTES_ENDPOINT = "api/v2/stocks/quote"
        const val STOCK_PRICES_DATASET = "stock-prices"
        const val STOCK_PRICES_ENDPOINT = "api/v2/stocks/historical"
        const val FII_PRICES_DATASET = "fii-prices"
        const val FII_PRICES_ENDPOINT = "api/v2/fii/historical"
        const val STOCK_DIVIDENDS_DATASET = "stock-dividends"
        const val STOCK_DIVIDENDS_ENDPOINT = "api/v2/stocks/dividends"
        const val FII_DIVIDENDS_DATASET = "fii-dividends"
        const val FII_DIVIDENDS_ENDPOINT = "api/v2/fii/dividends"
        const val RENAMES_DATASET = "ticker-renames"
        const val RENAMES_ENDPOINT = "api/v2/tickers/renames"
        const val FII_INDICATORS_DATASET = "fii-indicators"
        const val FII_INDICATORS_ENDPOINT = "api/v2/fii/indicators"
        const val FII_INDICATOR_HISTORY_DATASET = "fii-indicator-history"
        const val FII_INDICATOR_HISTORY_ENDPOINT = "api/v2/fii/indicators/history"
        const val FII_PROPERTIES_DATASET = "fii-properties"
        const val FII_PROPERTIES_ENDPOINT = "api/v2/fii/properties"

        const val INDEX_PRICES_DATASET = "index-prices"
        const val INDEX_COMPOSITION_DATASET = "index-composition"
        const val INDEX_COMPOSITION_ENDPOINT = "api/v2/indexes/composition"
        const val INDEX_COMPOSITION_LIMIT = "500"
        const val IBOV_HISTORY_CODE = "^BVSP"
        const val IBOV_COMPOSITION_CODE = "IBOV"

        const val TREASURY_LIST_DATASET = "treasury-list"
        const val TREASURY_LIST_ENDPOINT = "api/v2/treasury/list"
        const val TREASURY_INDICATORS_DATASET = "treasury-indicators"
        const val TREASURY_INDICATORS_ENDPOINT = "api/v2/treasury/indicators"
        const val TREASURY_HISTORY_DATASET = "treasury-history"
        const val TREASURY_HISTORY_ENDPOINT = "api/v2/treasury/indicators/history"

        const val FUND_PROFILE_DATASET = "funds-profile"
        const val FUND_PROFILE_ENDPOINT = "api/v2/funds/profile"
        const val FUND_INDICATORS_DATASET = "funds-indicators"
        const val FUND_INDICATORS_ENDPOINT = "api/v2/funds/indicators"
        const val FUND_NAV_DATASET = "funds-nav-history"
        const val FUND_NAV_ENDPOINT = "api/v2/funds/nav/history"
        const val FUND_PORTFOLIO_DATASET = "funds-portfolio"
        const val FUND_PORTFOLIO_ENDPOINT = "api/v2/funds/portfolio"
        const val FUND_HOLDINGS_DATASET = "funds-holdings"
        const val FUND_HOLDINGS_ENDPOINT = "api/v2/funds/holdings"
        const val FUND_EXPOSURE_DATASET = "funds-exposure"
        const val FUND_EXPOSURE_ENDPOINT = "api/v2/funds/exposure"

        const val SYMBOLS_PARAM = "symbols"
        const val TYPE_PARAM = "type"
        const val CNPJS_PARAM = "cnpjs"
        const val POSITIONS_PARAM = "positions"
        const val START_DATE_PARAM = "startDate"
        const val END_DATE_PARAM = "endDate"
        const val REFERENCE_DATE_PARAM = "referenceDate"
        const val LIMIT_PARAM = "limit"
        const val INTERVAL_PARAM = "interval"
        const val INCLUDE_RAW_PARAM = "includeRaw"
        const val FII_HISTORY_START_DATE = "2016-09-01"
        const val DAILY_INTERVAL = "1d"
        const val INCLUDE_RAW_TRUE = "true"
        const val FUNDAMENTALS_DATASET_PREFIX = "fundamentals/"
        const val MODE_PARAM = "mode"
        const val HISTORY_MODE = "history"
        const val CURRENT_MODE = "current"
        const val HISTORY_FLOOR = "2009-01-01"

        private val DAILY_PRICE_PARAMS = mapOf(
            INTERVAL_PARAM to DAILY_INTERVAL,
            INCLUDE_RAW_PARAM to INCLUDE_RAW_TRUE,
        )
        private val RAW_PARAMS = mapOf(INCLUDE_RAW_PARAM to INCLUDE_RAW_TRUE)

        // The quarter-end month/day pairs a property reference date snaps to (Mar/Jun/Sep/Dec ends).
        private val QUARTER_ENDS = listOf(3 to 31, 6 to 30, 9 to 30, 12 to 31)

        // The core statements carry their full history since 2009; the extended fundamentals are a
        // current snapshot only, so the archive holds deep financials without bloat.
        val CORE_FUNDAMENTALS: List<String> = listOf(
            "api/v2/stocks/profile",
            "api/v2/stocks/statistics",
            "api/v2/stocks/financial-data",
            "api/v2/stocks/balance-sheet",
            "api/v2/stocks/income-statement",
            "api/v2/stocks/cash-flow",
        )
        val EXTENDED_FUNDAMENTALS: List<String> = listOf(
            "api/v2/stocks/shares",
            "api/v2/stocks/shareholders",
            "api/v2/stocks/ownership-network",
            "api/v2/stocks/value-added",
            "api/v2/stocks/insider-transactions",
            "api/v2/revenue-sources",
        )
    }
}
