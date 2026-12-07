package dev.agner.portfolio.usecase.corporateaction.model

import dev.agner.portfolio.usecase.catalog.model.normalizedTicker
import kotlinx.datetime.LocalDate
import java.math.BigDecimal

// A corporate action as the log stores it: the holder-neutral template plus the engine's decision
// (APPLIED or NEEDS_REVIEW). The ticker is normalized at the boundary; `ratio` keeps the event's
// own direction — DESDOBRAMENTO multiplies by it, GRUPAMENTO divides by it — because that is how
// the issuer states the event and re-deriving a "new per old" fraction would make the stored number
// disagree with the source. `ordinal` is the event's occurrence within its (ticker, kind, exDate)
// tuple, so two same-day events of one kind stay distinct and replay in a deterministic order.
//
// `exDate` is nullable only for a parked row: a brapi event that carries no ex-date waits for a
// decision rather than guessing a date across a trade, and an applied row always has one.
//
// `targetTicker` is the event's other code: the new code of a TICKER_CHANGE, or the underlying a
// RIGHTS_ALLOTMENT was issued from. A rights allotment is keyed on the rights ticker it creates, so
// its replay (and the allocation exclusion) sees it on the paper it belongs to; `grantedQuantity` is
// the holder's computed grant — the underlying position at the ex-date times the factor — and is
// what the position replay adds at zero cost.
data class CorporateAction(
    val id: Int,
    val ticker: String,
    val kind: CorporateActionKind,
    val exDate: LocalDate?,
    val approvalDate: LocalDate?,
    val ratio: BigDecimal?,
    val declaredValuePerShare: BigDecimal?,
    val targetTicker: String?,
    val source: CorporateActionSource,
    val processNumber: String?,
    val rawType: String?,
    val ordinal: Int,
    val fileHash: String? = null,
    val status: CorporateActionStatus,
    val grantedQuantity: BigDecimal? = null,
    // The id linking the rows of one multi-outcome CONVERSION: the survivor and each redeemable
    // outcome share it. Null on every single-row event. `ratio` is non-null on the survivor (the
    // conversion factor its attribution slices scale by) and null on an outcome row.
    val conversionGroup: String? = null,
    // Read-only: why the engine parked the row, for the review queue. `QUANTITY_CREDIT_OR_CONVERSION`
    // on a restatement (`Atualização`) carrying a quantity — the owner credits the same code or
    // supplies the conversion origin; `SUSPECTED_CONVERSION` on a grant-less one under a code with no
    // prior ledger history (a rename signal). Never stored; `fetchAll` derives it.
    val reviewReason: String? = null,
) {
    val isApplied: Boolean get() = status == CorporateActionStatus.APPLIED

    // Whether the event rescales the attribution slices already held. A split, reverse split or
    // bonus scales by its factor; an incorporation and a conversion-with-ratio merge the source book
    // and scale the combined units; a rename only scales when it carries a conversion ratio. A
    // credit, a cash event or a bare rename touches no slice. One predicate, so the settle path and
    // the as-of read's reversal can never disagree about which events to scale or undo.
    val scalesAttributionSlices: Boolean
        get() = kind.isQuantityEvent ||
            kind == CorporateActionKind.INCORPORATION ||
            kind == CorporateActionKind.CONVERSION && ratio != null ||
            kind == CorporateActionKind.TICKER_CHANGE && ratio != null &&
            ratio.signum() > 0 && ratio.compareTo(BigDecimal.ONE) != 0

    fun naturalKey() = CorporateActionKey(ticker, kind, exDate, ordinal)
}

// The log's dedup key: an event already applied must never be applied again, even when a later
// export overlaps the period that carried it. Ordinal is the occurrence within a (ticker, kind,
// exDate) tuple, which is how two same-day events of one kind stay distinct. The file hash is a
// provenance column and a same-file no-op guard, not part of the identity — folding it in would let
// an overlapping re-export double a split's quantity and cash.
data class CorporateActionKey(
    val ticker: String,
    val kind: CorporateActionKind,
    val exDate: LocalDate?,
    val ordinal: Int,
)

// One holder-neutral event before persistence. It carries no quantity or total amount: the engine
// derives both from the holder's current Position, so the same template applies to any holder.
data class CorporateActionCreation(
    val ticker: String,
    val kind: CorporateActionKind,
    val exDate: LocalDate?,
    val approvalDate: LocalDate? = null,
    val ratio: BigDecimal? = null,
    val declaredValuePerShare: BigDecimal? = null,
    val targetTicker: String? = null,
    val source: CorporateActionSource = CorporateActionSource.B3_MOVEMENTS,
    val processNumber: String? = null,
    val rawType: String? = null,
    val ordinal: Int = 1,
    val fileHash: String? = null,
    // The holder's computed grant. The engine fills it when it settles a RIGHTS_ALLOTMENT, and the
    // derived fallback carries the sold quantity directly. For a CONVERSION it is the units this row
    // grants — the survivor's credit, or a redeemable outcome's credit. Null on every other kind.
    val grantedQuantity: BigDecimal? = null,
    // The id linking the rows of one multi-outcome CONVERSION. See CorporateAction.conversionGroup.
    val conversionGroup: String? = null,
) {
    fun normalized() = copy(
        ticker = ticker.normalizedTicker(),
        targetTicker = targetTicker?.normalizedTicker(),
    )

    fun naturalKey() = CorporateActionKey(ticker.normalizedTicker(), kind, exDate, ordinal)

    // A quantity event without its ratio cannot be applied; parking it is the honest outcome.
    // A review kind is parked regardless of the columns the row did carry. A cash-only event with
    // no declared per-share value has no amount to pay, a ticker change with no target code has
    // nothing to remap, an event with no ex-date has no day to land on, and a rights allotment needs
    // both its underlying (target code) and its factor to compute the grant — all wait for a human
    // rather than guessing. A bonus's declared capitalized value may be zero — the correct value for
    // a reserve-funded bonus, whose granted shares carry no cost — so only a null value parks it.
    fun needsReview(): Boolean {
        // An incorporation credits the surviving ticker it names; it needs the source ticker (the
        // code converted in) and the granted quantity, but not a ratio — the engine derives it.
        val incorporationMissingTerms = kind == CorporateActionKind.INCORPORATION &&
            (targetTicker == null || !grantedQuantity.isPositive())
        // A conversion row needs the same terms as an incorporation: the source it converted from and
        // the units this leg grants. The ratio (survivor) and per-unit cost are derived at resolve.
        val conversionMissingTerms = kind == CorporateActionKind.CONVERSION &&
            (targetTicker == null || !grantedQuantity.isPositive())
        // A same-ticker credit adds its granted units to the position; without a positive grant it
        // would be an applied event with no effect, so it stays parked.
        val creditMissingTerms = kind == CorporateActionKind.CREDIT && !grantedQuantity.isPositive()
        return exDate == null ||
            kind.requiresReview ||
            (kind.isQuantityEvent && !ratio.isPositive()) ||
            (kind == CorporateActionKind.BONUS_SHARES && !declaredValuePerShare.isNonNegative()) ||
            (kind.isCashOnly && !declaredValuePerShare.isPositive()) ||
            (kind == CorporateActionKind.TICKER_CHANGE && targetTicker == null) ||
            (kind == CorporateActionKind.RIGHTS_ALLOTMENT && (targetTicker == null || !ratio.isPositive())) ||
            incorporationMissingTerms ||
            conversionMissingTerms ||
            creditMissingTerms
    }
}

// A factor or per-share amount must be a real positive number of the event's own direction; zero or
// a negative is a malformed row, not an event the engine can apply. A bonus's declared capitalized
// value additionally admits zero (a reserve-funded bonus), while null still means the source did not
// carry it and parks the row for a human.
private fun BigDecimal?.isPositive(): Boolean = this != null && signum() > 0
private fun BigDecimal?.isNonNegative(): Boolean = this != null && signum() >= 0
