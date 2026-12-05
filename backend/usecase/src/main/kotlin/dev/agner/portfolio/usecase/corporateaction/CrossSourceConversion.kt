package dev.agner.portfolio.usecase.corporateaction

import dev.agner.portfolio.usecase.catalog.model.normalizedTicker
import dev.agner.portfolio.usecase.corporateaction.model.CorporateAction
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionCreation
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionKind
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionSource
import kotlinx.datetime.LocalDate
import java.math.BigDecimal
import kotlin.math.abs

// The same real-world conversion can reach the app twice. brapi states it as a rename carrying a
// conversion ratio — a `TICKER_CHANGE` keyed on the old code with the survivor as its target — while
// B3 states the same event as an `INCORPORATION`/`CONVERSION` keyed on the surviving code with the
// source as its target. The pair shares one source→survivor, dated a few days apart, so neither the
// log's natural key nor the same-kind B3 match sees them as one. Left alone both scale the book and
// each application floors the paper below the true count. This is the one place that recognises the
// pair, so both ingest paths agree: the second source's event is a duplicate and never applies.
//
// The surviving scaler is whichever source applied first — in the go-live order B3's Movimentação
// lands before the brapi sync, so B3 is authoritative and the later brapi rename is a no-op. In the
// reverse order brapi's rename is the application and the later B3 duplicate is not re-applied; it
// cannot be re-derived against brapi's, because brapi already retired the source code through the
// alias, so B3's grant/ratio has no distinct source book left to measure.
object CrossSourceConversion {

    // The bind tolerance: brapi states the data-com/approval day, B3 the credit day, a few days later.
    private const val MATCH_WINDOW_DAYS = 15

    // A row's identity for the pair match: the code it is keyed on plus the code it names as its
    // other side, dated on its ex-day. The brapi rename and the B3 conversion are mirror images of
    // the same instance.
    private data class ConversionLeg(val ticker: String, val targetTicker: String?, val exDate: LocalDate?)

    private val CorporateAction.conversionLeg get() = ConversionLeg(ticker, targetTicker, exDate)

    private val CorporateActionCreation.conversionLeg get() = ConversionLeg(ticker, targetTicker, exDate)

    // The brapi half: a rename that carries a real conversion ratio. A plain rename (no ratio, or 1)
    // only moves identity and scales nothing, so it never needs deduping.
    private fun isBrapiRename(kind: CorporateActionKind, source: CorporateActionSource, ratio: BigDecimal?) =
        kind == CorporateActionKind.TICKER_CHANGE &&
            source == CorporateActionSource.BRAPI &&
            ratio != null &&
            ratio.signum() > 0 &&
            ratio.compareTo(BigDecimal.ONE) != 0

    private val CorporateAction.isBrapiRename get() = isBrapiRename(kind, source, ratio)

    private val CorporateActionCreation.isBrapiRename get() = isBrapiRename(kind, source, ratio)

    // The B3 half: an incorporation or conversion that names the code it converted from. An outcome
    // row of a multi-outcome conversion names the source too, but its ticker is a redeemable leg, so
    // it never pairs with a brapi rename of the survivor.
    private fun isB3Survivor(kind: CorporateActionKind, source: CorporateActionSource, targetTicker: String?) =
        (kind == CorporateActionKind.INCORPORATION || kind == CorporateActionKind.CONVERSION) &&
            source == CorporateActionSource.B3_MOVEMENTS &&
            targetTicker != null

    private val CorporateAction.isB3Survivor get() = isB3Survivor(kind, source, targetTicker)

    private val CorporateActionCreation.isB3Survivor get() = isB3Survivor(kind, source, targetTicker)

    // The brapi row is keyed on the source (ticker) with the survivor as target; the B3 row is the
    // mirror (survivor as ticker, source as target). Same pair, dated within the match window.
    private fun matches(brapi: ConversionLeg, b3: ConversionLeg): Boolean {
        val source = b3.targetTicker?.normalizedTicker() ?: return false
        val survivor = brapi.targetTicker?.normalizedTicker() ?: return false
        val brapiDate = brapi.exDate ?: return false
        val b3Date = b3.exDate ?: return false
        return brapi.ticker.normalizedTicker() == source &&
            survivor == b3.ticker.normalizedTicker() &&
            source != survivor &&
            abs(brapiDate.toEpochDays() - b3Date.toEpochDays()) <= MATCH_WINDOW_DAYS
    }

    // A B3 incorporation/conversion in the log that states the same conversion a brapi rename does.
    // Applied or still parked, its presence means brapi must not add a second scaling.
    fun hasB3Counterpart(creation: CorporateActionCreation, existing: Collection<CorporateAction>): Boolean {
        if (!creation.isBrapiRename) return false
        return existing
            .filter { it.isB3Survivor }
            .any { matches(brapi = creation.conversionLeg, b3 = it.conversionLeg) }
    }

    // The reverse order: an applied brapi rename already scaled the conversion, then the B3 row
    // arrives. Only an applied brapi row counts; a parked one never scaled.
    fun hasAppliedBrapiCounterpart(
        creation: CorporateActionCreation,
        existing: Collection<CorporateAction>,
    ): Boolean {
        if (!creation.isB3Survivor) return false
        return existing.any {
            it.isApplied && it.isBrapiRename && matches(brapi = it.conversionLeg, b3 = creation.conversionLeg)
        }
    }
}
