package dev.agner.portfolio.usecase.portfolio.model

import java.math.BigDecimal

// A ticker's weight inside its Report Strategy — the chain's leaf. It is derived from the month's
// Edition, never stored as a month Target, so it carries only what the leaf needs: the canonical
// ticker and its percentage of the strategy.
data class TickerWeight(
    val ticker: String,
    val percentage: BigDecimal,
)

// The month's derived ticker weights, keyed by the Report Strategy's name — the same key the chain's
// strategy rung uses. A strategy absent from the map contributes no leaf.
typealias StrategyTickerWeights = Map<String, List<TickerWeight>>
