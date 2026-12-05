package dev.agner.portfolio.integrationTest.tests

import dev.agner.portfolio.integrationTest.config.ClockMock
import dev.agner.portfolio.integrationTest.config.IntegrationTest
import dev.agner.portfolio.integrationTest.helpers.getBean
import dev.agner.portfolio.usecase.import.ImportService
import dev.agner.portfolio.usecase.import.model.ImportDestination
import dev.agner.portfolio.usecase.import.model.ImportDestinationObject
import dev.agner.portfolio.usecase.import.model.ImportRowPayload
import dev.agner.portfolio.usecase.import.model.ImportSource
import dev.agner.portfolio.usecase.listedasset.GapService
import dev.agner.portfolio.usecase.listedasset.PositionService
import dev.agner.portfolio.usecase.listedasset.model.Gap
import dev.agner.portfolio.usecase.listedasset.model.TradeSide
import dev.agner.portfolio.usecase.listedasset.repository.IPositionRepository
import dev.agner.portfolio.usecase.quotes.model.Quote
import dev.agner.portfolio.usecase.quotes.model.QuoteSource
import dev.agner.portfolio.usecase.quotes.repository.IQuoteRepository
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import kotlinx.datetime.LocalDate
import java.math.BigDecimal
import java.time.Instant

// A custody snapshot's date is the whole point of the reconciliation: the delta it reports belongs to
// that day's book, so a trade imported after the snapshot must not explain it. This crosses the real
// MySQL round-trip, because the GAP's date, quantity and price are the columns the ADR turns on.
@IntegrationTest
class DatedCustodyReconciliationTest : StringSpec({

    beforeTest {
        every { ClockMock.clock.instant() } returns Instant.parse("2026-11-30T10:00:00Z")
    }

    "a dated snapshot measures the book through its own day and dates the gap with it" {
        importTrades(
            trade(date = "2020-01-10", quantity = "100", unitPrice = "10"),
            trade(date = "2020-03-10", quantity = "50", unitPrice = "20"),
        )
        // Two closes: the snapshot's day and a later one. A dated missing buy must take the former.
        getBean<IQuoteRepository>().upsertAll(
            listOf(quote("2020-02-27", "12"), quote("2020-03-05", "30")),
        )

        applyCustody(quantity = "120", asOf = SNAPSHOT_DATE)

        val gap = getBean<GapService>().fetchAll().single()
        val buy = gap as Gap.Buy
        buy.ticker shouldBe "PETR4"
        buy.date shouldBe SNAPSHOT_DATE
        buy.quantity.compareTo(BigDecimal("20")) shouldBe 0
        buy.unitPrice.compareTo(BigDecimal("12")) shouldBe 0

        // The stored projection carries the later trade and the historical GAP, so it stays today's
        // truth; the dated replay is what equals the snapshot.
        getBean<IPositionRepository>().fetchBy("PETR4")!!.quantity.compareTo(BigDecimal("170")) shouldBe 0
        getBean<PositionService>().fetchThrough(SNAPSHOT_DATE).single().quantity
            .compareTo(BigDecimal("120")) shouldBe 0
    }

    "a dated missing sale stays unpriced with its realized result pending" {
        importTrades(trade(date = "2020-01-10", quantity = "100", unitPrice = "10"))

        applyCustody(quantity = "60", asOf = SNAPSHOT_DATE)

        val sale = getBean<GapService>().fetchAll().single() as Gap.Sell
        sale.date shouldBe SNAPSHOT_DATE
        sale.quantity.compareTo(BigDecimal("40")) shouldBe 0
        sale.unitPrice shouldBe null
        sale.realizedPending shouldBe true
    }

    "with no snapshot date the apply keeps the stored projection and dates the gap at the run date" {
        importTrades(
            trade(date = "2020-01-10", quantity = "100", unitPrice = "10"),
            trade(date = "2020-03-10", quantity = "50", unitPrice = "20"),
        )

        applyCustody(quantity = "120")

        val sale = getBean<GapService>().fetchAll().single() as Gap.Sell
        sale.date shouldBe LocalDate.parse("2026-11-30")
        sale.quantity.compareTo(BigDecimal("30")) shouldBe 0
    }
})

private val SNAPSHOT_DATE = LocalDate.parse("2020-02-28")

private suspend fun importTrades(vararg rows: ImportRowPayload) {
    val service = getBean<ImportService>()
    val record = service.stage(
        ImportSource.B3_TRADES,
        "negociacao.xlsx",
        "trades-${rows.size}-${rows.first().date}",
        rows.toList(),
        ImportDestination(ImportDestinationObject.TRADES),
    ).record
    service.review(record.id)
    service.apply(record.id)
}

private suspend fun applyCustody(quantity: String, asOf: LocalDate? = null) {
    val service = getBean<ImportService>()
    val label = asOf?.toString() ?: "today"
    val record = service.stage(
        ImportSource.B3_POSITION,
        "posicao-$quantity-$label.xlsx",
        "custody-$quantity-$label",
        listOf(
            ImportRowPayload(
                date = asOf ?: LocalDate.parse("2026-11-30"),
                side = TradeSide.BUY,
                venue = "CUSTODIA",
                ticker = "PETR4",
                quantity = BigDecimal(quantity),
                unitPrice = BigDecimal.ZERO,
                institutionName = "CUSTODIA",
            ),
        ),
        ImportDestination(ImportDestinationObject.POSITIONS),
    ).record
    service.review(record.id, asOf)
    service.apply(record.id)
}

private fun trade(date: String, quantity: String, unitPrice: String) = ImportRowPayload(
    date = LocalDate.parse(date),
    side = TradeSide.BUY,
    venue = "VISTA",
    ticker = "PETR4",
    quantity = BigDecimal(quantity),
    unitPrice = BigDecimal(unitPrice),
    institutionName = "XP INVESTIMENTOS",
)

private fun quote(date: String, close: String) = Quote(
    ticker = "PETR4",
    date = LocalDate.parse(date),
    close = BigDecimal(close),
    source = QuoteSource.COTAHIST,
)
