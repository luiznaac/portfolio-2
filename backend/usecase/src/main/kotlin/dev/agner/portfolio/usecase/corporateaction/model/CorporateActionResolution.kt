package dev.agner.portfolio.usecase.corporateaction.model

import kotlinx.datetime.LocalDate
import java.math.BigDecimal

// One redeemable leg of a conversion the owner is supplying: the code it credits and the units it
// grants. The survivor leg is the parked row itself; the source is `targetTicker`.
data class ConversionOutcomeInput(
    val ticker: String,
    val grantedQuantity: BigDecimal,
)

// The owner's decision on a parked event: the template data the B3 export did not carry. A kind the
// engine can compute is applied with the supplied fields; a kind it can never compute on its own (a
// rights issue, a merger) is recorded as handled with no ledger effect. An absent field keeps the
// stored value, so a re-submitted form never erases what the export already brought.
//
// Resolving an unclassified restatement (`Atualização`) with a `targetTicker` promotes it to a
// multi-outcome CONVERSION: the parked row becomes the survivor and `outcomes` (or, when absent, the
// same-file restatement siblings on the same ex-date) become the redeemable legs. Resolving it with
// `applyAsCredit` instead applies the stored grant as a same-ticker quantity credit — a subscription
// or bonificação — where an optional `declaredValuePerShare` is the paid cost per credited unit.
data class CorporateActionResolution(
    // The ex-date a source event lacked; a dated event keeps its stored day.
    val exDate: LocalDate? = null,
    val ratio: BigDecimal? = null,
    val declaredValuePerShare: BigDecimal? = null,
    // The source ticker a conversion converted from (also the "origin code" of an incorporation).
    val targetTicker: String? = null,
    val outcomes: List<ConversionOutcomeInput> = emptyList(),
    // A quantity-bearing restatement applied as a same-ticker credit rather than a conversion.
    val applyAsCredit: Boolean = false,
) {
    fun mergedWith(action: CorporateAction): CorporateActionCreation = CorporateActionCreation(
        ticker = action.ticker,
        kind = action.kind,
        exDate = exDate ?: action.exDate,
        approvalDate = action.approvalDate,
        ratio = ratio ?: action.ratio,
        declaredValuePerShare = declaredValuePerShare ?: action.declaredValuePerShare,
        targetTicker = targetTicker ?: action.targetTicker,
        source = action.source,
        processNumber = action.processNumber,
        rawType = action.rawType,
        ordinal = action.ordinal,
        fileHash = action.fileHash,
        grantedQuantity = action.grantedQuantity,
        conversionGroup = action.conversionGroup,
    ).normalized()
}
