package dev.agner.portfolio.usecase.snapshot

import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.QUOTES_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.QUOTES_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.STOCK_LIST_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.STOCK_LIST_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.SYMBOLS_PARAM
import dev.agner.portfolio.usecase.snapshot.model.SnapshotDiscovery
import dev.agner.portfolio.usecase.snapshot.model.SnapshotFund
import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse
import io.kotest.core.spec.style.StringSpec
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
})

private fun universe(
    stockCount: Int = 21,
    fiis: List<String> = listOf("MXRF11", "HGLG11"),
) = SnapshotUniverse(
    stocks = (1..stockCount).map { "S$it" },
    fiis = fiis,
    indexes = SnapshotDiscovery.DEFAULT_INDEXES,
    funds = listOf(SnapshotFund.Resolved(cnpj = SnapshotDiscovery.DEFAULT_FUNDS.first(), name = "Trend Ouro")),
)
