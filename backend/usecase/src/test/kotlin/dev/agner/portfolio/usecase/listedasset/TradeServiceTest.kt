package dev.agner.portfolio.usecase.listedasset

import dev.agner.portfolio.usecase.buy
import dev.agner.portfolio.usecase.configuration.ITransactionTemplate
import dev.agner.portfolio.usecase.listedasset.model.Trade
import dev.agner.portfolio.usecase.listedasset.model.TradeCreation
import dev.agner.portfolio.usecase.listedasset.model.TradeLedgerCursor
import dev.agner.portfolio.usecase.listedasset.model.TradeLedgerFilter
import dev.agner.portfolio.usecase.listedasset.model.TradeSide
import dev.agner.portfolio.usecase.listedasset.model.TradeSource
import dev.agner.portfolio.usecase.listedasset.model.TradeTickerFilter
import dev.agner.portfolio.usecase.listedasset.repository.ITradeRepository
import dev.agner.portfolio.usecase.rename
import dev.agner.portfolio.usecase.sell
import dev.agner.portfolio.usecase.tickerAliases
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import io.mockk.slot
import kotlinx.datetime.LocalDate
import java.math.BigDecimal

class TradeServiceTest : StringSpec({
    val repository = mockk<ITradeRepository>(relaxed = true)
    val positionService = mockk<PositionService>(relaxed = true)
    val transaction = CountingTransaction()
    val gaps = mockk<GapService>(relaxed = true)
    val rightsAllotments = mockk<RightsAllotmentService>(relaxed = true)
    val service = TradeService(repository, positionService, gaps, tickerAliases(), rightsAllotments, transaction)

    beforeTest {
        clearAllMocks()
        transaction.count = 0
    }

    "createManual normalizes the ticker and saves a manual trade at the next ordinal" {
        coEvery { repository.fetchByKey(any()) } returns emptyList()
        val captured = slot<TradeCreation>()
        coEvery { repository.save(capture(captured), any(), any()) } returns savedManual

        service.createManual(creation(ticker = "petr4f")) shouldBe savedManual

        captured.captured.ticker shouldBe "PETR4"
        coVerify(exactly = 1) { repository.save(any(), TradeSource.MANUAL, 1) }
    }

    "createManual canonicalizes a retired code at the write boundary" {
        val aliased = TradeService(
            repository,
            positionService,
            gaps,
            tickerAliases(rename("OLD3", "NEW3")),
            rightsAllotments,
            transaction,
        )
        coEvery { repository.fetchByKey(any()) } returns emptyList()
        val captured = slot<TradeCreation>()
        coEvery { repository.save(capture(captured), any(), any()) } returns savedManual.copy(ticker = "NEW3")

        aliased.createManual(creation(ticker = "OLD3"))

        captured.captured.ticker shouldBe "NEW3"
        coVerify { positionService.reproject("NEW3") }
    }

    "fetchAll presents the canonical ticker and keeps the imported code as provenance" {
        val aliased = TradeService(
            repository,
            positionService,
            gaps,
            tickerAliases(rename("OLD3", "NEW3")),
            rightsAllotments,
            transaction,
        )
        coEvery { repository.fetchAll() } returns listOf(buy(id = 1, ticker = "OLD3"))

        val rows = aliased.fetchAll()

        rows.single().ticker shouldBe "NEW3"
        rows.single().originalTicker shouldBe "OLD3"
    }

    "createManual assigns the next ordinal when manual trades already share the tuple" {
        coEvery { repository.fetchByKey(any()) } returns listOf(manualTrade(1), manualTrade(2))
        coEvery { repository.save(any(), any(), any()) } returns savedManual

        service.createManual(creation())

        coVerify(exactly = 1) { repository.save(any(), TradeSource.MANUAL, 3) }
    }

    "createManual refuses a trade that dupes an already-imported B3 row" {
        coEvery { repository.fetchByKey(any()) } returns listOf(importedTrade(1))

        shouldThrow<DuplicateTradeException> { service.createManual(creation()) }

        coVerify(exactly = 0) { repository.save(any(), any(), any()) }
    }

    "a rights sale asks for a receipt before the sale is written" {
        coEvery { repository.fetchByKey(any()) } returns emptyList()
        coEvery { repository.save(any(), any(), any()) } returns savedManual

        service.createManual(creation(ticker = "RBRP12", side = TradeSide.SELL, quantity = "10"))

        coVerifyOrder {
            rightsAllotments.ensureReceipt("RBRP12", any(), any())
            repository.save(any(), TradeSource.MANUAL, 1)
        }
    }

    "a buy never asks for a rights receipt" {
        coEvery { repository.fetchByKey(any()) } returns emptyList()
        coEvery { repository.save(any(), any(), any()) } returns savedManual

        service.createManual(creation())

        coVerify(exactly = 0) { rightsAllotments.ensureReceipt(any(), any(), any()) }
    }

    "createManual reprojects the position inside the transaction" {
        coEvery { repository.fetchByKey(any()) } returns emptyList()
        coEvery { repository.save(any(), any(), any()) } returns savedManual

        service.createManual(creation())

        coVerify(exactly = 1) { positionService.reproject("PETR4") }
        transaction.count shouldBe 1
    }

    "reconcile creates the occurrences past the ledger at the next ordinal, normalizing the ticker" {
        coEvery { repository.fetchByKey(any()) } returns emptyList()
        coEvery { repository.save(any(), any(), any()) } returns savedImported

        service.reconcile(listOf(creation(ticker = "alup11f")))

        coVerify(exactly = 1) { repository.save(match { it.ticker == "ALUP11" }, TradeSource.B3_IMPORT, 1) }
    }

    "reconcile skips the occurrences the ledger already holds and creates the ones past it" {
        coEvery { repository.fetchByKey(any()) } returns listOf(importedTrade(1))
        coEvery { repository.save(any(), any(), any()) } returns savedImported

        // Two identical rows: the first is already in the ledger (dedup), the second is a new
        // occurrence and is created at ordinal 2.
        service.reconcile(listOf(creation(), creation()))

        coVerify(exactly = 1) { repository.save(any(), TradeSource.B3_IMPORT, 2) }
    }

    "reconcile marks an unconfirmed manual trade that an imported row matches as confirmed by B3" {
        val manual = manualTrade(1)
        coEvery { repository.fetchByKey(any()) } returns listOf(manual)

        service.reconcile(listOf(creation()))

        coVerify(exactly = 1) { repository.confirmByB3(manual.id) }
        coVerify(exactly = 0) { repository.save(any(), any(), any()) }
    }

    "reconcile leaves an already-confirmed manual trade alone" {
        coEvery { repository.fetchByKey(any()) } returns listOf(manualTrade(1).copy(confirmedByB3 = true))

        service.reconcile(listOf(creation()))

        coVerify(exactly = 0) { repository.confirmByB3(any()) }
        coVerify(exactly = 0) { repository.save(any(), any(), any()) }
    }

    "reconcile reprojects the position only when it wrote a new occurrence" {
        coEvery { repository.fetchByKey(any()) } returns emptyList()
        coEvery { repository.save(any(), any(), any()) } returns savedImported

        service.reconcile(listOf(creation()))

        coVerify(exactly = 1) { positionService.reproject("PETR4") }
    }

    "reconcile leaves the position untouched when nothing new was written" {
        coEvery { repository.fetchByKey(any()) } returns listOf(importedTrade(1))

        service.reconcile(listOf(creation()))

        coVerify(exactly = 0) { positionService.reproject(any()) }
    }

    "reconcile reprojects each distinct ticker once across a batch's natural keys" {
        coEvery { repository.fetchByKey(any()) } returns emptyList()
        coEvery { repository.save(any(), any(), any()) } returns savedImported
        val first = LocalDate.parse("2026-10-14")
        val second = LocalDate.parse("2026-10-15")
        val third = LocalDate.parse("2026-10-16")

        // Three keys on PETR4 (one per day) plus one on VALE3: the whole-window shape that made the
        // apply O(n²). Each key's first occurrence is written at ordinal 1.
        service.reconcile(
            listOf(
                creation(date = first),
                creation(date = second),
                creation(date = third),
                creation(ticker = "VALE3", date = first),
            ),
        )

        coVerify(exactly = 1) {
            repository.save(match { it.ticker == "PETR4" && it.date == first }, TradeSource.B3_IMPORT, 1)
        }
        coVerify(exactly = 1) {
            repository.save(match { it.ticker == "PETR4" && it.date == second }, TradeSource.B3_IMPORT, 1)
        }
        coVerify(exactly = 1) {
            repository.save(match { it.ticker == "PETR4" && it.date == third }, TradeSource.B3_IMPORT, 1)
        }
        coVerify(exactly = 1) {
            repository.save(match { it.ticker == "VALE3" }, TradeSource.B3_IMPORT, 1)
        }
        coVerify(exactly = 1) { positionService.reproject("PETR4") }
        coVerify(exactly = 1) { positionService.reproject("VALE3") }
        coVerify(exactly = 1) { gaps.reconcile("PETR4") }
        coVerify(exactly = 1) { gaps.reconcile("VALE3") }
    }

    "reconcile reprojects one paper once when its batch carries a retired and a current code" {
        val aliased = TradeService(
            repository,
            positionService,
            gaps,
            tickerAliases(rename("OLD3", "NEW3")),
            rightsAllotments,
            transaction,
        )
        coEvery { repository.fetchByKey(any()) } returns emptyList()
        coEvery { repository.save(any(), any(), any()) } returns savedImported

        aliased.reconcile(listOf(creation(ticker = "OLD3"), creation(ticker = "NEW3")))

        coVerify(exactly = 1) { positionService.reproject("NEW3") }
        coVerify(exactly = 0) { positionService.reproject("OLD3") }
        coVerify(exactly = 1) { gaps.reconcile("NEW3") }
        coVerify(exactly = 0) { gaps.reconcile("OLD3") }
    }

    "reconcile leaves a ticker's position untouched when its whole batch is deduplicated" {
        coEvery { repository.fetchByKey(any()) } returns listOf(importedTrade(1))

        service.reconcile(
            listOf(
                creation(date = LocalDate.parse("2026-10-14")),
                creation(date = LocalDate.parse("2026-10-15")),
            ),
        )

        coVerify(exactly = 0) { positionService.reproject(any()) }
        coVerify(exactly = 0) { gaps.reconcile(any()) }
    }

    "fetchAllBy looks the ticker up under its normalized key" {
        coEvery { repository.fetchAllBy(any()) } returns emptyList()

        service.fetchAllBy("petr4f")

        coVerify(exactly = 1) { repository.fetchAllBy("PETR4") }
    }

    "fetchLedger normalizes the ticker and exposes the filter's total beside the page" {
        val captured = slot<TradeLedgerFilter>()
        coEvery { repository.fetchLedger(capture(captured)) } returns
            listOf(
                sell(id = 3, date = "2026-10-03"),
                buy(id = 2, date = "2026-10-02"),
                buy(id = 1, date = "2026-10-01"),
            )
        coEvery { repository.countLedger(any()) } returns 7
        coEvery { repository.sumLedgerFinancial(any()) } returns BigDecimal("1234.56")

        val page = service.fetchLedger(TradeLedgerFilter(ticker = TradeTickerFilter.Search("petr4f"), limit = 2))

        captured.captured.ticker shouldBe TradeTickerFilter.Search("PETR4")
        page.rows.map { it.id } shouldBe listOf(3, 2)
        page.nextCursor shouldBe "2026-10-02:2"
        page.total shouldBe 7
        page.financialTotal shouldBe BigDecimal("1234.56")
    }

    "fetchLedger leaves the cursor absent on the last page" {
        coEvery { repository.fetchLedger(any()) } returns
            listOf(buy(id = 2, date = "2026-10-02"), buy(id = 1, date = "2026-10-01"))
        coEvery { repository.countLedger(any()) } returns 2
        coEvery { repository.sumLedgerFinancial(any()) } returns BigDecimal("200")

        val page = service.fetchLedger(TradeLedgerFilter(limit = 2))

        page.rows.map { it.id } shouldBe listOf(2, 1)
        page.nextCursor shouldBe null
        page.total shouldBe 2
        page.financialTotal shouldBe BigDecimal("200")
    }

    "fetchLedger sends a blank ticker as no ticker filter" {
        val captured = slot<TradeLedgerFilter>()
        coEvery { repository.fetchLedger(capture(captured)) } returns emptyList()
        coEvery { repository.countLedger(any()) } returns 0
        coEvery { repository.sumLedgerFinancial(any()) } returns BigDecimal.ZERO

        service.fetchLedger(TradeLedgerFilter(ticker = TradeTickerFilter.Search("   ")))

        captured.captured.ticker shouldBe null
    }

    "fetchLedger passes the cursor and side through unchanged" {
        val captured = slot<TradeLedgerFilter>()
        coEvery { repository.fetchLedger(capture(captured)) } returns emptyList()
        coEvery { repository.countLedger(any()) } returns 0
        coEvery { repository.sumLedgerFinancial(any()) } returns BigDecimal.ZERO
        val cursor = TradeLedgerCursor(LocalDate.parse("2026-10-02"), 2)

        service.fetchLedger(TradeLedgerFilter(side = TradeSide.SELL, after = cursor))

        captured.captured.side shouldBe TradeSide.SELL
        captured.captured.after shouldBe cursor
    }
})

private class CountingTransaction : ITransactionTemplate {
    var count = 0

    override suspend fun <T> execute(block: suspend () -> T): T {
        count++
        return block()
    }
}

private fun creation(
    ticker: String = "PETR4",
    side: TradeSide = TradeSide.BUY,
    quantity: String = "100",
    date: LocalDate = LocalDate.parse("2026-10-14"),
) = TradeCreation(
    ticker = ticker,
    side = side,
    date = date,
    venue = "VISTA",
    quantity = BigDecimal(quantity),
    unitPrice = BigDecimal("48.92"),
    institutionId = 1,
)

private fun manualTrade(ordinal: Int) = Trade.Buy(
    id = 7,
    ticker = "PETR4",
    date = LocalDate.parse("2026-10-14"),
    venue = "VISTA",
    quantity = BigDecimal("100"),
    unitPrice = BigDecimal("48.92"),
    institutionId = 1,
    fee = null,
    source = TradeSource.MANUAL,
    confirmedByB3 = false,
    ordinal = ordinal,
)

private fun importedTrade(ordinal: Int) = manualTrade(ordinal).copy(source = TradeSource.B3_IMPORT)

private val savedManual = manualTrade(1)
private val savedImported = importedTrade(1)
