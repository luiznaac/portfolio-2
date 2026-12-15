package dev.agner.portfolio.usecase.snapshot

import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.CNPJS_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.CORE_FUNDAMENTALS
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.CURRENT_MODE
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.DAILY_INTERVAL
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.END_DATE_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.EXTENDED_FUNDAMENTALS
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FII_DIVIDENDS_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FII_DIVIDENDS_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FII_INDICATORS_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FII_INDICATORS_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FII_INDICATOR_HISTORY_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FII_INDICATOR_HISTORY_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FII_PRICES_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FII_PRICES_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FII_PROPERTIES_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FII_PROPERTIES_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUNDAMENTALS_DATASET_PREFIX
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_EXPOSURE_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_EXPOSURE_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_HOLDINGS_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_INDICATORS_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_NAV_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_NAV_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_PAGE_LIMIT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_PORTFOLIO_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_PROFILE_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.HISTORY_FLOOR
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.HISTORY_MODE
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.HISTORY_START_DATE
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.INCLUDE_RAW_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.INCLUDE_RAW_TRUE
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.INDEX_COMPOSITION_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.INDEX_COMPOSITION_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.INDEX_COMPOSITION_LIMIT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.INDEX_PRICES_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.INTERVAL_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.LIMIT_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.MODE_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.PAGE_LIMIT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.POSITIONS_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.QUOTES_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.QUOTES_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.REFERENCE_DATE_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.RENAMES_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.RENAMES_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.START_DATE_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.STOCK_DIVIDENDS_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.STOCK_DIVIDENDS_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.STOCK_LIST_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.STOCK_LIST_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.STOCK_PRICES_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.STOCK_PRICES_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.SYMBOLS_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.TREASURY_HISTORY_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.TREASURY_HISTORY_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.TREASURY_INDICATORS_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.TREASURY_INDICATORS_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.TREASURY_LIST_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.TREASURY_LIST_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.TYPE_PARAM
import dev.agner.portfolio.usecase.snapshot.model.SnapshotChunk
import dev.agner.portfolio.usecase.snapshot.model.SnapshotDiscovery
import dev.agner.portfolio.usecase.snapshot.model.SnapshotFund
import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.datetime.LocalDate

class SnapshotPlannerTest : StringSpec({

    "plans the token-free stock list per asset type so the whole catalog fits under the page cap" {
        val chunks = SnapshotPlanner().plan(universe(), TODAY)

        val lists = chunks.filter { it.dataset == STOCK_LIST_DATASET }
        lists shouldHaveSize 3
        lists.forEach { it.endpoint shouldBe STOCK_LIST_ENDPOINT }
        lists.map { it.params[TYPE_PARAM] } shouldBe listOf("stock", "fund", "bdr")
    }

    "batches the quote symbols twenty per request" {
        val chunks = SnapshotPlanner().plan(universe(stockCount = 21, fiis = listOf("MXRF11", "HGLG11")), TODAY)

        val quotes = chunks.filter { it.dataset == QUOTES_DATASET }
        quotes.size shouldBe 2
        quotes.forEach { it.endpoint shouldBe QUOTES_ENDPOINT }
        quotes.first().params[SYMBOLS_PARAM]!!.split(",").size shouldBe 20
        quotes.last().params[SYMBOLS_PARAM]!!.split(",").size shouldBe 3
    }

    "deduplicates a symbol that appears in both the stock and the FII lists" {
        val chunks = SnapshotPlanner().plan(
            universe(stockCount = 3, fiis = listOf("S1", "MXRF11")),
            TODAY,
        )

        val symbols = chunks.filter { it.dataset == QUOTES_DATASET }
            .flatMap { it.params[SYMBOLS_PARAM]!!.split(",") }
        symbols.sorted() shouldBe listOf("MXRF11", "S1", "S2", "S3")
    }

    "keeps the index codes out of the quote batches" {
        val chunks = SnapshotPlanner().plan(universe(), TODAY)

        val symbols = chunks.filter { it.dataset == QUOTES_DATASET }
            .flatMap { it.params[SYMBOLS_PARAM]!!.split(",") }
        SnapshotDiscovery.DEFAULT_INDEXES.any { it in symbols } shouldBe false
    }

    "plans daily stock prices with adjusted prices over the 2018 window, batched twenty" {
        val chunks = SnapshotPlanner().plan(universe(stockCount = 21), TODAY)

        val prices = chunks.filter { it.dataset == STOCK_PRICES_DATASET }
        prices shouldHaveSize 2
        prices.forEach { chunk ->
            chunk.endpoint shouldBe STOCK_PRICES_ENDPOINT
            chunk.params[START_DATE_PARAM] shouldBe HISTORY_START_DATE
            chunk.params[END_DATE_PARAM] shouldBe "2026-12-13"
            chunk.params[INTERVAL_PARAM] shouldBe DAILY_INTERVAL
            chunk.params[INCLUDE_RAW_PARAM] shouldBe INCLUDE_RAW_TRUE
        }
        prices.first().params[SYMBOLS_PARAM]!!.split(",") shouldHaveSize 20
        prices.last().params[SYMBOLS_PARAM]!!.split(",") shouldHaveSize 1
    }

    "plans daily FII prices over the same date window, batched twenty" {
        val chunks = SnapshotPlanner().plan(universe(fiis = (1..21).map { "F$it" }), TODAY)

        val prices = chunks.filter { it.dataset == FII_PRICES_DATASET }
        prices shouldHaveSize 2
        prices.forEach { chunk ->
            chunk.endpoint shouldBe FII_PRICES_ENDPOINT
            chunk.params[START_DATE_PARAM] shouldBe HISTORY_START_DATE
            chunk.params[END_DATE_PARAM] shouldBe "2026-12-13"
            chunk.params.keys shouldBe setOf(SYMBOLS_PARAM, START_DATE_PARAM, END_DATE_PARAM)
        }
        prices.first().params[SYMBOLS_PARAM]!!.split(",") shouldHaveSize 20
        prices.last().params[SYMBOLS_PARAM]!!.split(",") shouldHaveSize 1
    }

    "plans stock dividends over the 2018 window with raw rates, batched twenty" {
        val chunks = SnapshotPlanner().plan(universe(stockCount = 21), TODAY)

        val dividends = chunks.filter { it.dataset == STOCK_DIVIDENDS_DATASET }
        dividends shouldHaveSize 2
        dividends.forEach { chunk ->
            chunk.endpoint shouldBe STOCK_DIVIDENDS_ENDPOINT
            chunk.params[START_DATE_PARAM] shouldBe HISTORY_START_DATE
            chunk.params[END_DATE_PARAM] shouldBe "2026-12-13"
            chunk.params[INCLUDE_RAW_PARAM] shouldBe INCLUDE_RAW_TRUE
        }
        dividends.first().params[SYMBOLS_PARAM]!!.split(",") shouldHaveSize 20
        dividends.last().params[SYMBOLS_PARAM]!!.split(",") shouldHaveSize 1
    }

    "plans FII dividends over the 2018 window without a raw flag, batched twenty" {
        val chunks = SnapshotPlanner().plan(universe(fiis = (1..21).map { "F$it" }), TODAY)

        val dividends = chunks.filter { it.dataset == FII_DIVIDENDS_DATASET }
        dividends shouldHaveSize 2
        dividends.forEach { chunk ->
            chunk.endpoint shouldBe FII_DIVIDENDS_ENDPOINT
            chunk.params[START_DATE_PARAM] shouldBe HISTORY_START_DATE
            chunk.params[END_DATE_PARAM] shouldBe "2026-12-13"
            chunk.params.keys shouldBe setOf(SYMBOLS_PARAM, START_DATE_PARAM, END_DATE_PARAM)
        }
        dividends.first().params[SYMBOLS_PARAM]!!.split(",") shouldHaveSize 20
        dividends.last().params[SYMBOLS_PARAM]!!.split(",") shouldHaveSize 1
    }

    "plans daily index history over the 2018 window with raw OHLC for the five index codes" {
        val chunks = SnapshotPlanner().plan(universe(), TODAY).filter { it.dataset == INDEX_PRICES_DATASET }

        chunks shouldHaveSize 1
        val history = chunks.single()
        history.endpoint shouldBe STOCK_PRICES_ENDPOINT
        history.params[SYMBOLS_PARAM] shouldBe "^BVSP,IFIX,IDIV,SMLL,IBXX"
        history.params[START_DATE_PARAM] shouldBe HISTORY_START_DATE
        history.params[END_DATE_PARAM] shouldBe "2026-12-13"
        history.params[INTERVAL_PARAM] shouldBe DAILY_INTERVAL
        history.params[INCLUDE_RAW_PARAM] shouldBe INCLUDE_RAW_TRUE
    }

    "keeps the index codes out of the stock-price batches" {
        val symbols = SnapshotPlanner().plan(universe(), TODAY)
            .filter { it.dataset == STOCK_PRICES_DATASET }
            .flatMap { it.params[SYMBOLS_PARAM]!!.split(",") }

        SnapshotDiscovery.DEFAULT_INDEXES.any { it in symbols } shouldBe false
    }

    "plans one index composition chunk for the four composable codes, since IFIX has none" {
        val chunks = SnapshotPlanner().plan(universe(), TODAY).filter { it.dataset == INDEX_COMPOSITION_DATASET }

        chunks shouldHaveSize 1
        val composition = chunks.single()
        composition.endpoint shouldBe INDEX_COMPOSITION_ENDPOINT
        composition.params shouldBe mapOf(
            SYMBOLS_PARAM to "IBOV,IDIV,SMLL,IBXX",
            LIMIT_PARAM to INDEX_COMPOSITION_LIMIT,
        )
    }

    "plans no index composition chunk when no index has a composition" {
        val chunks = SnapshotPlanner().plan(
            SnapshotUniverse(
                stocks = listOf("S1"),
                fiis = emptyList(),
                indexes = listOf("IFIX"),
                funds = emptyList(),
            ),
            TODAY,
        ).filter { it.dataset == INDEX_COMPOSITION_DATASET }

        chunks shouldHaveSize 0
    }

    "plans one renames chunk bounded at 2018-01-01 through today" {
        val renames = SnapshotPlanner().plan(universe(), TODAY).filter { it.dataset == RENAMES_DATASET }

        renames shouldHaveSize 1
        renames.single().endpoint shouldBe RENAMES_ENDPOINT
        renames.single().params shouldBe mapOf(START_DATE_PARAM to HISTORY_START_DATE, END_DATE_PARAM to "2026-12-13")
    }

    "plans every core fundamental with mode=history over a window starting at the 2009 floor" {
        val chunks = SnapshotPlanner().plan(universe(stockCount = 21), TODAY)

        val core = chunks.filter { it.endpoint in CORE_FUNDAMENTALS }
        core.map { it.endpoint }.distinct().sorted() shouldBe CORE_FUNDAMENTALS.sorted()
        for (chunk in core) {
            chunk.dataset shouldBe "$FUNDAMENTALS_DATASET_PREFIX${chunk.endpoint.substringAfterLast('/')}"
            chunk.params.keys shouldBe setOf(MODE_PARAM, START_DATE_PARAM, SYMBOLS_PARAM)
            chunk.params[MODE_PARAM] shouldBe HISTORY_MODE
            chunk.params[START_DATE_PARAM] shouldBe HISTORY_FLOOR
        }
        core.size shouldBe CORE_FUNDAMENTALS.size * 2
    }

    "plans every extended fundamental as a current snapshot" {
        val chunks = SnapshotPlanner().plan(universe(stockCount = 21), TODAY)

        val extended = chunks.filter { it.endpoint in EXTENDED_FUNDAMENTALS }
        extended.map { it.endpoint }.distinct().sorted() shouldBe EXTENDED_FUNDAMENTALS.sorted()
        for (chunk in extended) {
            chunk.dataset shouldBe "$FUNDAMENTALS_DATASET_PREFIX${chunk.endpoint.substringAfterLast('/')}"
            chunk.params.keys shouldBe setOf(MODE_PARAM, SYMBOLS_PARAM)
            chunk.params[MODE_PARAM] shouldBe CURRENT_MODE
        }
        extended.size shouldBe EXTENDED_FUNDAMENTALS.size * 2
    }

    "batches each fundamental twenty symbols per request" {
        val chunks = SnapshotPlanner().plan(universe(stockCount = 21), TODAY)

        val batches = chunks.filter { it.endpoint == CORE_FUNDAMENTALS.first() }
        batches.map { it.params.getValue(SYMBOLS_PARAM).split(",").size } shouldBe listOf(20, 1)
    }

    "batches the fundamentals from the stock list, not the FII list" {
        val chunks = SnapshotPlanner().plan(universe(stockCount = 3, fiis = listOf("MXRF11")), TODAY)

        val symbols = chunks
            .filter { it.endpoint in CORE_FUNDAMENTALS + EXTENDED_FUNDAMENTALS }
            .flatMap { it.params.getValue(SYMBOLS_PARAM).split(",") }
        symbols.toSet() shouldBe setOf("S1", "S2", "S3")
    }

    "plans the current FII indicators for the FII universe batched twenty per request" {
        val chunks = SnapshotPlanner().plan(universe(stockCount = 0, fiis = (1..21).map { "F$it" }), TODAY)

        val indicators = chunks.filter { it.dataset == FII_INDICATORS_DATASET }
        indicators shouldHaveSize 2
        indicators.forEach { it.endpoint shouldBe FII_INDICATORS_ENDPOINT }
        indicators.first().params[SYMBOLS_PARAM]!!.split(",") shouldHaveSize 20
        indicators.last().params[SYMBOLS_PARAM]!!.split(",") shouldHaveSize 1
        indicators.first().params.keys shouldBe setOf(SYMBOLS_PARAM)
    }

    "plans the FII indicator history with its full series pinned from 2016-09-01" {
        val chunks = SnapshotPlanner().plan(universe(stockCount = 0, fiis = listOf("HGLG11", "MXRF11")), TODAY)

        val history = chunks.single { it.dataset == FII_INDICATOR_HISTORY_DATASET }
        history.endpoint shouldBe FII_INDICATOR_HISTORY_ENDPOINT
        history.params[SYMBOLS_PARAM] shouldBe "HGLG11,MXRF11"
        history.params[START_DATE_PARAM] shouldBe "2016-09-01"
        history.params[END_DATE_PARAM] shouldBe "2026-12-13"
    }

    "plans the FII properties with the most recent quarter end pinned as the reference date" {
        val chunks = SnapshotPlanner().plan(universe(stockCount = 0, fiis = listOf("HGLG11", "MXRF11")), TODAY)

        val properties = chunks.single { it.dataset == FII_PROPERTIES_DATASET }
        properties.endpoint shouldBe FII_PROPERTIES_ENDPOINT
        properties.params[SYMBOLS_PARAM] shouldBe "HGLG11,MXRF11"
        properties.params[REFERENCE_DATE_PARAM] shouldBe "2026-09-30"
    }

    "pins the properties reference date to the most recent quarter end on or before the run day" {
        fun referenceDateFor(runDay: LocalDate): String = SnapshotPlanner()
            .plan(universe(stockCount = 0, fiis = listOf("HGLG11")), runDay)
            .single { it.dataset == FII_PROPERTIES_DATASET }
            .params[REFERENCE_DATE_PARAM]!!

        referenceDateFor(LocalDate(2026, 12, 13)) shouldBe "2026-09-30"
        referenceDateFor(LocalDate(2026, 12, 31)) shouldBe "2026-12-31"
        referenceDateFor(LocalDate(2026, 6, 30)) shouldBe "2026-06-30"
        referenceDateFor(LocalDate(2026, 1, 15)) shouldBe "2025-12-31"
    }

    "plans no FII analytics chunks when the FII universe is empty" {
        val datasets = SnapshotPlanner().plan(universe(stockCount = 2, fiis = emptyList()), TODAY).map { it.dataset }

        (FII_INDICATORS_DATASET in datasets) shouldBe false
        (FII_INDICATOR_HISTORY_DATASET in datasets) shouldBe false
        (FII_PROPERTIES_DATASET in datasets) shouldBe false
    }

    "records the run date in every window so a same-day re-run keys identically" {
        val first = SnapshotPlanner().plan(universe(), TODAY)
        val second = SnapshotPlanner().plan(universe(), TODAY)
        val nextDay = SnapshotPlanner().plan(universe(), LocalDate(2026, 12, 14))

        first.map { it.key } shouldBe second.map { it.key }
        windowed(first).map { it.key } shouldNotBe windowed(nextDay).map { it.key }
    }

    "plans the current Tesouro Direto curve and the per-title rate history" {
        val chunks = SnapshotPlanner().plan(universe(treasurySymbols = (1..21).map { "T$it" }), TODAY)

        val list = chunks.filter { it.dataset == TREASURY_LIST_DATASET }
        list shouldHaveSize 1
        list.single().endpoint shouldBe TREASURY_LIST_ENDPOINT
        list.single().params[LIMIT_PARAM] shouldBe PAGE_LIMIT

        val indicators = chunks.filter { it.dataset == TREASURY_INDICATORS_DATASET }
        indicators shouldHaveSize 2
        indicators.forEach { it.endpoint shouldBe TREASURY_INDICATORS_ENDPOINT }
        indicators.first().params[SYMBOLS_PARAM]!!.split(",").size shouldBe 20

        val history = chunks.filter { it.dataset == TREASURY_HISTORY_DATASET }
        history shouldHaveSize 2
        history.forEach {
            it.endpoint shouldBe TREASURY_HISTORY_ENDPOINT
            it.params[START_DATE_PARAM] shouldBe HISTORY_START_DATE
        }
    }

    "plans no Tesouro Direto chunks when discovery finds no titles" {
        SnapshotPlanner().plan(universe(treasurySymbols = emptyList()), TODAY)
            .filter { it.dataset.startsWith("treasury-") } shouldHaveSize 0
    }

    "plans the six fund datasets for each resolved fund" {
        val chunks = SnapshotPlanner().plan(
            universe(funds = listOf(resolved("22.963.439/0001-52"), resolved("33.755.733/0001-95"))),
            TODAY,
        )

        val funds = chunks.filter { it.dataset.startsWith("funds-") }
        funds shouldHaveSize 12
        funds.map { it.dataset }.toSet() shouldBe setOf(
            FUND_PROFILE_DATASET,
            FUND_INDICATORS_DATASET,
            FUND_NAV_DATASET,
            FUND_PORTFOLIO_DATASET,
            FUND_HOLDINGS_DATASET,
            FUND_EXPOSURE_DATASET,
        )
    }

    "addresses each fund by its unformatted CNPJ and bounds the NAV at 2018" {
        val chunks = SnapshotPlanner().plan(universe(funds = listOf(resolved("22.963.439/0001-52"))), TODAY)

        chunks.filter { it.dataset == FUND_PROFILE_DATASET }.single().params[CNPJS_PARAM] shouldBe "22963439000152"
        chunks.filter { it.dataset == FUND_HOLDINGS_DATASET }.single().params[CNPJS_PARAM] shouldBe "22963439000152"
        chunks.filter { it.dataset == FUND_HOLDINGS_DATASET }.single().params[LIMIT_PARAM] shouldBe FUND_PAGE_LIMIT
        chunks.filter { it.dataset == FUND_NAV_DATASET }.single().let {
            it.endpoint shouldBe FUND_NAV_ENDPOINT
            it.params[CNPJS_PARAM] shouldBe "22963439000152"
            it.params[START_DATE_PARAM] shouldBe HISTORY_START_DATE
        }
        chunks.filter { it.dataset == FUND_EXPOSURE_DATASET }.single().let {
            it.endpoint shouldBe FUND_EXPOSURE_ENDPOINT
            it.params[POSITIONS_PARAM] shouldBe "22963439000152:10000"
            it.params[LIMIT_PARAM] shouldBe FUND_PAGE_LIMIT
        }
    }

    "omits a fund the screener reported as not covered" {
        val chunks = SnapshotPlanner().plan(
            universe(
                funds = listOf(
                    resolved("22.963.439/0001-52"),
                    SnapshotFund.Unresolved(cnpj = "33.755.733/0001-95"),
                ),
            ),
            TODAY,
        )

        val fundParams = chunks
            .filter { it.dataset.startsWith("funds-") }
            .flatMap { it.params.values }
        fundParams.any { "33755733000195" in it } shouldBe false
        fundParams.any { "22963439000152" in it } shouldBe true
    }
})

private fun resolved(cnpj: String) = SnapshotFund.Resolved(cnpj = cnpj, name = "Fund $cnpj")

private val TODAY = LocalDate(2026, 12, 13)

private fun windowed(chunks: List<SnapshotChunk>) = chunks.filter { it.params.containsKey(END_DATE_PARAM) }

private fun universe(
    stockCount: Int = 21,
    fiis: List<String> = listOf("MXRF11", "HGLG11"),
    treasurySymbols: List<String> = emptyList(),
    funds: List<SnapshotFund> = emptyList(),
) = SnapshotUniverse(
    stocks = (1..stockCount).map { "S$it" },
    fiis = fiis,
    indexes = SnapshotDiscovery.DEFAULT_INDEXES,
    funds = funds,
    treasurySymbols = treasurySymbols,
)
