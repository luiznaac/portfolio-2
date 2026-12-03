package dev.agner.portfolio.usecase.corporateaction

// Why one batch failed without invalidating the run. A symbol rejection means brapi refused the whole
// request because one of its symbols is unknown, so the sync narrows the batch to the culprit; a
// transient failure (timeout, 429, 5xx, unreadable payload) fails the batch it hit, because retrying
// it cannot succeed.
sealed interface BrapiFailureKind {
    data class SymbolRejection(val statusCode: Int) : BrapiFailureKind

    data class Transient(val statusCode: Int? = null) : BrapiFailureKind
}

// One batch's failure that does not invalidate the run: a timeout, a 429, a 5xx, an unreadable
// payload, or a payload the provider refused for that ticker set. The sync records the batch's
// tickers and keeps the successful ones.
class BrapiFetchException(
    val reason: String,
    val kind: BrapiFailureKind,
    cause: Throwable? = null,
) : RuntimeException(reason, cause) {

    companion object {
        // brapi answers 400 when one symbol in the request is unknown; that is the only status the
        // sync narrows. 401/403 never reach here — the gateway raises BrapiSyncException and aborts.
        fun forStatus(status: Int, reason: String): BrapiFetchException = BrapiFetchException(
            reason = reason,
            kind = if (status == SYMBOL_REJECTION_STATUS) {
                BrapiFailureKind.SymbolRejection(status)
            } else {
                BrapiFailureKind.Transient(status)
            },
        )

        fun transient(reason: String, cause: Throwable? = null): BrapiFetchException =
            BrapiFetchException(reason, BrapiFailureKind.Transient(), cause)

        private const val SYMBOL_REJECTION_STATUS = 400
    }
}
