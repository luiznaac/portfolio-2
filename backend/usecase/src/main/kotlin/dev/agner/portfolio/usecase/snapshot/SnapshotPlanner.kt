package dev.agner.portfolio.usecase.snapshot

import dev.agner.portfolio.usecase.snapshot.model.SnapshotChunk
import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse

// The dataset plan for the snapshot. Pure and deterministic: the same universe always yields the
// same ordered chunks, so a re-run addresses exactly the chunks a prior run wrote. This slice plans
// the token-free stock list in one request, the stock quote snapshot batched 20 symbols per request,
// and the fundamentals families batched the same way — the core statements as a full history since
// the 2009 floor, the extended fundamentals as a current snapshot. The price, dividend, FII, index
// and treasury datasets are later slices and deliberately absent here.
class SnapshotPlanner(private val batchSize: Int = DEFAULT_BATCH_SIZE) {

    fun plan(universe: SnapshotUniverse): List<SnapshotChunk> = buildList {
        add(SnapshotChunk(dataset = STOCK_LIST_DATASET, endpoint = STOCK_LIST_ENDPOINT))
        addBatched(QUOTES_DATASET, QUOTES_ENDPOINT, universe.quoteSymbols)
        for (endpoint in CORE_FUNDAMENTALS) {
            addBatched(
                dataset = fundamentalsDataset(endpoint),
                endpoint = endpoint,
                symbols = universe.stocks,
                fixedParams = mapOf(MODE_PARAM to HISTORY_MODE, START_DATE_PARAM to HISTORY_FLOOR),
            )
        }
        for (endpoint in EXTENDED_FUNDAMENTALS) {
            addBatched(
                dataset = fundamentalsDataset(endpoint),
                endpoint = endpoint,
                symbols = universe.stocks,
                fixedParams = mapOf(MODE_PARAM to CURRENT_MODE),
            )
        }
    }

    // One endpoint over a symbol list, batched 20 symbols per request. The fixed params carry the
    // mode and, for the core statements, the open-ended window floor — no `endDate` rides the params,
    // so the chunk key stays identical across runs and a re-run resumes instead of re-fetching the
    // full history. Each batch's symbols ride the symbols param, so each batch is its own chunk.
    private fun MutableList<SnapshotChunk>.addBatched(
        dataset: String,
        endpoint: String,
        symbols: List<String>,
        fixedParams: Map<String, String> = emptyMap(),
    ) {
        for (batch in symbols.chunked(batchSize)) {
            add(
                SnapshotChunk(
                    dataset = dataset,
                    endpoint = endpoint,
                    params = fixedParams + (SYMBOLS_PARAM to batch.joinToString(separator = ",")),
                ),
            )
        }
    }

    private fun fundamentalsDataset(endpoint: String) = FUNDAMENTALS_DATASET_PREFIX + endpoint.substringAfterLast('/')

    companion object {
        const val DEFAULT_BATCH_SIZE = 20
        const val STOCK_LIST_DATASET = "stock-list"
        const val STOCK_LIST_ENDPOINT = "api/quote/list"
        const val QUOTES_DATASET = "quotes"
        const val QUOTES_ENDPOINT = "api/v2/stocks/quote"
        const val SYMBOLS_PARAM = "symbols"
        const val FUNDAMENTALS_DATASET_PREFIX = "fundamentals/"
        const val MODE_PARAM = "mode"
        const val HISTORY_MODE = "history"
        const val CURRENT_MODE = "current"
        const val START_DATE_PARAM = "startDate"
        const val HISTORY_FLOOR = "2009-01-01"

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
