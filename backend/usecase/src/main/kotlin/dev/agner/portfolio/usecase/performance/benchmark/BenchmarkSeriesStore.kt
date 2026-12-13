package dev.agner.portfolio.usecase.performance.benchmark

import dev.agner.portfolio.usecase.commons.BusinessTelemetry
import dev.agner.portfolio.usecase.commons.IngestTelemetry
import dev.agner.portfolio.usecase.commons.SourceFetchException
import dev.agner.portfolio.usecase.commons.dayBefore
import dev.agner.portfolio.usecase.commons.nextDay
import dev.agner.portfolio.usecase.commons.today
import dev.agner.portfolio.usecase.performance.gateway.IBenchmarkGateway
import dev.agner.portfolio.usecase.performance.gateway.IBenchmarkSeriesSource
import dev.agner.portfolio.usecase.performance.model.BenchmarkBackfillEntry
import dev.agner.portfolio.usecase.performance.model.BenchmarkBackfillReport
import dev.agner.portfolio.usecase.performance.model.BenchmarkStatus
import dev.agner.portfolio.usecase.performance.model.BenchmarkStatusReport
import dev.agner.portfolio.usecase.performance.repository.IBenchmarkCloseRepository
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Clock

// The benchmark series lives in the database, not at the provider: every read serves the stored
// range and only the windows that are missing (before the first row, after the last, or an internal
// hole) hit the index's ordered chain. A fetch upserts what it found and never deletes; an empty
// provider response leaves the stored rows exactly as they were.
@Service
class BenchmarkSeriesStore(
    private val repository: IBenchmarkCloseRepository,
    sources: List<IBenchmarkSeriesSource>,
    private val telemetry: IngestTelemetry,
    private val clock: Clock,
) : IBenchmarkGateway {

    private val orderedSources = sources.sortedBy { it.order }

    override suspend fun fetchSeries(
        index: BenchmarkIndex,
        from: LocalDate,
        to: LocalDate,
    ): List<BenchmarkObservation> = fillSeries(index, from, to, emitting = false).points
        .entries.sortedBy { it.key }
        .map { BenchmarkObservation(it.key, it.value) }

    // The manual data action: one pass over every index from the requested start to today. It has no
    // scheduler behind it — freshness is the lazy gap-fill above plus this call.
    suspend fun backfill(from: LocalDate): BenchmarkBackfillReport {
        val to = LocalDate.today(clock)
        val runs = BenchmarkIndex.entries.map { index ->
            fillFromChain(index, from, to, emptyMap(), emitting = true)
        }

        recordFailures(runs)
        telemetry.benchmarkRefreshed(BusinessTelemetry.MODE_BACKFILL, runs.sumOf { it.fetched.size })
        return BenchmarkBackfillReport(
            indexes = BenchmarkIndex.entries.zip(runs) { index, filled ->
                BenchmarkBackfillEntry(index = index, from = from, to = to, points = filled.points.size)
            },
        )
    }

    // The data panel's freshness read: one row per index and the moment it last stored a provider
    // point. Null when the index has never been fetched.
    suspend fun status(): BenchmarkStatusReport = BenchmarkStatusReport(
        indexes = BenchmarkIndex.entries.map { index ->
            BenchmarkStatus(index = index, lastFetchedAt = repository.fetchLastFetchedAt(index))
        },
    )

    // The manual "Atualizar benchmarks" action: fill the stored span's holes, then ask every
    // index's chain again for the trailing window even when the stored series already covers it —
    // a re-check must contact a provider, not just replay the cache. It never reaches back past what
    // the series already holds; the one-off backfill seeds that.
    suspend fun refresh(): BenchmarkStatusReport {
        val to = LocalDate.today(clock)
        val runs = BenchmarkIndex.entries.map { index -> fillIndex(index, to) }

        recordFailures(runs)
        telemetry.benchmarkRefreshed(BusinessTelemetry.MODE_REFRESH, runs.sumOf { it.fetched.size })
        return status()
    }

    // One index's explicit pass: fill the stored span's holes, then force the trailing re-check.
    private suspend fun fillIndex(index: BenchmarkIndex, to: LocalDate): Filled {
        val span = repository.fetchEarliest(index)
            ?.let { earliest -> fillSeries(index, earliest, to, emitting = true) }
            ?: Filled.EMPTY
        val trailing = refetch(
            index = index,
            from = to.minus(BenchmarkCadence.LEVEL_BASE_LOOKBACK_DAYS, DateTimeUnit.DAY),
            to = to,
        )
        return span + trailing
    }

    // One record per failing provider source in the run, never one per index or per walk.
    private fun recordFailures(runs: List<Filled>) {
        val failures = runs.fold(emptyMap<String, String>()) { merged, run -> merged + run.failures }
        for ((source, errorType) in failures) {
            telemetry.sourceFailed(source = source, errorType = errorType)
        }
    }

    private suspend fun fillSeries(
        index: BenchmarkIndex,
        from: LocalDate,
        to: LocalDate,
        emitting: Boolean,
    ): Filled {
        if (from > to) return Filled.EMPTY

        val stored = repository.fetch(index, from, to).associate { it.date to it.level }
        return fillFromChain(index, from, to, stored, emitting)
    }

    // The forced pass: the chain is asked for the whole window with no stored points to short-circuit
    // it, and each source fills only what the previous one left missing (the ordered chain's rule).
    private suspend fun refetch(index: BenchmarkIndex, from: LocalDate, to: LocalDate): Filled =
        if (from > to) {
            Filled.EMPTY
        } else {
            fillFromChain(index, from, to, emptyMap(), emitting = true)
        }

    // The ordered chain's one walk: each source fills the windows the previous ones left missing.
    private suspend fun fillFromChain(
        index: BenchmarkIndex,
        from: LocalDate,
        to: LocalDate,
        stored: Map<LocalDate, BigDecimal>,
        emitting: Boolean,
    ): Filled = orderedSources
        .filter { index in it.indexes }
        .fold(Filled(stored, emptySet())) { known, source ->
            known + fill(index, known.points, from, to, source, emitting)
        }

    private suspend fun fill(
        index: BenchmarkIndex,
        known: Map<LocalDate, BigDecimal>,
        from: LocalDate,
        to: LocalDate,
        source: IBenchmarkSeriesSource,
        emitting: Boolean,
    ): Filled {
        val windows = missingWindows(index, known.keys, from, to)
        if (windows.isEmpty()) return Filled(known, emptySet())

        val fetched = try {
            windows.flatMap { window ->
                source.fetchSeries(index, window.from, window.to).filter { it.date in window }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SourceFetchException) {
            // A lazy read falls through to the next source as an empty response would, and stays
            // silent; an explicit run carries the failure to its boundary, which records it once.
            return if (emitting) {
                Filled(known, emptySet(), mapOf(source.source.telemetrySource to e.errorType))
            } else {
                Filled(known, emptySet())
            }
        }
        if (fetched.isEmpty()) return Filled(known, emptySet())

        repository.upsertAll(fetched.map { BenchmarkClose(index, it.date, it.value, source.source) })
        return Filled(known + fetched.associate { it.date to it.value }, fetched.map { it.date }.toSet())
    }

    // The points a provider produced, the dates it served (a run counts a date once across its two
    // walks) and the source failures it met (recorded once per run, not per index or walk).
    private data class Filled(
        val points: Map<LocalDate, BigDecimal>,
        val fetched: Set<LocalDate>,
        val failures: Map<String, String> = emptyMap(),
    ) {
        operator fun plus(other: Filled) = Filled(
            points = points + other.points,
            fetched = fetched + other.fetched,
            failures = failures + other.failures,
        )

        companion object {
            val EMPTY = Filled(emptyMap(), emptySet())
        }
    }

    // A gap is missing only when it exceeds what a healthy series may skip: a weekend plus a holiday
    // for a daily series, the better part of a month for a monthly one. Anything smaller is a normal
    // publication cadence, not a reason to call a provider.
    private fun missingWindows(
        index: BenchmarkIndex,
        dates: Collection<LocalDate>,
        from: LocalDate,
        to: LocalDate,
    ): List<Window> {
        val tolerances = tolerancesFor(index)
        val sorted = dates.filter { it >= from && it <= to }.distinct().sorted()
        if (sorted.isEmpty()) return listOf(Window(from = from, to = to))

        val first = sorted.first()
        val last = sorted.last()
        return buildList {
            if (from.daysUntil(first) > tolerances.leading) add(Window(from = from, to = first.dayBefore()))
            sorted.zipWithNext()
                .filter { (previous, next) -> previous.daysUntil(next) > tolerances.internal }
                .forEach { (previous, next) -> add(Window(from = previous.nextDay(), to = next.dayBefore())) }
            if (last.daysUntil(to) > tolerances.trailing) add(Window(from = last.nextDay(), to = to))
        }
    }

    // The callers ask for ten days before the period so an index level has a base to measure from,
    // so a healthy daily series can lag the request start by that lookback without being a gap. A
    // monthly series is observed once in its own month, so a healthy first point can sit up to the
    // full month behind the request start; an internal step of a month is still one observation, so
    // only a wider gap is a hole.
    private fun tolerancesFor(index: BenchmarkIndex) = when (index.kind) {
        BenchmarkKind.MONTHLY_VARIATION -> Tolerances(
            leading = BenchmarkCadence.MONTHLY_LEADING_TOLERANCE_DAYS,
            trailing = BenchmarkCadence.MONTHLY_TOLERANCE_DAYS,
            internal = BenchmarkCadence.MONTHLY_TOLERANCE_DAYS,
        )

        BenchmarkKind.DAILY_RATE, BenchmarkKind.INDEX_LEVEL -> Tolerances(
            leading = BenchmarkCadence.REQUEST_LEADING_TOLERANCE_DAYS,
            trailing = BenchmarkCadence.DAILY_BOUND_TOLERANCE_DAYS,
            internal = BenchmarkCadence.DAILY_MAX_INTERNAL_GAP_DAYS,
        )
    }

    private data class Tolerances(val leading: Int, val trailing: Int, val internal: Int)

    private data class Window(val from: LocalDate, val to: LocalDate) {
        operator fun contains(date: LocalDate) = date >= from && date <= to
    }
}

// The bounded `source` a failure record carries, distinct from the stored close's source label.
private val BenchmarkSource.telemetrySource: String
    get() = when (this) {
        BenchmarkSource.SGS -> BusinessTelemetry.SOURCE_BACEN_SGS
        BenchmarkSource.BRAPI -> BusinessTelemetry.SOURCE_BRAPI
        BenchmarkSource.YAHOO -> BusinessTelemetry.SOURCE_YAHOO
    }
