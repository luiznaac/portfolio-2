package dev.agner.portfolio.usecase.snapshot

// One chunk's fetch failure. The service retries a [retryable] failure — a transport error, a 429 or
// a 5xx — up to its budget, sleeping for [retryAfterSeconds] when brapi answered 429 with a
// `Retry-After`; a non-retryable failure (auth or a bad-request rejection) is recorded failed at
// once. Either way the chunk is recorded in the manifest and the run exits non-zero.
class SnapshotFetchException(
    val reason: String,
    val status: Int? = null,
    val retryAfterSeconds: Long? = null,
    cause: Throwable? = null,
) : RuntimeException(reason, cause) {

    val retryable: Boolean =
        status == null || status == TOO_MANY_REQUESTS || status in SERVER_ERROR_RANGE

    private companion object {
        const val TOO_MANY_REQUESTS = 429
        val SERVER_ERROR_RANGE = 500..599
    }
}
