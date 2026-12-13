package dev.agner.portfolio.gateway.snapshot

import dev.agner.portfolio.gateway.benchmark.jsonHeaders
import dev.agner.portfolio.gateway.clientWith
import dev.agner.portfolio.usecase.commons.sha256Hex
import dev.agner.portfolio.usecase.configuration.JsonMapper
import dev.agner.portfolio.usecase.snapshot.BrapiSnapshotService
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner.Companion.SYMBOLS_PARAM
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.zip.GZIPInputStream

// The fundamentals contract end to end across the real gateway, the service and the file adapter:
// every core statement must be requested with `mode=history` over the 2009 window and every extended
// one as a `mode=current` snapshot, both batched symbols, all carrying the Pro bearer, and each raw
// response must land in the archive byte for byte under its dataset, checksummed in the manifest.
class FundamentalsArchiveContractTest : StringSpec({

    "pins every fundamentals endpoint's request and the archived bytes against the committed fixtures" {
        val root = Files.createTempDirectory("snapshot-fundamentals")
        try {
            val requests = ConcurrentLinkedQueue<HttpRequestData>()
            val client = clientWith { request ->
                requests += request
                respond(responseFixture(request), HttpStatusCode.OK, jsonHeaders())
            }
            val gateway = BrapiSnapshotGateway(client, HOST, TOKEN)

            val report = runBlocking {
                BrapiSnapshotService(gateway, FileArchiveStore(root), clock = CLOCK).run()
            }

            report.failures.shouldBeEmpty()
            report.succeeded shouldBe true
            val symbols = report.universe.stocks.joinToString(separator = ",")

            val fundamentalsRequests = requests.filter { request ->
                request.url.encodedPath.removePrefix("/") in FUNDAMENTALS_FIXTURES
            }
            val requestsByEndpoint = fundamentalsRequests.associateBy { it.url.encodedPath.removePrefix("/") }
            requestsByEndpoint.keys.sorted() shouldBe FUNDAMENTALS_FIXTURES.keys.sorted()

            for ((path, request) in requestsByEndpoint) {
                request.headers[HttpHeaders.Authorization] shouldBe "Bearer $TOKEN"
                request.url.parameters.names() shouldContainExactlyInAnyOrder expectedParams(path, symbols).keys
                for ((name, value) in expectedParams(path, symbols)) {
                    request.url.parameters[name] shouldBe value
                }
                request.url.parameters[SYMBOLS_PARAM] shouldBe symbols
            }

            val planned = SnapshotPlanner().plan(report.universe, RUN_DATE)
                .filter { it.dataset.startsWith(FUNDAMENTALS_PREFIX) }
            val archived = manifest(root).chunks
                .filter { it.dataset.startsWith(FUNDAMENTALS_PREFIX) }
                .associateBy { it.dataset }
            archived.keys.sorted() shouldBe planned.map { it.dataset }.sorted()

            for (chunk in planned) {
                val entry = archived.getValue(chunk.dataset)
                entry.endpoint shouldBe chunk.endpoint
                entry.params shouldBe chunk.params
                val stored = Files.readAllBytes(root.resolve(entry.path!!))
                entry.sha256 shouldBe sha256Hex(stored)
                gunzip(stored).contentEquals(
                    fixtureFile(FUNDAMENTALS_FIXTURES.getValue(chunk.endpoint)).readBytes(),
                ) shouldBe true
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }
})

private val CLOCK: Clock = Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC)
private val RUN_DATE = LocalDate(2026, 12, 13)

private const val HOST = "https://brapi.dev"
private const val TOKEN = "secret"
private const val FUNDAMENTALS_PREFIX = "fundamentals/"

private val CORE_FIXED_PARAMS: Map<String, String> = mapOf("mode" to "history", "startDate" to "2009-01-01")
private val CURRENT_FIXED_PARAMS: Map<String, String> = mapOf("mode" to "current")

private val FUNDAMENTALS_FIXTURES: Map<String, String> = mapOf(
    "api/v2/stocks/profile" to "fundamentals/profile.json",
    "api/v2/stocks/statistics" to "fundamentals/statistics.json",
    "api/v2/stocks/financial-data" to "fundamentals/financial-data.json",
    "api/v2/stocks/balance-sheet" to "fundamentals/balance-sheet.json",
    "api/v2/stocks/income-statement" to "fundamentals/income-statement.json",
    "api/v2/stocks/cash-flow" to "fundamentals/cash-flow.json",
    "api/v2/stocks/shares" to "fundamentals/shares.json",
    "api/v2/stocks/shareholders" to "fundamentals/shareholders.json",
    "api/v2/stocks/ownership-network" to "fundamentals/ownership-network.json",
    "api/v2/stocks/value-added" to "fundamentals/value-added.json",
    "api/v2/stocks/insider-transactions" to "fundamentals/insider-transactions.json",
    "api/v2/revenue-sources" to "fundamentals/revenue-sources.json",
)

private fun expectedParams(endpoint: String, symbols: String): Map<String, String> =
    (if (endpoint in CORE_ENDPOINTS) CORE_FIXED_PARAMS else CURRENT_FIXED_PARAMS) + (SYMBOLS_PARAM to symbols)

private val CORE_ENDPOINTS: Set<String> = setOf(
    "api/v2/stocks/profile",
    "api/v2/stocks/statistics",
    "api/v2/stocks/financial-data",
    "api/v2/stocks/balance-sheet",
    "api/v2/stocks/income-statement",
    "api/v2/stocks/cash-flow",
)

private fun responseFixture(request: HttpRequestData): ByteArray {
    val path = request.url.encodedPath.removePrefix("/")
    val symbols = request.url.parameters[SYMBOLS_PARAM].orEmpty()
    return when {
        path in FUNDAMENTALS_FIXTURES -> fixtureFile(FUNDAMENTALS_FIXTURES.getValue(path)).readBytes()
        path == "api/quote/list" -> fixtureFile("quote-list.json").readBytes()
        path == "api/v2/stocks/quote" -> fixtureFile("stocks-quote.json").readBytes()
        path == "api/v2/stocks/historical" && "^BVSP" in symbols ->
            fixtureFile("index-historical.json").readBytes()
        path == "api/v2/stocks/historical" -> fixtureFile("stocks-historical.json").readBytes()
        path == "api/v2/indexes/composition" -> fixtureFile("index-composition.json").readBytes()
        path == "api/v2/stocks/dividends" -> fixtureFile("stock-dividends.json").readBytes()
        path == "api/v2/tickers/renames" -> fixtureFile("ticker-renames.json").readBytes()
        path == "api/v2/fii/list" -> """{"fiis":[],"pagination":{"hasNextPage":false}}""".toByteArray()
        path == "api/v2/treasury/list" -> """{"results":[],"pagination":{"hasNextPage":false}}""".toByteArray()
        path == "api/v2/funds/screener" -> fixtureFile("funds-screener-empty.json").readBytes()
        else -> error("no fixture for $path")
    }
}

private fun fixtureFile(path: String): File = File(
    System.getProperty("contractsDir")
        ?: error("contractsDir system property is not set; see backend/build.gradle.kts"),
).resolve("brapi").resolve(path)

private fun manifest(root: Path): ArchiveManifest =
    JsonMapper.mapper.readValue(root.resolve("manifest.json").toFile(), ArchiveManifest::class.java)

private fun gunzip(bytes: ByteArray): ByteArray = GZIPInputStream(bytes.inputStream()).use { it.readBytes() }
