package dev.agner.portfolio.usecase.snapshot.model

// A chunk that stayed failed after its retry budget, kept in the report so a partial run names the
// exact dataset, endpoint and params that did not land.
data class SnapshotFailure(
    val dataset: String,
    val endpoint: String,
    val params: Map<String, String>,
    val reason: String,
)

// What one snapshot run did: the discovered universe, the planned chunk count and the fetched,
// skipped and failed split, the bytes fetched and the wall-clock duration. A run with any failed
// chunk is not clean, so `succeeded` drives the process exit code.
data class SnapshotReport(
    val universe: SnapshotUniverse,
    val chunksPlanned: Int,
    val chunksFetched: Int,
    val chunksSkipped: Int,
    val chunksFailed: Int,
    val bytes: Long,
    val durationMillis: Long,
    val failures: List<SnapshotFailure>,
) {
    val succeeded: Boolean = chunksFailed == 0
}
