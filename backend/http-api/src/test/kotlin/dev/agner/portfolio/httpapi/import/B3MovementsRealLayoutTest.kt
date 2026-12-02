package dev.agner.portfolio.httpapi.import

import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionKind
import dev.agner.portfolio.usecase.income.model.IncomeType
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import java.math.BigDecimal

// The real B3 portal "Movimentação" layout: Entrada/Saída, Data, Movimentação, Produto, Instituição,
// Quantidade, Preço unitário, Valor da Operação. The ticker sits inside "Produto", and the file
// carries Renda Fixa, transfers and rights that the go-live scope leaves out. The parser must
// recognise this header set, read the leading product token as the ticker, route the listed-asset
// income/events, and skip the out-of-scope rows instead of staging phantom corporate actions.
private val REAL_MOVEMENTS_HEADERS = listOf(
    "Entrada/Saída",
    "Data",
    "Movimentação",
    "Produto",
    "Instituição",
    "Quantidade",
    "Preço unitário",
    "Valor da Operação",
)

private fun realRow(
    type: String,
    product: String,
    quantity: Number? = null,
    unitPrice: Number? = null,
    value: Number? = null,
    direction: String = "Crédito",
): List<Any?> = listOf(
    direction,
    LocalDate.parse("2026-11-01"),
    type,
    product,
    "XP INVESTIMENTOS CCTVM S/A.",
    quantity,
    unitPrice,
    value,
)

class B3MovementsRealLayoutTest : DescribeSpec({

    val parser = B3MovementsParser()

    describe("the real B3 Movimentação export layout") {

        it("recognises the Movimentação/Produto header set") {
            parser.shouldExecute(
                "movimentacao.xlsx",
                b3Workbook(
                    REAL_MOVEMENTS_HEADERS,
                    listOf(realRow("Dividendo", "PETR4 - PETROLEO BRASILEIRO S/A", 10, 0.5, 5.0)),
                ),
            ) shouldBe true
        }

        it("reads the leading Produto token as the ticker and routes income") {
            val routing = parser.parse(
                "movimentacao.xlsx",
                b3Workbook(
                    REAL_MOVEMENTS_HEADERS,
                    listOf(
                        realRow("Dividendo", "PETR4 - PETROLEO BRASILEIRO S/A", 10, 0.5, 5.0),
                        realRow("Juros Sobre Capital Próprio", "ITSA4 - ITAUSA S/A", 10, 0.5, 4.25),
                        realRow("Rendimento", "MXRF11 - MAXI RENDA FDO INV IMOB - FII", 20, 0.1, 2.0),
                    ),
                ),
            )

            routing.incomes.map { it.ticker } shouldBe listOf("PETR4", "ITSA4", "MXRF11")
            routing.incomes.map { it.type } shouldBe
                listOf(IncomeType.DIVIDEND, IncomeType.JCP, IncomeType.FUND_INCOME)
            routing.incomes[1].grossAmount.compareTo(BigDecimal("5.0")) shouldBe 0
            routing.incomes[1].netAmount.compareTo(BigDecimal("4.25")) shouldBe 0
            routing.trades shouldBe emptyList()
            routing.corporateActions shouldBe emptyList()
        }

        it("routes the real bonus and split labels to review corporate actions") {
            val routing = parser.parse(
                "movimentacao.xlsx",
                b3Workbook(
                    REAL_MOVEMENTS_HEADERS,
                    listOf(
                        realRow("Bonificação em Ativos", "ITSA4 - ITAUSA S/A", 8.02),
                        realRow("Desdobro", "ORVR3 - ORIZON VALORIZACAO DE RESIDUOS S.A.", 42),
                    ),
                ),
            )

            routing.corporateActions.map { it.kind } shouldBe
                listOf(CorporateActionKind.BONUS_SHARES, CorporateActionKind.SPLIT)
            routing.corporateActions.map { it.ticker } shouldBe listOf("ITSA4", "ORVR3")
            routing.corporateActions.all { it.needsReview() } shouldBe true
        }

        it("skips RF products, transfers and subscription rights, but queues the listed-asset events") {
            val routing = parser.parse(
                "movimentacao.xlsx",
                b3Workbook(
                    REAL_MOVEMENTS_HEADERS,
                    listOf(
                        realRow("RESGATE ANTECIPADO/", "CDB - CDBU26ANU77 - BANCO XP S/A", 733245, 0.01000304, 7334.68),
                        realRow("Transferência", "ITSA4 - ITAUSA S/A", 401),
                        realRow("Direito de Subscrição", "KNSC12 - KINEA SECURITIES FII", 5),
                        realRow("Leilão de Fração", "ALUP11 - ALUPAR INVESTIMENTOS S/A", 0.8, 29.125, 23.29),
                    ),
                ),
            )

            routing.trades shouldBe emptyList()
            routing.incomes shouldBe emptyList()
            routing.corporateActions.map { it.kind } shouldBe listOf(CorporateActionKind.OTHER)
            routing.corporateActions.single().ticker shouldBe "ALUP11"
        }
    }
})
