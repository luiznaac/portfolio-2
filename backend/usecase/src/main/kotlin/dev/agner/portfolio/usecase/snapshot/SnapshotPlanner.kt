package dev.agner.portfolio.usecase.snapshot

import dev.agner.portfolio.usecase.snapshot.model.SnapshotChunk
import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse

// The dataset plan for the snapshot's walking skeleton. Pure and deterministic: the same universe
// always yields the same ordered chunks, so a re-run addresses exactly the chunks a prior run wrote.
// This slice plans the token-free stock list in one request and the stock quote snapshot batched
// 20 symbols per request; the price, dividend, fundamentals, FII, index and treasury datasets are
// later slices and deliberately absent here.
class SnapshotPlanner(private val batchSize: Int = DEFAULT_BATCH_SIZE) {

    fun plan(universe: SnapshotUniverse): List<SnapshotChunk> = buildList {
        add(SnapshotChunk(dataset = STOCK_LIST_DATASET, endpoint = STOCK_LIST_ENDPOINT))
        for (batch in universe.quoteSymbols.chunked(batchSize)) {
            add(
                SnapshotChunk(
                    dataset = QUOTES_DATASET,
                    endpoint = QUOTES_ENDPOINT,
                    params = mapOf(SYMBOLS_PARAM to batch.joinToString(separator = ",")),
                ),
            )
        }
    }

    companion object {
        const val DEFAULT_BATCH_SIZE = 20
        const val STOCK_LIST_DATASET = "stock-list"
        const val STOCK_LIST_ENDPOINT = "api/quote/list"
        const val QUOTES_DATASET = "quotes"
        const val QUOTES_ENDPOINT = "api/v2/stocks/quote"
        const val SYMBOLS_PARAM = "symbols"
    }
}
