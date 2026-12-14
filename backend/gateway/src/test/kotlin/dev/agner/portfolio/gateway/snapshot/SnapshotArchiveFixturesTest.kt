package dev.agner.portfolio.gateway.snapshot

import dev.agner.portfolio.usecase.commons.sha256Hex
import dev.agner.portfolio.usecase.configuration.JsonMapper
import dev.agner.portfolio.usecase.snapshot.BrapiSnapshotService
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner
import dev.agner.portfolio.usecase.snapshot.gateway.IBrapiSnapshotSource
import dev.agner.portfolio.usecase.snapshot.gateway.SnapshotPayload
import dev.agner.portfolio.usecase.snapshot.model.SnapshotDiscovery
import dev.agner.portfolio.usecase.snapshot.model.SnapshotFund
import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPInputStream

// The archive's raw-bytes contract end to end: the planned index, FII analytics, funds and Tesouro
// Direto chunks land as gzipped copies of the committed fixtures, each manifest entry's sha256
// matches the stored gzip, and a fund the screener did not cover leaves no file behind.
class SnapshotArchiveFixturesTest : StringSpec({

    "stores each planned funds and Tesouro Direto chunk as the committed fixture" {
        val root = Files.createTempDirectory("snapshot-fixtures")
        try {
            val universe = SnapshotUniverse(
                stocks = listOf("PETR4"),
                fiis = listOf("MXRF11"),
                indexes = SnapshotDiscovery.DEFAULT_INDEXES,
                funds = listOf(
                    SnapshotFund.Resolved(cnpj = "22.963.439/0001-52", name = "Trend Ouro"),
                    SnapshotFund.Unresolved(cnpj = "33.755.733/0001-95"),
                ),
                treasurySymbols = listOf("tesouro-selic-01032031"),
            )

            val source = FixtureSource(universe)
            val report = runBlocking { BrapiSnapshotService(source, FileArchiveStore(root)).run() }

            report.succeeded shouldBe true
            report.chunksFailed shouldBe 0

            val manifest = JsonMapper.mapper.readValue(
                root.resolve("manifest.json").toFile(),
                ArchiveManifest::class.java,
            )
            manifest.chunks shouldHaveSize report.chunksPlanned
            manifest.chunks.all { it.status == ArchiveStatus.OK } shouldBe true

            val datasets = manifest.chunks.map { it.dataset }
            datasets shouldContain SnapshotPlanner.INDEX_PRICES_DATASET
            datasets shouldContain SnapshotPlanner.INDEX_COMPOSITION_DATASET

            manifest.chunks.forEach { entry ->
                val stored = Files.readAllBytes(root.resolve(entry.path!!))
                val expected = fixtureFor(entry.endpoint, entry.params)
                sha256Hex(stored) shouldBe entry.sha256
                GZIPInputStream(stored.inputStream()).use { it.readBytes() }.contentEquals(expected) shouldBe true
            }

            val fundParams = manifest.chunks.flatMap { it.params.values }
            fundParams.any { "33755733000195" in it } shouldBe false
        } finally {
            root.toFile().deleteRecursively()
        }
    }
})

// One fixture per endpoint: the index, FII analytics, funds and Tesouro Direto endpoints under review,
// plus the walking-skeleton, market-history and fundamentals endpoints the same run also plans.
private val fixtures: Map<String, ByteArray> = mapOf(
    "api/quote/list" to fixtureBytes("brapi/quote-list.json"),
    "api/v2/stocks/quote" to fixtureBytes("brapi/stocks-quote.json"),
    "api/v2/stocks/historical" to fixtureBytes("brapi/stocks-historical.json"),
    "api/v2/indexes/composition" to fixtureBytes("brapi/index-composition.json"),
    "api/v2/fii/historical" to fixtureBytes("brapi/fii-historical.json"),
    "api/v2/stocks/dividends" to fixtureBytes("brapi/stock-dividends.json"),
    "api/v2/fii/dividends" to fixtureBytes("brapi/fii-dividends.json"),
    "api/v2/fii/indicators" to fixtureBytes("brapi/fii-indicators.json"),
    "api/v2/fii/indicators/history" to fixtureBytes("brapi/fii-indicator-history.json"),
    "api/v2/fii/properties" to fixtureBytes("brapi/fii-properties.json"),
    "api/v2/tickers/renames" to fixtureBytes("brapi/ticker-renames.json"),
    "api/v2/stocks/profile" to fixtureBytes("brapi/fundamentals/profile.json"),
    "api/v2/stocks/statistics" to fixtureBytes("brapi/fundamentals/statistics.json"),
    "api/v2/stocks/financial-data" to fixtureBytes("brapi/fundamentals/financial-data.json"),
    "api/v2/stocks/balance-sheet" to fixtureBytes("brapi/fundamentals/balance-sheet.json"),
    "api/v2/stocks/income-statement" to fixtureBytes("brapi/fundamentals/income-statement.json"),
    "api/v2/stocks/cash-flow" to fixtureBytes("brapi/fundamentals/cash-flow.json"),
    "api/v2/stocks/shares" to fixtureBytes("brapi/fundamentals/shares.json"),
    "api/v2/stocks/shareholders" to fixtureBytes("brapi/fundamentals/shareholders.json"),
    "api/v2/stocks/ownership-network" to fixtureBytes("brapi/fundamentals/ownership-network.json"),
    "api/v2/stocks/value-added" to fixtureBytes("brapi/fundamentals/value-added.json"),
    "api/v2/stocks/insider-transactions" to fixtureBytes("brapi/fundamentals/insider-transactions.json"),
    "api/v2/revenue-sources" to fixtureBytes("brapi/fundamentals/revenue-sources.json"),
    "api/v2/treasury/list" to fixtureBytes("brapi/treasury-list.json"),
    "api/v2/treasury/indicators" to fixtureBytes("brapi/treasury-indicators.json"),
    "api/v2/treasury/indicators/history" to fixtureBytes("brapi/treasury-history.json"),
    "api/v2/funds/profile" to fixtureBytes("brapi/funds-profile.json"),
    "api/v2/funds/indicators" to fixtureBytes("brapi/funds-indicators.json"),
    "api/v2/funds/nav/history" to fixtureBytes("brapi/funds-nav-history.json"),
    "api/v2/funds/portfolio" to fixtureBytes("brapi/funds-portfolio.json"),
    "api/v2/funds/holdings" to fixtureBytes("brapi/funds-holdings.json"),
    "api/v2/funds/exposure" to fixtureBytes("brapi/funds-exposure.json"),
)

private class FixtureSource(private val universe: SnapshotUniverse) : IBrapiSnapshotSource {

    override suspend fun discover(): SnapshotUniverse = universe

    override suspend fun fetchRaw(endpoint: String, params: Map<String, String>): SnapshotPayload =
        SnapshotPayload(status = 200, bytes = fixtureFor(endpoint, params))
}

// The stock history endpoint serves both the stock-price and the index-price chunks, so the fixture
// is chosen by the requested symbols; every other endpoint maps to its one fixture.
private fun fixtureFor(endpoint: String, params: Map<String, String>): ByteArray = when {
    endpoint == "api/v2/stocks/historical" && params["symbols"].orEmpty().contains("^BVSP") ->
        fixtureBytes("brapi/index-historical.json")

    else -> fixtures.getValue(endpoint)
}

private fun fixtureBytes(path: String): ByteArray = File(
    System.getProperty("contractsDir")
        ?: error("contractsDir system property is not set; see backend/build.gradle.kts"),
).resolve(path).readBytes()
