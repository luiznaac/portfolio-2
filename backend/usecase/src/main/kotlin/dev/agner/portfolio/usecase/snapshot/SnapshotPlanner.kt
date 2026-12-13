package dev.agner.portfolio.usecase.snapshot

import dev.agner.portfolio.usecase.snapshot.model.SnapshotChunk
import dev.agner.portfolio.usecase.snapshot.model.SnapshotFund
import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse
import dev.agner.portfolio.usecase.snapshot.model.cnpjDigits

// The dataset plan for the snapshot. Pure and deterministic: the same universe always yields the
// same ordered chunks, so a re-run addresses exactly the chunks a prior run wrote.
//
// This slice plans the token-free stock list and the stock quote snapshot batched 20 symbols per
// request; the discovered Tesouro Direto current curves and per-title rate history; and the six
// datasets of each verified off-exchange fund. A fund the screener did not cover is absent from the
// plan (kept only in the universe's surfaced status); the price, dividend, renames, fundamentals, FII
// and index datasets are later slices and deliberately absent here.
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
        addAll(treasuryChunks(universe))
        for (fund in universe.archivedFunds) {
            addAll(fundChunks(fund))
        }
    }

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
                val symbols = mapOf(SYMBOLS_PARAM to batch.joinToString(separator = ","))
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
                params = cnpjs + (LIMIT_PARAM to PAGE_LIMIT),
            ),
            SnapshotChunk(
                dataset = FUND_EXPOSURE_DATASET,
                endpoint = FUND_EXPOSURE_ENDPOINT,
                params = mapOf(
                    POSITIONS_PARAM to "${fund.cnpjDigits}:$EXPOSURE_WEIGHT",
                    LIMIT_PARAM to PAGE_LIMIT,
                ),
            ),
        )
    }

    companion object {
        const val DEFAULT_BATCH_SIZE = 20
        const val PAGE_LIMIT = "1000"
        const val HISTORY_START_DATE = "2018-01-01"
        const val EXPOSURE_WEIGHT = "100%"

        const val STOCK_LIST_DATASET = "stock-list"
        const val STOCK_LIST_ENDPOINT = "api/quote/list"
        const val QUOTES_DATASET = "quotes"
        const val QUOTES_ENDPOINT = "api/v2/stocks/quote"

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
        const val CNPJS_PARAM = "cnpjs"
        const val POSITIONS_PARAM = "positions"
        const val START_DATE_PARAM = "startDate"
        const val LIMIT_PARAM = "limit"
    }
}
