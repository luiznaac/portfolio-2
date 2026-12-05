package dev.agner.portfolio.usecase.portfolio.model

// The three owner-authored rungs of the target chain: class → strategy (or RF sub-class). Ticker
// weights are derived from the month's Edition, never stored on a target row. Stored as the
// discriminator column of `target`; the repository keys each row's meaning on it.
enum class TargetLevel {
    CLASS,
    STRATEGY,
    SUB_CLASS,
}
