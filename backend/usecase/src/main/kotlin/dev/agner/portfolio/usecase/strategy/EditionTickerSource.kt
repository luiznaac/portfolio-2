package dev.agner.portfolio.usecase.strategy

import dev.agner.portfolio.usecase.strategy.model.EditionEntry
import dev.agner.portfolio.usecase.strategy.model.EditionStatus
import dev.agner.portfolio.usecase.strategy.model.normalizedEntries
import dev.agner.portfolio.usecase.strategy.repository.IEditionRepository
import dev.agner.portfolio.usecase.tickeralias.TickerAliasResolver
import kotlinx.datetime.YearMonth

// The exact-month ticker source the effective chain and the NEUTRO read share: a Report Strategy's
// ACTIVE Edition whose referenceMonth equals the month being planned, its entries canonicalised
// (fractional `F` stripped, ticker aliases resolved). A missing or staged Edition contributes no
// entries, so it can neither create a leaf nor mark a slice NEUTRO.
suspend fun activeEditionEntries(
    editions: IEditionRepository,
    strategyId: Int,
    period: YearMonth,
    aliases: TickerAliasResolver,
): List<EditionEntry> {
    val entries = editions.fetch(strategyId, period)
        ?.takeIf { it.status == EditionStatus.ACTIVE }
        ?.entries
        ?.normalizedEntries()
        .orEmpty()
    if (entries.isEmpty()) return emptyList()

    val canonicalByTicker = aliases.canonicalAll(entries.map { it.ticker })
    return entries.map { it.copy(ticker = canonicalByTicker.getValue(it.ticker)) }
}
