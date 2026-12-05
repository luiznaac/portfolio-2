package dev.agner.portfolio.usecase.portfolio

import dev.agner.portfolio.usecase.catalog.CatalogService
import dev.agner.portfolio.usecase.portfolio.model.StrategyTickerWeights
import dev.agner.portfolio.usecase.portfolio.model.TargetChain
import dev.agner.portfolio.usecase.portfolio.model.Targets
import dev.agner.portfolio.usecase.portfolio.model.TickerWeight
import dev.agner.portfolio.usecase.strategy.activeEditionEntries
import dev.agner.portfolio.usecase.strategy.repository.IEditionRepository
import dev.agner.portfolio.usecase.strategy.repository.IStrategyRepository
import dev.agner.portfolio.usecase.tickeralias.TickerAliasResolver
import kotlinx.datetime.YearMonth
import org.springframework.stereotype.Service
import java.math.BigDecimal

// The one seam that composes a month's owner-authored Targets with that month's Editions into the
// ideal chain. A Report Strategy's ticker leaves are the entries of its ACTIVE Edition whose
// `referenceMonth` exactly equals the month being planned, keeping only entries with weight > 0. The
// Edition is the month-stamped per-ticker source, so the allocation tree, the order plan and the
// monthly close all read the same leaves instead of a hand-maintained second copy.
//
// Edition tickers are canonicalised exactly as a Target chain would be — the fractional-market `F`
// suffix stripped, ticker aliases resolved, duplicates merged per strategy — and Rights are dropped:
// a right is intentionally classless and can neither create an order nor appear as a leaf. A Report
// Strategy with no ACTIVE Edition for the month contributes no leaves, so it plans nothing and its
// attributed units stay outside the slice.
@Service
class EffectiveTargetChainService(
    private val strategies: IStrategyRepository,
    private val editions: IEditionRepository,
    private val aliases: TickerAliasResolver,
    private val catalog: CatalogService,
) {

    // The chain is scaled by the caller's Capital: the allocation tree passes the month's Capital,
    // the order engine its Investable Capital. Null period is a month-free read — no edition, no leaf.
    suspend fun compute(period: YearMonth?, capital: BigDecimal, targets: Targets): TargetChain {
        val tickerWeights = if (period == null || targets.strategies.isEmpty()) {
            emptyMap()
        } else {
            derivedWeights(period = period, targets = targets)
        }
        return TargetChainCalculator.compute(
            capital = capital,
            targets = targets,
            tickerWeights = tickerWeights,
        )
    }

    private suspend fun derivedWeights(period: YearMonth, targets: Targets): StrategyTickerWeights {
        val strategyByName = strategies.fetchAll().associateBy { it.name }
        val rights = catalog.fetchRightsTickers()
        return targets.strategies
            .distinctBy { it.strategy }
            .mapNotNull { target ->
                val strategy = strategyByName[target.strategy] ?: return@mapNotNull null
                target.strategy to strategy.id
            }
            .mapNotNull { (name, id) ->
                val entries = activeEditionEntries(editions, id, period, aliases)
                    .filter { it.weight.signum() > 0 }
                val leaves = entries
                    .groupBy { it.ticker }
                    .filterKeys { it !in rights }
                    .map { (ticker, rows) ->
                        TickerWeight(ticker = ticker, percentage = rows.sumOf { it.weight })
                    }
                if (leaves.isEmpty()) null else name to leaves
            }
            .toMap()
    }
}
