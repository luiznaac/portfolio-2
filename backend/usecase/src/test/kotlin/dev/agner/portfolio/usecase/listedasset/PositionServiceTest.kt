package dev.agner.portfolio.usecase.listedasset

import dev.agner.portfolio.usecase.corporateAction
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionKind
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionSource
import dev.agner.portfolio.usecase.corporateaction.repository.ICorporateActionRepository
import dev.agner.portfolio.usecase.listedasset.model.Position
import dev.agner.portfolio.usecase.listedasset.model.Trade
import dev.agner.portfolio.usecase.listedasset.model.TradeSide
import dev.agner.portfolio.usecase.listedasset.model.TradeSource
import dev.agner.portfolio.usecase.listedasset.repository.IGapRepository
import dev.agner.portfolio.usecase.listedasset.repository.IPositionRepository
import dev.agner.portfolio.usecase.listedasset.repository.ITradeRepository
import dev.agner.portfolio.usecase.rename
import dev.agner.portfolio.usecase.sell
import dev.agner.portfolio.usecase.tickerAliases
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.datetime.LocalDate
import java.math.BigDecimal

class PositionServiceTest : StringSpec({
    val positions = mockk<IPositionRepository>(relaxed = true)
    val trades = mockk<ITradeRepository>(relaxed = true)
    val corporateActions = mockk<ICorporateActionRepository>(relaxed = true)
    val gaps = mockk<IGapRepository>(relaxed = true)
    val service = PositionService(positions, trades, corporateActions, gaps, tickerAliases())

    beforeTest { clearAllMocks() }

    "reproject replays the ticker's ledger and persists the result" {
        coEvery { trades.fetchAllBy("PETR4") } returns listOf(buy(quantity = "100", unitPrice = "10"))
        coEvery { corporateActions.fetchByTicker("PETR4") } returns emptyList()
        val saved = slot<Position>()
        coEvery { positions.save(capture(saved)) } returns Unit

        val position = service.reproject("petr4")

        position.ticker shouldBe "PETR4"
        position.quantity.compareTo(BigDecimal("100")) shouldBe 0
        position.averagePrice.compareTo(BigDecimal("10")) shouldBe 0
        saved.captured shouldBe position
    }

    "reprojectAll groups the whole ledger by ticker and saves one position each" {
        coEvery { corporateActions.fetchApplied() } returns emptyList()
        coEvery { trades.fetchAll() } returns listOf(
            buy(id = 1, ticker = "PETR4", quantity = "100", unitPrice = "10"),
            buy(id = 2, ticker = "VALE3", quantity = "50", unitPrice = "20"),
            buy(id = 3, ticker = "PETR4", quantity = "100", unitPrice = "20"),
        )

        val reprojected = service.reprojectAll()

        reprojected.map { it.ticker } shouldBe listOf("PETR4", "VALE3")
        reprojected.single { it.ticker == "PETR4" }.averagePrice.compareTo(BigDecimal("15")) shouldBe 0
        coVerify(exactly = 2) { positions.save(any()) }
    }

    "reprojectAll replays a paper whose only ledger entry is a corporate action" {
        coEvery { trades.fetchAll() } returns emptyList()
        coEvery { corporateActions.fetchApplied() } returns listOf(rightsAllotment())
        coEvery { gaps.fetchAll() } returns emptyList()
        val saved = slot<Position>()
        coEvery { positions.save(capture(saved)) } returns Unit

        val reprojected = service.reprojectAll()

        reprojected.single().let {
            it.ticker shouldBe "RBRP12"
            it.quantity.compareTo(BigDecimal("100")) shouldBe 0
            it.averagePrice.compareTo(BigDecimal.ZERO) shouldBe 0
        }
        saved.captured.ticker shouldBe "RBRP12"
    }

    // The documented one-off repair: the runbook neutralises the brapi duplicate's ratio, then this
    // reproject replays the paper to the single conversion. Idempotent — a second reproject is the
    // same position.
    "reprojectAll restores the single application on a book the repair neutralised" {
        val aliased = PositionService(
            positions,
            trades,
            corporateActions,
            gaps,
            tickerAliases(rename("SULA11", "RDOR3")),
        )
        coEvery { trades.fetchAll() } returns
            listOf(buy(id = 1, ticker = "SULA11", date = "2022-12-20", quantity = "1000", unitPrice = "10"))
        coEvery { corporateActions.fetchApplied() } returns listOf(
            corporateAction(
                CorporateActionKind.TICKER_CHANGE,
                id = 1,
                ticker = "SULA11",
                targetTicker = "RDOR3",
                ratio = null,
                exDate = "2022-12-26",
                source = CorporateActionSource.BRAPI,
            ),
            corporateAction(
                CorporateActionKind.INCORPORATION,
                id = 2,
                ticker = "RDOR3",
                targetTicker = "SULA11",
                ratio = "0.765",
                grantedQuantity = "765",
                exDate = "2022-12-27",
            ),
        )
        coEvery { gaps.fetchAll() } returns emptyList()
        coEvery { positions.save(any()) } returns Unit

        val first = aliased.reprojectAll().single()
        val second = aliased.reprojectAll().single()

        first.ticker shouldBe "RDOR3"
        first.quantity.compareTo(BigDecimal("765")) shouldBe 0
        // The cost basis is the single B3 application's: the trade's R$ 10 divided by the B3 ratio.
        first.averagePrice.compareTo(BigDecimal("13.071895")) shouldBe 0
        second shouldBe first
    }

    "reproject folds in the ticker's applied corporate actions" {
        coEvery { trades.fetchAllBy("PETR4") } returns listOf(buy(quantity = "100", unitPrice = "10"))
        coEvery { corporateActions.fetchByTicker("PETR4") } returns listOf(split())
        val saved = slot<Position>()
        coEvery { positions.save(capture(saved)) } returns Unit

        val position = service.reproject("PETR4")

        position.quantity.compareTo(BigDecimal("200")) shouldBe 0
        position.averagePrice.compareTo(BigDecimal("5")) shouldBe 0
        saved.captured shouldBe position
    }

    "fetchThrough replays the whole ledger through a date, excluding later entries" {
        coEvery { trades.fetchAll() } returns listOf(
            buy(id = 1, date = "2026-10-01", quantity = "100", unitPrice = "10"),
            buy(id = 2, date = "2026-10-20", quantity = "50", unitPrice = "20"),
        )
        coEvery { corporateActions.fetchApplied() } returns emptyList()
        coEvery { gaps.fetchAll() } returns emptyList()

        val positions = service.fetchThrough(LocalDate.parse("2026-10-14"))

        positions.single().let {
            it.ticker shouldBe "PETR4"
            it.quantity.compareTo(BigDecimal("100")) shouldBe 0
        }
    }

    "fetchThrough folds an open gap dated on the day and excludes a later one" {
        coEvery { trades.fetchAll() } returns listOf(buy(date = "2026-10-01", quantity = "100", unitPrice = "10"))
        coEvery { corporateActions.fetchApplied() } returns emptyList()
        coEvery { gaps.fetchAll() } returns listOf(
            gap(date = LocalDate.parse("2026-10-14"), side = TradeSide.BUY, quantity = "10", unitPrice = "12"),
            gap(id = 2, date = LocalDate.parse("2026-10-20"), side = TradeSide.BUY, quantity = "99", unitPrice = "12"),
        )

        val positions = service.fetchThrough(LocalDate.parse("2026-10-14"))

        positions.single().quantity.compareTo(BigDecimal("110")) shouldBe 0
    }

    "fetchThrough groups an old code and its successor into one canonical position" {
        val aliased = PositionService(
            positions,
            trades,
            corporateActions,
            gaps,
            tickerAliases(rename("OLD3", "NEW3")),
        )
        coEvery { trades.fetchAll() } returns listOf(
            buy(id = 1, ticker = "OLD3", date = "2026-10-01", quantity = "100", unitPrice = "10"),
            sell(id = 2, ticker = "NEW3", date = "2026-10-14", quantity = "40", unitPrice = "12"),
        )
        coEvery { corporateActions.fetchApplied() } returns emptyList()
        coEvery { gaps.fetchAll() } returns emptyList()

        val positions = aliased.fetchThrough(LocalDate.parse("2026-10-14"))

        positions.single().let {
            it.ticker shouldBe "NEW3"
            it.quantity.compareTo(BigDecimal("60")) shouldBe 0
        }
    }

    "fetchBy looks the ticker up under its normalized key" {
        coEvery { positions.fetchBy("PETR4") } returns storedPosition

        service.fetchBy("petr4f") shouldBe storedPosition

        coVerify(exactly = 1) { positions.fetchBy("PETR4") }
    }

    "fetchDetail returns the stored position with its ledger" {
        coEvery { positions.fetchBy("PETR4") } returns storedPosition
        coEvery { trades.fetchAllBy("PETR4") } returns listOf(buy())

        val detail = service.fetchDetail("petr4")

        detail?.position shouldBe storedPosition
        detail?.trades?.size shouldBe 1
    }

    "a buy under the old code and a sell under the new code replay into one canonical position" {
        val aliased = PositionService(
            positions,
            trades,
            corporateActions,
            mockk<IGapRepository>(relaxed = true),
            tickerAliases(rename("OLD3", "NEW3")),
        )
        coEvery { trades.fetchAllBy("OLD3") } returns
            listOf(buy(id = 1, ticker = "OLD3", quantity = "100", unitPrice = "10"))
        coEvery { trades.fetchAllBy("NEW3") } returns
            listOf(sell(id = 2, ticker = "NEW3", date = "2026-10-14", quantity = "40", unitPrice = "12"))
        coEvery { corporateActions.fetchByTicker(any()) } returns emptyList()
        coEvery { positions.save(any()) } returns Unit

        val position = aliased.reproject("NEW3")

        position.ticker shouldBe "NEW3"
        position.quantity.compareTo(BigDecimal("60")) shouldBe 0
        position.averagePrice.compareTo(BigDecimal("10")) shouldBe 0
        coVerify { positions.delete("OLD3") }
    }

    "fetchDetail returns null when the ticker has no position" {
        coEvery { positions.fetchBy("PETR4") } returns null

        service.fetchDetail("petr4") shouldBe null
    }
})

private val storedPosition = Position("PETR4", BigDecimal("100"), BigDecimal("10"))

private fun split() = corporateAction(CorporateActionKind.SPLIT, ratio = "2")

private fun rightsAllotment() = corporateAction(
    CorporateActionKind.RIGHTS_ALLOTMENT,
    ticker = "RBRP12",
    exDate = "2026-10-14",
    grantedQuantity = "100",
)

private fun buy(
    id: Int = 1,
    ticker: String = "PETR4",
    date: String = "2026-10-14",
    quantity: String = "100",
    unitPrice: String = "10",
) = Trade.Buy(
    id = id,
    ticker = ticker,
    date = LocalDate.parse(date),
    venue = "VISTA",
    quantity = BigDecimal(quantity),
    unitPrice = BigDecimal(unitPrice),
    institutionId = 1,
    fee = null,
    source = TradeSource.B3_IMPORT,
    confirmedByB3 = false,
    ordinal = id,
)
