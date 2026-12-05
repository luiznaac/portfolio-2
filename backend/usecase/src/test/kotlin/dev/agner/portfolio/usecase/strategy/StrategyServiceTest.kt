package dev.agner.portfolio.usecase.strategy

import dev.agner.portfolio.usecase.catalog.model.AssetClass
import dev.agner.portfolio.usecase.configuration.ITransactionTemplate
import dev.agner.portfolio.usecase.configuration.JsonMapper
import dev.agner.portfolio.usecase.strategy.model.DiffChange
import dev.agner.portfolio.usecase.strategy.model.DiffWeight
import dev.agner.portfolio.usecase.strategy.model.EditionDetail
import dev.agner.portfolio.usecase.strategy.model.EditionDiff
import dev.agner.portfolio.usecase.strategy.model.EditionEntry
import dev.agner.portfolio.usecase.strategy.model.EditionImport
import dev.agner.portfolio.usecase.strategy.model.EditionStatus
import dev.agner.portfolio.usecase.strategy.model.EditionSummary
import dev.agner.portfolio.usecase.strategy.model.ParsedStrategyReport
import dev.agner.portfolio.usecase.strategy.model.Rating
import dev.agner.portfolio.usecase.strategy.model.Strategy
import dev.agner.portfolio.usecase.strategy.model.StrategyCatalogRow
import dev.agner.portfolio.usecase.strategy.model.StrategyCreation
import dev.agner.portfolio.usecase.strategy.model.StrategyKind
import dev.agner.portfolio.usecase.strategy.model.StrategyTicker
import dev.agner.portfolio.usecase.strategy.repository.IEditionRepository
import dev.agner.portfolio.usecase.strategy.repository.IStrategyRepository
import dev.agner.portfolio.usecase.tickerAliases
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.datetime.YearMonth
import java.math.BigDecimal

class StrategyServiceTest : StringSpec({
    val strategies = mockk<IStrategyRepository>(relaxed = true)
    val editions = mockk<IEditionRepository>(relaxed = true)
    val transaction = CountingTransaction()
    val service = StrategyService(strategies, editions, EditionDiffCalculator(), tickerAliases(), transaction)

    beforeTest {
        clearAllMocks()
        transaction.count = 0
    }

    "create delegates to the repository" {
        coEvery { strategies.fetchByName("Top Dividendos") } returns null
        coEvery { strategies.save(creation) } returns strategy

        service.create(creation) shouldBe strategy

        coVerify(exactly = 1) { strategies.save(creation) }
    }

    "create refuses a name already in use" {
        coEvery { strategies.fetchByName("Top Dividendos") } returns strategy

        val error = runCatching { service.create(creation) }.exceptionOrNull()

        (error is DuplicateStrategyNameException) shouldBe true
        coVerify(exactly = 0) { strategies.save(any()) }
    }

    "create returns a strategy without the dropped weight field" {
        coEvery { strategies.fetchByName("Top Dividendos") } returns null
        coEvery { strategies.save(creation) } returns strategy

        val created = service.create(creation)

        JsonMapper.mapper.writeValueAsString(created).contains("weight") shouldBe false
    }

    "create requires a kind" {
        val error = runCatching { service.create(creation.copy(kind = null)) }.exceptionOrNull()

        (error is MissingStrategyKindException) shouldBe true
        coVerify(exactly = 0) { strategies.save(any()) }
    }

    "create refuses a second manual strategy in the same class" {
        coEvery { strategies.fetchByName("Outro legado") } returns null
        coEvery { strategies.fetchManualByClass(AssetClass.ACOES) } returns manualStrategy

        val error = runCatching {
            service.create(StrategyCreation("Outro legado", AssetClass.ACOES, StrategyKind.MANUAL))
        }.exceptionOrNull()

        (error is DuplicateManualStrategyException) shouldBe true
        coVerify(exactly = 0) { strategies.save(any()) }
    }

    "create allows a manual strategy in a class that has none" {
        coEvery { strategies.fetchByName("Legado") } returns null
        coEvery { strategies.fetchManualByClass(AssetClass.ACOES) } returns null
        coEvery { strategies.save(manualCreation) } returns manualStrategy

        service.create(manualCreation) shouldBe manualStrategy

        coVerify(exactly = 1) { strategies.save(manualCreation) }
    }

    "create refuses Renda Fixa for either kind" {
        val reportDriven = StrategyCreation("RF report", AssetClass.RENDA_FIXA, StrategyKind.REPORT_DRIVEN)
        val manual = StrategyCreation("RF legado", AssetClass.RENDA_FIXA, StrategyKind.MANUAL)

        (runCatching { service.create(reportDriven) }.exceptionOrNull() is InvalidStrategyClassException) shouldBe true
        (runCatching { service.create(manual) }.exceptionOrNull() is InvalidStrategyClassException) shouldBe true
        coVerify(exactly = 0) { strategies.save(any()) }
    }

    "fetchAll carries each strategy's latest edition so the list reads them in one pass" {
        val summary = EditionSummary(9, SEPTEMBER, EditionStatus.STAGED)
        coEvery { strategies.fetchAll() } returns listOf(strategy, manualStrategy)
        coEvery { editions.fetchLatestByStrategy(listOf(1, 7)) } returns mapOf(1 to summary)

        service.fetchAll() shouldBe listOf(
            StrategyCatalogRow(1, "Top Dividendos", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN, summary),
            StrategyCatalogRow(7, "Legado", AssetClass.ACOES, StrategyKind.MANUAL, null),
        )
    }

    "fetchAll serialises latest_edition as an additive nested read" {
        coEvery { strategies.fetchAll() } returns listOf(strategy)
        coEvery { editions.fetchLatestByStrategy(listOf(1)) } returns mapOf(
            1 to EditionSummary(9, SEPTEMBER, EditionStatus.STAGED),
        )

        val json = JsonMapper.mapper.writeValueAsString(service.fetchAll())

        json.contains(
            "\"latest_edition\":{\"id\":9,\"reference_month\":\"2026-09\",\"status\":\"STAGED\"}",
        ) shouldBe true
        json.contains("\"entries\"") shouldBe false
    }

    "fetchEditions is null when the strategy does not exist" {
        coEvery { strategies.fetchById(404) } returns null

        service.fetchEditions(404) shouldBe null

        coVerify(exactly = 0) { editions.fetchByStrategy(any()) }
    }

    "fetchEditions reads the strategy's editions" {
        coEvery { strategies.fetchById(1) } returns strategy
        coEvery { editions.fetchByStrategy(1) } returns listOf(previousEdition, stagedEdition)

        service.fetchEditions(1) shouldBe listOf(previousEdition, stagedEdition)
    }

    "fetchNeutroSlices reads the exact-month active edition's doNotTrade entries" {
        coEvery { strategies.fetchAll() } returns listOf(strategy)
        coEvery { editions.fetch(1, SEPTEMBER) } returns previousEdition.copy(
            status = EditionStatus.ACTIVE,
            entries = listOf(
                EditionEntry("PETR4", BigDecimal("50.00"), Rating.BUY, doNotTrade = true),
                EditionEntry("VALE3", BigDecimal("50.00"), Rating.NEUTRAL, doNotTrade = false),
            ),
        )

        service.fetchNeutroSlices(SEPTEMBER) shouldBe setOf(StrategyTicker("Top Dividendos", "PETR4"))
    }

    "fetchNeutroSlices contributes nothing for a strategy with no active edition for the month" {
        coEvery { strategies.fetchAll() } returns listOf(strategy)
        coEvery { editions.fetch(1, SEPTEMBER) } returns previousEdition.copy(status = EditionStatus.STAGED)

        service.fetchNeutroSlices(SEPTEMBER) shouldBe emptySet()
    }

    "importEdition is null when the strategy does not exist" {
        coEvery { strategies.fetchById(404) } returns null

        service.importEdition(404, report) shouldBe null

        transaction.count shouldBe 0
        coVerify(exactly = 0) { editions.saveStaged(any(), any(), any(), any()) }
    }

    "importEdition stages the report with the diff against the previous active edition" {
        coEvery { strategies.fetchById(1) } returns strategy
        coEvery { editions.fetchLatestActive(1, SEPTEMBER) } returns previousEdition
        coEvery { editions.saveStaged(any(), any(), any(), any()) } returns stagedEdition

        service.importEdition(1, report) shouldBe EditionImport("XpEquityCarteira", stagedEdition)

        coVerify(exactly = 1) {
            editions.saveStaged(
                1,
                SEPTEMBER,
                match { it == listOf(petr4("60.00"), cxse3("40.00")) },
                match {
                    it == EditionDiff(
                        entered = listOf(DiffWeight("CXSE3", BigDecimal("40.00"))),
                        exited = listOf(DiffWeight("VALE3", BigDecimal("0.00"))),
                        changed = listOf(
                            DiffChange(
                                ticker = "PETR4",
                                weightBefore = BigDecimal("50.00"),
                                weightAfter = BigDecimal("60.00"),
                                ratingBefore = Rating.BUY,
                                ratingAfter = Rating.BUY,
                            ),
                        ),
                    )
                },
            )
        }
        transaction.count shouldBe 1
    }

    "importEdition stages a first edition with no diff" {
        coEvery { strategies.fetchById(1) } returns strategy
        coEvery { editions.fetchLatestActive(1, SEPTEMBER) } returns null
        coEvery { editions.saveStaged(any(), any(), any(), any()) } returns stagedEdition

        service.importEdition(1, report)

        coVerify(exactly = 1) {
            editions.saveStaged(
                1,
                SEPTEMBER,
                match { it == listOf(petr4("60.00"), cxse3("40.00")) },
                null,
            )
        }
    }

    "activateEdition is null when no edition is staged for the month" {
        coEvery { strategies.fetchById(1) } returns strategy
        coEvery { editions.fetch(1, SEPTEMBER) } returns null

        service.activateEdition(1, SEPTEMBER, listOf(petr4("100.00"))) shouldBe null

        coVerify(exactly = 0) { editions.activate(any(), any(), any()) }
    }

    "activateEdition recomputes the diff against the previous active edition and activates" {
        coEvery { strategies.fetchById(1) } returns strategy
        coEvery { editions.fetch(1, SEPTEMBER) } returns stagedEdition
        coEvery { editions.fetchLatestActive(1, SEPTEMBER) } returns previousEdition
        coEvery { editions.activate(9, any(), any()) } returns activatedEdition

        service.activateEdition(1, SEPTEMBER, listOf(petr4("60.00"), cxse3("40.00"))) shouldBe activatedEdition

        coVerify(exactly = 1) {
            editions.activate(
                9,
                match { it == listOf(petr4("60.00"), cxse3("40.00")) },
                match<EditionDiff> { it.entered.single().ticker == "CXSE3" && it.exited.single().ticker == "VALE3" },
            )
        }
        transaction.count shouldBe 1
    }

    "activateEdition refuses entries whose weights do not sum to 100" {
        coEvery { strategies.fetchById(1) } returns strategy
        coEvery { editions.fetch(1, SEPTEMBER) } returns stagedEdition

        val error = runCatching { service.activateEdition(1, SEPTEMBER, listOf(petr4("60.00"), cxse3("30.00"))) }
            .exceptionOrNull()

        (error is InvalidEditionException) shouldBe true
        transaction.count shouldBe 0
        coVerify(exactly = 0) { editions.activate(any(), any(), any()) }
    }

    "activateEdition refuses an edition that is already active" {
        coEvery { strategies.fetchById(1) } returns strategy
        coEvery { editions.fetch(1, SEPTEMBER) } returns stagedEdition.copy(status = EditionStatus.ACTIVE)

        val error = runCatching { service.activateEdition(1, SEPTEMBER, listOf(petr4("100.00"))) }
            .exceptionOrNull()

        (error is EditionAlreadyActiveException) shouldBe true
        coVerify(exactly = 0) { editions.activate(any(), any(), any()) }
    }

    "activateEdition normalises the reviewed tickers" {
        coEvery { strategies.fetchById(1) } returns strategy
        coEvery { editions.fetch(1, SEPTEMBER) } returns stagedEdition
        coEvery { editions.fetchLatestActive(1, SEPTEMBER) } returns null
        coEvery { editions.activate(9, any(), any()) } returns activatedEdition

        service.activateEdition(1, SEPTEMBER, listOf(EditionEntry("PETR4F", BigDecimal("100.00"))))

        coVerify(exactly = 1) {
            editions.activate(9, match { it.single().ticker == "PETR4" }, any())
        }
    }
})

private val SEPTEMBER = YearMonth.parse("2026-09")

private fun petr4(weight: String) = EditionEntry(
    ticker = "PETR4",
    weight = BigDecimal(weight),
    rating = Rating.BUY,
)

private fun cxse3(weight: String) = EditionEntry(
    ticker = "CXSE3",
    weight = BigDecimal(weight),
    rating = Rating.BUY,
)

private val strategy = Strategy(
    id = 1,
    name = "Top Dividendos",
    assetClass = AssetClass.ACOES,
    kind = StrategyKind.REPORT_DRIVEN,
)

private val creation = StrategyCreation(
    name = "Top Dividendos",
    assetClass = AssetClass.ACOES,
    kind = StrategyKind.REPORT_DRIVEN,
)

private val manualStrategy = Strategy(
    id = 7,
    name = "Legado",
    assetClass = AssetClass.ACOES,
    kind = StrategyKind.MANUAL,
)

private val manualCreation = StrategyCreation(
    name = "Legado",
    assetClass = AssetClass.ACOES,
    kind = StrategyKind.MANUAL,
)

private val report = ParsedStrategyReport(
    referenceMonth = SEPTEMBER,
    parser = "XpEquityCarteira",
    entries = listOf(
        EditionEntry("PETR4F", BigDecimal("60.00"), Rating.BUY),
        EditionEntry("CXSE3", BigDecimal("40.00"), Rating.BUY),
    ),
)

private val previousEdition = EditionDetail(
    id = 4,
    strategyId = 1,
    referenceMonth = YearMonth.parse("2026-08"),
    status = EditionStatus.ACTIVE,
    diffFromPrevious = null,
    entries = listOf(
        EditionEntry("PETR4", BigDecimal("50.00"), Rating.BUY),
        EditionEntry("VALE3", BigDecimal("50.00"), Rating.NEUTRAL),
    ),
)

private val stagedEdition = EditionDetail(
    id = 9,
    strategyId = 1,
    referenceMonth = SEPTEMBER,
    status = EditionStatus.STAGED,
    diffFromPrevious = null,
    entries = listOf(EditionEntry("PETR4", BigDecimal("60.00"), Rating.BUY)),
)

private val activatedEdition = stagedEdition.copy(status = EditionStatus.ACTIVE)

private class CountingTransaction : ITransactionTemplate {
    var count = 0

    override suspend fun <T> execute(block: suspend () -> T): T {
        count++
        return block()
    }
}
