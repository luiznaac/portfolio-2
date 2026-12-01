package dev.agner.portfolio.usecase.listedasset

import dev.agner.portfolio.usecase.corporateaction.model.CorporateAction
import dev.agner.portfolio.usecase.corporateaction.repository.ICorporateActionRepository
import dev.agner.portfolio.usecase.listedasset.model.CustodyPosition
import dev.agner.portfolio.usecase.listedasset.model.Gap
import dev.agner.portfolio.usecase.listedasset.model.GapCreation
import dev.agner.portfolio.usecase.listedasset.model.GapStatus
import dev.agner.portfolio.usecase.listedasset.model.Position
import dev.agner.portfolio.usecase.listedasset.model.Trade
import dev.agner.portfolio.usecase.listedasset.repository.IGapRepository
import dev.agner.portfolio.usecase.listedasset.repository.ITradeRepository
import dev.agner.portfolio.usecase.quotes.QuoteService
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.datetime.LocalDate
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

// The custody snapshot is the import assistant's POSITIONS apply: every delta the ledger cannot
// explain becomes a GAP, and the tickers the gaps explain are replayed to the snapshot. The
// divergence is recorded, never a blocker — reconciliation (pricing the gap) stays a separate act.
class CustodySnapshotServiceTest : StringSpec({

    "an upward custody delta becomes a buy gap at the current close" {
        val saved = slot<GapCreation>()
        val gaps = mockk<IGapRepository>(relaxed = true)
        coEvery { gaps.save(capture(saved)) } answers { saved.captured.toGap() }
        val service = service(
            ledger = listOf(Position("PETR4", BigDecimal("100"), BigDecimal("10"))),
            gaps = gaps,
            close = BigDecimal("12"),
        )

        service.apply(listOf(CustodyPosition("PETR4", BigDecimal("150"))))

        val buy = saved.captured as GapCreation.MissingBuy
        buy.ticker shouldBe "PETR4"
        buy.quantity.compareTo(BigDecimal("50")) shouldBe 0
        buy.unitPrice.compareTo(BigDecimal("12")) shouldBe 0
    }

    "a downward custody delta becomes an unpriced sell gap with pending proceeds" {
        val saved = slot<GapCreation>()
        val gaps = mockk<IGapRepository>(relaxed = true)
        coEvery { gaps.save(capture(saved)) } answers { saved.captured.toGap() }
        val service = service(
            ledger = listOf(Position("PETR4", BigDecimal("100"), BigDecimal("10"))),
            gaps = gaps,
        )

        service.apply(listOf(CustodyPosition("PETR4", BigDecimal("60"))))

        val sale = saved.captured as GapCreation.MissingSale
        sale.quantity.compareTo(BigDecimal("40")) shouldBe 0
        saved.captured shouldBe GapCreation.MissingSale("PETR4", sale.date, sale.quantity)
    }

    "a ledger ticker the snapshot drops becomes a full sell gap" {
        val saved = slot<GapCreation>()
        val gaps = mockk<IGapRepository>(relaxed = true)
        coEvery { gaps.save(capture(saved)) } answers { saved.captured.toGap() }
        val service = service(
            ledger = listOf(Position("VALE3", BigDecimal("30"), BigDecimal("10"))),
            gaps = gaps,
        )

        service.apply(listOf(CustodyPosition("PETR4", BigDecimal("10"))))

        val sale = saved.captured as GapCreation.MissingSale
        sale.ticker shouldBe "VALE3"
        sale.quantity.compareTo(BigDecimal("30")) shouldBe 0
    }

    "an aligned ticker opens no gap" {
        val gaps = mockk<IGapRepository>(relaxed = true)
        val service = service(
            ledger = listOf(Position("PETR4", BigDecimal("100"), BigDecimal("10"))),
            gaps = gaps,
        )

        service.apply(listOf(CustodyPosition("PETR4", BigDecimal("100"))))

        coVerify(exactly = 0) { gaps.save(any()) }
    }

    "apply replays every ticker a gap explains and leaves the aligned ones untouched" {
        val saved = slot<GapCreation>()
        val gaps = mockk<IGapRepository>(relaxed = true)
        coEvery { gaps.save(capture(saved)) } answers { saved.captured.toGap() }
        val positions = mockk<PositionService>(relaxed = true)
        coEvery { positions.fetchAll() } returns listOf(
            Position("PETR4", BigDecimal("100"), BigDecimal("10")),
            Position("VALE3", BigDecimal("50"), BigDecimal("10")),
        )
        val service = service(positions = positions, gaps = gaps)

        service.apply(
            listOf(
                CustodyPosition("PETR4", BigDecimal("150")),
                CustodyPosition("VALE3", BigDecimal("50")),
            ),
        )

        coVerify { positions.reproject("PETR4") }
        coVerify(exactly = 0) { positions.reproject("VALE3") }
    }

    "an unpriceable upward delta opens no gap and leaves the position untouched" {
        val gaps = mockk<IGapRepository>(relaxed = true)
        val positions = mockk<PositionService>(relaxed = true)
        coEvery { positions.fetchAll() } returns emptyList<Position>()
        val service = service(positions = positions, gaps = gaps)

        service.apply(listOf(CustodyPosition("PETR4", BigDecimal("100"))))

        coVerify(exactly = 0) { gaps.save(any()) }
        coVerify(exactly = 0) { positions.reproject(any()) }
    }

    "a dated apply reconciles against the position through the date, not the stored projection" {
        val saved = slot<GapCreation>()
        val gaps = mockk<IGapRepository>(relaxed = true)
        coEvery { gaps.save(capture(saved)) } answers { saved.captured.toGap() }
        val service = service(
            ledger = listOf(Position("PETR4", BigDecimal("150"), BigDecimal("10"))),
            through = listOf(Position("PETR4", BigDecimal("100"), BigDecimal("10"))),
            gaps = gaps,
        )

        service.apply(listOf(CustodyPosition("PETR4", BigDecimal("120"))), AS_OF)

        val buy = saved.captured as GapCreation.MissingBuy
        buy.quantity.compareTo(BigDecimal("20")) shouldBe 0
    }

    "a dated missing buy is priced at the close on the date and dated at the snapshot" {
        val saved = slot<GapCreation>()
        val gaps = mockk<IGapRepository>(relaxed = true)
        coEvery { gaps.save(capture(saved)) } answers { saved.captured.toGap() }
        val service = service(
            ledger = emptyList(),
            through = emptyList(),
            gaps = gaps,
            close = BigDecimal("99"),
            closeOn = BigDecimal("12"),
        )

        service.apply(listOf(CustodyPosition("PETR4", BigDecimal("100"))), AS_OF)

        val buy = saved.captured as GapCreation.MissingBuy
        buy.unitPrice.compareTo(BigDecimal("12")) shouldBe 0
        buy.date shouldBe AS_OF
    }

    "a dated missing sale stays unpriced, dated at the snapshot, with its proceeds pending" {
        val saved = slot<GapCreation>()
        val gaps = mockk<IGapRepository>(relaxed = true)
        coEvery { gaps.save(capture(saved)) } answers { saved.captured.toGap() }
        val service = service(
            ledger = listOf(Position("PETR4", BigDecimal("100"), BigDecimal("10"))),
            through = listOf(Position("PETR4", BigDecimal("100"), BigDecimal("10"))),
            gaps = gaps,
        )

        service.apply(listOf(CustodyPosition("PETR4", BigDecimal("60"))), AS_OF)

        val sale = saved.captured as GapCreation.MissingSale
        sale.quantity.compareTo(BigDecimal("40")) shouldBe 0
        sale.date shouldBe AS_OF
        saved.captured.toGap().let { it as Gap.Sell }.realizedPending shouldBe true
    }

    "an undated apply keeps the stored projection and dates the gap today" {
        val saved = slot<GapCreation>()
        val gaps = mockk<IGapRepository>(relaxed = true)
        coEvery { gaps.save(capture(saved)) } answers { saved.captured.toGap() }
        val service = service(
            ledger = listOf(Position("PETR4", BigDecimal("100"), BigDecimal("10"))),
            gaps = gaps,
        )

        service.apply(listOf(CustodyPosition("PETR4", BigDecimal("150"))))

        (saved.captured as GapCreation.MissingBuy).date shouldBe TODAY
    }
})

private fun GapCreation.toGap(): Gap = when (this) {
    is GapCreation.MissingBuy -> Gap.Buy(1, ticker, date, quantity, unitPrice, GapStatus.OPEN)
    is GapCreation.MissingSale -> Gap.Sell(1, ticker, date, quantity, null, GapStatus.OPEN)
}

private val AS_OF = LocalDate.parse("2026-02-28")
private val TODAY = LocalDate.parse("2026-11-30")
private val FIXED_CLOCK: Clock = Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC)

private fun service(
    ledger: List<Position> = emptyList(),
    through: List<Position> = emptyList(),
    positions: PositionService = mockk<PositionService>(relaxed = true).also {
        coEvery { it.fetchAll() } returns ledger
        coEvery { it.fetchThrough(any()) } returns through
    },
    gaps: IGapRepository = mockk(relaxed = true),
    close: BigDecimal? = null,
    closeOn: BigDecimal? = null,
): CustodySnapshotService {
    val quotes = mockk<QuoteService>(relaxed = true)
    coEvery { quotes.latestClose(any()) } returns close
    coEvery { quotes.latestCloseOn(any(), any()) } returns closeOn
    return CustodySnapshotService(
        positions = positions,
        gaps = gaps,
        trades = mockk<ITradeRepository>(relaxed = true).also {
            coEvery { it.fetchAll() } returns emptyList<Trade>()
        },
        corporateActions = mockk<ICorporateActionRepository>(relaxed = true).also {
            coEvery { it.fetchAll() } returns emptyList<CorporateAction>()
        },
        quotes = quotes,
        clock = FIXED_CLOCK,
    )
}
