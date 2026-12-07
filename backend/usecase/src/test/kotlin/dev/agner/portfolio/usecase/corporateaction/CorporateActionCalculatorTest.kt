package dev.agner.portfolio.usecase.corporateaction

import dev.agner.portfolio.usecase.bd
import dev.agner.portfolio.usecase.corporateAction
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionKind
import dev.agner.portfolio.usecase.listedasset.model.Position
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class CorporateActionCalculatorTest : StringSpec({

    "a desdobramento multiplies the quantity and divides the average price" {
        val position = CorporateActionCalculator.apply(position(quantity = "100", average = "10"), split("2"))

        position.quantity.compareTo(bd("200")) shouldBe 0
        position.averagePrice.compareTo(bd("5")) shouldBe 0
    }

    "a desdobramento keeps the total cost unchanged" {
        val before = position(quantity = "100", average = "10")
        val after = CorporateActionCalculator.apply(before, split("1.1"))

        after.quantity.compareTo(bd("110")) shouldBe 0
        after.averagePrice.compareTo(bd("9.090909")) shouldBe 0
        (before.quantity * before.averagePrice).subtract(after.quantity * after.averagePrice).abs()
            .compareTo(bd("0.01")) shouldBe -1
    }

    "a grupamento divides the quantity with a floor and multiplies the average price" {
        val position = CorporateActionCalculator.apply(position(quantity = "105", average = "10"), group("10"))

        position.quantity.compareTo(bd("10")) shouldBe 0
        position.averagePrice.compareTo(bd("100")) shouldBe 0
    }

    "a grupamento turns the leftover fraction into cash at the prior average price" {
        val action = group("10")

        requireNotNull(CorporateActionCalculator.cashAmount(position(quantity = "105", average = "10"), action))
            .compareTo(bd("50")) shouldBe 0
    }

    "a grupamento with no fraction pays no cash" {
        CorporateActionCalculator.cashAmount(position(quantity = "100", average = "10"), group("10"))
            .shouldBeNull()
    }

    "a bonificacao adds the declared value of the granted shares to the cost basis" {
        val action = bonus(ratio = "0.1", declaredValue = "2")

        val position = CorporateActionCalculator.apply(position(quantity = "100", average = "10"), action)

        position.quantity.compareTo(bd("110")) shouldBe 0
        position.averagePrice.compareTo(bd("10.909091")) shouldBe 0
    }

    "a bonificacao without a declared value only dilutes the average" {
        val position = CorporateActionCalculator.apply(
            position(quantity = "100", average = "10"),
            bonus(ratio = "1.0", declaredValue = null),
        )

        position.quantity.compareTo(bd("200")) shouldBe 0
        position.averagePrice.compareTo(bd("5")) shouldBe 0
    }

    "a bonificacao with a zero declared value only dilutes the average" {
        val position = CorporateActionCalculator.apply(
            position(quantity = "100", average = "10"),
            bonus(ratio = "0.1", declaredValue = "0"),
        )

        position.quantity.compareTo(bd("110")) shouldBe 0
        position.averagePrice.compareTo(bd("9.090909")) shouldBe 0
    }

    "a free quantity credit adds its units and dilutes the average" {
        val position = CorporateActionCalculator.apply(
            position(quantity = "100", average = "10"),
            credit(granted = "50", declaredValue = null),
        )

        position.quantity.compareTo(bd("150")) shouldBe 0
        position.averagePrice.compareTo(bd("6.666667")) shouldBe 0
    }

    "a paid subscription credit adds its cost basis and raises the average" {
        val position = CorporateActionCalculator.apply(
            position(quantity = "100", average = "10"),
            credit(granted = "50", declaredValue = "4"),
        )

        position.quantity.compareTo(bd("150")) shouldBe 0
        // prior 100 × 10 = 1000, paid 50 × 4 = 200 → 1200 over 150 units.
        position.averagePrice.compareTo(bd("8")) shouldBe 0
    }

    "a quantity credit with no granted units leaves the position untouched" {
        val position = CorporateActionCalculator.apply(
            position(quantity = "100", average = "10"),
            credit(granted = null),
        )

        position.quantity.compareTo(bd("100")) shouldBe 0
        position.averagePrice.compareTo(bd("10")) shouldBe 0
    }

    "a restituicao reduces the cost basis by the cash received and keeps the quantity" {
        val action = cashOnly(CorporateActionKind.CAPITAL_RETURN, perShare = "1.5")

        val position = CorporateActionCalculator.apply(position(quantity = "100", average = "10"), action)

        position.quantity.compareTo(bd("100")) shouldBe 0
        position.averagePrice.compareTo(bd("8.5")) shouldBe 0
        requireNotNull(CorporateActionCalculator.cashAmount(position(quantity = "100", average = "10"), action))
            .compareTo(bd("150")) shouldBe 0
    }

    "a restituicao larger than the cost basis floors the average at zero" {
        val position = CorporateActionCalculator.apply(
            position(quantity = "100", average = "1"),
            cashOnly(CorporateActionKind.CAPITAL_RETURN, perShare = "2"),
        )

        position.averagePrice.compareTo(bd("0")) shouldBe 0
    }

    "an amortizacao pays cash without touching quantity or average" {
        val action = cashOnly(CorporateActionKind.AMORTIZATION, perShare = "0.8")
        val before = position(quantity = "100", average = "10")

        CorporateActionCalculator.apply(before, action) shouldBe before
        requireNotNull(CorporateActionCalculator.cashAmount(before, action)).compareTo(bd("80")) shouldBe 0
    }

    "a cash bonus pays cash without touching quantity or average" {
        val action = cashOnly(CorporateActionKind.CASH_BONUS, perShare = "0.25")
        val before = position(quantity = "100", average = "10")

        CorporateActionCalculator.apply(before, action) shouldBe before
        requireNotNull(CorporateActionCalculator.cashAmount(before, action)).compareTo(bd("25")) shouldBe 0
    }

    "a ticker change has no quantity, cost or cash effect" {
        val before = position(quantity = "100", average = "10")
        val action = action(CorporateActionKind.TICKER_CHANGE, targetTicker = "VALE3")

        CorporateActionCalculator.apply(before, action) shouldBe before
        CorporateActionCalculator.cashAmount(before, action).shouldBeNull()
    }

    "a review kind is never an auto-math event" {
        val before = position(quantity = "100", average = "10")

        CorporateActionCalculator.apply(before, action(CorporateActionKind.RIGHTS_ISSUE)) shouldBe before
    }

    "a rights allotment grants its quantity at zero cost" {
        val position = CorporateActionCalculator.apply(
            position(quantity = "0", average = "0"),
            allotment(granted = "100"),
        )

        position.quantity.compareTo(bd("100")) shouldBe 0
        position.averagePrice.compareTo(bd("0")) shouldBe 0
    }

    "a rights allotment dilutes the average of a right already bought in the market" {
        val position = CorporateActionCalculator.apply(
            position(quantity = "100", average = "5"),
            allotment(granted = "100"),
        )

        position.quantity.compareTo(bd("200")) shouldBe 0
        position.averagePrice.compareTo(bd("2.5")) shouldBe 0
    }

    "a rights allotment with no granted quantity leaves the position untouched" {
        val before = position(quantity = "100", average = "5")

        CorporateActionCalculator.apply(before, allotment(granted = null)) shouldBe before
    }

    "an incorporation scales the surviving book by its conversion ratio, preserving the total cost" {
        val before = position(quantity = "100", average = "10")
        val after = CorporateActionCalculator.apply(before, action(CorporateActionKind.INCORPORATION, ratio = "2"))

        after.quantity.compareTo(bd("200")) shouldBe 0
        after.averagePrice.compareTo(bd("5")) shouldBe 0
        CorporateActionCalculator.cashAmount(before, action(CorporateActionKind.INCORPORATION, ratio = "2"))
            .shouldBeNull()
    }

    "a conversion row sets its granted units at the allocated per-unit cost" {
        val after = CorporateActionCalculator.apply(
            position(quantity = "0", average = "0"),
            action(CorporateActionKind.CONVERSION, grantedQuantity = "100", declaredValue = "5"),
        )

        after.quantity.compareTo(bd("100")) shouldBe 0
        after.averagePrice.compareTo(bd("5")) shouldBe 0
    }

    "a conversion survivor replaces the combined book with its granted units at the allocated cost" {
        val after = CorporateActionCalculator.apply(
            position(quantity = "100", average = "10"),
            action(CorporateActionKind.CONVERSION, grantedQuantity = "100", declaredValue = "5", ratio = "1"),
        )

        after.quantity.compareTo(bd("100")) shouldBe 0
        after.averagePrice.compareTo(bd("5")) shouldBe 0
    }

    "a conversion grant floors to whole shares" {
        val after = CorporateActionCalculator.apply(
            position(quantity = "0", average = "0"),
            action(CorporateActionKind.CONVERSION, grantedQuantity = "100.9", declaredValue = "5"),
        )

        after.quantity.compareTo(bd("100")) shouldBe 0
    }

    "a conversion with a ratio scales attribution slices like a split; an outcome without one leaves them" {
        CorporateActionCalculator.scaleQuantity(
            bd("30"),
            action(CorporateActionKind.CONVERSION, ratio = "2", grantedQuantity = "60"),
        ).compareTo(bd("60")) shouldBe 0
        CorporateActionCalculator.scaleQuantity(
            bd("30"),
            action(CorporateActionKind.CONVERSION, grantedQuantity = "60"),
        ).compareTo(bd("30")) shouldBe 0
    }

    "attribution slices scale by the event factor, with the grupamento floored" {
        CorporateActionCalculator.scaleQuantity(bd("30"), split("2")).compareTo(bd("60")) shouldBe 0
        CorporateActionCalculator.scaleQuantity(bd("30"), bonus(ratio = "0.1", declaredValue = null))
            .compareTo(bd("33")) shouldBe 0
        CorporateActionCalculator.scaleQuantity(bd("35"), group("10")).compareTo(bd("3")) shouldBe 0
        CorporateActionCalculator.scaleQuantity(bd("30"), action(CorporateActionKind.TICKER_CHANGE))
            .compareTo(bd("30")) shouldBe 0
        CorporateActionCalculator.scaleQuantity(bd("30"), action(CorporateActionKind.INCORPORATION, ratio = "2"))
            .compareTo(bd("60")) shouldBe 0
    }

    "an attribution slice un-scales by the inverse of the event factor" {
        CorporateActionCalculator.unscaleQuantity(bd("60"), split("2")).compareTo(bd("30")) shouldBe 0
        CorporateActionCalculator.unscaleQuantity(bd("33"), bonus(ratio = "0.1", declaredValue = null))
            .compareTo(bd("30")) shouldBe 0
        CorporateActionCalculator.unscaleQuantity(bd("3"), group("10")).compareTo(bd("30")) shouldBe 0
        CorporateActionCalculator.unscaleQuantity(bd("30"), action(CorporateActionKind.TICKER_CHANGE))
            .compareTo(bd("30")) shouldBe 0
        CorporateActionCalculator.unscaleQuantity(bd("60"), action(CorporateActionKind.INCORPORATION, ratio = "2"))
            .compareTo(bd("30")) shouldBe 0
    }

    "un-scaling recovers the whole slice a flooring forward factor started from" {
        // 105 * 1.1 floors to 115; ceiling-dividing the result restores the 105 units exactly.
        CorporateActionCalculator.scaleQuantity(bd("105"), split("1.1")).compareTo(bd("115")) shouldBe 0
        CorporateActionCalculator.unscaleQuantity(bd("115"), split("1.1")).compareTo(bd("105")) shouldBe 0
    }

    // B3 only ever credits whole shares: a bonificação/desdobramento is done in integers and the
    // leftover fraction is auctioned off (leilão de fração) for cash. The position must therefore
    // never carry a fraction, and the whole cost must spread over the shares actually credited.

    "a desdobramento with a fractional factor floors the quantity to whole shares" {
        val before = position(quantity = "105", average = "10")

        val after = CorporateActionCalculator.apply(before, split("1.1"))

        after.quantity.compareTo(bd("115")) shouldBe 0
        after.averagePrice.compareTo(bd("9.090909")) shouldBe 0
    }

    "a bonificacao with a fractional factor floors the quantity to whole shares" {
        val after = CorporateActionCalculator.apply(
            position(quantity = "100", average = "10"),
            bonus(ratio = "0.27152778", declaredValue = "0"),
        )

        after.quantity.compareTo(bd("127")) shouldBe 0
        after.averagePrice.compareTo(bd("7.864555")) shouldBe 0
    }

    "a conversion ratio floors the quantity to whole shares" {
        val after = CorporateActionCalculator.apply(
            position(quantity = "100", average = "10"),
            action(CorporateActionKind.TICKER_CHANGE, ratio = "0.9384908", targetTicker = "NEW3"),
        )

        after.quantity.compareTo(bd("93")) shouldBe 0
    }

    "a quantity event that floors the quantity to zero leaves no shares" {
        val after = CorporateActionCalculator.apply(position(quantity = "1", average = "10"), split("0.5"))

        after.quantity.compareTo(bd("0")) shouldBe 0
        after.averagePrice.compareTo(bd("0")) shouldBe 0
    }

    "attribution slices floor the same way the position does" {
        CorporateActionCalculator.scaleQuantity(bd("105"), split("1.1")).compareTo(bd("115")) shouldBe 0
        CorporateActionCalculator.scaleQuantity(bd("105"), bonus(ratio = "0.27152778", declaredValue = null))
            .compareTo(bd("133")) shouldBe 0
    }
})

private fun position(quantity: String, average: String) = Position("PETR4", bd(quantity), bd(average))

private fun action(
    kind: CorporateActionKind,
    ratio: String? = null,
    declaredValue: String? = null,
    targetTicker: String? = null,
    grantedQuantity: String? = null,
) = corporateAction(
    kind,
    ratio = ratio,
    declaredValuePerShare = declaredValue,
    targetTicker = targetTicker,
    grantedQuantity = grantedQuantity,
)

private fun allotment(granted: String?) =
    action(CorporateActionKind.RIGHTS_ALLOTMENT, grantedQuantity = granted)

private fun split(ratio: String) = action(CorporateActionKind.SPLIT, ratio = ratio)

private fun group(ratio: String) = action(CorporateActionKind.REVERSE_SPLIT, ratio = ratio)

private fun bonus(ratio: String, declaredValue: String?) =
    action(CorporateActionKind.BONUS_SHARES, ratio = ratio, declaredValue = declaredValue)

private fun credit(granted: String?, declaredValue: String? = null) =
    action(CorporateActionKind.CREDIT, declaredValue = declaredValue, grantedQuantity = granted)

private fun cashOnly(kind: CorporateActionKind, perShare: String) = action(kind, declaredValue = perShare)
