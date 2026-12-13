package dev.agner.portfolio.usecase.snapshot.model

import dev.agner.portfolio.usecase.commons.sha256Hex

// One archive unit: a dataset, the brapi endpoint and the request params that address it. The key
// derives only from these three, so identical inputs always yield the identical key and an existing
// chunk is recognised on a re-run without re-fetching it.
data class SnapshotChunk(
    val dataset: String,
    val endpoint: String,
    val params: Map<String, String> = emptyMap(),
) {
    val key: String = chunkKey(dataset, endpoint, params)
}

// The stable chunk key: a hex SHA-256 over the dataset, endpoint and params sorted by name, so map
// iteration order can never change it.
internal fun chunkKey(dataset: String, endpoint: String, params: Map<String, String>): String {
    val canonical = buildString {
        append(dataset).append('\n')
        append(endpoint).append('\n')
        params.toSortedMap().forEach { (name, value) -> append(name).append('=').append(value).append('\n') }
    }
    return sha256Hex(canonical.toByteArray(Charsets.UTF_8))
}
