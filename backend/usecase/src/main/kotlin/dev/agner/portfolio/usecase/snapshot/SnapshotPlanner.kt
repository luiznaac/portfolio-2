package dev.agner.portfolio.usecase.snapshot

import dev.agner.portfolio.usecase.snapshot.model.SnapshotChunk
import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse
import kotlinx.datetime.LocalDate

// The dataset plan for the snapshot. Pure and deterministic: the same universe and run date always
// yield the same ordered chunks, so a re-run addresses exactly the chunks a prior run wrote. This
// slice plans the token-free stock list, the stock quote snapshot, the daily price and dividend
// series for stocks and FIIs, and the ticker renames — all raw-archived and windowed from the
// ledger era's start. The fundamentals, FII indicator, index and treasury datasets are later slices
// and deliberately absent here.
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

    private fun symbolParam(batch: List<String>) = mapOf(SYMBOLS_PARAM to batch.joinToString(separator = ","))

    private fun windowParams(today: LocalDate) = mapOf(
        START_DATE_PARAM to HISTORY_START_DATE,
        END_DATE_PARAM to today.toString(),
    )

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

        private val DAILY_PRICE_PARAMS = mapOf(
            INTERVAL_PARAM to DAILY_INTERVAL,
            INCLUDE_RAW_PARAM to INCLUDE_RAW_TRUE,
        )
        private val RAW_PARAMS = mapOf(INCLUDE_RAW_PARAM to INCLUDE_RAW_TRUE)
    }
}
