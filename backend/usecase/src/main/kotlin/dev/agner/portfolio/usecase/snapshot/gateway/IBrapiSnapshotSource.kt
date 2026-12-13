package dev.agner.portfolio.usecase.snapshot.gateway

import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse

// One endpoint's raw answer: the HTTP status and the response bytes exactly as brapi sent them, so
// the archive stores the provider payload unchanged and the manifest checksums the stored bytes.
class SnapshotPayload(
    val status: Int,
    val bytes: ByteArray,
)

// The brapi source the snapshot archives: discovery resolves the stock/FII/index universe and the
// named funds, and fetchRaw returns one endpoint's raw answer for a chunk. The adapter owns the
// request shape; a non-2xx answer is a typed SnapshotFetchException carrying the status and any
// `Retry-After`, so the service decides what is worth retrying.
interface IBrapiSnapshotSource {

    suspend fun discover(): SnapshotUniverse

    suspend fun fetchRaw(endpoint: String, params: Map<String, String>): SnapshotPayload
}
