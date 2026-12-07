package dev.agner.portfolio.usecase.order

import dev.agner.portfolio.usecase.catalog.CatalogService
import dev.agner.portfolio.usecase.catalog.model.AssetClass
import dev.agner.portfolio.usecase.commons.defaultScale
import dev.agner.portfolio.usecase.commons.mapAsync
import dev.agner.portfolio.usecase.listedasset.AttributionService
import dev.agner.portfolio.usecase.listedasset.PositionService
import dev.agner.portfolio.usecase.listedasset.model.Position
import dev.agner.portfolio.usecase.order.model.OrderPlan
import dev.agner.portfolio.usecase.order.model.OrderPlanPhase
import dev.agner.portfolio.usecase.order.model.tickerSlices
import dev.agner.portfolio.usecase.portfolio.AllocationService
import dev.agner.portfolio.usecase.portfolio.EffectiveTargetChainService
import dev.agner.portfolio.usecase.portfolio.MonthService
import dev.agner.portfolio.usecase.portfolio.model.Allocation
import dev.agner.portfolio.usecase.portfolio.model.CurrentMonth
import dev.agner.portfolio.usecase.portfolio.targetedTickers
import dev.agner.portfolio.usecase.quotes.QuoteService
import dev.agner.portfolio.usecase.strategy.StrategyService
import dev.agner.portfolio.usecase.strategy.model.AttributionLedger
import dev.agner.portfolio.usecase.strategy.model.StrategyTicker
import kotlinx.coroutines.awaitAll
import kotlinx.datetime.LocalDate
import org.springframework.stereotype.Service
import java.math.BigDecimal

// The order plan's read side: gathers the open month's Capital, Floor and effective Target chain
// (the month's Targets composed with its Editions), the projected positions and the latest close for
// every ticker the chain can leaf on, plus the NEUTRO and Attribution inputs the leaf carries, then
// hands them to the pure calculator. A historical month is valued as of its last day — positions,
// prices, funding and attribution all switch to their dated reads — so the plan and the close that
// freezes it describe one book; the live calendar month keeps today's reads. At the funding phase
// it adds the funding pass, whose Uninvested Balance is the one input that needs the whole book's
// value — a shallower read never touches that path. The full phase then applies the pro-rata scaling,
// the attribution bias and transfers, and the RF sub-class orders. computePlan never writes — the
// persisted order lifecycle is a separate slice.
@Service
class OrderPlanService(
    private val months: MonthService,
    private val positions: PositionService,
    private val quotes: QuoteService,
    private val allocations: AllocationService,
    private val strategies: StrategyService,
    private val attributions: AttributionService,
    private val catalog: CatalogService,
    private val effectiveChain: EffectiveTargetChainService,
) {

    // Null when no month is open — the edge maps that to the 404 the current-month reads promise.
    suspend fun computePlan(phase: OrderPlanPhase): OrderPlan? {
        val current = months.fetchCurrent() ?: return null
        // A historical month is valued as of its last day, mirroring the close; the live calendar
        // month keeps today's book. Every read below switches together off this one date — pairing an
        // as-of position with a current allocation would corrupt the Uninvested Balance, and with
        // current attribution it would mismatch units.
        val asOf = months.asOfDate(current.month)
        // A right is intentionally classless and excluded from the planning tree: it can neither
        // create an order nor block the plan as an unclassified holding.
        val rights = catalog.fetchRightsTickers()
        val positionByTicker = positionsThrough(asOf)
            .filterNot { it.ticker in rights }
            .associate { it.ticker to it.quantity }
        val ledger = ledgerOn(asOf)
        val manualNames = strategies.fetchManualNames()
        // The report-membership half comes from the chain leaves, exactly as the order calculator
        // reads it, so a Target the chain does not carry cannot make a ticker inside.
        val investableCapital = (current.month.capital - current.month.floor).defaultScale()
        val chain = effectiveChain.compute(
            period = current.month.period,
            capital = investableCapital,
            targets = current.targets,
        )
        val unclassifiedTickers = catalog.fetchUnclassified(positionByTicker.keys)
        val placement = PlacementCalculator.compute(
            positions = positionByTicker,
            targetedTickers = chain.targetedTickers(),
            ledger = ledger,
            manualStrategies = manualNames,
            unclassifiedTickers = unclassifiedTickers,
        )

        // A targeted ticker with no position still needs a price: it is exactly where a NEW_ENTRY
        // candidate comes from. A ticker with neither a target nor a position never reaches the plan.
        val tickers = positionByTicker.keys + chain.targetedTickers()
        val prices = tickers
            .mapAsync { ticker -> ticker to quoteOn(ticker, asOf) }
            .awaitAll()
            .mapNotNull { (ticker, price) -> if (price == null) null else ticker to price }
            .toMap()

        // The plan refuses off an incomplete book: an unpriced or unclassified held ticker would let
        // the sizing run against a number or a class the book does not actually know. The unpriced
        // gate reports first because a missing price is the more fundamental unknown. A target-only
        // ticker is not held, so its missing close never blocks.
        val heldTickers = positionByTicker.filterValues { it.signum() > 0 }.keys
        val unpriced = heldTickers.filter { it !in prices }.sorted()
        if (unpriced.isNotEmpty()) throw UnpricedPositionsException(unpriced)
        val unclassifiedHeld = heldTickers.filter { it in unclassifiedTickers }.sorted()
        if (unclassifiedHeld.isNotEmpty()) throw UnclassifiedPositionsException(unclassifiedHeld)

        // The funding pass and the full phase need the whole book's Actual: its listed part prices the
        // Uninvested Balance and its RF part sizes the sub-class orders.
        val allocation = if (phase.includesFunding) allocationOn(current, asOf) else null

        val context = OrderPlanContext(
            period = current.month.period,
            phase = phase,
            capital = current.month.capital,
            floor = current.month.floor,
            chain = chain,
            positions = positionByTicker,
            prices = prices,
            placement = placement,
            neutroSlices = strategies.fetchNeutroSlices(current.month.period),
            attributionBySlice = ledger,
            manualSlices = ledger.filterKeys { it.strategy in manualNames },
            fixedIncomeActualBySubClass = allocation?.fixedIncomeActual.orEmpty(),
        )
        val plan = OrderPlanCalculator.compute(context)
        if (allocation == null) return plan

        val funded = plan.withFunding(
            holdingsValue = allocation.actual,
            positions = positionByTicker,
            prices = prices,
            placement = placement,
        )
        return if (phase.isFull) {
            funded.withFullPlan(manualSlices = context.manualSlices)
        } else {
            funded
        }
    }

    // The custody the plan values: today's projected book for the live month, or the ledger replayed
    // through the historical month's last day, exactly as the close values it.
    private suspend fun positionsThrough(asOf: LocalDate?): List<Position> =
        if (asOf == null) positions.fetchAll() else positions.fetchThrough(asOf)

    // A listed leaf's price as of the plan's date: the latest stored close, or the last close on or
    // before the historical month's end.
    private suspend fun quoteOn(ticker: String, asOf: LocalDate?): BigDecimal? =
        if (asOf == null) quotes.latestClose(ticker) else quotes.latestCloseOn(ticker, asOf)

    // The attribution ledger in the plan's units: today's slices for the live month, or the dated
    // as-of read for a historical one — paired with the as-of positions so a quantity event after the
    // month cannot leave the slices in today's units.
    private suspend fun ledgerOn(asOf: LocalDate?): AttributionLedger =
        if (asOf == null) attributions.fetchLedger() else attributions.fetchLedgerAsOf(asOf)

    // The whole book's Actual as of the plan's date — the funding pass's one historical-sensitive
    // input. `fetchAsOf` derives month-end from `current` itself (so its Capital, Floor and Target
    // chain stay the month's), so `asOf` here only selects the as-of path.
    private suspend fun allocationOn(current: CurrentMonth, asOf: LocalDate?): Allocation =
        if (asOf == null) allocations.fetchCurrent() else allocations.fetchAsOf(current)

    // The whole book's Actual is exactly the holdings the Capital is not sitting in cash; the
    // Uninvested Balance is the rest. Appends the funding SELLs to the candidates and the summary to
    // the plan — the phase's cumulative depth, composed here rather than in the pure calculator.
    private fun OrderPlan.withFunding(
        holdingsValue: BigDecimal,
        positions: TickerPositions,
        prices: TickerPrices,
        placement: TickerPlacements,
    ): OrderPlan {
        val funding = FundingCalculator.compute(
            FundingContext(
                candidates = candidates,
                slices = tickerSlices,
                positions = positions,
                prices = prices,
                placement = placement,
                floor = floor,
                uninvestedBalance = capital.subtract(holdingsValue),
            ),
        )
        return copy(candidates = candidates + funding.sells, funding = funding.summary)
    }

    // The full phase's last two layers: scale the buys to what the funding pass could deploy, then
    // aim the attribution at the scaled orders and finish with the cross-slice transfers. The funding
    // summary is restated in scaled terms so the plan never reports buying more than it can fund.
    // `manualSlices` is the bucket half of the ledger, so the transfer pass can suggest moving its
    // units into a short report slice.
    private fun OrderPlan.withFullPlan(manualSlices: Map<StrategyTicker, BigDecimal>): OrderPlan {
        val funding = funding ?: return this
        val proRata = ProRataCalculator.compute(candidates = candidates, funding = funding)
        val attribution = AttributionPlanner.compute(
            slices = tickerSlices,
            candidates = proRata.candidates,
            manualSlices = manualSlices,
        )
        return copy(
            candidates = proRata.candidates,
            funding = funding.copy(
                buyAmount = proRata.summary.buyAmount,
                unfundedAmount = proRata.summary.unfundedAmount,
            ),
            proRata = proRata.summary,
            attribution = attribution.moves,
            transfers = attribution.transfers,
        )
    }
}

// The RF sub-class Actuals the full phase's orders need, keyed the way the chain addresses them.
private val Allocation.fixedIncomeActual: SubClassAmounts
    get() = classes
        .firstOrNull { it.assetClass == AssetClass.RENDA_FIXA }
        ?.subClasses
        ?.associate { it.subClass to it.actual }
        .orEmpty()
