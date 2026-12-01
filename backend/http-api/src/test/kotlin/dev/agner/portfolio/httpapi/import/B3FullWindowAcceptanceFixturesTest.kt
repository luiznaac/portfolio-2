package dev.agner.portfolio.httpapi.import

import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionKind
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionSource
import dev.agner.portfolio.usecase.income.model.IncomeType
import dev.agner.portfolio.usecase.income.model.Provenance
import dev.agner.portfolio.usecase.income.model.TaxNature
import dev.agner.portfolio.usecase.listedasset.model.TradeSide
import dev.agner.portfolio.usecase.plain
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import java.math.BigDecimal

// The full-window B3 exports for the real-data go-live: Negociação (trades, 2021-05-10 -> today),
// Movimentação (corporate actions and income, 2019-11-12 -> today) and Proventos (income,
// 2019-11-12 -> today). Each is compiled to the exact layout its running parser claims and pinned
// here, so the go-live acceptance uploads the same bytes and there is no second copy under docs.
class B3FullWindowAcceptanceFixturesTest : DescribeSpec({

    describe("the B3 negociação 2021-2026 acceptance fixture") {
        val fixture = loadAcceptanceFixture("b3-negociacao-2021-2026.xlsx")
        val parser = B3NegotiationParser()
        val rows = parser.parse(fixture.name, fixture.bytes)

        it("is claimed by the B3 negotiation parser") {
            parser.shouldExecute(fixture.name, fixture.bytes) shouldBe true
        }

        it("stages the six enumerated rows with no row-level error") {
            rows.map { row ->
                WindowTrade(
                    date = row.date.toString(),
                    side = row.side,
                    ticker = requireNotNull(row.ticker),
                    quantity = row.quantity.plain(),
                    unitPrice = row.unitPrice.plain(),
                )
            } shouldBe WINDOW_TRADES
            rows.map { it.error } shouldBe List(WINDOW_TRADES.size) { null }
        }

        it("spans the negotiation window with both venues and the fractional ticker normalized") {
            rows.first().date.toString() shouldBe "2021-05-10"
            rows.last().date.toString() shouldBe "2026-10-15"
            rows.map { it.venue }.toSet() shouldBe setOf("VISTA", "FRACIONARIO")
            rows.map { it.institutionName }.toSet() shouldBe setOf("XP INVESTIMENTOS")
        }
    }

    describe("the B3 movimentação 2019-2026 acceptance fixture") {
        val fixture = loadAcceptanceFixture("b3-movimentacao-2019-2026.xlsx")
        val parser = B3MovementsParser()
        val routing = parser.parse(fixture.name, fixture.bytes)

        it("is claimed by the B3 movimentações parser") {
            parser.shouldExecute(fixture.name, fixture.bytes) shouldBe true
        }

        it("routes the bonus and split to actions and the two cash events to income") {
            routing.trades shouldBe emptyList()
            routing.corporateActions.map { it.ticker to it.kind } shouldBe listOf(
                "PETR4" to CorporateActionKind.BONUS_SHARES,
                "VALE3" to CorporateActionKind.SPLIT,
            )
            routing.corporateActions.map { it.ratio?.stripTrailingZeros()?.toPlainString() } shouldBe
                listOf("0.1", "2")
            routing.corporateActions.map { it.source }.toSet() shouldBe setOf(CorporateActionSource.B3_MOVEMENTS)
            routing.incomes.map { it.ticker to it.type } shouldBe listOf(
                "PETR4" to IncomeType.JCP,
                "VALE3" to IncomeType.DIVIDEND,
            )
        }

        it("keeps the JCP retention from the export's net value") {
            val jcp = routing.incomes.single { it.type == IncomeType.JCP }

            jcp.grossAmount.compareTo(BigDecimal("200")) shouldBe 0
            jcp.netAmount.compareTo(BigDecimal("170")) shouldBe 0
            jcp.retainedAmount.compareTo(BigDecimal("30")) shouldBe 0
        }

        it("spans 2019-12-16 to 2026-09-15") {
            val dates = routing.corporateActions.mapNotNull { it.exDate } + routing.incomes.map { it.date }

            dates.min() shouldBe LocalDate.parse("2019-12-16")
            dates.max() shouldBe LocalDate.parse("2026-09-15")
        }
    }

    describe("the B3 proventos 2019-2026 acceptance fixture") {
        val fixture = loadAcceptanceFixture("b3-proventos-2019-2026.xlsx")
        val parser = B3IncomeParser()
        val events = parser.parse(fixture.name, fixture.bytes)

        it("is claimed by the B3 proventos parser") {
            parser.shouldExecute(fixture.name, fixture.bytes) shouldBe true
        }

        it("stages the four enumerated income rows across the window") {
            events.map { it.ticker } shouldBe listOf("PETR4", "MXRF11", "PETR4", "VALE3")
            events.map { it.date.toString() } shouldBe
                listOf("2019-12-02", "2021-02-15", "2021-06-10", "2026-09-15")
            events.map { it.type } shouldBe
                listOf(IncomeType.DIVIDEND, IncomeType.FUND_INCOME, IncomeType.JCP, IncomeType.DIVIDEND)
        }

        it("derives gross from quantity x unit price and keeps the JCP retention") {
            val jcp = events.single { it.type == IncomeType.JCP }

            jcp.grossAmount.compareTo(BigDecimal("200")) shouldBe 0
            jcp.netAmount.compareTo(BigDecimal("170")) shouldBe 0
            jcp.retainedAmount.compareTo(BigDecimal("30")) shouldBe 0
        }

        it("stores the B3 provenance and income tax nature") {
            events.map { it.provenance }.toSet() shouldBe setOf(Provenance.B3)
            events.map { it.taxNature }.toSet() shouldBe setOf(TaxNature.INCOME)
        }
    }
})

private data class WindowTrade(
    val date: String,
    val side: TradeSide,
    val ticker: String,
    val quantity: String,
    val unitPrice: String,
)

private val WINDOW_TRADES = listOf(
    WindowTrade(
        date = "2021-05-10",
        side = TradeSide.BUY,
        ticker = "PETR4",
        quantity = "100",
        unitPrice = "22",
    ),
    WindowTrade(
        date = "2021-08-16",
        side = TradeSide.BUY,
        ticker = "ALUP11",
        quantity = "7",
        unitPrice = "24",
    ),
    WindowTrade(
        date = "2022-06-27",
        side = TradeSide.BUY,
        ticker = "INBR32",
        quantity = "40",
        unitPrice = "11",
    ),
    WindowTrade(
        date = "2023-04-03",
        side = TradeSide.BUY,
        ticker = "HGLG11",
        quantity = "4",
        unitPrice = "158",
    ),
    WindowTrade(
        date = "2024-09-09",
        side = TradeSide.SELL,
        ticker = "VALE3",
        quantity = "30",
        unitPrice = "61",
    ),
    WindowTrade(
        date = "2026-10-15",
        side = TradeSide.BUY,
        ticker = "MXRF11",
        quantity = "20",
        unitPrice = "9.8",
    ),
)
