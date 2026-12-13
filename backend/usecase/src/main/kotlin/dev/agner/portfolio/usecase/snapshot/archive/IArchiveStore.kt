package dev.agner.portfolio.usecase.snapshot.archive

import dev.agner.portfolio.usecase.snapshot.model.SnapshotChunk

// The raw archive: gzipped files under the run's `--out` root, indexed by a self-describing
// manifest. The adapter gzips the bytes, checksums the stored gzip bytes and keeps the manifest, so
// the archive is resumable and readable without the app.
interface IArchiveStore {

    // True when a prior run stored this chunk and its file is still on disk.
    suspend fun isComplete(chunk: SnapshotChunk): Boolean

    // Gzips the raw bytes, writes them under the store root and records the chunk as complete with
    // the stored gzip bytes' sha256.
    suspend fun save(chunk: SnapshotChunk, bytes: ByteArray)

    // Records a chunk that stayed failed after its retry budget, so the manifest shows the gap.
    suspend fun recordFailure(chunk: SnapshotChunk, reason: String)
}
