package dev.agner.portfolio.usecase.portfolio.model

import dev.agner.portfolio.usecase.catalog.model.AssetClass
import dev.agner.portfolio.usecase.fixedincome.model.FixedIncomeSubClass
import java.math.BigDecimal

// Target percentages are the percentage number — 50.00 is half — matching the Bond rate convention.
// The engine divides by 100 when it multiplies the chain.
//
// A class's share of Capital — the chain's first rung.
data class ClassTarget(
    val assetClass: AssetClass,
    val percentage: BigDecimal,
)

// A strategy's share of its class — the second rung of the ACOES/FIIS branch. The read shape carries
// the derived strategy id, name and class so the entry form lists every registered report strategy
// and never needs a free-text name. `percentage` is absent when no share is stored: the strategy is
// still present with a zero Ideal, exactly like an untargeted RF sub-class.
data class StrategyTarget(
    val assetClass: AssetClass,
    val name: String,
    val percentage: BigDecimal?,
    val strategyId: Int = 0,
)

// The RF sub-class share, the second rung of the RENDA_FIXA branch.
data class SubClassTarget(
    val subClass: FixedIncomeSubClass,
    val percentage: BigDecimal,
)

// The open month's read shape: the owner-authored class and RF sub-class rungs plus one strategy row
// per registered REPORT_DRIVEN strategy, merged with any stored share. A strategy registered after
// the month opened appears without a stored percentage.
data class Targets(
    val classes: List<ClassTarget>,
    val strategies: List<StrategyTarget>,
    val subClasses: List<SubClassTarget>,
)

// The write shape: a strategy target references its strategy by id and carries only the share. The
// name and class are derived from the catalog, never stored on the target. The service rejects an id
// that does not resolve to a registered REPORT_DRIVEN strategy.
data class StrategyTargetWrite(
    val strategyId: Int,
    val percentage: BigDecimal,
)

data class TargetsWrite(
    val classes: List<ClassTarget>,
    val strategies: List<StrategyTargetWrite>,
    val subClasses: List<SubClassTarget>,
) {
    companion object {
        val EMPTY = TargetsWrite(emptyList(), emptyList(), emptyList())
    }
}
