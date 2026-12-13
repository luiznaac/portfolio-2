package dev.agner.portfolio.gateway.snapshot

import com.fasterxml.jackson.databind.ObjectMapper
import dev.agner.portfolio.usecase.commons.sha256Hex
import dev.agner.portfolio.usecase.configuration.JsonMapper
import dev.agner.portfolio.usecase.snapshot.archive.IArchiveStore
import dev.agner.portfolio.usecase.snapshot.model.SnapshotChunk
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Clock
import java.time.Instant
import java.util.zip.GZIPOutputStream

// The file archive: one gzipped raw file per (dataset, request-batch) under the run's `--out` root,
// with a self-describing `manifest.json` recording each chunk's endpoint, params, path, gzip-byte
// sha256, status and fetch time. The manifest is rewritten after every chunk, so an interrupted run
// leaves the completed chunks recorded and a re-run resumes without re-fetching them.
class FileArchiveStore(
    private val root: Path,
    private val clock: Clock = Clock.systemUTC(),
    private val mapper: ObjectMapper = JsonMapper.mapper,
) : IArchiveStore {

    private val mutex = Mutex()
    private val entries: MutableMap<String, ArchiveEntry> = loadManifest().associateByTo(LinkedHashMap()) { it.key }

    override suspend fun isComplete(chunk: SnapshotChunk): Boolean = mutex.withLock {
        val entry = entries[chunk.key] ?: return@withLock false
        entry.status == ArchiveStatus.OK && entry.path != null && Files.exists(root.resolve(entry.path))
    }

    override suspend fun save(chunk: SnapshotChunk, bytes: ByteArray) {
        val gzipped = gzip(bytes)
        val relativePath = "${chunk.dataset}/${chunk.key}.json.gz"
        val target = root.resolve(relativePath)
        Files.createDirectories(target.parent)
        Files.write(target, gzipped)
        persist(
            ArchiveEntry(
                key = chunk.key,
                dataset = chunk.dataset,
                endpoint = chunk.endpoint,
                params = chunk.params,
                path = relativePath,
                sha256 = sha256Hex(gzipped),
                status = ArchiveStatus.OK,
                bytes = gzipped.size.toLong(),
                fetchedAt = clock.instant(),
                error = null,
            ),
        )
    }

    override suspend fun recordFailure(chunk: SnapshotChunk, reason: String) {
        persist(
            ArchiveEntry(
                key = chunk.key,
                dataset = chunk.dataset,
                endpoint = chunk.endpoint,
                params = chunk.params,
                path = null,
                sha256 = null,
                status = ArchiveStatus.FAILED,
                bytes = null,
                fetchedAt = clock.instant(),
                error = reason,
            ),
        )
    }

    private suspend fun persist(entry: ArchiveEntry): Unit = mutex.withLock {
        entries[entry.key] = entry
        writeManifest()
    }

    private fun writeManifest() {
        Files.createDirectories(root)
        val manifest = ArchiveManifest(version = MANIFEST_VERSION, chunks = entries.values.sortedBy { it.key })
        val temp = Files.createTempFile(root, MANIFEST_FILE, ".tmp")
        Files.newBufferedWriter(temp).use { writer ->
            mapper.writerWithDefaultPrettyPrinter().writeValue(writer, manifest)
        }
        Files.move(temp, root.resolve(MANIFEST_FILE), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun loadManifest(): List<ArchiveEntry> {
        val file = root.resolve(MANIFEST_FILE)
        return if (Files.exists(file)) {
            mapper.readValue(file.toFile(), ArchiveManifest::class.java).chunks
        } else {
            emptyList()
        }
    }

    private companion object {
        const val MANIFEST_FILE = "manifest.json"
        const val MANIFEST_VERSION = 1
    }
}

internal data class ArchiveManifest(
    val version: Int,
    val chunks: List<ArchiveEntry>,
)

internal data class ArchiveEntry(
    val key: String,
    val dataset: String,
    val endpoint: String,
    val params: Map<String, String>,
    val path: String?,
    val sha256: String?,
    val status: ArchiveStatus,
    val bytes: Long?,
    val fetchedAt: Instant,
    val error: String?,
)

internal enum class ArchiveStatus { OK, FAILED }

private fun gzip(bytes: ByteArray): ByteArray = ByteArrayOutputStream().use { out ->
    GZIPOutputStream(out).use { it.write(bytes) }
    out.toByteArray()
}
