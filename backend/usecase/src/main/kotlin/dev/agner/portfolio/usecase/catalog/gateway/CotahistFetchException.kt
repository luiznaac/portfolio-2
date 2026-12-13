package dev.agner.portfolio.usecase.catalog.gateway

import dev.agner.portfolio.usecase.commons.SourceFetchException

// A COTAHIST download or parse that could not produce rows. The caller must see the failure instead
// of a silent empty result: a refresh that stores nothing is an outage, not a quote of zero. The
// reason is redacted and the error type is bounded, so the caller classifies without parsing text.
class CotahistFetchException(
    reason: String,
    errorType: String,
    cause: Throwable? = null,
) : SourceFetchException(reason, errorType, cause)
