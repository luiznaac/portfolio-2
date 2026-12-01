package dev.agner.portfolio.usecase.listedasset

import dev.agner.portfolio.usecase.buy
import dev.agner.portfolio.usecase.corporateAction
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionKind
import dev.agner.portfolio.usecase.listedasset.model.TradeSide
import dev.agner.portfolio.usecase.sell
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import java.math.BigDecimal

// The whole-book replay through a date is what a custody snapshot at that date is measured against:
// trades, applied actions and open GAPs dated on or before the day, one Position per canonical code.
class PositionCalculatorPortfolioTest : StringSpec({

    "replays the whole book through a date, excluding every later entry" {
        val asOf = LocalDate.parse("2026-03-15")

        val positions = PositionCalculator.portfolioThroughDate(
            trades = listOf(
                buy(id = 1, date = "2026-03-01", quantity = "100", unitPrice = "10"),
                buy(id = 2, date = "2026-03-25", quantity = "50", unitPrice = "20"),
            ),
            corporateActions = listOf(
                corporateAction(CorporateActionKind.SPLIT, id = 3, exDate = "2026-03-10", ratio = "2"),
                corporateAction(CorporateActionKind.SPLIT, id = 4, exDate = "2026-03-20", ratio = "3"),
            ),
            gaps = listOf(
                gap(
                    id = 5,
                    date = LocalDate.parse("2026-03-12"),
                    side = TradeSide.BUY,
                    quantity = "10",
                    unitPrice = "12",
                ),
                gap(
                    id = 6,
                    date = LocalDate.parse("2026-03-30"),
                    side = TradeSide.BUY,
                    quantity = "99",
                    unitPrice = "12",
                ),
            ),
            asOf = asOf,
            canonicalByTicker = mapOf("PETR4" to "PETR4"),
        )

        positions.single().let { position ->
            position.ticker shouldBe "PETR4"
            position.quantity.compareTo(BigDecimal("210")) shouldBe 0
        }
    }

    "groups an old code and its successor into one canonical position" {
        val positions = PositionCalculator.portfolioThroughDate(
            trades = listOf(
                buy(id = 1, ticker = "OLD3", date = "2026-03-01", quantity = "100", unitPrice = "10"),
                sell(id = 2, ticker = "NEW3", date = "2026-03-05", quantity = "40", unitPrice = "12"),
            ),
            corporateActions = emptyList(),
            gaps = emptyList(),
            asOf = LocalDate.parse("2026-03-31"),
            canonicalByTicker = mapOf("OLD3" to "NEW3", "NEW3" to "NEW3"),
        )

        positions.single().let { position ->
            position.ticker shouldBe "NEW3"
            position.quantity.compareTo(BigDecimal("60")) shouldBe 0
        }
    }
})
