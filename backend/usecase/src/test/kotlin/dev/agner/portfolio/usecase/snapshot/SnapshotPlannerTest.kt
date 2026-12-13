package dev.agner.portfolio.usecase.snapshot

import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.CNPJS_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_EXPOSURE_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_EXPOSURE_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_HOLDINGS_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_INDICATORS_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_NAV_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_NAV_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_PORTFOLIO_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUND_PROFILE_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.HISTORY_START_DATE
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.LIMIT_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.PAGE_LIMIT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.POSITIONS_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.QUOTES_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.QUOTES_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.START_DATE_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.STOCK_LIST_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.STOCK_LIST_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.SYMBOLS_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.TREASURY_HISTORY_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.TREASURY_HISTORY_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.TREASURY_INDICATORS_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.TREASURY_INDICATORS_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.TREASURY_LIST_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.TREASURY_LIST_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.model.SnapshotDiscovery
import dev.agner.portfolio.usecase.snapshot.model.SnapshotFund
import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe

class SnapshotPlannerTest : StringSpec({

    "plans the token-free stock list as one unparameterised chunk" {
        val chunks = SnapshotPlanner().plan(universe())

        chunks.first().dataset shouldBe STOCK_LIST_DATASET
        chunks.first().endpoint shouldBe STOCK_LIST_ENDPOINT
        chunks.first().params shouldBe emptyMap()
    }

    "batches the quote symbols twenty per request" {
        val chunks = SnapshotPlanner().plan(universe(stockCount = 21, fiis = listOf("MXRF11", "HGLG11")))

        val quotes = chunks.filter { it.dataset == QUOTES_DATASET }
        quotes.size shouldBe 2
        quotes.forEach { it.endpoint shouldBe QUOTES_ENDPOINT }
        quotes.first().params[SYMBOLS_PARAM]!!.split(",").size shouldBe 20
        quotes.last().params[SYMBOLS_PARAM]!!.split(",").size shouldBe 3
    }

    "deduplicates a symbol that appears in both the stock and the FII lists" {
        val chunks = SnapshotPlanner().plan(
            universe(stockCount = 3, fiis = listOf("S1", "MXRF11")),
        )

        val symbols = chunks.filter { it.dataset == QUOTES_DATASET }
            .flatMap { it.params[SYMBOLS_PARAM]!!.split(",") }
        symbols.sorted() shouldBe listOf("MXRF11", "S1", "S2", "S3")
    }

    "keeps the index codes out of the quote batches" {
        val chunks = SnapshotPlanner().plan(universe())

        val symbols = chunks.filter { it.dataset == QUOTES_DATASET }
            .flatMap { it.params[SYMBOLS_PARAM]!!.split(",") }
        SnapshotDiscovery.DEFAULT_INDEXES.any { it in symbols } shouldBe false
    }

    "identical universes yield identical chunk keys" {
        val first = SnapshotPlanner().plan(universe())
        val second = SnapshotPlanner().plan(universe())

        first.map { it.key } shouldBe second.map { it.key }
    }

    "plans the current Tesouro Direto curve and the per-title rate history" {
        val chunks = SnapshotPlanner().plan(universe(treasurySymbols = (1..21).map { "T$it" }))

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
        SnapshotPlanner().plan(universe(treasurySymbols = emptyList()))
            .filter { it.dataset.startsWith("treasury-") } shouldHaveSize 0
    }

    "plans the six fund datasets for each resolved fund" {
        val chunks = SnapshotPlanner().plan(
            universe(funds = listOf(resolved("22.963.439/0001-52"), resolved("33.755.733/0001-95"))),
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
        val chunks = SnapshotPlanner().plan(universe(funds = listOf(resolved("22.963.439/0001-52"))))

        chunks.filter { it.dataset == FUND_PROFILE_DATASET }.single().params[CNPJS_PARAM] shouldBe "22963439000152"
        chunks.filter { it.dataset == FUND_HOLDINGS_DATASET }.single().params[CNPJS_PARAM] shouldBe "22963439000152"
        chunks.filter { it.dataset == FUND_HOLDINGS_DATASET }.single().params[LIMIT_PARAM] shouldBe PAGE_LIMIT
        chunks.filter { it.dataset == FUND_NAV_DATASET }.single().let {
            it.endpoint shouldBe FUND_NAV_ENDPOINT
            it.params[CNPJS_PARAM] shouldBe "22963439000152"
            it.params[START_DATE_PARAM] shouldBe HISTORY_START_DATE
        }
        chunks.filter { it.dataset == FUND_EXPOSURE_DATASET }.single().let {
            it.endpoint shouldBe FUND_EXPOSURE_ENDPOINT
            it.params[POSITIONS_PARAM] shouldBe "22963439000152:100%"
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
        )

        val fundParams = chunks
            .filter { it.dataset.startsWith("funds-") }
            .flatMap { it.params.values }
        fundParams.any { "33755733000195" in it } shouldBe false
        fundParams.any { "22963439000152" in it } shouldBe true
    }
})

private fun resolved(cnpj: String) = SnapshotFund.Resolved(cnpj = cnpj, name = "Fund $cnpj")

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
