package dev.agner.portfolio.usecase.commons

/**
 * A source fetch that could not serve its window. The classification lives here, at the adapter,
 * never in a parsed message string: [errorType] is the bounded `error.type` vocabulary value and
 * [reason] a short, redacted summary safe to log or surface — never a raw provider body, URL or
 * token.
 */
open class SourceFetchException(
    val reason: String,
    val errorType: String,
    cause: Throwable? = null,
) : RuntimeException(reason, cause)
