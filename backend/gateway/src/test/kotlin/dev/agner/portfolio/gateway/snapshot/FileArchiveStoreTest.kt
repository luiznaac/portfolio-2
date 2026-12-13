package dev.agner.portfolio.gateway.snapshot

import dev.agner.portfolio.usecase.commons.sha256Hex
import dev.agner.portfolio.usecase.configuration.JsonMapper
import dev.agner.portfolio.usecase.snapshot.model.SnapshotChunk
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.zip.GZIPInputStream

class FileArchiveStoreTest : StringSpec({

    "gzips the raw bytes and records the stored gzip's sha256" {
        withStore { root, store ->
            val chunk = chunk()
            val raw = """{"results":[]}""".toByteArray()

            runBlocking { store.save(chunk, raw) }

            val file = root.resolve("quotes/${chunk.key}.json.gz")
            Files.exists(file) shouldBe true
            val gzBytes = Files.readAllBytes(file)
            GZIPInputStream(gzBytes.inputStream()).use { it.readBytes() }.contentEquals(raw) shouldBe true

            val entry = manifest(root).chunks.single()
            entry.endpoint shouldBe chunk.endpoint
            entry.params shouldBe chunk.params
            entry.path shouldBe "quotes/${chunk.key}.json.gz"
            entry.status shouldBe ArchiveStatus.OK
            entry.sha256 shouldBe sha256Hex(gzBytes)
            entry.fetchedAt shouldBe FIXED_INSTANT
            entry.bytes shouldBe gzBytes.size.toLong()
        }
    }

    "reports a saved chunk complete and an unknown chunk incomplete" {
        withStore { _, store ->
            val chunk = chunk()

            runBlocking { store.isComplete(chunk) } shouldBe false
            runBlocking { store.save(chunk, byteArrayOf(1)) }
            runBlocking { store.isComplete(chunk) } shouldBe true
        }
    }

    "treats a chunk complete only while its file exists" {
        withStore { root, store ->
            val chunk = chunk()

            runBlocking { store.save(chunk, byteArrayOf(1)) }
            Files.delete(root.resolve("quotes/${chunk.key}.json.gz"))

            runBlocking { store.isComplete(chunk) } shouldBe false
        }
    }

    "resumes from an existing manifest" {
        withStore { root, store ->
            val chunk = chunk()
            runBlocking { store.save(chunk, byteArrayOf(1)) }

            val reopened = FileArchiveStore(root, FIXED_CLOCK)

            runBlocking { reopened.isComplete(chunk) } shouldBe true
        }
    }

    "records a failed chunk without a stored file" {
        withStore { root, store ->
            val chunk = chunk()

            runBlocking { store.recordFailure(chunk, "brapi returned 503") }

            val entry = manifest(root).chunks.single()
            entry.status shouldBe ArchiveStatus.FAILED
            entry.error shouldBe "brapi returned 503"
            entry.sha256 shouldBe null
            entry.path shouldBe null
            runBlocking { store.isComplete(chunk) } shouldBe false
        }
    }

    "records the market-history window params in the manifest" {
        withStore { root, store ->
            val chunk = SnapshotChunk(
                dataset = "stock-prices",
                endpoint = "api/v2/stocks/historical",
                params = mapOf(
                    "symbols" to "PETR4",
                    "startDate" to "2018-01-01",
                    "endDate" to "2026-12-13",
                    "interval" to "1d",
                    "includeRaw" to "true",
                ),
            )

            runBlocking { store.save(chunk, byteArrayOf(1)) }

            val entry = manifest(root).chunks.single()
            entry.dataset shouldBe "stock-prices"
            entry.endpoint shouldBe "api/v2/stocks/historical"
            entry.params shouldBe chunk.params
        }
    }

    "writes a self-describing manifest sorted by chunk key" {
        withStore { root, store ->
            val first = chunk(symbols = "PETR4")
            val second = chunk(symbols = "VALE3")

            runBlocking {
                store.save(second, byteArrayOf(2))
                store.save(first, byteArrayOf(1))
            }

            val keys = manifest(root).chunks.map { it.key }
            keys shouldHaveSize 2
            keys shouldBe keys.sorted()
        }
    }
})

private val FIXED_INSTANT: Instant = Instant.parse("2026-12-13T00:00:00Z")
private val FIXED_CLOCK: Clock = Clock.fixed(FIXED_INSTANT, ZoneOffset.UTC)

private fun chunk(symbols: String = "PETR4,VALE3") = SnapshotChunk(
    dataset = "quotes",
    endpoint = "api/v2/stocks/quote",
    params = mapOf("symbols" to symbols),
)

private fun manifest(root: Path): ArchiveManifest =
    JsonMapper.mapper.readValue(root.resolve("manifest.json").toFile(), ArchiveManifest::class.java)

private fun withStore(block: (Path, FileArchiveStore) -> Unit) {
    val root = Files.createTempDirectory("snapshot-archive")
    try {
        block(root, FileArchiveStore(root, FIXED_CLOCK))
    } finally {
        root.toFile().deleteRecursively()
    }
}
