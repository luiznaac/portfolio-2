package dev.agner.portfolio.usecase.snapshot

import dev.agner.portfolio.usecase.commons.today
import dev.agner.portfolio.usecase.snapshot.archive.IArchiveStore
import dev.agner.portfolio.usecase.snapshot.gateway.IBrapiSnapshotSource
import dev.agner.portfolio.usecase.snapshot.model.SnapshotChunk
import dev.agner.portfolio.usecase.snapshot.model.SnapshotFailure
import dev.agner.portfolio.usecase.snapshot.model.SnapshotReport
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.datetime.LocalDate
import java.time.Clock
import kotlin.time.TimeSource

// The snapshot orchestrator: it discovers the universe, plans the chunks, then fetches and stores
// each one with bounded concurrency. A chunk a prior run completed is skipped; a transient failure
// is retried up to the budget (honouring `Retry-After` on a 429); a chunk still failed is recorded
// in the manifest and makes the report unclean, so the process exits non-zero. It depends only on
// the source and archive ports — never Exposed or the ledger.
class BrapiSnapshotService(
    private val source: IBrapiSnapshotSource,
    private val store: IArchiveStore,
    private val planner: SnapshotPlanner = SnapshotPlanner(),
    private val concurrency: Int = DEFAULT_CONCURRENCY,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val clock: Clock = Clock.systemUTC(),
) {

    suspend fun run(): SnapshotReport {
        val mark = TimeSource.Monotonic.markNow()
        val universe = retry { source.discover() }
        val chunks = planner.plan(universe, LocalDate.today(clock))
        val outcomes = processAll(chunks)
        val fetched = outcomes.filterIsInstance<ChunkOutcome.Fetched>()

        return SnapshotReport(
            universe = universe,
            chunksPlanned = chunks.size,
            chunksFetched = fetched.size,
            chunksSkipped = outcomes.count { it is ChunkOutcome.Skipped },
            chunksFailed = outcomes.count { it is ChunkOutcome.Failed },
            bytes = fetched.sumOf { it.bytes },
            durationMillis = mark.elapsedNow().inWholeMilliseconds,
            failures = outcomes.filterIsInstance<ChunkOutcome.Failed>().map { it.failure },
        )
    }

    private suspend fun processAll(chunks: List<SnapshotChunk>): List<ChunkOutcome> = coroutineScope {
        val gate = Semaphore(concurrency)
        chunks
            .map { chunk -> async { gate.withPermit { process(chunk) } } }
            .awaitAll()
    }

    private suspend fun process(chunk: SnapshotChunk): ChunkOutcome {
        if (store.isComplete(chunk)) return ChunkOutcome.Skipped

        return try {
            val payload = retry { source.fetchRaw(chunk.endpoint, chunk.params) }
            store.save(chunk, payload.bytes)
            ChunkOutcome.Fetched(payload.bytes.size.toLong())
        } catch (e: SnapshotFetchException) {
            store.recordFailure(chunk, e.reason)
            ChunkOutcome.Failed(SnapshotFailure(chunk.dataset, chunk.endpoint, chunk.params, e.reason))
        }
    }

    // A bound retry shared by discovery and each chunk: a transport error, a 429 or a 5xx is retried
    // up to the budget, sleeping for `Retry-After` when brapi sent one; anything else fails at once.
    private suspend fun <T> retry(block: suspend () -> T): T {
        var attempt = 1
        while (true) {
            try {
                return block()
            } catch (e: SnapshotFetchException) {
                if (!e.retryable || attempt >= maxAttempts) throw e
                sleeper(e.retryAfterSeconds?.times(MILLIS_PER_SECOND) ?: backoffMillis(attempt))
                attempt++
            }
        }
    }

    private fun backoffMillis(attempt: Int): Long = BASE_BACKOFF_MILLIS shl (attempt - 1)

    private sealed interface ChunkOutcome {
        data object Skipped : ChunkOutcome

        data class Fetched(val bytes: Long) : ChunkOutcome

        data class Failed(val failure: SnapshotFailure) : ChunkOutcome
    }

    companion object {
        const val DEFAULT_CONCURRENCY = 4
        const val DEFAULT_MAX_ATTEMPTS = 4

        private const val BASE_BACKOFF_MILLIS = 500L
        private const val MILLIS_PER_SECOND = 1_000L
    }
}
