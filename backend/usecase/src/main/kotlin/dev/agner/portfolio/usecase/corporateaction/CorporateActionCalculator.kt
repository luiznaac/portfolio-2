package dev.agner.portfolio.usecase.corporateaction

import dev.agner.portfolio.usecase.corporateaction.model.CorporateAction
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionKind
import dev.agner.portfolio.usecase.listedasset.model.Position
import java.math.BigDecimal
import java.math.RoundingMode

// The holder-side math of a corporate action. Pure and side-effect free, so the Position replay and
// the unit tests both drive it without a repository or a clock.
//
// `ratio` follows the issuer's own direction: a split multiplies the quantity by it, a reverse
// split divides by it. Both preserve total cost (the Brazilian fiscal rule: split shares cost
// zero, a reverse split keeps the cost of the remaining units); a bonificação raises cost by the
// declared capitalised value per prior share, and a restituição lowers it by the cash returned.
object CorporateActionCalculator {

    private const val SCALE = 6

    fun apply(position: Position, action: CorporateAction): Position = when (action.kind) {
        // A rename with a conversion ratio moves the same quantity and average-price arithmetic as a
        // split; without a ratio it is only an identity move and leaves the position untouched.
        CorporateActionKind.SPLIT,
        CorporateActionKind.TICKER_CHANGE,
        CorporateActionKind.INCORPORATION,
        -> split(position, action)
        CorporateActionKind.REVERSE_SPLIT -> reverseSplit(position, action)
        CorporateActionKind.BONUS_SHARES -> bonusShares(position, action)
        CorporateActionKind.CAPITAL_RETURN -> capitalReturn(position, action)
        CorporateActionKind.RIGHTS_ALLOTMENT -> rightsAllotment(position, action)
        CorporateActionKind.CREDIT -> credit(position, action)
        // A conversion row sets the position to the units it grants at the cost basis the conversion
        // allocated to this leg. The survivor row's book already carries the combined source cost via
        // the alias; this replaces it with the survivor's allocated share, and each redeemable row
        // on its own code starts from its granted units at the same per-unit basis.
        CorporateActionKind.CONVERSION -> conversion(position, action)
        else -> position
    }

    // How an attribution slice moves with the event. The slice is scaled by the same rule as the
    // position so the attributed/unattributed split keeps its proportion; a reverse split floors each
    // slice, and the sum stays within the floored position.
    fun scaleQuantity(quantity: BigDecimal, action: CorporateAction): BigDecimal = when (action.kind) {
        CorporateActionKind.SPLIT,
        CorporateActionKind.TICKER_CHANGE,
        CorporateActionKind.INCORPORATION,
        CorporateActionKind.CONVERSION,
        -> ratio(action)?.let { quantity.multiply(it).wholeShares() } ?: quantity
        CorporateActionKind.BONUS_SHARES ->
            ratio(action)?.let { quantity.multiply(BigDecimal.ONE.add(it)).wholeShares() } ?: quantity
        CorporateActionKind.REVERSE_SPLIT ->
            ratio(action)?.let { quantity.divide(it, 0, RoundingMode.FLOOR) } ?: quantity
        else -> quantity
    }

    // The quantity a slice held before an already-applied scaling event — the inverse of
    // `scaleQuantity`, used to reconstruct a slice as of a date before the event. A split, bonus,
    // rename or conversion multiplies and floors, so ceiling-dividing restores the original whole
    // slice exactly when its factor is at least one (a reverse-style factor below one can come back a
    // unit high); a reverse split divides and floors, so multiplying restores the floored multiple
    // and can lose the leftover fraction (the documented floored-boundary tolerance).
    fun unscaleQuantity(quantity: BigDecimal, action: CorporateAction): BigDecimal = when (action.kind) {
        CorporateActionKind.SPLIT,
        CorporateActionKind.TICKER_CHANGE,
        CorporateActionKind.INCORPORATION,
        CorporateActionKind.CONVERSION,
        -> ratio(action)?.let { quantity.divide(it, 0, RoundingMode.CEILING) } ?: quantity
        CorporateActionKind.BONUS_SHARES ->
            ratio(action)?.let { quantity.divide(BigDecimal.ONE.add(it), 0, RoundingMode.CEILING) } ?: quantity
        CorporateActionKind.REVERSE_SPLIT ->
            ratio(action)?.let { quantity.multiply(it) } ?: quantity
        else -> quantity
    }

    // The cash the event pays the holder, if any. A reverse split's leftover fraction is auctioned and
    // paid in cash; without a market price for the auction, its cost basis at the prior average is
    // the best estimate the ledger can make, and the movement is tagged OTHER (no tax character).
    fun cashAmount(position: Position, action: CorporateAction): BigDecimal? = when (action.kind) {
        CorporateActionKind.CAPITAL_RETURN,
        CorporateActionKind.AMORTIZATION,
        CorporateActionKind.CASH_BONUS,
        -> perShareCash(position, action)
        CorporateActionKind.REVERSE_SPLIT -> fractionCash(position, action)
        else -> null
    }

    // B3 credits whole shares only: a bonificação/desdobramento/conversion is done in integers and
    // the leftover fraction is auctioned off (leilão de fração) for cash. Every quantity event
    // therefore floors the stored quantity; the per-share cost is preserved, so the floored
    // fraction carries its own cost away with it rather than inflating the remaining shares.
    private fun split(position: Position, action: CorporateAction): Position {
        val ratio = ratio(action) ?: return position
        val quantity = position.quantity.multiply(ratio).wholeShares()
        if (quantity.signum() <= 0) return position.copy(quantity = quantity, averagePrice = BigDecimal.ZERO)
        return position.copy(
            quantity = quantity,
            averagePrice = position.averagePrice.divide(ratio, SCALE, RoundingMode.HALF_UP),
        )
    }

    private fun reverseSplit(position: Position, action: CorporateAction): Position {
        val ratio = ratio(action) ?: return position
        return position.copy(
            quantity = position.quantity.divide(ratio, 0, RoundingMode.FLOOR),
            averagePrice = position.averagePrice.multiply(ratio).setScale(SCALE, RoundingMode.HALF_UP),
        )
    }

    private fun bonusShares(position: Position, action: CorporateAction): Position {
        val ratio = ratio(action) ?: return position
        // The entitled quantity keeps its fraction so the average price is computed over the whole
        // entitlement; only the stored quantity is floored to the shares B3 actually credits.
        val entitledQuantity = position.quantity.multiply(BigDecimal.ONE.add(ratio))
        val newQuantity = entitledQuantity.wholeShares()
        if (newQuantity.signum() <= 0 || entitledQuantity.signum() <= 0) {
            return position.copy(quantity = newQuantity, averagePrice = BigDecimal.ZERO)
        }
        val priorCost = position.quantity.multiply(position.averagePrice)
        val grantedCost = position.quantity.multiply(action.declaredValuePerShare ?: BigDecimal.ZERO)
        return position.copy(
            quantity = newQuantity,
            averagePrice = priorCost.add(grantedCost).divide(entitledQuantity, SCALE, RoundingMode.HALF_UP),
        )
    }

    // A subscription right received in the issuance costs nothing: the grant adds its units and
    // dilutes the average, exactly as a zero-price buy would. A right bought in the market keeps
    // its purchase price as the basis until an issuance dilutes it.
    private fun rightsAllotment(position: Position, action: CorporateAction): Position {
        val granted = action.grantedQuantity ?: return position
        return addGrant(position, granted, paidCostPerUnit = BigDecimal.ZERO)
    }

    // A same-ticker quantity credit adds its granted units. A free credit (a bonificação) passes a
    // zero paid cost and only dilutes the average; a paid subscription adds its per-unit cost to the
    // pool first. Unlike a split or conversion this never floors an existing book — the grant is
    // already whole shares.
    private fun credit(position: Position, action: CorporateAction): Position {
        val granted = action.grantedQuantity ?: return position
        val paidCost = action.declaredValuePerShare?.takeIf { it.signum() > 0 } ?: BigDecimal.ZERO
        return addGrant(position, granted, paidCostPerUnit = paidCost)
    }

    // The shared grant arithmetic behind a rights allotment and a same-ticker credit: add the granted
    // units and recompute the average over the new quantity, with the paid cost (if any) joining the
    // pool. A non-positive result leaves no shares.
    private fun addGrant(position: Position, granted: BigDecimal, paidCostPerUnit: BigDecimal): Position {
        if (granted.signum() <= 0) return position
        val newQuantity = position.quantity.add(granted)
        if (newQuantity.signum() <= 0) return position.copy(quantity = newQuantity, averagePrice = BigDecimal.ZERO)
        val priorCost = position.quantity.multiply(position.averagePrice)
        val addedCost = granted.multiply(paidCostPerUnit)
        return position.copy(
            quantity = newQuantity,
            averagePrice = priorCost.add(addedCost).divide(newQuantity, SCALE, RoundingMode.HALF_UP),
        )
    }

    // A conversion row moves a position to the units its outcome grants, at the cost basis the
    // conversion allocated to that leg. The survivor carries a ratio (it scales the combined
    // source+survivor book, preserving any survivor units already held); an outcome row has no ratio
    // and starts its newly-created code from the granted units. B3 credits whole shares, so both
    // floor. The stored per-unit basis is the leg's own share of the source's carried cost, so a
    // later sale of a redeemable leg realizes against it (never zero unless the whole book was).
    private fun conversion(position: Position, action: CorporateAction): Position {
        val factor = ratio(action)
        if (factor != null) {
            val quantity = position.quantity.multiply(factor).wholeShares()
            if (quantity.signum() <= 0) return position.copy(quantity = quantity, averagePrice = BigDecimal.ZERO)
            val average = action.declaredValuePerShare
                ?: position.averagePrice.divide(factor, SCALE, RoundingMode.HALF_UP)
            return position.copy(
                quantity = quantity,
                averagePrice = average.max(BigDecimal.ZERO).setScale(SCALE, RoundingMode.HALF_UP),
            )
        }
        val granted = action.grantedQuantity?.wholeShares() ?: return position
        if (granted.signum() <= 0) return position.copy(quantity = granted, averagePrice = BigDecimal.ZERO)
        val perUnit = action.declaredValuePerShare ?: position.averagePrice
        return position.copy(
            quantity = granted,
            averagePrice = perUnit.max(BigDecimal.ZERO).setScale(SCALE, RoundingMode.HALF_UP),
        )
    }

    private fun capitalReturn(position: Position, action: CorporateAction): Position {
        val cash = cashAmount(position, action) ?: return position
        val remainingCost = position.quantity.multiply(position.averagePrice).subtract(cash).max(BigDecimal.ZERO)
        val average = if (position.quantity.signum() > 0) {
            remainingCost.divide(position.quantity, SCALE, RoundingMode.HALF_UP)
        } else {
            BigDecimal.ZERO
        }
        return position.copy(averagePrice = average)
    }

    private fun perShareCash(position: Position, action: CorporateAction): BigDecimal? {
        val perShare = action.declaredValuePerShare ?: return null
        return perShare.multiply(position.quantity).takeIf { it.signum() > 0 }
    }

    private fun fractionCash(position: Position, action: CorporateAction): BigDecimal? {
        val ratio = ratio(action) ?: return null
        val converted = position.quantity.divide(ratio, 0, RoundingMode.FLOOR).multiply(ratio)
        val fraction = position.quantity.subtract(converted)
        return fraction.multiply(position.averagePrice).takeIf { it.signum() > 0 }
    }

    private fun ratio(action: CorporateAction): BigDecimal? =
        action.ratio?.takeIf { it.signum() > 0 }
}

// A listed-asset custody quantity is always a whole number of shares; the sub-share remainder of a
// bonificação/desdobramento/conversion is auctioned off by B3, never held.
private fun BigDecimal.wholeShares(): BigDecimal = setScale(0, RoundingMode.FLOOR)

// Whether the event rescales the attribution slices already held. A split, reverse split or bonus
// scales by its factor; an incorporation and a conversion-with-ratio merge the source book and scale
// the combined units; a rename only scales when it carries a conversion ratio. A credit, a cash
// event or a bare rename touches no slice. One predicate, so the settle path and the as-of read's
// reversal cannot disagree about which events to scale or undo. A top-level extension, not a model
// property: the edge DTO serialises every property of `CorporateAction`, so this stays out of the
// wire shape.
val CorporateAction.scalesAttributionSlices: Boolean
    get() = kind.isQuantityEvent ||
        kind == CorporateActionKind.INCORPORATION ||
        kind == CorporateActionKind.CONVERSION && ratio != null ||
        kind == CorporateActionKind.TICKER_CHANGE && ratio != null &&
        ratio.signum() > 0 && ratio.compareTo(BigDecimal.ONE) != 0
