package dev.agner.portfolio.gateway.snapshot

import dev.agner.portfolio.usecase.configuration.JsonMapper
import dev.agner.portfolio.usecase.snapshot.BrapiSnapshotService
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner
import dev.agner.portfolio.usecase.snapshot.gateway.IBrapiSnapshotSource
import dev.agner.portfolio.usecase.snapshot.gateway.SnapshotPayload
import dev.agner.portfolio.usecase.snapshot.model.SnapshotDiscovery
import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

// The resume contract end to end across the service and the real file adapter: a second run against
// the same `--out` skips every chunk the first run stored and issues no fetch at all.
class SnapshotArchiveResumeTest : StringSpec({

    "re-running against the same archive skips every complete chunk and fetches nothing" {
        val root = Files.createTempDirectory("snapshot-resume")
        try {
            val universe = SnapshotUniverse(
                stocks = listOf("PETR4", "VALE3"),
                fiis = emptyList(),
                indexes = SnapshotDiscovery.DEFAULT_INDEXES,
                funds = emptyList(),
            )

            val planned = SnapshotPlanner().plan(universe, RUN_DATE)

            val firstSource = CountingSource(universe)
            val first = runBlocking { BrapiSnapshotService(firstSource, FileArchiveStore(root), clock = CLOCK).run() }

            first.chunksPlanned shouldBe planned.size
            first.chunksFetched shouldBe planned.size
            first.chunksSkipped shouldBe 0
            firstSource.calls.get() shouldBe planned.size

            val secondSource = CountingSource(universe)
            val second = runBlocking { BrapiSnapshotService(secondSource, FileArchiveStore(root), clock = CLOCK).run() }

            second.chunksSkipped shouldBe planned.size
            second.chunksFetched shouldBe 0
            secondSource.calls.get() shouldBe 0
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    "archives the FII analytics datasets and resumes them from the manifest" {
        val root = Files.createTempDirectory("snapshot-fii-resume")
        try {
            val universe = SnapshotUniverse(
                stocks = emptyList(),
                fiis = listOf("HGLG11", "MXRF11"),
                indexes = SnapshotDiscovery.DEFAULT_INDEXES,
                funds = emptyList(),
            )

            val firstSource = CountingSource(universe)
            val first = runBlocking { BrapiSnapshotService(firstSource, FileArchiveStore(root), clock = CLOCK).run() }

            first.chunksPlanned shouldBe 10
            first.chunksFetched shouldBe 10
            first.chunksSkipped shouldBe 0
            firstSource.calls.get() shouldBe 10

            val manifest = manifest(root)
            manifest.chunks.map { it.dataset } shouldContainAll
                listOf("fii-indicators", "fii-indicator-history", "fii-properties")
            manifest.chunks.all { it.status == ArchiveStatus.OK } shouldBe true

            val secondSource = CountingSource(universe)
            val second = runBlocking { BrapiSnapshotService(secondSource, FileArchiveStore(root), clock = CLOCK).run() }

            second.chunksSkipped shouldBe 10
            second.chunksFetched shouldBe 0
            secondSource.calls.get() shouldBe 0
        } finally {
            root.toFile().deleteRecursively()
        }
    }
})

private val CLOCK: Clock = Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC)
private val RUN_DATE = LocalDate(2026, 12, 13)

private fun manifest(root: Path): ArchiveManifest =
    JsonMapper.mapper.readValue(root.resolve("manifest.json").toFile(), ArchiveManifest::class.java)

private class CountingSource(private val universe: SnapshotUniverse) : IBrapiSnapshotSource {

    val calls = AtomicInteger()

    override suspend fun discover(): SnapshotUniverse = universe

    override suspend fun fetchRaw(endpoint: String, params: Map<String, String>): SnapshotPayload {
        calls.incrementAndGet()
        return SnapshotPayload(status = 200, bytes = """{"endpoint":"$endpoint"}""".toByteArray())
    }
}
