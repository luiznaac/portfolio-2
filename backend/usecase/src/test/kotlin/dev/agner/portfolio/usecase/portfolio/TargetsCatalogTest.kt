package dev.agner.portfolio.usecase.portfolio

import dev.agner.portfolio.usecase.catalog.model.AssetClass
import dev.agner.portfolio.usecase.portfolio.model.ClassTarget
import dev.agner.portfolio.usecase.portfolio.model.StrategyTarget
import dev.agner.portfolio.usecase.portfolio.model.StrategyTargetWrite
import dev.agner.portfolio.usecase.portfolio.model.TargetsWrite
import dev.agner.portfolio.usecase.strategy.model.Strategy
import dev.agner.portfolio.usecase.strategy.model.StrategyKind
import dev.agner.portfolio.usecase.strategy.repository.IStrategyRepository
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import java.math.BigDecimal

// The catalog overlay: the open month's read is the full report catalog, while a historical read
// resolves only the stored ids so a strategy registered later never rewrites a closed book.
class TargetsCatalogTest : StringSpec({
    val strategies = mockk<IStrategyRepository>()
    val catalog = TargetsCatalog(strategies)

    coEvery { strategies.fetchAll() } returns listOf(
        Strategy(1, "Top Dividendos", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN),
        Strategy(2, "Small Caps", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN),
        Strategy(3, "Legado", AssetClass.ACOES, StrategyKind.MANUAL),
        Strategy(4, "Top FIIs", AssetClass.FIIS, StrategyKind.REPORT_DRIVEN),
    )

    "synthesizes one row per report strategy, grouped by class, with an absent stored share" {
        val stored = TargetsWrite(
            classes = listOf(ClassTarget(AssetClass.ACOES, BigDecimal("50"))),
            strategies = listOf(StrategyTargetWrite(1, BigDecimal("34"))),
            subClasses = emptyList(),
        )

        catalog.synthesize(stored) shouldBe
            dev.agner.portfolio.usecase.portfolio.model.Targets(
                classes = stored.classes,
                strategies = listOf(
                    StrategyTarget(AssetClass.ACOES, "Small Caps", null, 2),
                    StrategyTarget(AssetClass.ACOES, "Top Dividendos", BigDecimal("34"), 1),
                    StrategyTarget(AssetClass.FIIS, "Top FIIs", null, 4),
                ),
                subClasses = emptyList(),
            )
    }

    "enrich resolves only the stored ids and drops an id the catalog no longer carries" {
        val stored = TargetsWrite(
            classes = emptyList(),
            strategies = listOf(
                StrategyTargetWrite(1, BigDecimal("34")),
                StrategyTargetWrite(99, BigDecimal("10")),
            ),
            subClasses = emptyList(),
        )

        catalog.enrich(stored).strategies shouldBe
            listOf(StrategyTarget(AssetClass.ACOES, "Top Dividendos", BigDecimal("34"), 1))
    }
})
