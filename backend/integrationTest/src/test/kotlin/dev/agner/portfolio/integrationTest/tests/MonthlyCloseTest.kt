package dev.agner.portfolio.integrationTest.tests

import dev.agner.portfolio.integrationTest.config.ClockMock
import dev.agner.portfolio.integrationTest.config.IntegrationTest
import dev.agner.portfolio.integrationTest.config.appBaseUrl
import dev.agner.portfolio.integrationTest.config.getRequest
import dev.agner.portfolio.integrationTest.helpers.getBean
import dev.agner.portfolio.usecase.catalog.model.AssetClass
import dev.agner.portfolio.usecase.catalog.model.AssetKind
import dev.agner.portfolio.usecase.catalog.model.CatalogEntry
import dev.agner.portfolio.usecase.catalog.repository.ICatalogRepository
import dev.agner.portfolio.usecase.institution.InstitutionService
import dev.agner.portfolio.usecase.institution.model.InstitutionCreation
import dev.agner.portfolio.usecase.listedasset.AttributionService
import dev.agner.portfolio.usecase.listedasset.TradeService
import dev.agner.portfolio.usecase.listedasset.model.AttributionSliceCreation
import dev.agner.portfolio.usecase.listedasset.model.TradeCreation
import dev.agner.portfolio.usecase.listedasset.model.TradeSide
import dev.agner.portfolio.usecase.monthlyclose.SnapshotAlreadyExistsException
import dev.agner.portfolio.usecase.monthlyclose.repository.ISnapshotRepository
import dev.agner.portfolio.usecase.order.OrderLifecycleService
import dev.agner.portfolio.usecase.order.model.TransferStatus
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
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.post
import io.ktor.http.HttpStatusCode
import io.mockk.every
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import java.math.BigDecimal
import java.time.Instant

// The close's guarantees only hold across a real MySQL round-trip: the month lock, the snapshot's
// JSON state, the closed-month list and the immutable second write. A mocked unit test cannot see
// the unique key or the serialized document.
@IntegrationTest
class MonthlyCloseTest : StringSpec({

    beforeTest {
        every { ClockMock.clock.instant() } returns Instant.parse("2026-10-31T18:00:00Z")
    }

    "closing the open month persists an immutable snapshot and lists it" {
        val month = getBean<MonthService>().open(
            MonthCreation(period = period, capital = BigDecimal("245000"), floor = BigDecimal("20000")),
        )
        val client = getBean<HttpClient>()

        val response = client.post("${appBaseUrl()}/month/current/close")

        response.status shouldBe HttpStatusCode.OK
        val body = response.body<Map<String, Any>>()
        (body["month_id"] as Number).toInt() shouldBe month.month.id
        @Suppress("UNCHECKED_CAST")
        val state = body["state"] as Map<String, Any>
        state["period"] shouldBe "2026-10"

        val snapshots = getBean<ISnapshotRepository>()
        val persisted = snapshots.fetchByMonth(month.month.id)!!
        persisted.state.period shouldBe period
        persisted.state.capital.compareTo(BigDecimal("245000.00")) shouldBe 0
        persisted.state.caixa.compareTo(BigDecimal("245000.00")) shouldBe 0

        val closed = getRequest<List<Map<String, Any>>> { path = "/months" }
        closed.single()["period"] shouldBe "2026-10"
        closed.single()["status"] shouldBe "CLOSED"

        client.post("${appBaseUrl()}/month/current/close").status shouldBe HttpStatusCode.NotFound

        shouldThrow<SnapshotAlreadyExistsException> {
            snapshots.save(month.month.id, persisted.state)
        }
    }

    "closing a past month freezes the book as of its last day, not today's" {
        val institution = getBean<InstitutionService>().create(InstitutionCreation("XP INVESTIMENTOS"))
        getBean<TradeService>().createManual(
            TradeCreation(
                ticker = "ITUB4",
                side = TradeSide.BUY,
                date = LocalDate.parse("2026-09-05"),
                venue = "VISTA",
                quantity = BigDecimal("100"),
                unitPrice = BigDecimal("10"),
                institutionId = institution.id,
            ),
        )
        getBean<ICatalogRepository>().upsertAll(listOf(catalogEntry("ITUB4")))
        // A Sep month-end close and a much later Oct close: the snapshot must take the Sep one.
        getBean<IQuoteRepository>().upsertAll(
            listOf(
                quoteOn("ITUB4", "2026-09-30", "12"),
                quoteOn("ITUB4", "2026-10-20", "99"),
            ),
        )
        val month = getBean<MonthService>().open(
            MonthCreation(
                period = YearMonth.parse("2026-09"),
                capital = BigDecimal("5000"),
                floor = BigDecimal.ZERO,
            ),
        )
        getBean<MonthService>().replaceCurrentTargets(
            TargetsWrite(
                classes = listOf(ClassTarget(AssetClass.ACOES, BigDecimal("100"))),
                strategies = emptyList(),
                subClasses = emptyList(),
            ),
        )

        val response = getBean<HttpClient>().post("${appBaseUrl()}/month/current/close")

        response.status shouldBe HttpStatusCode.OK
        val persisted = getBean<ISnapshotRepository>().fetchByMonth(month.month.id)!!
        persisted.state.period shouldBe YearMonth.parse("2026-09")
        persisted.state.holdings.single().ticker shouldBe "ITUB4"
        persisted.state.holdings.single().quantity.compareTo(BigDecimal("100")) shouldBe 0
        val acoes = persisted.state.classes.first { it.assetClass == AssetClass.ACOES }
        // 100 units × the 2026-09-30 close (R$ 12), never the later R$ 99 close.
        acoes.actual.compareTo(BigDecimal("1200.00")) shouldBe 0
        persisted.state.caixa.compareTo(BigDecimal("3800.00")) shouldBe 0
        getBean<MonthService>().fetchCurrent() shouldBe null
    }

    "closing the month freezes a slice per strategy, the bucket included" {
        val (monthId, bucketId) = openMonthWithAttributedHolding()

        val response = getBean<HttpClient>().post("${appBaseUrl()}/month/current/close")

        response.status shouldBe HttpStatusCode.OK
        val persisted = getBean<ISnapshotRepository>().fetchByMonth(monthId)!!
        val slices = persisted.state.strategies.associateBy { it.strategyId }
        slices.size shouldBe 2
        val bucket = slices.getValue(bucketId)
        bucket.strategy shouldBe "Legado"
        bucket.kind shouldBe StrategyKind.MANUAL
        bucket.valueEnd.compareTo(BigDecimal("1000.00")) shouldBe 0
        bucket.flow.compareTo(BigDecimal.ZERO) shouldBe 0
        val report = slices.values.single { it.kind == StrategyKind.REPORT_DRIVEN }
        report.strategy shouldBe "Top Dividendos"
        report.valueEnd.compareTo(BigDecimal.ZERO) shouldBe 0
        val acoes = persisted.state.classes.first { it.assetClass == AssetClass.ACOES }
        acoes.actual.compareTo(BigDecimal("1000.00")) shouldBe 0
        acoes.unattributed.compareTo(BigDecimal.ZERO) shouldBe 0
    }

    "rejecting the pending transfer releases the close gate" {
        val monthId = openMonthWithPendingTransfer()
        val orders = getBean<OrderLifecycleService>()
        orders.refresh()
        val pending = orders.fetch()!!.transfers.single { it.status == TransferStatus.PENDING }
        val client = getBean<HttpClient>()

        client.post("${appBaseUrl()}/orders/transfers/${pending.id}/reject").status shouldBe
            HttpStatusCode.OK

        val closed = client.post("${appBaseUrl()}/month/current/close")

        closed.status shouldBe HttpStatusCode.OK
        (getBean<ISnapshotRepository>().fetchByMonth(monthId) != null) shouldBe true
        getBean<MonthService>().fetchCurrent() shouldBe null
    }

    "a pending transfer blocks the close and leaves the month open" {
        val monthId = openMonthWithPendingTransfer()
        val client = getBean<HttpClient>()

        val response = client.post("${appBaseUrl()}/month/current/close")

        response.status shouldBe HttpStatusCode.Conflict
        val body = response.body<Map<String, Any>>()
        body["error"] shouldBe "pending-transfers"
        @Suppress("UNCHECKED_CAST")
        val pending = body["pending_transfers"] as List<Map<String, Any>>
        pending.single()["ticker"] shouldBe "ITUB4"
        pending.single()["from_strategy"] shouldBe "Small Caps"
        pending.single()["to_strategy"] shouldBe "Top Dividendos"

        getBean<MonthService>().fetchCurrent()!!.month.id shouldBe monthId
        getBean<ISnapshotRepository>().fetchByMonth(monthId) shouldBe null
    }
})

private val period = YearMonth.parse("2026-10")

// Two slices of one ticker, 150 units apart, at R$10 — the donor's 50-unit transfer is worth exactly
// R$500, so the threshold leaves it pending for a human.
private suspend fun openMonthWithPendingTransfer(): Int {
    seedBoughtPosition(quantity = BigDecimal("200"))
    val top = getBean<StrategyService>().create(
        StrategyCreation("Top Dividendos", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN),
    )
    val small = getBean<StrategyService>().create(
        StrategyCreation("Small Caps", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN),
    )
    activateEdition(top.id, listOf(EditionEntry("ITUB4", BigDecimal("100"))))
    activateEdition(small.id, listOf(EditionEntry("ITUB4", BigDecimal("100"))))

    val month = getBean<MonthService>().open(
        MonthCreation(period = period, capital = BigDecimal("1000"), floor = BigDecimal.ZERO),
    )
    getBean<MonthService>().replaceCurrentTargets(targets(top.id, small.id))
    getBean<AttributionService>().setSlice("ITUB4", AttributionSliceCreation(small.id, BigDecimal("200")))
    return month.month.id
}

// One report strategy that targets nothing and the manual bucket owning the whole position — the
// close has no transfer to gate on, so the snapshot freezes both slices.
private suspend fun openMonthWithAttributedHolding(): Pair<Int, Int> {
    seedBoughtPosition(quantity = BigDecimal("100"))
    val top = getBean<StrategyService>().create(
        StrategyCreation("Top Dividendos", AssetClass.ACOES, StrategyKind.REPORT_DRIVEN),
    )
    val bucket = getBean<StrategyService>().create(
        StrategyCreation("Legado", AssetClass.ACOES, StrategyKind.MANUAL),
    )

    val month = getBean<MonthService>().open(
        MonthCreation(period = period, capital = BigDecimal("1000"), floor = BigDecimal.ZERO),
    )
    getBean<MonthService>().replaceCurrentTargets(
        TargetsWrite(
            classes = listOf(ClassTarget(AssetClass.ACOES, BigDecimal("100"))),
            strategies = listOf(StrategyTargetWrite(top.id, BigDecimal("0"))),
            subClasses = emptyList(),
        ),
    )
    getBean<AttributionService>().setSlice("ITUB4", AttributionSliceCreation(bucket.id, BigDecimal("100")))
    return month.month.id to bucket.id
}

private suspend fun seedBoughtPosition(quantity: BigDecimal) {
    val institution = getBean<InstitutionService>().create(InstitutionCreation("XP INVESTIMENTOS"))
    getBean<TradeService>().createManual(
        TradeCreation(
            ticker = "ITUB4",
            side = TradeSide.BUY,
            date = LocalDate.parse("2026-10-05"),
            venue = "VISTA",
            quantity = quantity,
            unitPrice = BigDecimal("10"),
            institutionId = institution.id,
        ),
    )
    getBean<ICatalogRepository>().upsertAll(listOf(catalogEntry("ITUB4")))
    getBean<IQuoteRepository>().upsertAll(listOf(quote("ITUB4")))
}

private fun catalogEntry(ticker: String) = CatalogEntry(
    ticker = ticker,
    shortName = ticker,
    bdiType = "02",
    isin = null,
    assetKind = AssetKind.STOCK,
    assetClass = AssetClass.ACOES,
    firstSeen = LocalDate.parse("2026-10-05"),
    lastSeen = LocalDate.parse("2026-10-05"),
)

private fun quote(ticker: String) = quoteOn(ticker, "2026-10-05", "10")

private fun quoteOn(ticker: String, date: String, close: String) = Quote(
    ticker = ticker,
    date = LocalDate.parse(date),
    close = BigDecimal(close),
    source = QuoteSource.COTAHIST,
)

private fun targets(topId: Int, smallId: Int) = TargetsWrite(
    classes = listOf(ClassTarget(AssetClass.ACOES, BigDecimal("100"))),
    strategies = listOf(
        StrategyTargetWrite(topId, BigDecimal("50")),
        StrategyTargetWrite(smallId, BigDecimal("50")),
    ),
    subClasses = emptyList(),
)

// The strategy's ACTIVE Edition for the close's month — the source of its ticker leaves.
private suspend fun activateEdition(strategyId: Int, entries: List<EditionEntry>) {
    getBean<StrategyService>().importEdition(
        strategyId,
        ParsedStrategyReport(referenceMonth = period, parser = "test", entries = entries),
    )
    getBean<StrategyService>().activateEdition(strategyId, period, entries)
}
