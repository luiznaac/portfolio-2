package dev.agner.portfolio.usecase.snapshot

import dev.agner.portfolio.usecase.snapshot.model.SnapshotChunk
import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse
import kotlinx.datetime.LocalDate

// The dataset plan for the snapshot. Pure and deterministic: the same universe and run date always
// yield the same ordered chunks, so a re-run addresses exactly the chunks a prior run wrote. This
// slice plans the token-free stock list, the stock quote snapshot, the daily price and dividend
// series for stocks and FIIs, the ticker renames, and the fundamentals families — the core
// statements as a full history since the 2009 floor, the extended fundamentals as a current
// snapshot. The FII indicator, index and treasury datasets are later slices and deliberately absent
// here.
class SnapshotPlanner(private val batchSize: Int = DEFAULT_BATCH_SIZE) {

    fun plan(universe: SnapshotUniverse, today: LocalDate): List<SnapshotChunk> = buildList {
        add(SnapshotChunk(dataset = STOCK_LIST_DATASET, endpoint = STOCK_LIST_ENDPOINT))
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
        add(SnapshotChunk(dataset = RENAMES_DATASET, endpoint = RENAMES_ENDPOINT, params = windowParams(today)))
        for (endpoint in CORE_FUNDAMENTALS) {
            addAll(
                fundamentalsChunks(
                    universe.stocks,
                    endpoint,
                    mapOf(MODE_PARAM to HISTORY_MODE, START_DATE_PARAM to HISTORY_FLOOR),
                ),
            )
        }
        for (endpoint in EXTENDED_FUNDAMENTALS) {
            addAll(fundamentalsChunks(universe.stocks, endpoint, mapOf(MODE_PARAM to CURRENT_MODE)))
        }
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

    // One fundamentals endpoint over the stock universe, batched 20 symbols per request. The fixed
    // params carry the mode and, for the core statements, the open-ended 2009 window floor — no
    // `endDate` rides them, so the chunk key stays identical across runs and a re-run resumes
    // instead of re-fetching the full history.
    private fun fundamentalsChunks(
        symbols: List<String>,
        endpoint: String,
        fixedParams: Map<String, String>,
    ): List<SnapshotChunk> = symbols.chunked(batchSize).map { batch ->
        SnapshotChunk(
            dataset = fundamentalsDataset(endpoint),
            endpoint = endpoint,
            params = symbolParam(batch) + fixedParams,
        )
    }

    private fun symbolParam(batch: List<String>) = mapOf(SYMBOLS_PARAM to batch.joinToString(separator = ","))

    private fun windowParams(today: LocalDate) = mapOf(
        START_DATE_PARAM to HISTORY_START_DATE,
        END_DATE_PARAM to today.toString(),
    )

    private fun fundamentalsDataset(endpoint: String) = FUNDAMENTALS_DATASET_PREFIX + endpoint.substringAfterLast('/')

    companion object {
        const val DEFAULT_BATCH_SIZE = 20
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
        const val SYMBOLS_PARAM = "symbols"
        const val START_DATE_PARAM = "startDate"
        const val END_DATE_PARAM = "endDate"
        const val INTERVAL_PARAM = "interval"
        const val INCLUDE_RAW_PARAM = "includeRaw"
        const val HISTORY_START_DATE = "2018-01-01"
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
