package dev.agner.portfolio.usecase.portfolio

import dev.agner.portfolio.usecase.portfolio.model.StrategyTarget
import dev.agner.portfolio.usecase.portfolio.model.Targets
import dev.agner.portfolio.usecase.portfolio.model.TargetsWrite
import dev.agner.portfolio.usecase.strategy.model.StrategyKind
import dev.agner.portfolio.usecase.strategy.repository.IStrategyRepository
import org.springframework.stereotype.Service

// The one seam that joins the stored strategy-id shares to the strategy catalog. The open month's
// read is the full synthesized set — every registered REPORT_DRIVEN strategy, grouped under its own
// class, with an absent percentage when no share is stored — so a strategy registered after the month
// opened appears without a save. Historical reads resolve only the stored rows, so a closed book is
// never rewritten by a strategy registered later.
@Service
class TargetsCatalog(
    private val strategies: IStrategyRepository,
) {

    suspend fun synthesize(stored: TargetsWrite): Targets {
        val shareById = stored.strategies.associate { it.strategyId to it.percentage }
        val report = strategies.fetchAll()
            .filter { it.kind == StrategyKind.REPORT_DRIVEN }
            .sortedWith(compareBy({ it.assetClass }, { it.name }))
            .map { StrategyTarget(it.assetClass, it.name, shareById[it.id], it.id) }
        return Targets(stored.classes, report, stored.subClasses)
    }

    suspend fun enrich(stored: TargetsWrite): Targets {
        val catalog = strategies.fetchAll().associateBy { it.id }
        val rows = stored.strategies.mapNotNull { row ->
            catalog[row.strategyId]?.let { StrategyTarget(it.assetClass, it.name, row.percentage, it.id) }
        }
        return Targets(stored.classes, rows, stored.subClasses)
    }
}
