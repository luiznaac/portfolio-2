package dev.agner.portfolio.integrationTest.tests

import com.fasterxml.jackson.databind.ObjectMapper
import dev.agner.portfolio.integrationTest.config.ClockMock
import dev.agner.portfolio.integrationTest.config.IntegrationTest
import dev.agner.portfolio.integrationTest.config.appBaseUrl
import dev.agner.portfolio.integrationTest.helpers.getBean
import dev.agner.portfolio.usecase.catalog.model.AssetClass
import dev.agner.portfolio.usecase.catalog.model.AssetKind
import dev.agner.portfolio.usecase.catalog.model.CatalogEntry
import dev.agner.portfolio.usecase.catalog.repository.ICatalogRepository
import dev.agner.portfolio.usecase.institution.InstitutionService
import dev.agner.portfolio.usecase.institution.model.InstitutionCreation
import dev.agner.portfolio.usecase.listedasset.TradeService
import dev.agner.portfolio.usecase.listedasset.model.TradeCreation
import dev.agner.portfolio.usecase.listedasset.model.TradeSide
import dev.agner.portfolio.usecase.monthlyclose.repository.ISnapshotRepository
import dev.agner.portfolio.usecase.portfolio.MonthService
import dev.agner.portfolio.usecase.portfolio.model.ClassTarget
import dev.agner.portfolio.usecase.portfolio.model.MonthCreation
import dev.agner.portfolio.usecase.portfolio.model.StrategyTargetWrite
import dev.agner.portfolio.usecase.portfolio.model.TargetsWrite
import dev.agner.portfolio.usecase.quotes.model.Quote
import dev.agner.portfolio.usecase.quotes.model.QuoteSource
import dev.agner.portfolio.usecase.quotes.repository.IQuoteRepository
import dev.agner.portfolio.usecase.strategy.StrategyService
import dev.agner.portfolio.usecase.strategy.model.EditionEntry
import dev.agner.portfolio.usecase.strategy.model.ParsedStrategyReport
import dev.agner.portfolio.usecase.strategy.model.StrategyCreation
import dev.agner.portfolio.usecase.strategy.model.StrategyKind
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.mockk.every
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import java.math.BigDecimal
import java.time.Instant

// A historical month's plan and its close must describe the same book: the plan values positions,
// prices and funding as of month-end (never a later trade or close), so the orders the month was
// reviewed with match the Snapshot that freezes them. This is the end-to-end pairing of the two
// as-of reads over a real MySQL round-trip.
@IntegrationTest
class HistoricalPlanValuationTest : StringSpec({

    beforeTest {
        // The open month (Sep/26) is historical: the server clock sits in Nov/26.
        every { ClockMock.clock.instant() } returns Instant.parse("2026-11-30T18:00:00Z")
    }

    "a historical month's plan values the book as of month-end, matching its as-of snapshot" {
        val institution = getBean<InstitutionService>().create(InstitutionCreation("XP INVESTIMENTOS"))
        val trades = getBean<TradeService>()
        // The month-end book: 100 units.
        trades.createManual(trade("2026-09-05", "100", "10", institution.id))
        // A later trade in today's book that must not leak into the historical plan.
        trades.createManual(trade("2026-11-20", "50", "15", institution.id))
        getBean<ICatalogRepository>().upsertAll(listOf(catalogEntry("ITUB4")))
        // The month-end close and a much later one: the plan must price the 2026-09-30 one.
        getBean<IQuoteRepository>().upsertAll(
            listOf(quote("2026-09-30", "12"), quote("2026-11-20", "99")),
        )

        val month = getBean<MonthService>().open(
            MonthCreation(period = period, capital = BigDecimal("5000"), floor = BigDecimal.ZERO),
        )
        val top = getBean<StrategyService>()
            .create(StrategyCreation("Top", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN))
        getBean<StrategyService>().importEdition(
            top.id,
            ParsedStrategyReport(
                referenceMonth = period,
                parser = "test",
                entries = listOf(EditionEntry("ITUB4", BigDecimal("100"))),
            ),
        )
        getBean<StrategyService>().activateEdition(
            top.id,
            period,
            listOf(EditionEntry("ITUB4", BigDecimal("100"))),
        )
        getBean<MonthService>().replaceCurrentTargets(
            TargetsWrite(
                classes = listOf(ClassTarget(AssetClass.ACOES, BigDecimal("100"))),
                strategies = listOf(StrategyTargetWrite(top.id, BigDecimal("100"))),
                subClasses = emptyList(),
            ),
        )

        // Every phase prices the leaf at the month-end close and sizes it from the month's 100 units.
        val leaf = plan("candidates").single()
        leaf.ticker shouldBe "ITUB4"
        leaf.price.compareTo(BigDecimal("12")) shouldBe 0
        leaf.positionQuantity.compareTo(BigDecimal("100")) shouldBe 0
        leaf.quantity.compareTo(BigDecimal("316")) shouldBe 0

        // The full plan funds that buy from the month-end Uninvested Balance (5000 − 100×12 = 3800),
        // so it is not scaled down against today's much larger, higher-priced book.
        plan("full").single().quantity.compareTo(BigDecimal("316")) shouldBe 0

        // Persist and close; the Snapshot freezes the same as-of valuation the plan reviewed.
        getBean<HttpClient>().post("${appBaseUrl()}/orders/plan/refresh").status shouldBe HttpStatusCode.OK
        getBean<HttpClient>().post("${appBaseUrl()}/month/current/close").status shouldBe HttpStatusCode.OK

        val snapshot = getBean<ISnapshotRepository>().fetchByMonth(month.month.id)!!
        snapshot.state.holdings.single { it.ticker == "ITUB4" }.quantity
            .compareTo(BigDecimal("100")) shouldBe 0
        val acoes = snapshot.state.classes.first { it.assetClass == AssetClass.ACOES }
        // The plan's valuation (price × month-end quantity) is exactly the Snapshot's class value.
        acoes.actual.compareTo(leaf.price.multiply(leaf.positionQuantity)) shouldBe 0
        acoes.actual.compareTo(BigDecimal("1200")) shouldBe 0
    }
})

private val period = YearMonth.parse("2026-09")

// The plan's leaf as the wire exposes it: the price and quantity the plan valued the book at.
private data class PlanLeaf(
    val ticker: String,
    val quantity: BigDecimal,
    val price: BigDecimal,
    val positionQuantity: BigDecimal,
)

private suspend fun plan(phase: String): List<PlanLeaf> {
    val text = getBean<HttpClient>()
        .get("${appBaseUrl()}/month/current/orders?phase=$phase")
        .bodyAsText()
    return ObjectMapper().readTree(text).get("candidates").map { row ->
        PlanLeaf(
            ticker = row.get("ticker").asText(),
            quantity = row.get("quantity").decimalValue(),
            price = row.get("price").decimalValue(),
            positionQuantity = row.get("position_quantity").decimalValue(),
        )
    }
}

private fun trade(date: String, quantity: String, unitPrice: String, institutionId: Int) = TradeCreation(
    ticker = "ITUB4",
    side = TradeSide.BUY,
    date = LocalDate.parse(date),
    venue = "VISTA",
    quantity = BigDecimal(quantity),
    unitPrice = BigDecimal(unitPrice),
    institutionId = institutionId,
)

private fun catalogEntry(ticker: String) = CatalogEntry(
    ticker = ticker,
    shortName = ticker,
    bdiType = "02",
    isin = null,
    assetKind = AssetKind.STOCK,
    assetClass = AssetClass.ACOES,
    firstSeen = LocalDate.parse("2026-09-05"),
    lastSeen = LocalDate.parse("2026-09-05"),
)

private fun quote(date: String, close: String) = Quote(
    ticker = "ITUB4",
    date = LocalDate.parse(date),
    close = BigDecimal(close),
    source = QuoteSource.COTAHIST,
)
