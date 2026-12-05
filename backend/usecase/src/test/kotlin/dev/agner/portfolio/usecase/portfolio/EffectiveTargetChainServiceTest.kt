package dev.agner.portfolio.usecase.portfolio

import dev.agner.portfolio.usecase.catalog.CatalogService
import dev.agner.portfolio.usecase.catalog.model.AssetClass
import dev.agner.portfolio.usecase.classTarget
import dev.agner.portfolio.usecase.portfolio.model.EquitiesChain
import dev.agner.portfolio.usecase.portfolio.model.Targets
import dev.agner.portfolio.usecase.portfolio.model.TickerChain
import dev.agner.portfolio.usecase.rename
import dev.agner.portfolio.usecase.strategy.model.EditionDetail
import dev.agner.portfolio.usecase.strategy.model.EditionEntry
import dev.agner.portfolio.usecase.strategy.model.EditionStatus
import dev.agner.portfolio.usecase.strategy.model.Strategy
import dev.agner.portfolio.usecase.strategy.model.StrategyKind
import dev.agner.portfolio.usecase.strategy.repository.IEditionRepository
import dev.agner.portfolio.usecase.strategy.repository.IStrategyRepository
import dev.agner.portfolio.usecase.strategyTarget
import dev.agner.portfolio.usecase.tickerAliases
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.datetime.YearMonth
import java.math.BigDecimal

// The effective-chain seam: the month's owner-authored class/strategy shares composed with the
// exact-month ACTIVE Edition into one TargetChain, the leaves every consumer reads.
class EffectiveTargetChainServiceTest : StringSpec({
    val strategies = mockk<IStrategyRepository>(relaxed = true)
    val editions = mockk<IEditionRepository>(relaxed = true)
    val catalog = mockk<CatalogService>(relaxed = true)
    val service = EffectiveTargetChainService(
        strategies = strategies,
        editions = editions,
        aliases = tickerAliases(),
        catalog = catalog,
    )

    beforeTest {
        clearAllMocks()
        coEvery { catalog.fetchRightsTickers() } returns emptySet()
    }

    "derives a Report Strategy's leaves from its ACTIVE exact-month Edition" {
        coEvery { strategies.fetchAll() } returns listOf(top)
        coEvery { editions.fetch(1, AUGUST) } returns edition(
            referenceMonth = AUGUST,
            entries = listOf(
                Entry("VALE3", "50"),
                Entry("ITUB4", "50"),
            ),
        )

        val chain = service.compute(AUGUST, BigDecimal("100000"), targets())

        chain.leaves("Top") shouldBe listOf(
            TickerChain(ticker = "VALE3", target = BigDecimal("50"), ideal = BigDecimal("25000.00")),
            TickerChain(ticker = "ITUB4", target = BigDecimal("50"), ideal = BigDecimal("25000.00")),
        )
    }

    "keeps only entries with weight > 0" {
        coEvery { strategies.fetchAll() } returns listOf(top)
        coEvery { editions.fetch(1, AUGUST) } returns edition(
            referenceMonth = AUGUST,
            entries = listOf(Entry("VALE3", "100"), Entry("ITUB4", "0")),
        )

        service.compute(AUGUST, BigDecimal("100000"), targets()).leaves("Top").map { it.ticker } shouldBe
            listOf("VALE3")
    }

    "a STAGED Edition contributes no leaves" {
        coEvery { strategies.fetchAll() } returns listOf(top)
        coEvery { editions.fetch(1, AUGUST) } returns edition(
            referenceMonth = AUGUST,
            status = EditionStatus.STAGED,
            entries = listOf(Entry("VALE3", "100")),
        )

        service.compute(AUGUST, BigDecimal("100000"), targets()).leaves("Top") shouldBe emptyList()
    }

    "a Report Strategy with no Edition for the month contributes no leaves" {
        coEvery { strategies.fetchAll() } returns listOf(top)
        coEvery { editions.fetch(1, AUGUST) } returns null

        service.compute(AUGUST, BigDecimal("100000"), targets()).leaves("Top") shouldBe emptyList()
    }

    "reads only the Edition whose referenceMonth exactly equals the month being planned" {
        coEvery { strategies.fetchAll() } returns listOf(top)
        coEvery { editions.fetch(1, AUGUST) } returns null
        coEvery { editions.fetch(1, SEPTEMBER) } returns edition(
            referenceMonth = SEPTEMBER,
            entries = listOf(Entry("VALE3", "100")),
        )

        service.compute(AUGUST, BigDecimal("100000"), targets()).leaves("Top") shouldBe emptyList()
    }

    "canonicalises aliases, strips the fractional suffix and merges duplicates per strategy" {
        val aliased = EffectiveTargetChainService(
            strategies = strategies,
            editions = editions,
            aliases = tickerAliases(rename("OLD3", "NEW3")),
            catalog = catalog,
        )
        coEvery { strategies.fetchAll() } returns listOf(top)
        coEvery { editions.fetch(1, AUGUST) } returns edition(
            referenceMonth = AUGUST,
            entries = listOf(Entry("OLD3", "30"), Entry("NEW3", "20"), Entry("VALE3F", "50")),
        )

        val leaves = aliased.compute(AUGUST, BigDecimal("100000"), targets()).leaves("Top")

        leaves.map { it.ticker to it.target } shouldBe listOf(
            "NEW3" to BigDecimal("50"),
            "VALE3" to BigDecimal("50"),
        )
    }

    "excludes a right from the leaves" {
        coEvery { strategies.fetchAll() } returns listOf(top)
        coEvery { catalog.fetchRightsTickers() } returns setOf("RBRP12")
        coEvery { editions.fetch(1, AUGUST) } returns edition(
            referenceMonth = AUGUST,
            entries = listOf(Entry("VALE3", "50"), Entry("RBRP12", "50")),
        )

        service.compute(AUGUST, BigDecimal("100000"), targets()).leaves("Top").map { it.ticker } shouldBe
            listOf("VALE3")
    }

    "a month-free read has no leaves" {
        val chain = service.compute(null, BigDecimal("100000"), targets())

        chain.leaves("Top") shouldBe emptyList()
    }
})

private data class Entry(val ticker: String, val weight: String)

private fun entry(ticker: String, weight: String) =
    EditionEntry(ticker = ticker, weight = BigDecimal(weight))

private fun edition(
    referenceMonth: YearMonth,
    status: EditionStatus = EditionStatus.ACTIVE,
    entries: List<Entry>,
) = EditionDetail(
    id = 1,
    strategyId = 1,
    referenceMonth = referenceMonth,
    status = status,
    diffFromPrevious = null,
    entries = entries.map { entry(it.ticker, it.weight) },
)

private fun targets() = Targets(
    classes = listOf(classTarget(AssetClass.ACOES, "50")),
    strategies = listOf(strategyTarget(AssetClass.ACOES, "Top", "100")),
    subClasses = emptyList(),
)

private fun dev.agner.portfolio.usecase.portfolio.model.TargetChain.leaves(strategy: String): List<TickerChain> =
    classes.filterIsInstance<EquitiesChain>()
        .flatMap { it.strategies }
        .filter { it.strategy == strategy }
        .flatMap { it.tickers }

private val AUGUST = YearMonth.parse("2026-08")
private val SEPTEMBER = YearMonth.parse("2026-09")

private val top = Strategy(1, "Top", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN)
