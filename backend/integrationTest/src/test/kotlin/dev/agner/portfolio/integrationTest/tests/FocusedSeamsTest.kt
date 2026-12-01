package dev.agner.portfolio.integrationTest.tests

import dev.agner.portfolio.integrationTest.config.ClockMock
import dev.agner.portfolio.integrationTest.config.IntegrationTest
import dev.agner.portfolio.integrationTest.helpers.getBean
import dev.agner.portfolio.usecase.catalog.model.AssetClass
import dev.agner.portfolio.usecase.catalog.model.AssetKind
import dev.agner.portfolio.usecase.catalog.model.CatalogEntry
import dev.agner.portfolio.usecase.catalog.repository.ICatalogRepository
import dev.agner.portfolio.usecase.corporateaction.CorporateActionService
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionCreation
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionKind
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionStatus
import dev.agner.portfolio.usecase.history.BackfillService
import dev.agner.portfolio.usecase.institution.InstitutionService
import dev.agner.portfolio.usecase.institution.model.InstitutionCreation
import dev.agner.portfolio.usecase.listedasset.AttributionService
import dev.agner.portfolio.usecase.listedasset.GapService
import dev.agner.portfolio.usecase.listedasset.PositionService
import dev.agner.portfolio.usecase.listedasset.TradeService
import dev.agner.portfolio.usecase.listedasset.model.AttributionSliceCreation
import dev.agner.portfolio.usecase.listedasset.model.OpeningSeedCreation
import dev.agner.portfolio.usecase.listedasset.model.Position
import dev.agner.portfolio.usecase.listedasset.model.Trade
import dev.agner.portfolio.usecase.listedasset.model.TradeCreation
import dev.agner.portfolio.usecase.listedasset.model.TradeSide
import dev.agner.portfolio.usecase.order.OrderLifecycleService
import dev.agner.portfolio.usecase.order.OrderPlanService
import dev.agner.portfolio.usecase.order.model.OrderPlanPhase
import dev.agner.portfolio.usecase.order.model.TransferStatus
import dev.agner.portfolio.usecase.order.model.tickerSlices
import dev.agner.portfolio.usecase.portfolio.MonthService
import dev.agner.portfolio.usecase.portfolio.model.ClassTarget
import dev.agner.portfolio.usecase.portfolio.model.MonthCreation
import dev.agner.portfolio.usecase.portfolio.model.StrategyTarget
import dev.agner.portfolio.usecase.portfolio.model.Targets
import dev.agner.portfolio.usecase.portfolio.model.TickerTarget
import dev.agner.portfolio.usecase.quotes.model.Quote
import dev.agner.portfolio.usecase.quotes.model.QuoteSource
import dev.agner.portfolio.usecase.quotes.repository.IQuoteRepository
import dev.agner.portfolio.usecase.strategy.StrategyService
import dev.agner.portfolio.usecase.strategy.model.EditionEntry
import dev.agner.portfolio.usecase.strategy.model.ParsedStrategyReport
import dev.agner.portfolio.usecase.strategy.model.Rating
import dev.agner.portfolio.usecase.strategy.model.StrategyCreation
import dev.agner.portfolio.usecase.strategy.model.StrategyKind
import dev.agner.portfolio.usecase.tax.StockTaxService
import dev.agner.portfolio.usecase.tax.model.RealizedKind
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import java.math.BigDecimal
import java.time.Instant

// The four hard go-live seams, each as a self-contained deterministic seed over the real stack. Every
// section imports nothing from another: it seeds its own book, crosses the real MySQL round-trip and
// asserts the resulting custody, cost, tax, slice or plan — never a call sequence.
@IntegrationTest
class FocusedSeamsTest : StringSpec({

    beforeTest {
        every { ClockMock.clock.instant() } returns Instant.parse("2026-11-30T10:00:00Z")
    }

    // The INTER ghost shape: a sale whose IPO buy is absent from the notes. PETR4 stands in for the
    // INTER paper; a dated OPENING trade stands in for the missing purchase, so the sold quantity
    // reconciles, the fiscal average price and the month's realized result are right, and the running
    // position never goes negative.
    "a sale with no recorded buy reconciles against a dated OPENING trade" {
        seedCatalog(catalogEntry("PETR4", AssetClass.ACOES, AssetKind.STOCK))
        getBean<BackfillService>().seedOpenings(
            listOf(
                OpeningSeedCreation(
                    ticker = "PETR4",
                    quantity = BigDecimal("100"),
                    unitPrice = BigDecimal("10"),
                    date = LocalDate.parse("2020-01-10"),
                ),
            ),
        )

        val institution = getBean<InstitutionService>().create(InstitutionCreation("XP INVESTIMENTOS"))
        getBean<TradeService>().createManual(
            TradeCreation(
                ticker = "PETR4",
                side = TradeSide.SELL,
                date = LocalDate.parse("2020-06-10"),
                venue = "VISTA",
                quantity = BigDecimal("100"),
                unitPrice = BigDecimal("20"),
                institutionId = institution.id,
            ),
        )

        // The book never goes negative: the opening is held until the sale, then the position is flat.
        positionAt("PETR4", "2020-01-10").assertPosition(quantity = "100", averagePrice = "10")
        positionAt("PETR4", "2020-06-09").assertPosition(quantity = "100", averagePrice = "10")
        positionAt("PETR4", "2020-06-10").assertPosition(quantity = "0", averagePrice = "0")
        getBean<PositionService>().fetchBy("PETR4")!!.quantity.compareTo(BigDecimal.ZERO) shouldBe 0

        // The opening resolves the missing buy, so no custody GAP is created.
        getBean<GapService>().fetchAll() shouldBe emptyList()

        val tax = getBean<StockTaxService>().fetch(YearMonth.parse("2020-06"))
        val swing = tax.realized.single { it.kind == RealizedKind.SWING }
        swing.grossSales.compareTo(BigDecimal("2000")) shouldBe 0
        swing.result.compareTo(BigDecimal("1000")) shouldBe 0
        tax.meter.grossSales.compareTo(BigDecimal("2000")) shouldBe 0
        tax.meter.exceeded shouldBe false
        tax.meter.tax.compareTo(BigDecimal.ZERO) shouldBe 0
    }

    // A rename plus a split, both keyed off the original buy. Every read canonicalises to the new
    // code, the cost basis survives the rename and halves with the split, and the attribution slices
    // — stored under the retired code — scale with the same quantity event.
    "a rename then a split canonicalise the read and replay quantity, cost and attribution" {
        seedCatalog(catalogEntry("OLD3", AssetClass.ACOES, AssetKind.STOCK))
        val institution = getBean<InstitutionService>().create(InstitutionCreation("XP INVESTIMENTOS"))
        getBean<TradeService>().createManual(
            TradeCreation(
                ticker = "OLD3",
                side = TradeSide.BUY,
                date = LocalDate.parse("2020-01-10"),
                venue = "VISTA",
                quantity = BigDecimal("100"),
                unitPrice = BigDecimal("10"),
                institutionId = institution.id,
            ),
        )
        val report = getBean<StrategyService>()
            .create(StrategyCreation("Top Dividendos", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN))
        val bucket = getBean<StrategyService>()
            .create(StrategyCreation("Legado", AssetClass.ACOES, StrategyKind.MANUAL))
        // The slices land before the rename, so they are stored under the code the paper later retires.
        getBean<AttributionService>()
            .setSlice("OLD3", AttributionSliceCreation(report.id, BigDecimal("60")))
        getBean<AttributionService>()
            .setSlice("OLD3", AttributionSliceCreation(bucket.id, BigDecimal("40")))

        val actions = getBean<CorporateActionService>().importEvents(
            listOf(
                CorporateActionCreation(
                    ticker = "OLD3",
                    kind = CorporateActionKind.TICKER_CHANGE,
                    exDate = LocalDate.parse("2020-03-01"),
                    targetTicker = "NEW3",
                    ratio = BigDecimal.ONE,
                ),
                CorporateActionCreation(
                    ticker = "NEW3",
                    kind = CorporateActionKind.SPLIT,
                    exDate = LocalDate.parse("2020-04-01"),
                    ratio = BigDecimal("2"),
                ),
            ),
        )
        actions.map { it.status } shouldBe listOf(CorporateActionStatus.APPLIED, CorporateActionStatus.APPLIED)

        // The stored position is keyed on the new code; a read under either code presents it.
        getBean<PositionService>().fetchBy("NEW3")!!.assertPosition(quantity = "200", averagePrice = "5")
        getBean<PositionService>().fetchBy("OLD3")!!.let { position ->
            position.ticker shouldBe "NEW3"
            position.assertPosition(quantity = "200", averagePrice = "5")
        }

        // The ledger read canonicalises the stored row onto the new code.
        val ledger = getBean<TradeService>().fetchAllBy("NEW3")
        ledger.size shouldBe 1
        ledger.single().ticker shouldBe "NEW3"
        (ledger.single() as Trade.Buy).quantity.compareTo(BigDecimal("100")) shouldBe 0

        // Both slices replay across the rename chain and scale with the split.
        val attribution = getBean<AttributionService>().fetchSummary("NEW3")!!
        attribution.ticker shouldBe "NEW3"
        attribution.attributedQuantity.compareTo(BigDecimal("200")) shouldBe 0
        attribution.unattributedQuantity.compareTo(BigDecimal.ZERO) shouldBe 0
        attribution.slices.associate { it.strategyName to it.quantity.toInt() } shouldBe
            mapOf("Top Dividendos" to 120, "Legado" to 80)
    }

    // The manual-to-report handoff: the engine may suggest moving the legacy bucket's units into a
    // short report slice, but a bucket-sourced move never auto-approves, whatever its amount — it
    // waits for the owner, and approving it moves the slice.
    "a manual-to-report transfer waits for approval and moves the slice when approved" {
        seedCatalog(catalogEntry("ITUB4", AssetClass.ACOES, AssetKind.STOCK))
        seedMonthWithHolding(quantity = "100", price = "10")
        val top = getBean<StrategyService>()
            .create(StrategyCreation("Top Dividendos", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN))
        val bucket = getBean<StrategyService>()
            .create(StrategyCreation("Legado", AssetClass.ACOES, StrategyKind.MANUAL))
        getBean<AttributionService>()
            .setSlice("ITUB4", AttributionSliceCreation(bucket.id, BigDecimal("100")))

        openMonth(
            capital = "1000",
            targets = targets(
                "Top Dividendos" to "100",
                tickers = listOf(TickerShare("Top Dividendos", "ITUB4", "100")),
            ),
        )

        val lifecycle = getBean<OrderLifecycleService>()
        lifecycle.refresh()
        val pending = lifecycle.fetch()!!.transfers.single()
        pending.ticker shouldBe "ITUB4"
        pending.fromStrategy shouldBe "Legado"
        pending.toStrategy shouldBe "Top Dividendos"
        pending.quantity.compareTo(BigDecimal("100")) shouldBe 0
        pending.autoApproved shouldBe false
        pending.status shouldBe TransferStatus.PENDING

        val approved = lifecycle.approveTransfer(pending.id)!!
        approved.status shouldBe TransferStatus.APPROVED

        val moved = getBean<AttributionService>().fetchSummary("ITUB4")!!
        moved.attributedQuantity.compareTo(BigDecimal("100")) shouldBe 0
        moved.slices.single().strategyName shouldBe "Top Dividendos"
        moved.slices.single().quantity.compareTo(BigDecimal("100")) shouldBe 0
        // The report slice this move reached was the strategy the plan attributed it to.
        approved.toStrategyId shouldBe top.id
    }

    // The same inbox rule the other way: a report-to-report move below R$500 is decided by the
    // engine itself, recorded APPROVED and applied in the refresh — no human gate.
    "a small report-to-report transfer auto-approves and moves the slice" {
        seedCatalog(catalogEntry("ITUB4", AssetClass.ACOES, AssetKind.STOCK))
        seedMonthWithHolding(quantity = "100", price = "10")
        val donor = getBean<StrategyService>()
            .create(StrategyCreation("Doadora", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN))
        val receiver = getBean<StrategyService>()
            .create(StrategyCreation("Recebedora", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN))
        getBean<AttributionService>()
            .setSlice("ITUB4", AttributionSliceCreation(donor.id, BigDecimal("80")))
        getBean<AttributionService>()
            .setSlice("ITUB4", AttributionSliceCreation(receiver.id, BigDecimal("20")))

        openMonth(
            capital = "1000",
            targets = targets(
                "Doadora" to "60",
                "Recebedora" to "40",
                tickers = listOf(
                    TickerShare("Doadora", "ITUB4", "100"),
                    TickerShare("Recebedora", "ITUB4", "100"),
                ),
            ),
        )

        val lifecycle = getBean<OrderLifecycleService>()
        lifecycle.refresh()
        val decided = lifecycle.fetch()!!.transfers.single()
        decided.fromStrategy shouldBe "Doadora"
        decided.toStrategy shouldBe "Recebedora"
        decided.quantity.compareTo(BigDecimal("20")) shouldBe 0
        decided.amount!!.compareTo(BigDecimal("200")) shouldBe 0
        decided.autoApproved shouldBe true
        decided.status shouldBe TransferStatus.APPROVED

        val moved = getBean<AttributionService>().fetchSummary("ITUB4")!!
        moved.slices.associate { it.strategyName to it.quantity.toInt() } shouldBe
            mapOf("Doadora" to 60, "Recebedora" to 40)
    }

    // A NEUTRO slice — an active Edition Entry flagged "não operar" — never becomes a buy. The plan
    // keeps its R$ deficit visible and the funding pass reports it unfunded.
    "a NEUTRO slice generates no buy and leaves its deficit visible and unfunded" {
        seedCatalog(catalogEntry("PETR4", AssetClass.ACOES, AssetKind.STOCK))
        seedMonthWithHolding(quantity = "40", price = "10", ticker = "PETR4")
        val top = getBean<StrategyService>()
            .create(StrategyCreation("Top Dividendos", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN))
        getBean<AttributionService>()
            .setSlice("PETR4", AttributionSliceCreation(top.id, BigDecimal("40")))
        seedNeutroEdition(top.id, "PETR4", YearMonth.parse("2026-08"))

        openMonth(
            capital = "1000",
            targets = targets(
                "Top Dividendos" to "100",
                tickers = listOf(TickerShare("Top Dividendos", "PETR4", "100")),
            ),
        )

        val plan = getBean<OrderPlanService>().computePlan(OrderPlanPhase.FULL)!!

        plan.candidates shouldBe emptyList()
        val slice = plan.tickerSlices.single { it.ticker == "PETR4" }
        slice.neutro shouldBe true
        slice.attributedQuantity.compareTo(BigDecimal("40")) shouldBe 0
        slice.targetQuantity!!.compareTo(BigDecimal("100")) shouldBe 0
        slice.deficit!!.compareTo(BigDecimal("600")) shouldBe 0

        plan.funding!!.buyAmount.compareTo(BigDecimal.ZERO) shouldBe 0
        plan.funding!!.unfundedAmount.compareTo(BigDecimal.ZERO) shouldBe 0
        plan.funding!!.neutroDeficit.compareTo(BigDecimal("600")) shouldBe 0
    }
})

private suspend fun positionAt(ticker: String, date: String): Position =
    getBean<PositionService>().fetchThrough(LocalDate.parse(date)).single { it.ticker == ticker }

private fun Position.assertPosition(quantity: String, averagePrice: String) {
    this.quantity.compareTo(BigDecimal(quantity)) shouldBe 0
    this.averagePrice.compareTo(BigDecimal(averagePrice)) shouldBe 0
}

private suspend fun seedCatalog(vararg entries: CatalogEntry) {
    getBean<ICatalogRepository>().upsertAll(entries.toList())
}

private fun catalogEntry(
    ticker: String,
    assetClass: AssetClass,
    kind: AssetKind,
) = CatalogEntry(
    ticker = ticker,
    shortName = ticker,
    bdiType = if (kind == AssetKind.FII) "12" else "02",
    isin = null,
    assetKind = kind,
    assetClass = assetClass,
    firstSeen = LocalDate.parse("2020-01-10"),
    lastSeen = LocalDate.parse("2026-10-05"),
)

// One bought holding with its close, the custody both the transfer and the NEUTRO seeds price against.
private suspend fun seedMonthWithHolding(quantity: String, price: String, ticker: String = "ITUB4") {
    val institution = getBean<InstitutionService>().create(InstitutionCreation("XP INVESTIMENTOS"))
    getBean<TradeService>().createManual(
        TradeCreation(
            ticker = ticker,
            side = TradeSide.BUY,
            date = LocalDate.parse("2026-10-05"),
            venue = "VISTA",
            quantity = BigDecimal(quantity),
            unitPrice = BigDecimal(price),
            institutionId = institution.id,
        ),
    )
    getBean<IQuoteRepository>().upsertAll(
        listOf(
            Quote(
                ticker = ticker,
                date = LocalDate.parse("2026-10-05"),
                close = BigDecimal(price),
                source = QuoteSource.COTAHIST,
            ),
        ),
    )
}

private suspend fun openMonth(capital: String, targets: Targets) {
    getBean<MonthService>().open(
        MonthCreation(
            period = YearMonth.parse("2026-10"),
            capital = BigDecimal(capital),
            floor = BigDecimal.ZERO,
        ),
    )
    getBean<MonthService>().replaceCurrentTargets(targets)
}

// One ticker leaf's share of its strategy, named so the three same-typed strings never travel bare.
private data class TickerShare(val strategy: String, val ticker: String, val percentage: String)

private fun targets(
    vararg strategyShares: Pair<String, String>,
    tickers: List<TickerShare>,
) = Targets(
    classes = listOf(ClassTarget(AssetClass.ACOES, BigDecimal("100"))),
    strategies = strategyShares.map { (name, share) ->
        StrategyTarget(AssetClass.ACOES, name, BigDecimal(share))
    },
    subClasses = emptyList(),
    tickers = tickers.map { share ->
        TickerTarget(strategy = share.strategy, ticker = share.ticker, percentage = BigDecimal(share.percentage))
    },
)

// An active Edition whose one Entry carries the "não operar" flag the order engine reads.
private suspend fun seedNeutroEdition(strategyId: Int, ticker: String, referenceMonth: YearMonth) {
    val entries = listOf(
        EditionEntry(ticker = ticker, weight = BigDecimal("100"), rating = Rating.NEUTRAL, doNotTrade = true),
    )
    getBean<StrategyService>().importEdition(
        strategyId,
        ParsedStrategyReport(referenceMonth = referenceMonth, parser = "test", entries = entries),
    )
    getBean<StrategyService>().activateEdition(strategyId, referenceMonth, entries)
}
