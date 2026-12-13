package dev.agner.portfolio.usecase.snapshot

import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.CORE_FUNDAMENTALS
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.CURRENT_MODE
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.EXTENDED_FUNDAMENTALS
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.FUNDAMENTALS_DATASET_PREFIX
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.HISTORY_FLOOR
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.HISTORY_MODE
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.MODE_PARAM
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.QUOTES_DATASET
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.QUOTES_ENDPOINT
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.START_DATE_PARAM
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

    "plans every core fundamental with mode=history over a window starting at the 2009 floor" {
        val chunks = SnapshotPlanner().plan(universe(stockCount = 21))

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
        val chunks = SnapshotPlanner().plan(universe(stockCount = 21))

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
        val chunks = SnapshotPlanner().plan(universe(stockCount = 21))

        val batches = chunks.filter { it.endpoint == CORE_FUNDAMENTALS.first() }
        batches.map { it.params.getValue(SYMBOLS_PARAM).split(",").size } shouldBe listOf(20, 1)
    }

    "batches the fundamentals from the stock list, not the FII list" {
        val chunks = SnapshotPlanner().plan(universe(stockCount = 3, fiis = listOf("MXRF11")))

        val symbols = chunks
            .filter { it.endpoint in CORE_FUNDAMENTALS + EXTENDED_FUNDAMENTALS }
            .flatMap { it.params.getValue(SYMBOLS_PARAM).split(",") }
        symbols.toSet() shouldBe setOf("S1", "S2", "S3")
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
