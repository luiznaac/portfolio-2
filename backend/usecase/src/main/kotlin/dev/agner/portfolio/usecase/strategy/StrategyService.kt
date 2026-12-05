package dev.agner.portfolio.usecase.strategy

import dev.agner.portfolio.usecase.catalog.model.AssetClass
import dev.agner.portfolio.usecase.commons.mapAsync
import dev.agner.portfolio.usecase.configuration.ITransactionTemplate
import dev.agner.portfolio.usecase.strategy.model.EditionDetail
import dev.agner.portfolio.usecase.strategy.model.EditionEntry
import dev.agner.portfolio.usecase.strategy.model.EditionImport
import dev.agner.portfolio.usecase.strategy.model.EditionStatus
import dev.agner.portfolio.usecase.strategy.model.ParsedStrategyReport
import dev.agner.portfolio.usecase.strategy.model.Strategy
import dev.agner.portfolio.usecase.strategy.model.StrategyCatalogRow
import dev.agner.portfolio.usecase.strategy.model.StrategyCreation
import dev.agner.portfolio.usecase.strategy.model.StrategyKind
import dev.agner.portfolio.usecase.strategy.model.StrategyTicker
import dev.agner.portfolio.usecase.strategy.model.editionWeightProblem
import dev.agner.portfolio.usecase.strategy.model.normalizedEntries
import dev.agner.portfolio.usecase.strategy.repository.IEditionRepository
import dev.agner.portfolio.usecase.strategy.repository.IStrategyRepository
import dev.agner.portfolio.usecase.tickeralias.TickerAliasResolver
import kotlinx.coroutines.awaitAll
import kotlinx.datetime.YearMonth
import org.springframework.stereotype.Service

@Service
class StrategyService(
    private val strategies: IStrategyRepository,
    private val editions: IEditionRepository,
    private val diffCalculator: EditionDiffCalculator,
    private val aliases: TickerAliasResolver,
    private val transaction: ITransactionTemplate,
) {

    // The catalog read: every Strategy plus its latest edition, fetched in one pass so the list
    // never fans out one editions call per strategy. The latest is the highest reference month,
    // staged or active — the staged badge is the caller's read of `status`.
    suspend fun fetchAll(): List<StrategyCatalogRow> {
        val all = strategies.fetchAll()
        val latest = editions.fetchLatestByStrategy(all.map { it.id })
        return all.map { strategy ->
            StrategyCatalogRow(
                id = strategy.id,
                name = strategy.name,
                assetClass = strategy.assetClass,
                kind = strategy.kind,
                latestEdition = latest[strategy.id],
            )
        }
    }

    // The name is the strategy's natural key, so a second strategy under it is rejected here with a
    // domain error rather than surfacing the unique-index violation as a 500. The kind has no
    // default, Renda Fixa never holds a Strategy, and a class has at most one manual bucket.
    suspend fun create(creation: StrategyCreation): Strategy {
        val kind = creation.kind ?: throw MissingStrategyKindException()
        if (creation.assetClass == AssetClass.RENDA_FIXA) throw InvalidStrategyClassException(creation.assetClass)
        strategies.fetchByName(creation.name)?.let { throw DuplicateStrategyNameException(creation.name) }
        if (kind == StrategyKind.MANUAL) {
            strategies.fetchManualByClass(creation.assetClass)?.let {
                throw DuplicateManualStrategyException(creation.assetClass, it.name)
            }
        }
        return strategies.save(creation.copy(kind = kind))
    }

    suspend fun fetchEditions(strategyId: Int): List<EditionDetail>? =
        strategies.fetchById(strategyId)?.let { editions.fetchByStrategy(strategyId) }

    // The names of the Manual Strategies — the only Attribution slices that make a ticker inside a
    // Strategy. The placement rule filters the ledger with this set; a report-driven slice is inert.
    suspend fun fetchManualNames(): Set<String> = strategies.fetchAll()
        .filter { it.kind == StrategyKind.MANUAL }
        .map { it.name }
        .toSet()

    // The "não operar" slices of every strategy's ACTIVE edition whose reference month exactly
    // equals the month being planned. A strategy with no active edition for that month contributes
    // none — an absent report never blocks trading. Tickers are canonicalised so a NEUTRO slice lines
    // up with the leaf the effective chain derives from the same edition.
    suspend fun fetchNeutroSlices(period: YearMonth): Set<StrategyTicker> = strategies.fetchAll()
        .mapAsync { strategy ->
            activeEditionEntries(editions, strategy.id, period, aliases)
                .filter { it.doNotTrade }
                .map { entry -> StrategyTicker(strategy.name, entry.ticker) }
        }
        .awaitAll()
        .flatten()
        .toSet()

    // Stages a parsed report as a STAGED edition, diffed against the strategy's previous active one.
    // The diff is computed over canonical tickers, since the report may print a fractional-market
    // `F` suffix that the rest of the domain has already stripped. A first edition has no previous,
    // so its diff is null — the browser reads that as "primeira edição", never an empty delta.
    suspend fun importEdition(strategyId: Int, report: ParsedStrategyReport): EditionImport? {
        val strategy = strategies.fetchById(strategyId) ?: return null
        return transaction.execute {
            val previous = editions.fetchLatestActive(strategy.id, before = report.referenceMonth)
            val entries = report.entries.normalizedEntries()
            val diff = previous?.let { diffCalculator.compute(previous = it.entries, current = entries) }
            EditionImport(report.parser, editions.saveStaged(strategy.id, report.referenceMonth, entries, diff))
        }
    }

    // Confirms a staged edition with the reviewer's inline overrides. The reviewed entries must still
    // be a valid portfolio (the rule has one home: editionWeightProblem), and the diff is recomputed
    // against the previous active edition, so an overridden weight cannot leave the stored delta stale.
    suspend fun activateEdition(
        strategyId: Int,
        referenceMonth: YearMonth,
        entries: List<EditionEntry>,
    ): EditionDetail? {
        val strategy = strategies.fetchById(strategyId) ?: return null
        val staged = editions.fetch(strategy.id, referenceMonth) ?: return null
        if (staged.status != EditionStatus.STAGED) {
            throw EditionAlreadyActiveException(strategyId, referenceMonth)
        }
        val normalized = entries.normalizedEntries()
        editionWeightProblem(normalized)?.let { throw InvalidEditionException(strategyId, referenceMonth, it) }

        return transaction.execute {
            val previous = editions.fetchLatestActive(strategy.id, before = referenceMonth)
            val diff = previous?.let { diffCalculator.compute(previous = it.entries, current = normalized) }
            editions.activate(staged.id, normalized, diff)
        }
    }
}
