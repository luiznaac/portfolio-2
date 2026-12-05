package dev.agner.portfolio.usecase.corporateaction.model

import dev.agner.portfolio.usecase.income.model.TaxNature

// The kind of corporate action a listed asset undergoes. The quantity events mutate a holder's
// Position (and its attribution slices); the cash-only kinds leave the quantity alone and produce a
// CashMovement with the matching tax nature. The review kinds are persisted for a human decision
// and never applied automatically — a rights issue or a merger ratio needs information the B3
// movement export does not carry. OTHER is the catch-all for a movement type the parser does not
// classify (an RF row, an unknown label): it is queued, never dropped.
//
// CONVERSION is the multi-outcome class unification (ISO 15022 `CONV`): a source code becomes a
// surviving class plus, optionally, one or more redeemable classes. It is stored as a group of
// linked rows — the survivor and each outcome on its own code — so the ordinary single-ticker
// replay applies each leg. The redeemed leg is disposed by the shipped `RESGATE` sale (a capital
// gain against its allocated basis, never a return of capital), so no separate redemption kind is
// needed.
//
// CREDIT is a same-ticker quantity grant — a subscription or bonificação the B3 export states as an
// `Atualização` carrying a quantity. It ADDS its granted units to the position instead of scaling the
// book by a ratio, so it is not a `isQuantityEvent` (that set scales the existing units and slices).
// Its optional per-share value is the paid cost of a subscription: present, it raises the cost basis;
// absent or zero, the credit is free and only dilutes the average.
//
// The English keys are what the API serialises; the canonical pt-BR labels (desdobramento,
// grupamento, bonificação em ações, restituição, …) live in the frontend.
enum class CorporateActionKind {
    SPLIT,
    REVERSE_SPLIT,
    BONUS_SHARES,
    TICKER_CHANGE,
    RIGHTS_ISSUE,
    RIGHTS_ASSIGNMENT,
    RIGHTS_ALLOTMENT,
    INCORPORATION,
    CONVERSION,
    MERGER,
    SPIN_OFF,
    CAPITAL_RETURN,
    AMORTIZATION,
    CASH_BONUS,
    CREDIT,
    OTHER,
    ;

    // Kinds that change the holder's quantity and therefore scale the attribution slices.
    val isQuantityEvent: Boolean
        get() = this == SPLIT || this == REVERSE_SPLIT || this == BONUS_SHARES

    // Kinds that change the holder's custody quantity — whether by scaling the existing book or by
    // adding a granted credit. Gap reconciliation uses this to decide a record explains a custody
    // delta; only the scaling kinds (`isQuantityEvent`) also scale the existing attribution slices.
    val changesQuantity: Boolean
        get() = isQuantityEvent || this == CREDIT

    // A rename, an incorporation or a conversion is an identity move, so it applies before any other
    // event of its own date: a quantity event keyed to either the old or the new code then lands on
    // the one canonical book. The import batch and the position replay both order by this rank
    // before the ordinal.
    val replayRank: Int
        get() = if (this == TICKER_CHANGE || this == INCORPORATION || this == CONVERSION) 0 else 1

    // Kinds that pay cash without changing the quantity.
    val isCashOnly: Boolean
        get() = this == CAPITAL_RETURN || this == AMORTIZATION || this == CASH_BONUS

    // Kinds the engine refuses to apply on its own. A rights issue and a rights assignment are
    // voluntary and priced by the holder; a merger/spin-off carries an assembly-fixed exchange ratio
    // that is not in the export; OTHER is an unclassified row. A rights allotment, an incorporation
    // and a conversion are computable once their terms are present (the rights factor; the source
    // ticker and granted quantity), so they are applied (see CorporateActionCreation.needsReview).
    val requiresReview: Boolean
        get() = this == RIGHTS_ISSUE || this == RIGHTS_ASSIGNMENT || this == MERGER ||
            this == SPIN_OFF || this == OTHER

    // The tax character a cash event's movement carries. A capital return reduces cost (IN 1.585
    // §8); an amortization returns capital; a cash bonus and an auctioned fraction have no character
    // the sources pin down, so they stay OTHER.
    val cashTaxNature: TaxNature?
        get() = when (this) {
            CAPITAL_RETURN -> TaxNature.COST_REDUCTION
            AMORTIZATION -> TaxNature.RETURN_OF_CAPITAL
            CASH_BONUS -> TaxNature.OTHER
            else -> null
        }
}
