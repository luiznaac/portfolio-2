package dev.agner.portfolio.usecase.portfolio

import dev.agner.portfolio.usecase.bond.BondService
import dev.agner.portfolio.usecase.bond.model.Bond
import dev.agner.portfolio.usecase.bond.position.BondPositionService
import dev.agner.portfolio.usecase.bond.position.model.BondPosition
import dev.agner.portfolio.usecase.catalog.CatalogService
import dev.agner.portfolio.usecase.catalog.model.AssetClass
import dev.agner.portfolio.usecase.catalog.model.AssetKind
import dev.agner.portfolio.usecase.catalog.model.CatalogEntry
import dev.agner.portfolio.usecase.index.model.IndexId
import dev.agner.portfolio.usecase.listedasset.PositionService
import dev.agner.portfolio.usecase.listedasset.model.Attribution
import dev.agner.portfolio.usecase.listedasset.model.Position
import dev.agner.portfolio.usecase.listedasset.repository.IAttributionRepository
import dev.agner.portfolio.usecase.plain
import dev.agner.portfolio.usecase.portfolio.model.ClassTarget
import dev.agner.portfolio.usecase.portfolio.model.CurrentMonth
import dev.agner.portfolio.usecase.portfolio.model.Month
import dev.agner.portfolio.usecase.portfolio.model.MonthStatus
import dev.agner.portfolio.usecase.portfolio.model.StrategyTarget
import dev.agner.portfolio.usecase.portfolio.model.Targets
import dev.agner.portfolio.usecase.quotes.QuoteService
import dev.agner.portfolio.usecase.quotes.model.Quote
import dev.agner.portfolio.usecase.quotes.model.QuoteSource
import dev.agner.portfolio.usecase.rename
import dev.agner.portfolio.usecase.strategy.model.EditionDetail
import dev.agner.portfolio.usecase.strategy.model.EditionEntry
import dev.agner.portfolio.usecase.strategy.model.EditionStatus
import dev.agner.portfolio.usecase.strategy.model.Strategy
import dev.agner.portfolio.usecase.strategy.model.StrategyKind
import dev.agner.portfolio.usecase.strategy.repository.IEditionRepository
import dev.agner.portfolio.usecase.strategy.repository.IStrategyRepository
import dev.agner.portfolio.usecase.tickerAliases
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

// The orchestration seam: which book reads feed the allocation tree and how each value is resolved —
// Position × the latest quote for the listed side, the consolidation engine's principal + yield for
// the RF side.
class AllocationServiceTest : StringSpec({
    val months = mockk<MonthService>(relaxed = true)
    val positions = mockk<PositionService>(relaxed = true)
    val catalog = mockk<CatalogService>(relaxed = true)
    val quotes = mockk<QuoteService>(relaxed = true)
    val bonds = mockk<BondService>(relaxed = true)
    val bondPositions = mockk<BondPositionService>(relaxed = true)
    val strategies = mockk<IStrategyRepository>(relaxed = true)
    val attributions = mockk<IAttributionRepository>(relaxed = true)
    val editions = mockk<IEditionRepository>(relaxed = true)
    val effectiveChain = EffectiveTargetChainService(strategies, editions, tickerAliases(), catalog)
    val service = AllocationService(
        months,
        positions,
        catalog,
        quotes,
        bonds,
        bondPositions,
        strategies,
        attributions,
        tickerAliases(),
        effectiveChain,
    )

    beforeTest {
        clearAllMocks()
        coEvery { catalog.fetchRightsTickers() } returns emptySet()
        coEvery { editions.fetch(any(), any()) } returns activeEdition("VALE3" to "100")
    }

    "returns an Actual-only tree when no month is open" {
        coEvery { months.fetchCurrent() } returns null
        coEvery { positions.fetchAll() } returns listOf(Position("VALE3", BigDecimal("100"), BigDecimal("10")))
        coEvery { catalog.fetchBy("VALE3") } returns catalogEntry
        coEvery { quotes.latestQuote("VALE3") } returns quote("2026-10-13", "10")
        coEvery { bonds.fetchAll() } returns emptySet()
        coEvery { strategies.fetchAll() } returns listOf(manualStrategy)
        coEvery { attributions.fetchAll() } returns listOf(
            Attribution("VALE3", manualStrategy.id, BigDecimal("40")),
        )

        val allocation = service.fetchCurrent()

        allocation.period shouldBe null
        allocation.actual.plain() shouldBe "1000"
        val acoes = allocation.classes.single { it.assetClass == AssetClass.ACOES }
        acoes.actual.plain() shouldBe "1000"
        acoes.manual!!.actual.plain() shouldBe "400"
        acoes.outside.actual.plain() shouldBe "600"
    }

    "maps an attribution row stored under a retired code onto the canonical position" {
        val aliased = AllocationService(
            months,
            positions,
            catalog,
            quotes,
            bonds,
            bondPositions,
            strategies,
            attributions,
            tickerAliases(rename("OLD3", "NEW3")),
            effectiveChain,
        )
        coEvery { months.fetchCurrent() } returns null
        coEvery { positions.fetchAll() } returns listOf(Position("NEW3", BigDecimal("100"), BigDecimal("10")))
        coEvery { catalog.fetchBy("NEW3") } returns catalogEntry
        coEvery { quotes.latestQuote("NEW3") } returns quote("2026-10-13", "10")
        coEvery { bonds.fetchAll() } returns emptySet()
        coEvery { strategies.fetchAll() } returns listOf(manualStrategy)
        coEvery { attributions.fetchAll() } returns listOf(
            Attribution("OLD3", manualStrategy.id, BigDecimal("40")),
        )

        val allocation = aliased.fetchCurrent()

        val acoes = allocation.classes.single { it.assetClass == AssetClass.ACOES }
        acoes.manual!!.actual.plain() shouldBe "400"
        acoes.outside.actual.plain() shouldBe "600"
    }

    "composes the listed positions (Position × quote) and the RF consolidated values" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns listOf(Position("VALE3", BigDecimal("100"), BigDecimal("10")))
        coEvery { catalog.fetchBy("VALE3") } returns catalogEntry
        coEvery { quotes.latestQuote("VALE3") } returns quote("2026-10-13", "10")
        coEvery { bonds.fetchAll() } returns setOf(bond)
        coEvery { bondPositions.getByBondId(1) } returns listOf(bondPosition)

        val allocation = service.fetchCurrent()

        allocation.classes.single { it.assetClass == AssetClass.ACOES }.actual.plain() shouldBe "1000"
        allocation.classes.single { it.assetClass == AssetClass.RENDA_FIXA }.actual.plain() shouldBe "2000"
        allocation.actual.plain() shouldBe "3000"
    }

    "counts every RF product once, whichever way the account holds it" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns emptyList()
        coEvery { bonds.fetchAll() } returns setOf(bond, secondBond)
        coEvery { bondPositions.getByBondId(1) } returns listOf(bondPosition)
        coEvery { bondPositions.getByBondId(2) } returns listOf(secondBondPosition)

        val allocation = service.fetchCurrent()

        allocation.classes.single { it.assetClass == AssetClass.RENDA_FIXA }.actual.plain() shouldBe "5000"
        allocation.actual.plain() shouldBe "5000"
    }

    "values a listed position at the current quote" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns listOf(Position("VALE3", BigDecimal("100"), BigDecimal("10")))
        coEvery { catalog.fetchBy("VALE3") } returns catalogEntry
        coEvery { quotes.latestQuote("VALE3") } returns quote("2026-10-13", "12")
        coEvery { bonds.fetchAll() } returns emptySet()

        val allocation = service.fetchCurrent()

        allocation.classes.single { it.assetClass == AssetClass.ACOES }.actual.plain() shouldBe "1200"
    }

    "splits the class custody across the report Strategy, the bucket and the outside row" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns listOf(
            Position("VALE3", BigDecimal("100"), BigDecimal("10")),
            Position("ITUB4", BigDecimal("50"), BigDecimal("10")),
        )
        coEvery { catalog.fetchBy("VALE3") } returns catalogEntry
        coEvery { catalog.fetchBy("ITUB4") } returns catalogEntry.copy(ticker = "ITUB4")
        coEvery { quotes.latestQuote("VALE3") } returns quote("2026-10-13", "10")
        coEvery { quotes.latestQuote("ITUB4") } returns quote("2026-10-13", "10")
        coEvery { bonds.fetchAll() } returns emptySet()
        coEvery { strategies.fetchAll() } returns listOf(reportStrategy, manualStrategy)
        coEvery { attributions.fetchAll() } returns listOf(
            Attribution("VALE3", reportStrategy.id, BigDecimal("60")),
            Attribution("VALE3", manualStrategy.id, BigDecimal("20")),
            Attribution("ITUB4", manualStrategy.id, BigDecimal("30")),
        )

        val acoes = service.fetchCurrent().classes.single { it.assetClass == AssetClass.ACOES }

        acoes.actual.plain() shouldBe "1500"
        acoes.strategies.single().actual.plain() shouldBe "600"
        acoes.strategies.single().strategyId shouldBe reportStrategy.id
        acoes.manual!!.strategy shouldBe "Legado Ações"
        acoes.manual.strategyId shouldBe manualStrategy.id
        acoes.manual.actual.plain() shouldBe "500"
        acoes.outside.actual.plain() shouldBe "400"
    }

    "files a manually classified ticker under the override's class, not its BDI class" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns listOf(Position("VALE3", BigDecimal("100"), BigDecimal("10")))
        coEvery { catalog.fetchBy("VALE3") } returns catalogEntry.copy(
            assetClass = AssetClass.FIIS,
            assetClassOverride = AssetClass.ACOES,
        )
        coEvery { quotes.latestQuote("VALE3") } returns quote("2026-10-13", "10")
        coEvery { bonds.fetchAll() } returns emptySet()

        val allocation = service.fetchCurrent()

        allocation.classes.single { it.assetClass == AssetClass.ACOES }.actual.plain() shouldBe "1000"
        allocation.unclassified.actual.plain() shouldBe "0"
    }

    "excludes a position with no stored quote from Actual and carries it as unpriced" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns listOf(Position("VALE3", BigDecimal("100"), BigDecimal("10")))
        coEvery { catalog.fetchBy("VALE3") } returns catalogEntry
        coEvery { quotes.latestQuote("VALE3") } returns null
        coEvery { bonds.fetchAll() } returns emptySet()

        val allocation = service.fetchCurrent()

        allocation.classes.single { it.assetClass == AssetClass.ACOES }.actual.plain() shouldBe "0"
        allocation.actual.plain() shouldBe "0"
        allocation.partial shouldBe true
        allocation.unpriced.single().ticker shouldBe "VALE3"
        allocation.unpriced.single().quantity.plain() shouldBe "100"
    }

    "excludes a held right from the tree" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns listOf(
            Position("VALE3", BigDecimal("100"), BigDecimal("10")),
            Position("RBRP12", BigDecimal("100"), BigDecimal("5")),
        )
        coEvery { catalog.fetchBy("VALE3") } returns catalogEntry
        coEvery { catalog.fetchBy("RBRP12") } returns rightsEntry
        coEvery { catalog.fetchRightsTickers() } returns setOf("RBRP12")
        coEvery { quotes.latestQuote("VALE3") } returns quote("2026-10-13", "10")
        coEvery { bonds.fetchAll() } returns emptySet()
        coEvery { strategies.fetchAll() } returns listOf(reportStrategy)
        coEvery { attributions.fetchAll() } returns emptyList()

        val allocation = service.fetchCurrent()

        allocation.actual.plain() shouldBe "1000"
        allocation.unclassified.tickers shouldBe emptyList()
        allocation.classes
            .single { it.assetClass == AssetClass.ACOES }
            .strategies
            .single()
            .tickers
            .map { it.ticker } shouldBe listOf("VALE3")
    }

    "values an as-of read at the month-end close and the last dated RF point" {
        val monthEnd = LocalDate.parse("2026-09-30")
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchThrough(monthEnd) } returns
            listOf(Position("VALE3", BigDecimal("100"), BigDecimal("10")))
        coEvery { catalog.fetchBy("VALE3") } returns catalogEntry
        coEvery { quotes.latestQuoteOn("VALE3", monthEnd) } returns quote("2026-09-30", "8")
        coEvery { quotes.latestQuote("VALE3") } returns quote("2026-10-13", "10")
        coEvery { bonds.fetchAll() } returns setOf(bond)
        coEvery { bondPositions.getByBondId(1) } returns listOf(
            BondPosition(
                date = LocalDate.parse("2026-09-30"),
                principal = BigDecimal("1000"),
                yield = BigDecimal("100"),
                taxes = BigDecimal.ZERO,
            ),
            BondPosition(
                date = LocalDate.parse("2026-10-10"),
                principal = BigDecimal("2000"),
                yield = BigDecimal("300"),
                taxes = BigDecimal.ZERO,
            ),
        )
        coEvery { strategies.fetchAll() } returns emptyList()
        coEvery { attributions.fetchAll() } returns emptyList()

        val allocation = service.fetchAsOf(currentMonth)

        allocation.classes.single { it.assetClass == AssetClass.ACOES }.actual.plain() shouldBe "800"
        // The RF book takes the 2026-09-30 point (1000 + 100), never the later 2000 + 300.
        allocation.classes.single { it.assetClass == AssetClass.RENDA_FIXA }.actual.plain() shouldBe "1100"
        allocation.actual.plain() shouldBe "1900"
    }

    "marks a close older than five days as stale and keeps its date" {
        val fixedClock = Clock.fixed(Instant.parse("2026-10-14T10:00:00Z"), ZoneOffset.UTC)
        val staleService = AllocationService(
            months,
            positions,
            catalog,
            quotes,
            bonds,
            bondPositions,
            strategies,
            attributions,
            tickerAliases(),
            effectiveChain,
            fixedClock,
        )
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns listOf(Position("VALE3", BigDecimal("100"), BigDecimal("10")))
        coEvery { catalog.fetchBy("VALE3") } returns catalogEntry
        coEvery { quotes.latestQuote("VALE3") } returns quote("2026-10-08", "10")
        coEvery { bonds.fetchAll() } returns emptySet()

        val allocation = staleService.fetchCurrent()

        val leaf = allocation.classes
            .single { it.assetClass == AssetClass.ACOES }
            .outside
            .tickers
            .single()
        allocation.actual.plain() shouldBe "1000"
        allocation.partial shouldBe false
        leaf.stale shouldBe true
        leaf.quoteDate shouldBe LocalDate.parse("2026-10-08")
    }
})

private val currentMonth = CurrentMonth(
    month = Month(
        id = 7,
        period = YearMonth.parse("2026-09"),
        capital = BigDecimal("100000.00"),
        floor = BigDecimal("20000.00"),
        status = MonthStatus.OPEN,
    ),
    targets = Targets(
        classes = listOf(
            ClassTarget(AssetClass.ACOES, BigDecimal("50")),
            ClassTarget(AssetClass.RENDA_FIXA, BigDecimal("50")),
        ),
        strategies = listOf(StrategyTarget(AssetClass.ACOES, "Top Dividendos", BigDecimal("100"))),
        subClasses = emptyList(),
    ),
)

private val reportStrategy = Strategy(1, "Top Dividendos", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN)

private val manualStrategy = Strategy(9, "Legado Ações", AssetClass.ACOES, StrategyKind.MANUAL)

private val catalogEntry = CatalogEntry(
    ticker = "VALE3",
    shortName = "VALE",
    bdiType = "02",
    isin = null,
    assetKind = AssetKind.STOCK,
    assetClass = AssetClass.ACOES,
    firstSeen = LocalDate.parse("2026-01-01"),
    lastSeen = LocalDate.parse("2026-09-10"),
)

private val rightsEntry = CatalogEntry(
    ticker = "RBRP12",
    shortName = "RBRP12",
    bdiType = "??",
    isin = null,
    assetKind = AssetKind.RIGHT,
    assetClass = null,
    firstSeen = LocalDate.parse("2026-01-01"),
    lastSeen = LocalDate.parse("2026-09-10"),
)

private val bond = Bond.FloatingRateBond(
    id = 1,
    name = "Tesouro Selic 2031",
    rate = BigDecimal("10.00"),
    maturityDate = LocalDate.parse("2031-01-01"),
    indexId = IndexId.CDI,
)

private val secondBond = Bond.FloatingRateBond(
    id = 2,
    name = "Conta corrente [2026-09]",
    rate = BigDecimal("10.00"),
    maturityDate = LocalDate.parse("2031-01-01"),
    indexId = IndexId.CDI,
)

private val bondPosition = BondPosition(
    date = LocalDate.parse("2026-09-10"),
    principal = BigDecimal("1500.00"),
    yield = BigDecimal("500.00"),
    taxes = BigDecimal("50.00"),
)

private val secondBondPosition = BondPosition(
    date = LocalDate.parse("2026-09-10"),
    principal = BigDecimal("2500.00"),
    yield = BigDecimal("500.00"),
    taxes = BigDecimal("50.00"),
)

private fun activeEdition(vararg entries: Pair<String, String>) = EditionDetail(
    id = 1,
    strategyId = 1,
    referenceMonth = YearMonth.parse("2026-09"),
    status = EditionStatus.ACTIVE,
    diffFromPrevious = null,
    entries = entries.map { (ticker, weight) -> EditionEntry(ticker, BigDecimal(weight)) },
)

private fun quote(date: String, close: String) = Quote(
    ticker = "VALE3",
    date = LocalDate.parse(date),
    close = BigDecimal(close),
    source = QuoteSource.COTAHIST,
)
