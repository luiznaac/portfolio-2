package dev.agner.portfolio.usecase.snapshot

import dev.agner.portfolio.usecase.snapshot.archive.IArchiveStore
import dev.agner.portfolio.usecase.snapshot.gateway.IBrapiSnapshotSource
import dev.agner.portfolio.usecase.snapshot.gateway.SnapshotPayload
import dev.agner.portfolio.usecase.snapshot.model.SnapshotChunk
import dev.agner.portfolio.usecase.snapshot.model.SnapshotDiscovery
import dev.agner.portfolio.usecase.snapshot.model.SnapshotFund
import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

class BrapiSnapshotServiceTest : StringSpec({

    "archives every planned chunk and reports the totals" {
        val universe = universe(stockCount = 21)
        val planned = SnapshotPlanner().plan(universe, RUN_DATE)
        val source = FakeSource(universe) { _, _, _ -> byteArrayOf(1, 2, 3) }
        val store = FakeStore()

        val report = runBlocking { service(source, store).run() }

        report.chunksPlanned shouldBe planned.size
        report.chunksFetched shouldBe planned.size
        report.chunksSkipped shouldBe 0
        report.chunksFailed shouldBe 0
        report.bytes shouldBe planned.size * 3L
        report.succeeded shouldBe true
        store.savedKeys shouldHaveSize planned.size
    }

    "windows the market-history chunks at the injected run date" {
        val universe = universe(stockCount = 1)
        val source = FakeSource(universe) { _, _, _ -> byteArrayOf(1) }
        val store = FakeStore()

        runBlocking { service(source, store).run() }

        val prices = store.savedChunks.values.filter { it.dataset == "stock-prices" }.single()
        prices.params["startDate"] shouldBe "2018-01-01"
        prices.params["endDate"] shouldBe "2026-12-13"
        val renames = store.savedChunks.values.filter { it.dataset == "ticker-renames" }.single()
        renames.params["startDate"] shouldBe "2018-01-01"
        renames.params["endDate"] shouldBe "2026-12-13"
    }

    "resumes by skipping chunks a prior run completed and fetching nothing for them" {
        val universe = universe(stockCount = 21)
        val planned = SnapshotPlanner().plan(universe, RUN_DATE)
        val source = FakeSource(universe) { _, _, _ -> byteArrayOf(1) }
        val store = FakeStore(preComplete = planned.take(2).map { it.key }.toSet())

        val report = runBlocking { service(source, store).run() }

        report.chunksSkipped shouldBe 2
        report.chunksFetched shouldBe planned.size - 2
        source.calls.size shouldBe planned.size - 2
    }

    "retries a transient failure up to the budget then succeeds" {
        val universe = singleChunkUniverse()
        val planned = SnapshotPlanner().plan(universe, RUN_DATE)
        val delays = mutableListOf<Long>()
        val source = FakeSource(universe) { attempt, endpoint, _ ->
            if (endpoint == STOCK_LIST_ENDPOINT && attempt < 3) throw SnapshotFetchException("boom", status = 503)
            byteArrayOf(7)
        }

        val report = runBlocking {
            service(source, FakeStore(), maxAttempts = 3, sleeper = { delays += it }).run()
        }

        report.chunksFetched shouldBe planned.size
        source.attempts(STOCK_LIST_ENDPOINT) shouldBe 3
        delays shouldBe listOf(500L, 1_000L)
    }

    "honours the Retry-After header on a 429" {
        val universe = singleChunkUniverse()
        val delays = mutableListOf<Long>()
        val source = FakeSource(universe) { attempt, endpoint, _ ->
            if (endpoint == STOCK_LIST_ENDPOINT && attempt == 1) {
                throw SnapshotFetchException("slow down", status = 429, retryAfterSeconds = 2)
            }
            byteArrayOf(7)
        }

        runBlocking {
            service(source, FakeStore(), maxAttempts = 3, sleeper = { delays += it }).run()
        }

        delays shouldBe listOf(2_000L)
    }

    "retries a transient discovery failure before planning" {
        val universe = singleChunkUniverse()
        val planned = SnapshotPlanner().plan(universe, RUN_DATE)
        val delays = mutableListOf<Long>()
        val source = FakeSource(universe, discoverFailures = 1) { _, _, _ -> byteArrayOf(1) }

        val report = runBlocking {
            service(source, FakeStore(), maxAttempts = 3, sleeper = { delays += it }).run()
        }

        source.discoverCalls.get() shouldBe 2
        delays shouldBe listOf(1_000L)
        report.chunksFetched shouldBe planned.size
    }

    "records a chunk that keeps failing after the budget and reports an unclean run" {
        val universe = singleChunkUniverse()
        val source = FakeSource(universe) { _, endpoint, _ ->
            if (endpoint == STOCK_LIST_ENDPOINT) throw SnapshotFetchException("down", status = 503)
            byteArrayOf(1)
        }
        val store = FakeStore()

        val report = runBlocking { service(source, store, maxAttempts = 3).run() }

        report.chunksFailed shouldBe 1
        report.succeeded shouldBe false
        source.attempts(STOCK_LIST_ENDPOINT) shouldBe 3
        store.failures.keys shouldHaveSize 1
        report.failures.single().dataset shouldBe SnapshotPlanner.STOCK_LIST_DATASET
    }

    "does not retry a non-retryable auth rejection" {
        val universe = singleChunkUniverse()
        val delays = mutableListOf<Long>()
        val source = FakeSource(universe) { _, endpoint, _ ->
            if (endpoint == STOCK_LIST_ENDPOINT) throw SnapshotFetchException("forbidden", status = 403)
            byteArrayOf(1)
        }

        val report = runBlocking {
            service(source, FakeStore(), maxAttempts = 4, sleeper = { delays += it }).run()
        }

        source.attempts(STOCK_LIST_ENDPOINT) shouldBe 1
        delays.shouldBeEmpty()
        report.chunksFailed shouldBe 1
    }

    "reports an uncovered fund without failing the run" {
        val universe = universe(stockCount = 2).copy(
            funds = listOf(
                SnapshotFund.Resolved(cnpj = "22.963.439/0001-52", name = "Trend Ouro"),
                SnapshotFund.Unresolved(cnpj = "33.755.733/0001-95"),
            ),
        )
        val source = FakeSource(universe) { _, _, _ -> byteArrayOf(1) }

        val report = runBlocking { service(source, FakeStore()).run() }

        report.universe.uncoveredFunds.single().cnpj shouldBe "33.755.733/0001-95"
        report.succeeded shouldBe true
    }

    "keeps at most the configured number of fetches in flight" {
        val universe = universe(stockCount = 80)
        val source = FakeSource(universe, delayMillis = 5) { _, _, _ -> byteArrayOf(1) }

        runBlocking { service(source, FakeStore(), concurrency = 2).run() }

        source.maxConcurrent shouldNotBe 0
        (source.maxConcurrent <= 2) shouldBe true
    }

    "serialises fetches when the concurrency is one" {
        val universe = universe(stockCount = 80)
        val source = FakeSource(universe, delayMillis = 5) { _, _, _ -> byteArrayOf(1) }

        runBlocking { service(source, FakeStore(), concurrency = 1).run() }

        source.maxConcurrent shouldBe 1
    }
})

private const val STOCK_LIST_ENDPOINT = SnapshotPlanner.STOCK_LIST_ENDPOINT
private val RUN_DATE = LocalDate(2026, 12, 13)
private val FIXED_CLOCK: Clock = Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC)

private fun service(
    source: IBrapiSnapshotSource,
    store: IArchiveStore,
    maxAttempts: Int = 4,
    concurrency: Int = 4,
    sleeper: suspend (Long) -> Unit = { delay(it) },
) = BrapiSnapshotService(
    source = source,
    store = store,
    concurrency = concurrency,
    maxAttempts = maxAttempts,
    sleeper = sleeper,
    clock = FIXED_CLOCK,
)

private fun universe(stockCount: Int) = SnapshotUniverse(
    stocks = (1..stockCount).map { "S$it" },
    fiis = emptyList(),
    indexes = SnapshotDiscovery.DEFAULT_INDEXES,
    funds = emptyList(),
)

// A minimal universe (no stocks, FIIs, funds or treasury): the plan is the stock list, the renames
// chunk and the two index chunks, so a retry test can target one endpoint's retries.
private fun singleChunkUniverse() = universe(stockCount = 0)

private class FakeSource(
    private val universe: SnapshotUniverse,
    private val delayMillis: Long = 0,
    private val discoverFailures: Int = 0,
    private val responder: (attempt: Int, endpoint: String, params: Map<String, String>) -> ByteArray,
) : IBrapiSnapshotSource {

    private val attemptCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val active = AtomicInteger()
    val calls = ConcurrentLinkedQueue<Pair<String, Map<String, String>>>()
    val discoverCalls = AtomicInteger()

    @Volatile
    var maxConcurrent = 0

    override suspend fun discover(): SnapshotUniverse {
        if (discoverCalls.incrementAndGet() <= discoverFailures) {
            throw SnapshotFetchException("discovery throttled", status = 429, retryAfterSeconds = 1)
        }
        return universe
    }

    override suspend fun fetchRaw(endpoint: String, params: Map<String, String>): SnapshotPayload {
        val key = "$endpoint|${params.toSortedMap()}"
        val attempt = attemptCounts.getOrPut(key) { AtomicInteger() }.incrementAndGet()
        calls += endpoint to params
        maxConcurrent = maxOf(maxConcurrent, active.incrementAndGet())
        try {
            if (delayMillis > 0) delay(delayMillis)
            return SnapshotPayload(status = 200, bytes = responder(attempt, endpoint, params))
        } finally {
            active.decrementAndGet()
        }
    }

    fun attempts(endpoint: String): Int = attemptCounts
        .filterKeys { it.startsWith("$endpoint|") }
        .values
        .sumOf { it.get() }
}

private class FakeStore(preComplete: Set<String> = emptySet()) : IArchiveStore {

    private val complete = ConcurrentHashMap.newKeySet<String>().apply { addAll(preComplete) }
    private val saved = ConcurrentHashMap<String, ByteArray>()
    val savedChunks = ConcurrentHashMap<String, SnapshotChunk>()
    val failures = ConcurrentHashMap<String, String>()

    val savedKeys: Set<String> get() = saved.keys

    override suspend fun isComplete(chunk: SnapshotChunk): Boolean = chunk.key in complete

    override suspend fun save(chunk: SnapshotChunk, bytes: ByteArray) {
        saved[chunk.key] = bytes
        savedChunks[chunk.key] = chunk
        complete += chunk.key
    }

    override suspend fun recordFailure(chunk: SnapshotChunk, reason: String) {
        failures[chunk.key] = reason
    }
}
