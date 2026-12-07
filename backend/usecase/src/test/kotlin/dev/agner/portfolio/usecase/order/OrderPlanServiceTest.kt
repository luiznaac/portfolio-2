package dev.agner.portfolio.usecase.order

import dev.agner.portfolio.usecase.catalog.CatalogService
import dev.agner.portfolio.usecase.catalog.model.AssetClass
import dev.agner.portfolio.usecase.classTarget
import dev.agner.portfolio.usecase.listedasset.AttributionService
import dev.agner.portfolio.usecase.listedasset.PositionService
import dev.agner.portfolio.usecase.listedasset.model.Position
import dev.agner.portfolio.usecase.order.model.AttributionSide
import dev.agner.portfolio.usecase.order.model.EquitiesOrderPlan
import dev.agner.portfolio.usecase.order.model.FundingSource
import dev.agner.portfolio.usecase.order.model.OrderCandidate
import dev.agner.portfolio.usecase.order.model.OrderPlanPhase
import dev.agner.portfolio.usecase.order.model.OrderSide
import dev.agner.portfolio.usecase.plain
import dev.agner.portfolio.usecase.portfolio.AllocationService
import dev.agner.portfolio.usecase.portfolio.EffectiveTargetChainService
import dev.agner.portfolio.usecase.portfolio.MonthService
import dev.agner.portfolio.usecase.portfolio.model.Allocation
import dev.agner.portfolio.usecase.portfolio.model.CurrentMonth
import dev.agner.portfolio.usecase.portfolio.model.Month
import dev.agner.portfolio.usecase.portfolio.model.MonthStatus
import dev.agner.portfolio.usecase.portfolio.model.Targets
import dev.agner.portfolio.usecase.portfolio.model.UnclassifiedAllocation
import dev.agner.portfolio.usecase.quotes.QuoteService
import dev.agner.portfolio.usecase.strategy.StrategyService
import dev.agner.portfolio.usecase.strategy.model.EditionDetail
import dev.agner.portfolio.usecase.strategy.model.EditionEntry
import dev.agner.portfolio.usecase.strategy.model.EditionStatus
import dev.agner.portfolio.usecase.strategy.model.Strategy
import dev.agner.portfolio.usecase.strategy.model.StrategyKind
import dev.agner.portfolio.usecase.strategy.model.StrategyTicker
import dev.agner.portfolio.usecase.strategy.repository.IEditionRepository
import dev.agner.portfolio.usecase.strategy.repository.IStrategyRepository
import dev.agner.portfolio.usecase.strategyTarget
import dev.agner.portfolio.usecase.tickerAliases
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import java.math.BigDecimal

// The orchestration seam: the ideal chain is fed by the open month's targets, the projected
// positions and the latest stored close for every ticker the plan can leaf on; the funding pass also
// gets the whole book's value, the strategies' NEUTRO slices and the attribution ledger.
class OrderPlanServiceTest : StringSpec({
    val months = mockk<MonthService>(relaxed = true)
    val positions = mockk<PositionService>(relaxed = true)
    val quotes = mockk<QuoteService>(relaxed = true)
    val allocations = mockk<AllocationService>(relaxed = true)
    val strategies = mockk<StrategyService>(relaxed = true)
    val attributions = mockk<AttributionService>(relaxed = true)
    val catalog = mockk<CatalogService>(relaxed = true)
    val strategyRepo = mockk<IStrategyRepository>(relaxed = true)
    val editions = mockk<IEditionRepository>(relaxed = true)
    val effectiveChain = EffectiveTargetChainService(strategyRepo, editions, tickerAliases(), catalog)
    val service = OrderPlanService(
        months,
        positions,
        quotes,
        allocations,
        strategies,
        attributions,
        catalog,
        effectiveChain,
    )

    beforeTest {
        clearAllMocks()
        // The open month is the live calendar month unless a test dates it back.
        coEvery { months.asOfDate(any()) } returns null
        coEvery { catalog.fetchUnclassified(any()) } returns emptySet()
        coEvery { catalog.fetchRightsTickers() } returns emptySet()
        coEvery { strategyRepo.fetchAll() } returns listOf(topStrategy)
        coEvery { editions.fetch(any(), any()) } returns activeEdition("VALE3" to "50", "ITUB4" to "50")
    }

    "returns null when no month is open and reads no book" {
        coEvery { months.fetchCurrent() } returns null

        service.computePlan(OrderPlanPhase.IDEALS) shouldBe null

        coVerify(exactly = 0) { positions.fetchAll() }
        coVerify(exactly = 0) { quotes.latestClose(any()) }
        coVerify(exactly = 0) { allocations.fetchCurrent() }
    }

    "plans the leaves the effective chain derives from the month's Edition" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { editions.fetch(any(), any()) } returns activeEdition("NEW3" to "100")
        coEvery { positions.fetchAll() } returns emptyList()
        coEvery { quotes.latestClose("NEW3") } returns BigDecimal("10")

        val plan = service.computePlan(OrderPlanPhase.CANDIDATES)!!

        plan.candidates.map { it.ticker } shouldBe listOf("NEW3")
    }

    "values a position at its current quote and targets a ticker with no position from its quote" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns listOf(Position("VALE3", BigDecimal("10"), BigDecimal("8")))
        coEvery { quotes.latestClose("VALE3") } returns BigDecimal("12")
        coEvery { quotes.latestClose("ITUB4") } returns BigDecimal("20")

        val plan = service.computePlan(OrderPlanPhase.CANDIDATES)!!

        plan.phase shouldBe OrderPlanPhase.CANDIDATES
        plan.candidates.associate { it.ticker to (it.side to it.quantity.plain()) } shouldBe mapOf(
            "ITUB4" to (OrderSide.NEW_ENTRY to "250"),
            "VALE3" to (OrderSide.BUY to "406"),
        )
        plan.candidates.single { it.ticker == "VALE3" }.price!!.plain() shouldBe "12"
        coVerify(exactly = 1) { positions.fetchAll() }
        // A shallower phase never touches the whole-book valuation.
        coVerify(exactly = 0) { allocations.fetchCurrent() }
    }

    "fetches the quote of every targeted ticker, including one with no position" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns emptyList()
        coEvery { quotes.latestClose("VALE3") } returns null
        coEvery { quotes.latestClose("ITUB4") } returns null

        val plan = service.computePlan(OrderPlanPhase.IDEALS)

        // A target-only ticker with no position and no close is not a held position: the plan still
        // computes, it just cannot price the new entry.
        plan shouldNotBe null
        coVerify { quotes.latestClose("VALE3") }
        coVerify { quotes.latestClose("ITUB4") }
    }

    "refuses while a held ticker has no close, naming only the held tickers" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns listOf(Position("VALE3", BigDecimal("10"), BigDecimal("8")))
        coEvery { quotes.latestClose("VALE3") } returns null
        coEvery { quotes.latestClose("ITUB4") } returns null

        val error = shouldThrow<UnpricedPositionsException> {
            service.computePlan(OrderPlanPhase.IDEALS)
        }

        error.tickers shouldBe listOf("VALE3")
    }

    "refuses while a held ticker is unclassified, naming it" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns listOf(Position("ZZZZ3", BigDecimal("10"), BigDecimal("9")))
        coEvery { quotes.latestClose("ZZZZ3") } returns BigDecimal("10")
        coEvery { quotes.latestClose("VALE3") } returns BigDecimal("12")
        coEvery { quotes.latestClose("ITUB4") } returns BigDecimal("20")
        coEvery { catalog.fetchUnclassified(any()) } returns setOf("ZZZZ3")

        val error = shouldThrow<UnclassifiedPositionsException> {
            service.computePlan(OrderPlanPhase.IDEALS)
        }

        error.tickers shouldBe listOf("ZZZZ3")
    }

    "reports the unpriced gate before the unclassified one when both apply" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns listOf(Position("ZZZZ3", BigDecimal("10"), BigDecimal("9")))
        coEvery { quotes.latestClose("ZZZZ3") } returns null
        coEvery { quotes.latestClose("VALE3") } returns BigDecimal("12")
        coEvery { quotes.latestClose("ITUB4") } returns BigDecimal("20")
        coEvery { catalog.fetchUnclassified(any()) } returns setOf("ZZZZ3")

        shouldThrow<UnpricedPositionsException> {
            service.computePlan(OrderPlanPhase.IDEALS)
        }
    }

    "feeds the funding pass the whole-book cash, the NEUTRO slices and the attribution ledger" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { allocations.fetchCurrent() } returns allocation(actual = "120")
        coEvery { positions.fetchAll() } returns listOf(Position("VALE3", BigDecimal("10"), BigDecimal("8")))
        coEvery { quotes.latestClose("VALE3") } returns BigDecimal("12")
        coEvery { quotes.latestClose("ITUB4") } returns BigDecimal("20")
        coEvery { strategies.fetchNeutroSlices(any()) } returns setOf(StrategyTicker("Top", "ITUB4"))
        coEvery { attributions.fetchLedger() } returns mapOf(StrategyTicker("Top", "VALE3") to BigDecimal("5"))

        val plan = service.computePlan(OrderPlanPhase.FUNDING)!!

        val slices = plan.classes.filterIsInstance<EquitiesOrderPlan>()
            .flatMap { it.strategies }
            .flatMap { it.tickers }
            .associateBy { it.ticker }
        slices.getValue("ITUB4").neutro shouldBe true
        slices.getValue("VALE3").attributedQuantity.plain() shouldBe "5"
        plan.funding!!.buyAmount.plain() shouldBe "4872"
        plan.funding.neutroDeficit.plain() shouldBe "5000"
    }

    "values a historical month's positions, prices, funding and attribution as of month-end" {
        coEvery { months.fetchCurrent() } returns historicalMonth
        coEvery { months.asOfDate(historicalMonth.month) } returns historicalAsOf
        coEvery { positions.fetchThrough(historicalAsOf) } returns
            listOf(Position("VALE3", BigDecimal("10"), BigDecimal("8")))
        coEvery { quotes.latestCloseOn("VALE3", historicalAsOf) } returns BigDecimal("12")
        coEvery { quotes.latestCloseOn("ITUB4", historicalAsOf) } returns BigDecimal("20")
        coEvery { allocations.fetchAsOf(historicalMonth) } returns allocation(actual = "120")
        coEvery { attributions.fetchLedgerAsOf(historicalAsOf) } returns
            mapOf(StrategyTicker("Top", "VALE3") to BigDecimal("5"))

        val plan = service.computePlan(OrderPlanPhase.FUNDING)!!

        plan.candidates.single { it.ticker == "VALE3" }.price!!.plain() shouldBe "12"
        coVerify(exactly = 1) { positions.fetchThrough(historicalAsOf) }
        coVerify(exactly = 1) { quotes.latestCloseOn("VALE3", historicalAsOf) }
        coVerify(exactly = 1) { allocations.fetchAsOf(historicalMonth) }
        coVerify(exactly = 1) { attributions.fetchLedgerAsOf(historicalAsOf) }
        coVerify(exactly = 0) { positions.fetchAll() }
        coVerify(exactly = 0) { quotes.latestClose(any()) }
        coVerify(exactly = 0) { allocations.fetchCurrent() }
        coVerify(exactly = 0) { attributions.fetchLedger() }
    }

    "funds a historical month's buy against its month-end Uninvested Balance, not today's" {
        coEvery { months.fetchCurrent() } returns historicalMonth
        coEvery { months.asOfDate(historicalMonth.month) } returns historicalAsOf
        coEvery { positions.fetchThrough(historicalAsOf) } returns
            listOf(Position("VALE3", BigDecimal("100"), BigDecimal("8")))
        coEvery { quotes.latestCloseOn("VALE3", historicalAsOf) } returns BigDecimal("12")
        coEvery { quotes.latestCloseOn("ITUB4", historicalAsOf) } returns BigDecimal("20")
        // Today's book would leave the buys unfunded; the month-end Actual is 100 × 12 = 1200, so the
        // Uninvested Balance is 10000 − 1200 = 8800 and covers the 8792 of buys in full.
        coEvery { allocations.fetchCurrent() } returns allocation(actual = "99999")
        coEvery { allocations.fetchAsOf(historicalMonth) } returns allocation(actual = "1200")

        val plan = service.computePlan(OrderPlanPhase.FULL)!!

        plan.candidates.associate { it.ticker to it.quantity.plain() } shouldBe mapOf(
            "VALE3" to "316",
            "ITUB4" to "250",
        )
        plan.proRata!!.factor.plain() shouldBe "1"
        plan.funding!!.buyAmount.plain() shouldBe "8792"
        coVerify(exactly = 0) { allocations.fetchCurrent() }
    }

    "keeps the live calendar month on today's reads" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { months.asOfDate(currentMonth.month) } returns null
        coEvery { positions.fetchAll() } returns listOf(Position("VALE3", BigDecimal("10"), BigDecimal("8")))
        coEvery { quotes.latestClose("VALE3") } returns BigDecimal("12")
        coEvery { quotes.latestClose("ITUB4") } returns BigDecimal("20")
        coEvery { allocations.fetchCurrent() } returns allocation(actual = "120")
        coEvery { attributions.fetchLedger() } returns mapOf(StrategyTicker("Top", "VALE3") to BigDecimal("5"))

        val plan = service.computePlan(OrderPlanPhase.FUNDING)!!

        plan.candidates.single { it.ticker == "VALE3" }.price!!.plain() shouldBe "12"
        coVerify(exactly = 0) { positions.fetchThrough(any()) }
        coVerify(exactly = 0) { quotes.latestCloseOn(any(), any()) }
        coVerify(exactly = 0) { allocations.fetchAsOf(any()) }
        coVerify(exactly = 0) { attributions.fetchLedgerAsOf(any()) }
    }

    "adds funding sells to the plan when the Uninvested Balance cannot cover the buys" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { allocations.fetchCurrent() } returns allocation(actual = "6000")
        coEvery { positions.fetchAll() } returns listOf(Position("VALE3", BigDecimal("500"), BigDecimal("8")))
        coEvery { quotes.latestClose("VALE3") } returns BigDecimal("12")
        coEvery { quotes.latestClose("ITUB4") } returns BigDecimal("20")

        val plan = service.computePlan(OrderPlanPhase.FUNDING)!!

        plan.candidates.single { it.ticker == "ITUB4" }.let {
            it.side shouldBe OrderSide.NEW_ENTRY
            it.quantity.plain() shouldBe "250"
        }

        val sell = plan.candidates.single { it.side == OrderSide.SELL } as OrderCandidate.FundingSell
        sell.ticker shouldBe "VALE3"
        sell.quantity.plain() shouldBe "83"
        sell.fundingSource shouldBe FundingSource.SURPLUS
        plan.funding!!.buyAmount.plain() shouldBe "5000"
        plan.funding.sellAmount.plain() shouldBe "996"
        plan.funding.unfundedAmount.plain() shouldBe "4"
    }

    "scales the buys and aims the attribution at the full phase" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { allocations.fetchCurrent() } returns allocation(actual = "6000")
        coEvery { positions.fetchAll() } returns listOf(Position("VALE3", BigDecimal("500"), BigDecimal("8")))
        coEvery { quotes.latestClose("VALE3") } returns BigDecimal("12")
        coEvery { quotes.latestClose("ITUB4") } returns BigDecimal("20")

        val plan = service.computePlan(OrderPlanPhase.FULL)!!

        plan.phase shouldBe OrderPlanPhase.FULL
        plan.candidates.single { it.ticker == "ITUB4" }.quantity.plain() shouldBe "249"
        plan.proRata!!.factor.plain() shouldBe "0.9992"
        plan.proRata.buyAmount.plain() shouldBe "4980"
        plan.funding!!.buyAmount.plain() shouldBe "4980"
        plan.funding.unfundedAmount.plain() shouldBe "20"
        plan.attribution.map { Triple(it.ticker, it.strategy, it.side) } shouldBe listOf(
            Triple("ITUB4", "Top", AttributionSide.ALLOCATE),
        )
        plan.attribution.single().quantity.plain() shouldBe "249"
    }

    "reads the manual ledger into the placement instead of calling the bucket outside" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns listOf(
            Position("VALE3", BigDecimal("10"), BigDecimal("8")),
            Position("MXRF11", BigDecimal("40"), BigDecimal("9")),
        )
        coEvery { quotes.latestClose("VALE3") } returns BigDecimal("12")
        coEvery { quotes.latestClose("ITUB4") } returns BigDecimal("20")
        coEvery { quotes.latestClose("MXRF11") } returns BigDecimal("10")
        coEvery { strategies.fetchManualNames() } returns setOf("Legado")
        coEvery { attributions.fetchLedger() } returns mapOf(
            StrategyTicker("Legado", "MXRF11") to BigDecimal("40"),
        )

        val plan = service.computePlan(OrderPlanPhase.CANDIDATES)!!

        plan.outsideStrategy shouldBe emptyList()
        plan.unclassified shouldBe emptyList()
    }

    "feeds the full phase's transfer pass the bucket as a target-less donor" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { allocations.fetchCurrent() } returns allocation(actual = "9992")
        coEvery { positions.fetchAll() } returns listOf(
            Position("VALE3", BigDecimal("416"), BigDecimal("8")),
            Position("ITUB4", BigDecimal("250"), BigDecimal("8")),
        )
        coEvery { quotes.latestClose("VALE3") } returns BigDecimal("12")
        coEvery { quotes.latestClose("ITUB4") } returns BigDecimal("20")
        coEvery { strategies.fetchManualNames() } returns setOf("Legado")
        coEvery { attributions.fetchLedger() } returns mapOf(
            StrategyTicker("Top", "ITUB4") to BigDecimal("50"),
            StrategyTicker("Legado", "ITUB4") to BigDecimal("100"),
        )

        val plan = service.computePlan(OrderPlanPhase.FULL)!!

        // The report slice is short while the ticker's custody already meets its Target, so the plan
        // moves bucket units instead of buying.
        plan.candidates shouldBe emptyList()
        plan.transfers.single().let {
            it.fromStrategy shouldBe "Legado"
            it.toStrategy shouldBe "Top"
            it.quantity.plain() shouldBe "100"
        }
    }

    "keeps a held right out of the plan instead of blocking on its class" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns listOf(
            Position("VALE3", BigDecimal("10"), BigDecimal("8")),
            Position("RBRP12", BigDecimal("100"), BigDecimal("5")),
        )
        coEvery { catalog.fetchRightsTickers() } returns setOf("RBRP12")
        coEvery { quotes.latestClose("VALE3") } returns BigDecimal("12")
        coEvery { quotes.latestClose("ITUB4") } returns BigDecimal("20")

        val plan = service.computePlan(OrderPlanPhase.CANDIDATES)!!

        plan.candidates.map { it.ticker }.toSet() shouldBe setOf("ITUB4", "VALE3")
        coVerify(exactly = 0) { quotes.latestClose("RBRP12") }
        coVerify(exactly = 0) { catalog.fetchUnclassified(match { "RBRP12" in it }) }
    }

    "keeps a held ticker the effective chain does not name outside" {
        coEvery { months.fetchCurrent() } returns currentMonth
        coEvery { positions.fetchAll() } returns listOf(Position("MXRF11", BigDecimal("40"), BigDecimal("9")))
        coEvery { quotes.latestClose("VALE3") } returns BigDecimal("12")
        coEvery { quotes.latestClose("ITUB4") } returns BigDecimal("20")
        coEvery { quotes.latestClose("MXRF11") } returns BigDecimal("10")

        val plan = service.computePlan(OrderPlanPhase.CANDIDATES)!!

        plan.outsideStrategy.single().ticker shouldBe "MXRF11"
    }
})

private val currentMonth = CurrentMonth(
    month = Month(
        id = 8,
        period = YearMonth.parse("2026-10"),
        capital = BigDecimal("10000.00"),
        floor = BigDecimal("0.00"),
        status = MonthStatus.OPEN,
    ),
    targets = Targets(
        classes = listOf(classTarget(AssetClass.ACOES, "100")),
        strategies = listOf(strategyTarget(AssetClass.ACOES, "Top", "100")),
        subClasses = emptyList(),
    ),
)

// The same open month, moved one calendar month back: the plan must value it as of 2026-09-30.
private val historicalMonth = currentMonth.copy(
    month = currentMonth.month.copy(id = 9, period = YearMonth.parse("2026-09")),
)

private val historicalAsOf = LocalDate.parse("2026-09-30")

private val topStrategy = Strategy(1, "Top", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN)

private fun activeEdition(vararg entries: Pair<String, String>) = EditionDetail(
    id = 1,
    strategyId = 1,
    referenceMonth = YearMonth.parse("2026-10"),
    status = EditionStatus.ACTIVE,
    diffFromPrevious = null,
    entries = entries.map { (ticker, weight) -> EditionEntry(ticker, BigDecimal(weight)) },
)

private fun allocation(actual: String) = Allocation(
    period = YearMonth.parse("2026-10"),
    capital = BigDecimal("10000.00"),
    floor = BigDecimal.ZERO,
    ideal = BigDecimal("10000.00"),
    actual = BigDecimal(actual),
    deficit = BigDecimal.ZERO,
    drift = BigDecimal.ZERO,
    unattributed = BigDecimal.ZERO,
    unclassified = UnclassifiedAllocation(actual = BigDecimal.ZERO, tickers = emptyList()),
    classes = emptyList(),
)
