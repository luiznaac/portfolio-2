package dev.agner.portfolio.usecase.corporateaction

import dev.agner.portfolio.usecase.catalog.CatalogService
import dev.agner.portfolio.usecase.catalog.model.normalizedTicker
import dev.agner.portfolio.usecase.commons.BusinessAttributes
import dev.agner.portfolio.usecase.commons.BusinessTelemetry
import dev.agner.portfolio.usecase.commons.event
import dev.agner.portfolio.usecase.commons.logger
import dev.agner.portfolio.usecase.configuration.ITransactionTemplate
import dev.agner.portfolio.usecase.corporateaction.model.ConversionOutcomeInput
import dev.agner.portfolio.usecase.corporateaction.model.CorporateAction
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionCreation
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionKind
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionResolution
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionSource
import dev.agner.portfolio.usecase.corporateaction.model.CorporateActionStatus
import dev.agner.portfolio.usecase.corporateaction.model.CorporateCashMovement
import dev.agner.portfolio.usecase.corporateaction.repository.ICorporateActionRepository
import dev.agner.portfolio.usecase.income.model.TaxNature
import dev.agner.portfolio.usecase.listedasset.PositionService
import dev.agner.portfolio.usecase.listedasset.RightsAllotmentService
import dev.agner.portfolio.usecase.listedasset.repository.IAttributionRepository
import dev.agner.portfolio.usecase.tickeralias.TickerAliasResolver
import dev.agner.portfolio.usecase.tickeralias.model.TickerAlias
import dev.agner.portfolio.usecase.tickeralias.repository.ITickerAliasRepository
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

// The corporate-action engine. An imported event is either applied to the holder's position (the
// quantity events and a capital return), paid as cash (amortization and a cash bonus), remapped in
// the catalog (a ticker change), or parked for review when the engine cannot know what to do — a
// rights issue, a merger ratio, or an unclassified movement row. Everything runs inside one
// transaction so a failure cannot leave the log, the position, the slices and the cash ledger
// disagreeing.
@Service
class CorporateActionService(
    private val repository: ICorporateActionRepository,
    private val attributions: IAttributionRepository,
    private val catalog: CatalogService,
    private val positionService: PositionService,
    private val tickerAliases: ITickerAliasRepository,
    private val aliases: TickerAliasResolver,
    private val rightsAllotments: RightsAllotmentService,
    private val transaction: ITransactionTemplate,
) {

    private val log = logger()

    // The log read presents each event under the paper's canonical ticker, so a rename does not
    // hide the old code's history. The stored row keeps the code the export carried.
    suspend fun fetchAll(): List<CorporateAction> {
        val rows = repository.fetchAll()
        val canonicalByTicker = aliases.canonicalAll(
            rows.flatMap { listOfNotNull(it.ticker, it.targetTicker) }.distinct(),
        )
        return rows.map { action ->
            action.copy(
                ticker = canonicalByTicker.getValue(action.ticker),
                targetTicker = action.targetTicker?.let { canonicalByTicker.getValue(it) },
                reviewReason = reviewReasonOf(action),
            )
        }
    }

    // A restatement (`Atualização`) the parser could not classify is the only signal of a class
    // conversion whose source the export omitted. A grant-bearing one may instead be a same-ticker
    // subscription/bonificação credit, so the review row names that choice rather than asserting a
    // conversion. The review row is what stops the owner acknowledging it away with no ledger effect.
    private fun reviewReasonOf(action: CorporateAction): String? = when {
        action.status != CorporateActionStatus.NEEDS_REVIEW -> null
        isQuantityBearingRestatement(action) -> QUANTITY_CREDIT_OR_CONVERSION
        action.kind == CorporateActionKind.OTHER && isRestatement(action.rawType) -> SUSPECTED_CONVERSION
        else -> null
    }

    // Applies a batch in the deterministic replay order — ex date, then a rename before any other
    // event of its own date, then the event's own ordinal. The log's natural key is the dedup: a
    // re-export of a period already applied is a no-op.
    suspend fun importEvents(creations: List<CorporateActionCreation>): List<CorporateAction> =
        transaction.execute {
            val existingRows = repository.fetchAll()
            val existing = existingRows.map { it.naturalKey() }.toSet()
            val importedHashes = existingRows.mapNotNull { it.fileHash }.toSet()
            val batchHashes = creations.mapNotNull { it.fileHash }.toSet()
            // The file hash is the file-level guard: re-uploading the same Movimentação file is a
            // no-op even if a row's ordinal changed in a re-save. The natural key still dedups a
            // different file that overlaps the period.
            if (batchHashes.any { it in importedHashes }) return@execute emptyList()
            val fresh = creations
                .map { it.normalized() }
                .distinctBy { it.naturalKey() }
                .filter { it.naturalKey() !in existing }
                .filterNot { CrossSourceConversion.hasAppliedBrapiCounterpart(it, existingRows) }
                .sortedWith(REPLAY_ORDER)
            fresh.map { apply(it) }
        }

    // The owner's decision on a parked event. The supplied data fills the columns the B3 export
    // lacked and the engine then applies the event exactly as an import would; a kind the engine can
    // never compute (a rights issue, a merger) is the owner's acknowledgement that it was handled
    // outside the app, so it joins the applied history with no ledger effect.
    suspend fun resolve(id: Int, resolution: CorporateActionResolution): CorporateAction {
        val resolved = transaction.execute { resolveLocked(id, resolution) }
        log.event(
            BusinessTelemetry.CORPORATEACTION_RESOLVED,
            BusinessAttributes.CORPORATEACTION_ID to resolved.action.id,
            BusinessAttributes.CORPORATEACTION_KIND to resolved.action.kind.token(),
            BusinessAttributes.CORPORATEACTION_OUTCOME to resolved.outcome.token,
        )
        return resolved.action
    }

    // The resolution itself, inside the transaction; the caller logs the committed outcome.
    private suspend fun resolveLocked(
        id: Int,
        resolution: CorporateActionResolution,
    ): ResolvedCorporateAction {
        val parked = repository.fetchById(id) ?: throw CorporateActionNotFoundException(id)
        if (parked.status != CorporateActionStatus.NEEDS_REVIEW) {
            throw InvalidCorporateActionResolutionException(id, "the event is already ${parked.status}")
        }
        if (resolution.applyAsCredit && resolution.targetTicker != null) {
            throw InvalidCorporateActionResolutionException(
                id,
                "a restatement resolution cannot be both a same-ticker credit and a conversion",
            )
        }
        // An unclassified restatement resolved with a source is a multi-outcome conversion: the
        // parked row becomes the survivor and its sibling restatements (or the supplied outcomes)
        // become the redeemable legs. The redeemed leg is then disposed by the ordinary RESGATE
        // sale, realizing against the basis the conversion allocated to it.
        if (isConversionPromotion(parked, resolution)) {
            return ResolvedCorporateAction(
                promoteConversion(id, parked, resolution),
                ResolveOutcome.CONVERTED,
            )
        }
        // A grant-bearing restatement resolved as a credit stays on its own code: the stored grant
        // is applied as a same-ticker quantity credit, never acknowledged away with no effect.
        if (resolution.applyAsCredit) {
            return ResolvedCorporateAction(
                applyCredit(id, parked, resolution),
                ResolveOutcome.CREDITED,
            )
        }
        // A quantity-bearing restatement cannot be handled by the catch-all acknowledgement: the
        // owner must either credit the same code or supply the conversion origin. Without the
        // guard the row would join the applied history with no ledger effect — the defect this
        // event kind exists to close.
        if (isQuantityBearingRestatement(parked)) {
            throw InvalidCorporateActionResolutionException(
                id,
                "a quantity-bearing restatement needs a credit or a conversion decision",
            )
        }
        val creation = resolution.mergedWith(parked)
        // A computable kind still needs its missing column; an incomplete decision is rejected
        // rather than silently acknowledging an event the position replay cannot apply.
        if (creation.needsReview() && !creation.kind.requiresReview) {
            throw InvalidCorporateActionResolutionException(
                id,
                "the event still lacks the data the engine needs",
            )
        }
        val settled = creation.withComputedGrant()
        // An incorporation needs a source position to convert; without one there is no cost basis
        // to carry, so the owner must enter the source holding first rather than guess.
        if (settled.kind == CorporateActionKind.INCORPORATION && settled.ratio.positiveOrNull() == null) {
            throw InvalidCorporateActionResolutionException(
                id,
                "ticker ${settled.targetTicker} has no position before the event",
            )
        }
        val resolved = repository.update(id, settled, CorporateActionStatus.APPLIED)
            ?: throw CorporateActionNotFoundException(id)
        return if (settled.kind.requiresReview) {
            ResolvedCorporateAction(resolved, ResolveOutcome.ACKNOWLEDGED)
        } else {
            ResolvedCorporateAction(settle(resolved), ResolveOutcome.APPLIED)
        }
    }

    // A restatement under a new code, resolved with the source it converted from, is promoted to a
    // multi-outcome conversion. The parked row is the survivor; the supplied outcomes (or, when none
    // are given, the same-file restatement siblings on the same ex-date) are the redeemable legs.
    private fun isConversionPromotion(parked: CorporateAction, resolution: CorporateActionResolution): Boolean =
        parked.kind == CorporateActionKind.OTHER &&
            isRestatement(parked.rawType) &&
            resolution.targetTicker != null

    private suspend fun promoteConversion(
        id: Int,
        parked: CorporateAction,
        resolution: CorporateActionResolution,
    ): CorporateAction {
        val source = requireNotNull(resolution.targetTicker).normalizedTicker()
        val date = resolution.exDate ?: parked.exDate
            ?: throw InvalidCorporateActionResolutionException(id, "the conversion has no ex-date")
        val survivor = parked.ticker.normalizedTicker()
        val survivorGranted = parked.grantedQuantity?.takeIf { it.signum() > 0 }
            ?: throw InvalidCorporateActionResolutionException(
                id,
                "the restatement carries no granted quantity; the source row is the wrong leg",
            )

        val outcomes = if (resolution.outcomes.isNotEmpty()) {
            resolution.outcomes.map { ConversionOutcomeInput(it.ticker.normalizedTicker(), it.grantedQuantity) }
        } else {
            detectOutcomes(parked, date)
        }
        validateConversion(id, source, survivor, outcomes)

        // The source and the survivor must be distinct papers; if they already canonicalize to one
        // book, `positionBefore` would return it twice and double-count the carried cost.
        if (aliases.canonical(source) == aliases.canonical(survivor)) {
            throw InvalidCorporateActionResolutionException(id, "$source and $survivor are already the same paper")
        }

        // The source book (through its alias chain) is what the conversion splits; any units of the
        // survivor already held stay with their own cost. A conversion with no source position has no
        // cost basis to carry, so the owner must record the source holding first.
        val sourcePosition = positionService.positionBefore(source, date)
        val survivorPosition = positionService.positionBefore(survivor, date)
        val combinedQuantity = sourcePosition.quantity.add(survivorPosition.quantity)
        val sourceCost = sourcePosition.quantity.multiply(sourcePosition.averagePrice)
        val survivorCost = survivorPosition.quantity.multiply(survivorPosition.averagePrice)
        val outcomeGrant = outcomes.fold(BigDecimal.ZERO) { total, outcome -> total.add(outcome.grantedQuantity) }
        val totalGranted = survivorGranted.add(outcomeGrant)
        if (sourcePosition.quantity.signum() <= 0 || combinedQuantity.signum() <= 0 || totalGranted.signum() <= 0) {
            throw InvalidCorporateActionResolutionException(id, "ticker $source has no position before the event")
        }

        // Cost is carried, never reset: only the SOURCE basis is split uniformly over the new units it
        // grants (the assembly's ratio fallback when the export carries no fair value). The survivor
        // keeps its own previously-held cost plus its share of the source, each redeemable leg gets an
        // equal per-unit share, and the whole basis stays conserved across the chain.
        val sourcePerUnit = sourceCost.divide(totalGranted, COST_SCALE, RoundingMode.HALF_UP).max(BigDecimal.ZERO)
        val finalSurvivorQuantity = survivorPosition.quantity.add(survivorGranted)
        val survivorCostBasis = survivorCost.add(sourcePerUnit.multiply(survivorGranted))
        val survivorPerUnit = survivorCostBasis.divide(finalSurvivorQuantity, COST_SCALE, RoundingMode.HALF_UP)
            .max(BigDecimal.ZERO)
        val ratio = finalSurvivorQuantity.divide(combinedQuantity, CONVERSION_RATIO_SCALE, RoundingMode.HALF_UP)
        val group = UUID.randomUUID().toString()

        val survivorCreation = CorporateActionCreation(
            ticker = survivor,
            kind = CorporateActionKind.CONVERSION,
            exDate = date,
            approvalDate = parked.approvalDate,
            ratio = ratio.takeIf { it.signum() > 0 },
            declaredValuePerShare = survivorPerUnit,
            targetTicker = source,
            source = parked.source,
            processNumber = parked.processNumber,
            rawType = parked.rawType,
            ordinal = parked.ordinal,
            fileHash = parked.fileHash,
            grantedQuantity = survivorGranted,
            conversionGroup = group,
        )
        val survivorRow = repository.update(id, survivorCreation, CorporateActionStatus.APPLIED)
            ?: throw CorporateActionNotFoundException(id)

        val outcomeRows = outcomes.mapIndexed { index, outcome ->
            repository.save(
                CorporateActionCreation(
                    ticker = outcome.ticker,
                    kind = CorporateActionKind.CONVERSION,
                    exDate = date,
                    approvalDate = parked.approvalDate,
                    // No ratio: an outcome row is not the survivor, so it only credits its own units.
                    ratio = null,
                    declaredValuePerShare = sourcePerUnit,
                    targetTicker = source,
                    source = parked.source,
                    processNumber = parked.processNumber,
                    rawType = parked.rawType,
                    ordinal = parked.ordinal + index + 1,
                    fileHash = parked.fileHash,
                    grantedQuantity = outcome.grantedQuantity,
                    conversionGroup = group,
                ),
                CorporateActionStatus.APPLIED,
            )
        }

        // The restatement rows the outcomes came from are superseded by the conversion rows; leaving
        // them parked would show the same event twice and invite a second resolve.
        retireSiblings(parked, outcomes, date)

        // The survivor retires the source through its alias and its slices scale to the granted units;
        // each redeemable leg gets its position from its own outcome row.
        settle(survivorRow)
        outcomeRows.forEach { settle(it) }
        return survivorRow
    }

    // A grant-bearing restatement applied as a same-ticker quantity credit: the stored grant becomes
    // a CREDIT event on the row's own code. An owner-supplied per-unit value is the paid subscription
    // cost the calculator adds to the basis; absent (or zero) it is a free bonificação. The parked row
    // is updated in place so the applied history still shows where the credit came from.
    private suspend fun applyCredit(
        id: Int,
        parked: CorporateAction,
        resolution: CorporateActionResolution,
    ): CorporateAction {
        if (!isQuantityBearingRestatement(parked)) {
            throw InvalidCorporateActionResolutionException(
                id,
                "the restatement carries no granted quantity to credit",
            )
        }
        val paidCost = resolution.declaredValuePerShare
        if (paidCost != null && paidCost.signum() < 0) {
            throw InvalidCorporateActionResolutionException(id, "the per-unit subscription cost cannot be negative")
        }
        if (parked.exDate == null && resolution.exDate == null) {
            throw InvalidCorporateActionResolutionException(id, "the credit has no ex-date")
        }
        val credit = resolution.mergedWith(parked).copy(
            kind = CorporateActionKind.CREDIT,
            ratio = null,
            targetTicker = null,
            declaredValuePerShare = paidCost,
            grantedQuantity = requireNotNull(parked.grantedQuantity),
        )
        val resolved = repository.update(id, credit, CorporateActionStatus.APPLIED)
            ?: throw CorporateActionNotFoundException(id)
        return settle(resolved)
    }

    // The restatement siblings of the same import that the survivor's decision turns into outcomes:
    // an unclassified restatement under another code, on the same ex-date, from the same file. The
    // owner supplies the outcomes explicitly when the export split them across dates or files.
    private suspend fun detectOutcomes(
        parked: CorporateAction,
        date: kotlinx.datetime.LocalDate,
    ): List<ConversionOutcomeInput> =
        repository.fetchAll()
            .filter {
                it.id != parked.id &&
                    it.kind == CorporateActionKind.OTHER &&
                    isRestatement(it.rawType) &&
                    it.ticker.normalizedTicker() != parked.ticker.normalizedTicker() &&
                    it.exDate == date &&
                    it.fileHash == parked.fileHash &&
                    (it.grantedQuantity?.signum() ?: 0) > 0
            }
            .map { ConversionOutcomeInput(it.ticker, requireNotNull(it.grantedQuantity)) }

    // An explicit or auto-detected outcome must name a real, distinct paper with a positive grant;
    // a zero/negative or duplicate outcome, or one that renames the survivor into itself, would
    // corrupt the carried cost or write a self-alias cycle, so it is rejected before any write.
    private fun validateConversion(
        id: Int,
        source: String,
        survivor: String,
        outcomes: List<ConversionOutcomeInput>,
    ) {
        val tickers = outcomes.map { it.ticker }
        if (source == survivor) {
            throw InvalidCorporateActionResolutionException(id, "the source and the survivor are the same ticker")
        }
        if (tickers.size != tickers.toSet().size) {
            throw InvalidCorporateActionResolutionException(id, "a conversion outcome is listed twice")
        }
        if (source in tickers || survivor in tickers) {
            throw InvalidCorporateActionResolutionException(
                id,
                "an outcome cannot be the source or the survivor code",
            )
        }
        if (outcomes.any { it.grantedQuantity.signum() <= 0 }) {
            throw InvalidCorporateActionResolutionException(
                id,
                "every conversion outcome must grant a positive quantity",
            )
        }
    }

    // The restatement siblings the conversion supersedes: same file, same ex-date, still parked, under
    // one of the outcome codes. Scoping by file, date and status keeps an unrelated restatement under
    // the same ticker on another day or import from being deleted.
    private suspend fun retireSiblings(
        parked: CorporateAction,
        outcomes: List<ConversionOutcomeInput>,
        date: kotlinx.datetime.LocalDate,
    ) {
        val targets = outcomes.map { it.ticker.normalizedTicker() }.toSet()
        repository.fetchAll()
            .filter {
                it.id != parked.id &&
                    it.kind == CorporateActionKind.OTHER &&
                    it.status == CorporateActionStatus.NEEDS_REVIEW &&
                    isRestatement(it.rawType) &&
                    it.exDate == date &&
                    it.fileHash == parked.fileHash &&
                    it.ticker.normalizedTicker() in targets
            }
            .forEach { repository.delete(it.id) }
    }

    // The brapi one-off sync's write path. Unlike an import, an event whose natural key is already
    // in the log is not simply skipped: a B3 row wins on the values it carries, while brapi fills
    // the columns the export lacked and the engine then settles the event it could not apply
    // before. A row that is already applied (from either source) is a no-op, so a re-run never
    // duplicates an event or applies it twice.
    suspend fun applyBrapi(creations: List<CorporateActionCreation>): BrapiApplyResult =
        transaction.execute {
            val existing = repository.fetchAll().associateBy { it.naturalKey() }
            // brapi only fills where B3 has left no identity edge: the old codes B3 already mapped
            // are the ones a brapi rename must not touch.
            val b3MappedCodes = tickerAliases.fetchAll()
                .filter { it.source == CorporateActionSource.B3_MOVEMENTS }
                .map { it.oldTicker }
                .toSet()
            var applied = 0
            var parked = 0
            val fresh = mutableListOf<CorporateActionCreation>()
            val settled = mutableSetOf<Int>()
            for (creation in creations.map { it.normalized() }.distinctBy { it.naturalKey() }) {
                val current = existing[creation.naturalKey()]
                    ?: orphanOf(creation, existing.values)
                    ?: findSameB3Event(creation, existing.values)
                when {
                    // brapi only fills where no B3 edge exists: when B3 already mapped this old code,
                    // brapi's rename is superseded and must add neither a second identity nor, even
                    // when it carries a ratio, a second scaling of the book.
                    isSupersededByB3Rename(creation, b3MappedCodes) -> Unit
                    // The same conversion may already be in the log as a B3 incorporation/conversion
                    // while brapi states it as a rename-with-ratio. B3 is authoritative, so brapi
                    // must not add a second scaling.
                    CrossSourceConversion.hasB3Counterpart(creation, existing.values) -> Unit
                    current == null -> fresh += creation
                    current.isApplied -> Unit
                    // A second incoming event within the batch can match a row this run already
                    // settled; the in-memory snapshot is stale, so skip it rather than settle twice.
                    current.id in settled -> Unit
                    else -> {
                        val merged = current.enrichedWith(creation)
                        val status = statusFor(merged)
                        val updated = repository.update(current.id, merged, status)
                            ?: throw CorporateActionNotFoundException(current.id)
                        settled += current.id
                        if (status == CorporateActionStatus.APPLIED) {
                            settle(updated)
                            applied++
                        } else {
                            parked++
                        }
                    }
                }
            }
            for (creation in fresh.sortedWith(REPLAY_ORDER)) {
                val action = apply(creation)
                if (action.isApplied) applied++ else parked++
            }
            BrapiApplyResult(applied = applied, parked = parked)
        }

    // The one-off heal for renames the earlier rule parked only because their source code was absent
    // from the catalog. Identity is independent of the catalog, so a parked rename that already names
    // its target is applied under the current rule using its stored target, ratio and date — no brapi
    // call, no fabricated catalog row. Idempotent: a re-run finds nothing parked. A rename that names
    // no target stays parked for the owner to supply its new code.
    suspend fun resettleRenames(): RenameResettleResult = transaction.execute {
        val parked = repository.fetchAll().filter {
            it.kind == CorporateActionKind.TICKER_CHANGE && it.status == CorporateActionStatus.NEEDS_REVIEW
        }
        var healed = 0
        for (action in parked) {
            val creation = CorporateActionResolution().mergedWith(action)
            if (creation.needsReview()) continue
            val updated = repository.update(action.id, creation, CorporateActionStatus.APPLIED) ?: continue
            settle(updated)
            healed++
        }
        RenameResettleResult(healed = healed, remaining = parked.size - healed)
    }

    // brapi only fills where no B3 identity edge exists: a brapi rename whose old code B3 already
    // mapped to a target is superseded, whatever the two sources name.
    private fun isSupersededByB3Rename(
        creation: CorporateActionCreation,
        b3MappedCodes: Set<String>,
    ): Boolean =
        creation.kind == CorporateActionKind.TICKER_CHANGE &&
            creation.source == CorporateActionSource.BRAPI &&
            creation.ticker.normalizedTicker() in b3MappedCodes

    // A parked row with no ex-date is the same event a later payload now dates: match it instead of
    // inserting a second row, but only when exactly one candidate exists — two undated rows of one
    // kind are ambiguous and the sync must not guess which one the date belongs to.
    private fun orphanOf(
        creation: CorporateActionCreation,
        existing: Collection<CorporateAction>,
    ): CorporateAction? {
        if (creation.exDate == null) return null
        return existing
            .filter { !it.isApplied && it.exDate == null && it.ticker == creation.ticker && it.kind == creation.kind }
            .singleOrNull()
    }

    // brapi states a stock event on its approval/data-com day, a few days before the B3 Movimentação
    // credit date, so the natural key misses even when both describe one event. Match a single B3 row
    // of the same ticker and kind within the event window, so brapi enriches the authoritative B3 row
    // (keeping its date) and an already-applied B3 event is a no-op rather than a duplicate.
    private fun findSameB3Event(
        creation: CorporateActionCreation,
        existing: Collection<CorporateAction>,
    ): CorporateAction? {
        val exDate = creation.exDate ?: return null
        return existing
            .filter {
                it.source == CorporateActionSource.B3_MOVEMENTS &&
                    it.ticker == creation.ticker &&
                    it.kind == creation.kind &&
                    it.exDate != null &&
                    abs(it.exDate.toEpochDays() - exDate.toEpochDays()) <= EVENT_MATCH_WINDOW_DAYS
            }
            .singleOrNull()
    }

    private suspend fun apply(creation: CorporateActionCreation): CorporateAction {
        val status = statusFor(creation)
        val action = repository.save(
            if (status == CorporateActionStatus.APPLIED) creation.withComputedGrant() else creation,
            status,
        )
        if (status == CorporateActionStatus.NEEDS_REVIEW) return action
        return settle(action)
    }

    // The holder-side value an event derives once its terms are known, stored so the position replay
    // needs no cross-ticker read. A rights allotment computes its granted units; an incorporation and
    // a standalone conversion compute their conversion ratio and the per-unit cost carried. A
    // conversion that was promoted from a restatement is fully computed by `promoteConversion`.
    private suspend fun CorporateActionCreation.withComputedGrant(): CorporateActionCreation =
        when (kind) {
            CorporateActionKind.RIGHTS_ALLOTMENT -> withComputedRightsGrant()
            CorporateActionKind.INCORPORATION -> withComputedConversionRatio()
            CorporateActionKind.CONVERSION -> withComputedConversionTerms()
            else -> this
        }

    // A rights allotment's grant is the holder's underlying units before the ex-date times the
    // issuance factor.
    private suspend fun CorporateActionCreation.withComputedRightsGrant(): CorporateActionCreation {
        val underlying = targetTicker ?: return this
        val factor = ratio ?: return this
        val date = exDate ?: return this
        val held = positionService.positionBefore(underlying, date).quantity
        val granted = held.multiply(factor).setScale(0, RoundingMode.FLOOR)
        return copy(grantedQuantity = granted.takeIf { it.signum() > 0 })
    }

    // An incorporation converts a source position into the surviving ticker the event names
    // (`ticker` is the survivor, `targetTicker` the source). The exchange ratio makes the combined
    // book — the source units plus any surviving units already held — become the surviving units plus
    // the granted credit, so the replay scales the one canonical book by this ratio and the total cost
    // carries over tax-free. No source position means nothing to convert; the caller rejects it.
    private suspend fun CorporateActionCreation.withComputedConversionRatio(): CorporateActionCreation {
        val source = targetTicker ?: return this
        val grade = grantedQuantity ?: return this
        val date = exDate ?: return this
        val sourceQuantity = positionService.positionBefore(source, date).quantity
        val survivingQuantity = positionService.positionBefore(ticker, date).quantity
        val combined = sourceQuantity.add(survivingQuantity)
        if (sourceQuantity.signum() <= 0 || combined.signum() <= 0) return this
        val ratio = survivingQuantity.add(grade).divide(combined, CONVERSION_RATIO_SCALE, RoundingMode.HALF_UP)
        return copy(ratio = ratio.takeIf { it.signum() > 0 })
    }

    // A conversion row imported on its own (no linked outcomes) is a one-for-one class conversion:
    // the survivor takes the whole combined cost and its ratio turns the combined book into the
    // granted units. A promoted multi-outcome conversion is computed by `promoteConversion` instead.
    private suspend fun CorporateActionCreation.withComputedConversionTerms(): CorporateActionCreation {
        if (conversionGroup != null) return this
        val source = targetTicker ?: return this
        val granted = grantedQuantity ?: return this
        val date = exDate ?: return this
        val sourcePosition = positionService.positionBefore(source, date)
        val survivorPosition = positionService.positionBefore(ticker, date)
        val combined = sourcePosition.quantity.add(survivorPosition.quantity)
        val finalSurvivor = survivorPosition.quantity.add(granted)
        if (sourcePosition.quantity.signum() <= 0 || combined.signum() <= 0 || finalSurvivor.signum() <= 0) {
            return this
        }
        val combinedCost = sourcePosition.quantity.multiply(sourcePosition.averagePrice)
            .add(survivorPosition.quantity.multiply(survivorPosition.averagePrice))
        val ratio = finalSurvivor.divide(combined, CONVERSION_RATIO_SCALE, RoundingMode.HALF_UP)
        val perUnit = combinedCost.divide(finalSurvivor, COST_SCALE, RoundingMode.HALF_UP).max(BigDecimal.ZERO)
        return copy(
            ratio = ratio.takeIf { it.signum() > 0 },
            declaredValuePerShare = declaredValuePerShare ?: perUnit,
        )
    }

    // A rename is a global identity fact, not a catalog or ledger one: a targeted rename applies
    // even when its old code is absent from both, so the alias edge lands and a later old-code trade
    // canonicalises. The catalog remap no-ops on an absent source row; the rename parks only when it
    // names no target (a `needsReview` term).
    private fun statusFor(creation: CorporateActionCreation): CorporateActionStatus =
        if (creation.needsReview()) CorporateActionStatus.NEEDS_REVIEW else CorporateActionStatus.APPLIED

    // The ledger effects of an applied event, shared by the import and the human resolve: the remap
    // or the quantity scaling, the cash entitlement, and the reprojection the position read needs.
    private suspend fun settle(action: CorporateAction): CorporateAction {
        when {
            action.kind == CorporateActionKind.TICKER_CHANGE -> {
                remapTicker(action)
                // The projection moves to the new code in the same event, so the read never shows
                // two rows for one paper.
                positionService.reproject(action.ticker)
            }
            action.kind == CorporateActionKind.INCORPORATION -> {
                // The source identity retires into the surviving code.
                remapIncorporation(action)
                positionService.reproject(action.ticker)
            }
            // A conversion survivor retires the source into the surviving code exactly as an
            // incorporation does; an outcome row only credits its own code's position.
            action.kind == CorporateActionKind.CONVERSION && action.ratio != null -> {
                remapIncorporation(action)
                positionService.reproject(action.ticker)
            }
            action.kind == CorporateActionKind.CONVERSION -> positionService.reproject(action.ticker)
            action.kind == CorporateActionKind.RIGHTS_ALLOTMENT -> {
                // The rights paper is now real: mark it, retire the derived guess a sale without a
                // receipt may have created, and replay the rights position from the stored grant.
                // An applied event always has its ex-date (a null one parks in needsReview).
                catalog.markRights(action.ticker)
                action.exDate?.let { rightsAllotments.replaceDerived(action.ticker, it) }
                positionService.reproject(action.ticker)
            }
        }
        // The identity remap runs first, so the alias set names the paper's whole book. Only the
        // events that scale a slice already held touch the attribution.
        if (action.scalesAttributionSlices) scaleAttributions(action)
        // Cash is read off the position before the replay: a grupamento's fraction belongs to the
        // pre-event quantity, and a capital return's per-share amount to the unchanged quantity.
        recordCash(action)
        if (action.kind.changesQuantity || action.kind == CorporateActionKind.CAPITAL_RETURN) {
            positionService.reproject(action.ticker)
        }
        return action
    }

    // The fraction a grupamento could not convert is paid in cash at the prior average price; a
    // cash-only event pays its declared per-share value. Both use the position before the replay so
    // the amount is the holder's actual entitlement, not a post-event guess.
    private suspend fun recordCash(action: CorporateAction) {
        // Only an applied event pays cash, and an applied event always carries its ex-date.
        val exDate = action.exDate ?: return
        val position = positionService.positionBefore(action)
        val amount = CorporateActionCalculator.cashAmount(position, action) ?: return
        repository.saveCashMovement(
            CorporateCashMovement(
                ticker = action.ticker,
                date = exDate,
                amount = amount,
                taxNature = cashNature(action),
                corporateActionId = action.id,
            ),
        )
    }

    // A rename retires the event's own code into its target.
    private suspend fun remapTicker(action: CorporateAction) {
        val target = action.targetTicker ?: return
        remap(action.ticker, target, action)
    }

    // An incorporation retires the source code into the surviving ticker the event names.
    private suspend fun remapIncorporation(action: CorporateAction) {
        val source = action.targetTicker ?: return
        remap(source, action.ticker, action)
    }

    // The catalog remap and the alias edge are one atomic event: the resolver can never see the new
    // code in the catalog without the chain that points the old code at it.
    private suspend fun remap(oldTicker: String, newTicker: String, action: CorporateAction) {
        val exDate = action.exDate ?: return
        val old = oldTicker.normalizedTicker()
        // B3 is authoritative for identity: a brapi rename never overwrites the edge a B3 event
        // already wrote for the same old code (the two sources can name different targets), and
        // never remaps the catalog to its own target when B3's edge already owns the old code.
        if (action.source == CorporateActionSource.BRAPI && hasB3Edge(old)) return
        catalog.remapTicker(old, newTicker)
        tickerAliases.save(
            TickerAlias(
                oldTicker = old,
                canonicalTicker = newTicker.normalizedTicker(),
                effectiveDate = exDate,
                source = action.source,
                ratio = action.ratio,
                corporateActionId = action.id,
            ),
        )
    }

    private suspend fun hasB3Edge(oldTicker: String): Boolean =
        tickerAliases.fetchAll().any {
            it.oldTicker == oldTicker && it.source == CorporateActionSource.B3_MOVEMENTS
        }

    // Every stored slice of the paper scales, not only the ones keyed to the event's own code: after
    // a rename the slices may still sit under the old code, and a same-date quantity event can be
    // keyed to the new one. The alias set is what names the paper's whole book.
    private suspend fun scaleAttributions(action: CorporateAction) {
        aliases.aliasesOf(action.ticker)
            .flatMap { attributions.fetchBy(it) }
            .forEach { slice ->
                attributions.save(
                    slice.copy(quantity = CorporateActionCalculator.scaleQuantity(slice.quantity, action)),
                )
            }
    }

    private fun cashNature(action: CorporateAction): TaxNature =
        action.kind.cashTaxNature ?: TaxNature.OTHER
}

// The deterministic replay order the import and the brapi sync share: ex date, then a rename before
// any other event of its own date, then the event's own ordinal.
private val REPLAY_ORDER = compareBy<CorporateActionCreation>(
    { it.exDate },
    { it.kind.replayRank },
    { it.ordinal },
    { it.kind.name },
)

// The date tolerance for matching a brapi stock event to its B3 row: brapi carries the approval and
// data-com days, a few days before B3's credit date.
private const val EVENT_MATCH_WINDOW_DAYS = 15

// The stored `ratio` column is decimal(18,8); an incorporation's or conversion's derived ratio is
// kept to the same scale so a replayed projection compares equal to a fresh read.
private const val CONVERSION_RATIO_SCALE = 8

// A conversion's allocated per-unit cost basis, rounded to the position average's scale.
private const val COST_SCALE = 6

// The review-reason code for an unclassified restatement under a new code — the surfaced signal of a
// class conversion whose source the export omitted.
private const val SUSPECTED_CONVERSION = "SUSPECTED_CONVERSION"

// The review-reason code for a restatement that carries a quantity: a same-ticker subscription/
// bonificação credit, or a class conversion. The owner chooses which; it is never acknowledged away.
private const val QUANTITY_CREDIT_OR_CONVERSION = "QUANTITY_CREDIT_OR_CONVERSION"

// A restatement (`Atualização`) row: the only signal a class conversion leaves when the B3 export
// names only the new codes. Accent- and case-insensitive, like the parser's own label normalization.
private fun isRestatement(rawType: String?): Boolean =
    rawType?.let {
        Normalizer.normalize(it.trim().uppercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(DIACRITICS, "")
    } == "ATUALIZACAO"

// A restatement that carries a positive quantity is a real quantity movement (a subscription or
// bonificação credit, or the survivor leg of a conversion), not a bare rename signal.
private fun isQuantityBearingRestatement(action: CorporateAction): Boolean =
    action.kind == CorporateActionKind.OTHER &&
        isRestatement(action.rawType) &&
        (action.grantedQuantity?.signum() ?: 0) > 0

private val DIACRITICS = Regex("\\p{M}+")

// What one brapi apply did: the events the engine settled and the ones still waiting for a human.
data class BrapiApplyResult(
    val applied: Int,
    val parked: Int,
)

// What one rename re-settle did: the parked renames it promoted to applied and the ones still parked
// (a rename that names no target, which only the owner can clear by supplying its new code).
data class RenameResettleResult(
    val healed: Int,
    val remaining: Int,
)

// The parked row enriched by a brapi event: the stored value wins where it has one (B3 is
// authoritative), and the incoming event only fills a missing or unusable column. The source, the
// identity and the provenance columns stay the row's own.
private fun CorporateAction.enrichedWith(creation: CorporateActionCreation) = CorporateActionCreation(
    ticker = ticker,
    kind = kind,
    exDate = exDate ?: creation.exDate,
    approvalDate = approvalDate ?: creation.approvalDate,
    ratio = ratio.positiveOrNull() ?: creation.ratio,
    // A bonus's stored zero is a valid zero-cost basis, not an absent value, so it survives the merge.
    declaredValuePerShare = when (kind) {
        CorporateActionKind.BONUS_SHARES ->
            declaredValuePerShare.nonNegativeOrNull() ?: creation.declaredValuePerShare
        else -> declaredValuePerShare.positiveOrNull() ?: creation.declaredValuePerShare
    },
    targetTicker = targetTicker ?: creation.targetTicker,
    source = source,
    processNumber = processNumber,
    rawType = rawType ?: creation.rawType,
    ordinal = ordinal,
    fileHash = fileHash,
    conversionGroup = conversionGroup,
)

private fun BigDecimal?.positiveOrNull(): BigDecimal? = this?.takeIf { it.signum() > 0 }
private fun BigDecimal?.nonNegativeOrNull(): BigDecimal? = this?.takeIf { it.signum() >= 0 }

// One committed resolution: the row the caller receives and the branch the owner's decision took,
// labelled with the catalog's bounded outcome vocabulary.
private data class ResolvedCorporateAction(val action: CorporateAction, val outcome: ResolveOutcome)

// The four branches a resolve decision can take, each mapped to the catalog's log-only vocabulary.
private enum class ResolveOutcome(val token: String) {
    APPLIED(BusinessTelemetry.CORPORATEACTION_OUTCOME_APPLIED),
    CREDITED(BusinessTelemetry.CORPORATEACTION_OUTCOME_CREDITED),
    CONVERTED(BusinessTelemetry.CORPORATEACTION_OUTCOME_CONVERTED),
    ACKNOWLEDGED(BusinessTelemetry.CORPORATEACTION_OUTCOME_ACKNOWLEDGED),
}

private fun CorporateActionKind.token() = name.lowercase()
