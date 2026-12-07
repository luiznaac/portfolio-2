package dev.agner.portfolio.usecase.portfolio

import dev.agner.portfolio.usecase.catalog.model.AssetClass
import dev.agner.portfolio.usecase.commons.endDate
import dev.agner.portfolio.usecase.commons.nextMonth
import dev.agner.portfolio.usecase.commons.today
import dev.agner.portfolio.usecase.listedasset.repository.ITradeRepository
import dev.agner.portfolio.usecase.portfolio.model.CurrentMonth
import dev.agner.portfolio.usecase.portfolio.model.Month
import dev.agner.portfolio.usecase.portfolio.model.MonthCreation
import dev.agner.portfolio.usecase.portfolio.model.MonthPeriodRange
import dev.agner.portfolio.usecase.portfolio.model.MonthStatus
import dev.agner.portfolio.usecase.portfolio.model.MonthUpdate
import dev.agner.portfolio.usecase.portfolio.model.Targets
import dev.agner.portfolio.usecase.portfolio.model.TargetsWrite
import dev.agner.portfolio.usecase.portfolio.repository.IMonthRepository
import dev.agner.portfolio.usecase.portfolio.repository.ITargetRepository
import dev.agner.portfolio.usecase.strategy.model.Strategy
import dev.agner.portfolio.usecase.strategy.model.StrategyKind
import dev.agner.portfolio.usecase.strategy.repository.IStrategyRepository
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.yearMonth
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Clock

@Service
class MonthService(
    private val monthRepository: IMonthRepository,
    private val targetRepository: ITargetRepository,
    private val trades: ITradeRepository,
    private val strategies: IStrategyRepository,
    private val targetsCatalog: TargetsCatalog,
    private val clock: Clock,
) {

    // Null when no month is open — the edge maps that to the 404 that GET /month/current promises.
    suspend fun fetchCurrent(): CurrentMonth? = monthRepository.fetchOpen()?.let { view(it) }

    // The as-of date the plan values a month at: its last day when the period is before the server's
    // calendar month, null when it is the live month (whose as-of reads degenerate to today's). It is
    // the plan's single source of "historical vs live", the same keyed convention AllocationService
    // uses. The close is not gated on it: a close is always valued at month-end, live or historical.
    fun asOfDate(month: Month): LocalDate? =
        if (month.period < LocalDate.today(clock).yearMonth) month.period.endDate() else null

    // The window a month may be planned in, derived from the ledger, the existing months and the
    // server clock in one read. The opener, the opener's validation and the tax period picker all
    // read this same rule. `openMin` is the month after the latest close — the ritual advances one
    // month per close — so the opener and `open` share one lower bound.
    suspend fun fetchPeriodRange(): MonthPeriodRange = periodWindow().range

    // The window plus its closed frontier, from one read: `fetchPeriodRange` exposes the range, the
    // close ordering reads the same frontier, so the open and close bounds can never drift.
    private suspend fun periodWindow(): PeriodWindow {
        val current = LocalDate.today(clock).yearMonth
        val months = monthRepository.fetchAll()
        val periods = months.map { it.period }
        val executionRange = trades.fetchExecutionDateRange()
        val earliestTrade = executionRange?.first?.yearMonth
        val latestTrade = executionRange?.last?.yearMonth
        val max = maxOf(current, periods.maxOrNull() ?: current)
        val min = minOf(earliestTrade ?: max, periods.minOrNull() ?: max, max)
        val lastClosed = months.filter { it.status == MonthStatus.CLOSED }.maxOfOrNull { it.period }
        val nextRitual = lastClosed?.nextMonth()
        val openMin = nextRitual ?: min
        val default = if (nextRitual != null) {
            nextRitual.coerceAtMost(max)
        } else {
            (latestTrade ?: max).coerceIn(min, max)
        }
        val range = MonthPeriodRange(min = min, max = max, default = default, openMin = openMin)
        return PeriodWindow(range = range, lastClosed = lastClosed)
    }

    // Opening returns the new month with its — still empty — target chain. A period that already has
    // a month is refused, and so is one outside the window or before the month after the last close.
    // A past OPEN month is never discarded: the owner must close it first. Once the live calendar
    // month is open the ritual is one-way, so a backdated month is refused too.
    suspend fun open(creation: MonthCreation): CurrentMonth {
        if (monthRepository.fetchByPeriod(creation.period) != null) {
            throw MonthPeriodTakenException(creation.period)
        }
        val range = fetchPeriodRange()
        if (!range.contains(creation.period)) {
            throw MonthPeriodOutsideWindowException(period = creation.period, range = range)
        }
        if (creation.period < range.openMin) {
            throw MonthOpenBeforeLastCloseException(period = creation.period, openMin = range.openMin)
        }

        val open = monthRepository.fetchOpen()
        val current = LocalDate.today(clock).yearMonth
        if (open != null) {
            if (open.period < current) throw MonthStillOpenException(open.period)
            if (creation.period < current) {
                throw MonthBackdatedWhileLiveException(period = creation.period, livePeriod = open.period)
            }
        }
        return view(monthRepository.open(creation))
    }

    // A close freezes an immutable Snapshot valued as of the month's end. A past month inside the
    // window may close; a future month, one outside the window, or one at/before the latest closed
    // month is refused before any write. Months close in order so the Snapshot era stays gapless.
    suspend fun requireClosable(month: Month) {
        val current = LocalDate.today(clock).yearMonth
        if (month.period > current) throw MonthCloseFutureException(month.period)
        val window = periodWindow()
        if (!window.range.contains(month.period)) {
            throw MonthPeriodOutsideWindowException(period = month.period, range = window.range)
        }
        val lastClosed = window.lastClosed
        if (lastClosed != null && month.period <= lastClosed) {
            throw MonthCloseOutOfOrderException(period = month.period, lastClosed = lastClosed)
        }
    }

    suspend fun updateCurrent(update: MonthUpdate): CurrentMonth? =
        monthRepository.updateCurrent(update)?.let { view(it) }

    // Locks the open month and returns it; null when it is not open (or already closed).
    suspend fun close(id: Int): Month? = monthRepository.close(id)

    suspend fun fetchClosed(): List<Month> = monthRepository.fetchClosed()

    // The synthesized read: every registered REPORT_DRIVEN strategy merged with the stored shares.
    suspend fun fetchCurrentTargets(): Targets? =
        monthRepository.fetchOpen()?.let { targetsCatalog.synthesize(targetRepository.fetchByMonth(it.id)) }

    // Null when no month is open. Validates every strategy id against the report catalog, rejects a
    // class whose shares over-plan it, replaces the chain and returns the refreshed current month.
    // Ticker weights are not part of the month's Targets — they are derived from the month's Edition.
    suspend fun replaceCurrentTargets(targets: TargetsWrite): CurrentMonth? =
        monthRepository.fetchOpen()?.let { month ->
            val reportById = resolveReportStrategies(targets)
            targets.rejectOverplannedClasses(reportById)
            targetRepository.replaceAll(month.id, targets)
            view(month)
        }

    private suspend fun resolveReportStrategies(targets: TargetsWrite): Map<Int, Strategy> {
        val catalog = strategies.fetchAll().associateBy { it.id }
        return targets.strategies.associate { row ->
            val strategy = catalog[row.strategyId]
                ?.takeIf { it.kind == StrategyKind.REPORT_DRIVEN && it.assetClass != AssetClass.RENDA_FIXA }
                ?: throw InvalidStrategyTargetException(row.strategyId)
            row.strategyId to strategy
        }
    }

    private suspend fun view(month: Month) =
        CurrentMonth(month, targetsCatalog.synthesize(targetRepository.fetchByMonth(month.id)))
}

// The period window and the latest closed month it was derived from — one value, one read.
private data class PeriodWindow(
    val range: MonthPeriodRange,
    val lastClosed: YearMonth?,
)

private val STRATEGY_SHARE_LIMIT = BigDecimal("100")

// Strategy Targets are shares of their class. A class may be targeted in full — 100 leaves the
// bucket's custody as the shortfall the plan offers to transfer — but never above it. Class Targets
// are not checked here; ticker weights come from the Edition, not a month Target.
private fun TargetsWrite.rejectOverplannedClasses(reportById: Map<Int, Strategy>) {
    val sharesByClass = strategies.groupBy { reportById.getValue(it.strategyId).assetClass }
        .mapValues { (_, rows) -> rows.sumOf { it.percentage } }
    for ((assetClass, percentage) in sharesByClass) {
        if (percentage > STRATEGY_SHARE_LIMIT) throw StrategyTargetsExceedClassException(assetClass, percentage)
    }
}
