package dev.agner.portfolio.usecase.portfolio

import dev.agner.portfolio.usecase.bond.BondService
import dev.agner.portfolio.usecase.bond.model.Bond
import dev.agner.portfolio.usecase.bond.position.BondPositionService
import dev.agner.portfolio.usecase.catalog.CatalogService
import dev.agner.portfolio.usecase.catalog.model.AssetKind
import dev.agner.portfolio.usecase.catalog.model.effectiveAssetClass
import dev.agner.portfolio.usecase.commons.endDate
import dev.agner.portfolio.usecase.commons.mapAsync
import dev.agner.portfolio.usecase.commons.today
import dev.agner.portfolio.usecase.listedasset.PositionService
import dev.agner.portfolio.usecase.listedasset.model.Position
import dev.agner.portfolio.usecase.listedasset.repository.IAttributionRepository
import dev.agner.portfolio.usecase.portfolio.model.Allocation
import dev.agner.portfolio.usecase.portfolio.model.CurrentMonth
import dev.agner.portfolio.usecase.portfolio.model.Targets
import dev.agner.portfolio.usecase.quotes.QuoteService
import dev.agner.portfolio.usecase.quotes.model.isStale
import dev.agner.portfolio.usecase.strategy.model.AttributionLedger
import dev.agner.portfolio.usecase.strategy.model.StrategyKind
import dev.agner.portfolio.usecase.strategy.model.StrategyTicker
import dev.agner.portfolio.usecase.strategy.repository.IStrategyRepository
import dev.agner.portfolio.usecase.tickeralias.TickerAliasResolver
import kotlinx.coroutines.awaitAll
import kotlinx.datetime.LocalDate
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Clock

// Composes the open month's allocation: the effective target chain (the month's Targets and its
// Editions, composed by EffectiveTargetChainService), the listed book (Position × current quote) and
// the RF book (the consolidation engine's latest principal + yield per product). The arithmetic
// itself lives in AllocationCalculator; this class only gathers its inputs.
@Service
class AllocationService(
    private val months: MonthService,
    private val positions: PositionService,
    private val catalog: CatalogService,
    private val quotes: QuoteService,
    private val bonds: BondService,
    private val bondPositions: BondPositionService,
    private val strategies: IStrategyRepository,
    private val attributions: IAttributionRepository,
    private val aliases: TickerAliasResolver,
    private val effectiveChain: EffectiveTargetChainService,
    private val clock: Clock = Clock.systemDefaultZone(),
) {

    // The read is month-free: without an open month it still returns the tree, with `period` absent
    // and Actual only, so the bucket and outside rows stay visible before the ritual starts.
    suspend fun fetchCurrent(): Allocation = compute(months.fetchCurrent(), asOf = null)

    // The as-of read the monthly close uses: you value a month at its last day, not against today's
    // book. Positions replay the ledger through that date, listed holdings take the last close on or
    // before it, and the RF book takes each product's last dated point up to it. The Capital, Floor
    // and Target chain still come from the month being closed, never from the calendar month.
    suspend fun fetchAsOf(current: CurrentMonth): Allocation =
        compute(current, asOf = current.month.period.endDate())

    private suspend fun compute(current: CurrentMonth?, asOf: LocalDate?): Allocation {
        val listed = positionsThrough(asOf).mapAsync { toListedHolding(it, asOf) }.awaitAll()
        // Every RF product is a bond, including the ones a checking account creates on each deposit
        // (BondRepository.save(checkingAccountId, …)). Counting the bonds counts each product once;
        // summing the accounts too would count the account-held bonds a second time.
        val fixedIncome = bonds.fetchAll().mapNotNull { toFixedIncomeHolding(it, asOf) }

        val strategyList = strategies.fetchAll()
        val strategyById = strategyList.associateBy { it.id }
        // The chain names a strategy; the tree links by id. The catalog is the one place that maps
        // the two, so a renamed strategy keeps its link and a deleted one simply has none.
        val strategyIdsByName = strategyList.associate { it.name to it.id }
        // The ledger is keyed by strategy name because that is how the Target chain names its
        // strategies; the id resolves the name and the kind in one read.
        val attributionRows = attributions.fetchAll()
        val canonicalByTicker = aliases.canonicalAll(attributionRows.map { it.ticker })
        val ledger: AttributionLedger = attributionRows
            .mapNotNull { row ->
                strategyById[row.strategyId]?.let { strategy ->
                    StrategyTicker(strategy.name, canonicalByTicker.getValue(row.ticker)) to row.quantity
                }
            }
            // Two stored rows can collapse onto one canonical slice (a rename before the slices were
            // remapped); the ledger sums them instead of dropping one.
            .groupBy { it.first }
            .mapValues { (_, rows) -> rows.sumOf { it.second } }
        val manual = strategyList
            .filter { it.kind == StrategyKind.MANUAL }
            .map { ManualStrategyHolding(it.name, it.assetClass) }
        val period = current?.month?.period
        val capital = current?.month?.capital ?: BigDecimal.ZERO
        // The one seam that derives the month's ticker leaves from its Edition, so the tree, the
        // order plan and the close slice all read the same chain.
        val chain = effectiveChain.compute(
            period = period,
            capital = capital,
            targets = current?.targets ?: EMPTY_TARGETS,
        )

        return AllocationCalculator.compute(
            period = period,
            capital = capital,
            floor = current?.month?.floor ?: BigDecimal.ZERO,
            chain = chain,
            listed = listed,
            fixedIncome = fixedIncome,
            attributions = ledger,
            manualStrategies = manual,
            strategyIds = strategyIdsByName,
        )
    }

    // The custody the read values: the stored projection for today's read, or the ledger replayed
    // through an as-of date for a historical close.
    private suspend fun positionsThrough(asOf: LocalDate?): List<Position> =
        if (asOf == null) positions.fetchAll() else positions.fetchThrough(asOf)

    // A position is valued at the quote for the read's date; a ticker with no close stays unknown
    // (null), never zero. Its class is the catalog's effective class, so a manual classification
    // outranks the BDI-derived one, and its kind lets the calculator drop a right. A right needs no
    // quote read: the tree excludes it, so an unpriced right is never a data-quality finding. A close
    // older than five calendar days relative to the read's date travels with its date and a stale
    // flag — an as-of read is not stale just because the month ended months ago.
    private suspend fun toListedHolding(position: Position, asOf: LocalDate?): ListedHolding {
        val entry = catalog.fetchBy(position.ticker)
        val quote = when {
            entry?.assetKind == AssetKind.RIGHT -> null
            asOf == null -> quotes.latestQuote(position.ticker)
            else -> quotes.latestQuoteOn(position.ticker, asOf)
        }
        return ListedHolding(
            ticker = position.ticker,
            assetClass = entry?.effectiveAssetClass,
            quantity = position.quantity,
            price = quote?.close,
            quoteDate = quote?.date,
            stale = quote?.isStale(asOf ?: LocalDate.today(clock)) ?: false,
            assetKind = entry?.assetKind,
        )
    }

    // A product with no consolidated position yet contributes nothing. An as-of read takes the last
    // dated point on or before the month's end, not the product's latest value.
    private suspend fun toFixedIncomeHolding(bond: Bond, asOf: LocalDate?): FixedIncomeHolding? =
        bondPositions.getByBondId(bond.id)
            .let { series -> if (asOf == null) series.lastOrNull() else series.lastOrNull { it.date <= asOf } }
            ?.let { position -> FixedIncomeHolding(bond.subClass, position.principal + position.yield) }
}

// The chain a month-free read scales: nothing. The calculator still lays out every class and RF
// sub-class so their Actuals show, with no target rung above them.
private val EMPTY_TARGETS = Targets(
    classes = emptyList(),
    strategies = emptyList(),
    subClasses = emptyList(),
)
