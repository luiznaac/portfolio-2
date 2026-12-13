package dev.agner.portfolio.usecase.corporateaction

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import dev.agner.portfolio.usecase.InlineTransaction
import dev.agner.portfolio.usecase.TelemetryFixture
import dev.agner.portfolio.usecase.actionCreation
import dev.agner.portfolio.usecase.catalog.CatalogService
import dev.agner.portfolio.usecase.catalog.model.AssetClass
import dev.agner.portfolio.usecase.catalog.model.AssetKind
import dev.agner.portfolio.usecase.catalog.model.CatalogEntry
import dev.agner.portfolio.usecase.commons.BusinessAttributes
import dev.agner.portfolio.usecase.commons.BusinessTelemetry
import dev.agner.portfolio.usecase.corporateAction
import dev.agner.portfolio.usecase.corporateaction.model.ConversionOutcomeInput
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
import dev.agner.portfolio.usecase.listedasset.model.Attribution
import dev.agner.portfolio.usecase.listedasset.model.Position
import dev.agner.portfolio.usecase.listedasset.repository.IAttributionRepository
import dev.agner.portfolio.usecase.rename
import dev.agner.portfolio.usecase.tickerAliases
import dev.agner.portfolio.usecase.tickerAliasesRepository
import dev.agner.portfolio.usecase.tickeralias.TickerAliasResolver
import dev.agner.portfolio.usecase.tickeralias.repository.ITickerAliasRepository
import dev.agner.portfolio.usecase.toModel
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.mockk.clearAllMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.datetime.LocalDate
import org.slf4j.LoggerFactory
import java.math.BigDecimal

class CorporateActionServiceTest : StringSpec({
    val repository = mockk<ICorporateActionRepository>(relaxed = true)
    val attributions = mockk<IAttributionRepository>(relaxed = true)
    val catalog = mockk<CatalogService>(relaxed = true)
    val positionService = mockk<PositionService>(relaxed = true)
    val rightsAllotments = mockk<RightsAllotmentService>(relaxed = true)
    val transaction = InlineTransaction()
    val aliasRepository = tickerAliasesRepository()
    val service = CorporateActionService(
        repository,
        attributions,
        catalog,
        positionService,
        aliasRepository,
        tickerAliases(),
        rightsAllotments,
        transaction,
    )

    // A service over a fresh alias table, so a rename spec does not see the shared repository's
    // edges from an earlier spec.
    fun renamingService(aliases: ITickerAliasRepository) = CorporateActionService(
        repository,
        attributions,
        catalog,
        positionService,
        aliases,
        TickerAliasResolver(aliases),
        rightsAllotments,
        transaction,
    )

    beforeTest {
        clearAllMocks()
        aliasRepository.clear()
        coEvery { repository.fetchAll() } returns emptyList()
        coEvery { catalog.fetchBy(any()) } returns catalogEntry
        coEvery { positionService.positionBefore(any()) } returns Position("PETR4", BigDecimal("100"), BigDecimal("10"))
        coEvery { positionService.reproject(any()) } returns Position("PETR4", BigDecimal.ZERO, BigDecimal.ZERO)
    }

    "a split applies, scales the attribution slices and reprojects the position" {
        val saved = slot<CorporateActionCreation>()
        coEvery { repository.save(capture(saved), CorporateActionStatus.APPLIED) } returns
            action(creation = split(ratio = "2"), status = CorporateActionStatus.APPLIED)
        coEvery { attributions.fetchBy("PETR4") } returns listOf(
            Attribution("PETR4", strategyId = 1, quantity = BigDecimal("60")),
            Attribution("PETR4", strategyId = 2, quantity = BigDecimal("40")),
        )

        service.importEvents(listOf(split(ratio = "2")))

        saved.captured.kind shouldBe CorporateActionKind.SPLIT
        coVerify { attributions.save(Attribution("PETR4", 1, BigDecimal("120"))) }
        coVerify { attributions.save(Attribution("PETR4", 2, BigDecimal("80"))) }
        coVerify(exactly = 1) { positionService.reproject("PETR4") }
    }

    "a grupamento queues its leftover fraction as an OTHER cash movement" {
        coEvery { positionService.positionBefore(any()) } returns
            Position("PETR4", BigDecimal("105"), BigDecimal("10"))
        coEvery { repository.save(any(), CorporateActionStatus.APPLIED) } returns
            action(creation = group(ratio = "10"), status = CorporateActionStatus.APPLIED)
        val cash = slot<CorporateCashMovement>()

        service.importEvents(listOf(group(ratio = "10")))

        coVerify { repository.saveCashMovement(capture(cash)) }
        cash.captured.ticker shouldBe "PETR4"
        cash.captured.amount.compareTo(BigDecimal("50")) shouldBe 0
        cash.captured.taxNature shouldBe TaxNature.OTHER
        cash.captured.corporateActionId shouldBe 7
    }

    "a capital return is a COST_REDUCTION cash movement and reprojects the position" {
        coEvery { repository.save(any(), CorporateActionStatus.APPLIED) } returns
            action(
                creation = cash(CorporateActionKind.CAPITAL_RETURN, perShare = "1.5"),
                status = CorporateActionStatus.APPLIED,
            )
        val cash = slot<CorporateCashMovement>()

        service.importEvents(listOf(cash(CorporateActionKind.CAPITAL_RETURN, perShare = "1.5")))

        coVerify { repository.saveCashMovement(capture(cash)) }
        cash.captured.amount.compareTo(BigDecimal("150")) shouldBe 0
        cash.captured.taxNature shouldBe TaxNature.COST_REDUCTION
        coVerify(exactly = 1) { positionService.reproject("PETR4") }
    }

    "an amortization is a RETURN_OF_CAPITAL cash movement with no position replay" {
        coEvery { repository.save(any(), CorporateActionStatus.APPLIED) } returns
            action(
                creation = cash(CorporateActionKind.AMORTIZATION, perShare = "0.8"),
                status = CorporateActionStatus.APPLIED,
            )
        val cash = slot<CorporateCashMovement>()

        service.importEvents(listOf(cash(CorporateActionKind.AMORTIZATION, perShare = "0.8")))

        coVerify { repository.saveCashMovement(capture(cash)) }
        cash.captured.taxNature shouldBe TaxNature.RETURN_OF_CAPITAL
        coVerify(exactly = 0) { positionService.reproject(any()) }
    }

    "a ticker change remaps the catalog, writes the alias and moves the position" {
        coEvery { repository.save(any(), CorporateActionStatus.APPLIED) } returns
            action(
                creation = CorporateActionCreation(
                    ticker = "PETR4",
                    kind = CorporateActionKind.TICKER_CHANGE,
                    exDate = date,
                    targetTicker = "VALE3",
                ),
                status = CorporateActionStatus.APPLIED,
            )

        service.importEvents(
            listOf(
                CorporateActionCreation(
                    ticker = "PETR4",
                    kind = CorporateActionKind.TICKER_CHANGE,
                    exDate = date,
                    targetTicker = "VALE3",
                ),
            ),
        )

        coVerify { catalog.remapTicker("PETR4", "VALE3") }
        aliasRepository.fetchAll().single().oldTicker shouldBe "PETR4"
        aliasRepository.fetchAll().single().canonicalTicker shouldBe "VALE3"
        aliasRepository.fetchAll().single().corporateActionId shouldBe 7
        coVerify(exactly = 1) { positionService.reproject("PETR4") }
    }

    "a rename carrying a conversion ratio scales the attribution slices and stores the ratio on the alias" {
        val freshAliases = tickerAliasesRepository()
        val renaming = renamingService(freshAliases)
        val creation = actionCreation(
            CorporateActionKind.TICKER_CHANGE,
            ticker = "OLD3",
            targetTicker = "NEW3",
            ratio = "2",
        )
        coEvery { repository.save(any(), CorporateActionStatus.APPLIED) } returns action(creation = creation)
        coEvery { attributions.fetchBy("OLD3") } returns
            listOf(Attribution("OLD3", strategyId = 1, quantity = BigDecimal("60")))
        coEvery { attributions.fetchBy("NEW3") } returns emptyList()

        renaming.importEvents(listOf(creation))

        freshAliases.fetchAll().single().ratio?.compareTo(BigDecimal("2")) shouldBe 0
        coVerify { attributions.save(Attribution("OLD3", 1, BigDecimal("120"))) }
        coVerify { positionService.reproject("OLD3") }
    }

    "a same-date quantity event keyed to the new code scales the old code's attribution slices" {
        val freshAliases = tickerAliasesRepository()
        val renaming = renamingService(freshAliases)
        val rename = actionCreation(
            CorporateActionKind.TICKER_CHANGE,
            ticker = "OLD3",
            targetTicker = "NEW3",
        )
        val split = actionCreation(CorporateActionKind.SPLIT, ticker = "NEW3", ratio = "2")
        coEvery { repository.save(any(), CorporateActionStatus.APPLIED) } answers {
            action(creation = firstArg(), status = CorporateActionStatus.APPLIED)
        }
        coEvery { attributions.fetchBy("OLD3") } returns
            listOf(Attribution("OLD3", strategyId = 1, quantity = BigDecimal("60")))
        coEvery { attributions.fetchBy("NEW3") } returns emptyList()

        // The split is listed first to prove the batch order, not the input order, decides: the
        // rename has to land first so the split finds the old code's slices through the alias.
        renaming.importEvents(listOf(split, rename))

        coVerify { attributions.save(Attribution("OLD3", 1, BigDecimal("120"))) }
    }

    "a same-date quantity event keyed to the old code scales the same slices" {
        val freshAliases = tickerAliasesRepository()
        val renaming = renamingService(freshAliases)
        val rename = actionCreation(
            CorporateActionKind.TICKER_CHANGE,
            ticker = "OLD3",
            targetTicker = "NEW3",
        )
        val split = actionCreation(CorporateActionKind.SPLIT, ticker = "OLD3", ratio = "2")
        coEvery { repository.save(any(), CorporateActionStatus.APPLIED) } answers {
            action(creation = firstArg(), status = CorporateActionStatus.APPLIED)
        }
        coEvery { attributions.fetchBy("OLD3") } returns
            listOf(Attribution("OLD3", strategyId = 1, quantity = BigDecimal("60")))
        coEvery { attributions.fetchBy("NEW3") } returns emptyList()

        renaming.importEvents(listOf(split, rename))

        coVerify { attributions.save(Attribution("OLD3", 1, BigDecimal("120"))) }
    }

    "a rename applies even when the target changes the class digit" {
        val freshAliases = tickerAliasesRepository()
        val renaming = renamingService(freshAliases)
        // BIDI11 and INBR32 share no root or class digit; brapi's old-to-canonical result is the
        // authority, so the apply path must not gate a rename on the codes looking alike.
        val creation = actionCreation(
            CorporateActionKind.TICKER_CHANGE,
            ticker = "BIDI11",
            targetTicker = "INBR32",
        )
        coEvery { repository.save(any(), CorporateActionStatus.APPLIED) } returns action(creation = creation)

        renaming.importEvents(listOf(creation))

        coVerify { catalog.remapTicker("BIDI11", "INBR32") }
        freshAliases.fetchAll().single().canonicalTicker shouldBe "INBR32"
        coVerify { positionService.reproject("BIDI11") }
    }

    "fetchAll presents the canonical ticker and target of a rename chain" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.TICKER_CHANGE,
                ticker = "OLD3",
                targetTicker = "MID3",
            ),
        )
        val aliased = CorporateActionService(
            repository,
            attributions,
            catalog,
            positionService,
            aliasRepository,
            tickerAliases(rename("OLD3", "MID3"), rename("MID3", "NEW3")),
            rightsAllotments,
            transaction,
        )

        val action = aliased.fetchAll().single()

        action.ticker shouldBe "NEW3"
        action.targetTicker shouldBe "NEW3"
    }

    // A rename is an identity fact independent of the catalog: an ancestor code never traded (so
    // absent from the catalog) still applies, writes the alias edge and canonicalises later reads.
    "a ticker change for a ticker absent from the catalog still applies and writes the alias" {
        val freshAliases = tickerAliasesRepository()
        val renaming = renamingService(freshAliases)
        coEvery { catalog.fetchBy("PETR4") } returns null
        val saved = slot<CorporateActionCreation>()
        coEvery { repository.save(capture(saved), any()) } answers {
            action(creation = firstArg(), status = CorporateActionStatus.APPLIED)
        }

        renaming.importEvents(
            listOf(
                CorporateActionCreation(
                    ticker = "PETR4",
                    kind = CorporateActionKind.TICKER_CHANGE,
                    exDate = date,
                    targetTicker = "VALE3",
                ),
            ),
        )

        saved.captured.kind shouldBe CorporateActionKind.TICKER_CHANGE
        coVerify { repository.save(any(), CorporateActionStatus.APPLIED) }
        coVerify { catalog.remapTicker("PETR4", "VALE3") }
        freshAliases.fetchAll().single().canonicalTicker shouldBe "VALE3"
        coVerify(exactly = 1) { positionService.reproject("PETR4") }
    }

    "a review kind is stored as NEEDS_REVIEW with no ledger effect" {
        coEvery { repository.save(any(), CorporateActionStatus.NEEDS_REVIEW) } returns
            action(creation = review(CorporateActionKind.RIGHTS_ISSUE), status = CorporateActionStatus.NEEDS_REVIEW)

        service.importEvents(listOf(review(CorporateActionKind.RIGHTS_ISSUE)))

        coVerify(exactly = 0) { positionService.reproject(any()) }
        coVerify(exactly = 0) { repository.saveCashMovement(any()) }
        coVerify(exactly = 0) { attributions.save(any()) }
    }

    "a quantity event with no ratio is parked for review" {
        coEvery { repository.save(any(), CorporateActionStatus.NEEDS_REVIEW) } returns
            action(creation = split(ratio = null), status = CorporateActionStatus.NEEDS_REVIEW)

        service.importEvents(listOf(split(ratio = null)))

        coVerify { repository.save(any(), CorporateActionStatus.NEEDS_REVIEW) }
        coVerify(exactly = 0) { positionService.reproject(any()) }
    }

    "a zero factor is parked for review instead of silently doing nothing" {
        coEvery { repository.save(any(), CorporateActionStatus.NEEDS_REVIEW) } returns
            action(creation = split(ratio = "0"), status = CorporateActionStatus.NEEDS_REVIEW)

        service.importEvents(listOf(split(ratio = "0")))

        coVerify { repository.save(any(), CorporateActionStatus.NEEDS_REVIEW) }
        coVerify(exactly = 0) { positionService.reproject(any()) }
    }

    "a zero declared value is parked for review" {
        coEvery { repository.save(any(), CorporateActionStatus.NEEDS_REVIEW) } returns
            action(
                creation = cash(CorporateActionKind.CAPITAL_RETURN, perShare = "0"),
                status = CorporateActionStatus.NEEDS_REVIEW,
            )

        service.importEvents(listOf(cash(CorporateActionKind.CAPITAL_RETURN, perShare = "0")))

        coVerify { repository.save(any(), CorporateActionStatus.NEEDS_REVIEW) }
        coVerify(exactly = 0) { repository.saveCashMovement(any()) }
    }

    "a re-upload of the same file is a no-op even when its rows do not match by natural key" {
        coEvery { repository.fetchAll() } returns listOf(
            action(creation = split(ratio = "2").copy(fileHash = "hash")),
        )

        service.importEvents(listOf(split(ratio = "3").copy(fileHash = "hash"))) shouldBe emptyList()

        coVerify(exactly = 0) { repository.save(any(), any()) }
    }

    "an event already in the log is skipped" {
        coEvery { repository.fetchAll() } returns listOf(action(creation = split(ratio = "2")))

        service.importEvents(listOf(split(ratio = "2")))

        coVerify(exactly = 0) { repository.save(any(), any()) }
    }

    "same-day events are applied in ordinal order rather than input order" {
        val stored = mutableListOf<CorporateActionCreation>()
        coEvery { repository.save(any(), any()) } answers {
            val creation = firstArg<CorporateActionCreation>()
            stored += creation
            action(creation = creation, status = CorporateActionStatus.APPLIED)
        }

        service.importEvents(
            listOf(
                split(ratio = "2", ordinal = 2),
                split(ratio = "3", ordinal = 1),
            ),
        )

        stored.map { it.ordinal } shouldContainExactly listOf(1, 2)
    }

    "the ticker is normalized before the event is stored" {
        val saved = slot<CorporateActionCreation>()
        coEvery { repository.save(capture(saved), any()) } returns action(creation = split(ratio = "2"))

        service.importEvents(listOf(split(ratio = "2").copy(ticker = "petr4f")))

        saved.captured.ticker shouldBe "PETR4"
    }

    "a rights allotment grants the underlying position's factor and retires the derived receipt" {
        coEvery { positionService.positionBefore("RBRP11", date) } returns
            Position("RBRP11", BigDecimal("100"), BigDecimal("10"))
        val saved = slot<CorporateActionCreation>()
        coEvery { repository.save(capture(saved), CorporateActionStatus.APPLIED) } answers {
            saved.captured.toModel(status = CorporateActionStatus.APPLIED)
        }

        service.importEvents(listOf(allotment(ratio = "0.1")))

        saved.captured.let {
            it.ticker shouldBe "RBRP12"
            it.targetTicker shouldBe "RBRP11"
            it.grantedQuantity!!.compareTo(BigDecimal("10")) shouldBe 0
        }
        coVerify { catalog.markRights("RBRP12") }
        coVerify { rightsAllotments.replaceDerived("RBRP12", date) }
        coVerify(exactly = 1) { positionService.reproject("RBRP12") }
        coVerify(exactly = 0) { repository.saveCashMovement(any()) }
    }

    "a rights allotment with no factor is parked for review" {
        service.importEvents(listOf(allotment(ratio = null)))

        coVerify { repository.save(any(), CorporateActionStatus.NEEDS_REVIEW) }
        coVerify(exactly = 0) { rightsAllotments.replaceDerived(any(), any()) }
        coVerify(exactly = 0) { positionService.reproject(any()) }
    }

    "resolving a parked rights allotment computes the grant from the supplied factor" {
        coEvery { repository.fetchById(7) } returns
            action(creation = allotment(ratio = null), status = CorporateActionStatus.NEEDS_REVIEW)
        coEvery { positionService.positionBefore("RBRP11", date) } returns
            Position("RBRP11", BigDecimal("100"), BigDecimal("10"))
        val saved = slot<CorporateActionCreation>()
        coEvery { repository.update(7, capture(saved), CorporateActionStatus.APPLIED) } answers {
            saved.captured.toModel(status = CorporateActionStatus.APPLIED)
        }

        service.resolve(7, CorporateActionResolution(ratio = BigDecimal("0.1")))

        saved.captured.grantedQuantity!!.compareTo(BigDecimal("10")) shouldBe 0
        coVerify { rightsAllotments.replaceDerived("RBRP12", date) }
        coVerify(exactly = 1) { positionService.reproject("RBRP12") }
    }

    "resolving a parked quantity event applies the supplied factor and its ledger effects" {
        coEvery { repository.fetchById(7) } returns
            action(creation = split(ratio = null), status = CorporateActionStatus.NEEDS_REVIEW)
        coEvery { repository.update(7, any(), CorporateActionStatus.APPLIED) } returns
            action(creation = split(ratio = "2"), status = CorporateActionStatus.APPLIED)
        coEvery { attributions.fetchBy("PETR4") } returns listOf(
            Attribution("PETR4", strategyId = 1, quantity = BigDecimal("60")),
        )
        val saved = slot<CorporateActionCreation>()

        val (event, metrics) = capturedResolve {
            service.resolve(7, CorporateActionResolution(ratio = BigDecimal("2")))
        }

        coVerify { repository.update(7, capture(saved), CorporateActionStatus.APPLIED) }
        saved.captured.ratio?.compareTo(BigDecimal("2")) shouldBe 0
        coVerify { attributions.save(Attribution("PETR4", 1, BigDecimal("120"))) }
        coVerify(exactly = 1) { positionService.reproject("PETR4") }
        event.level shouldBe Level.INFO
        event.mdcPropertyMap[BusinessAttributes.CORPORATEACTION_ID] shouldBe "7"
        event.mdcPropertyMap[BusinessAttributes.CORPORATEACTION_KIND] shouldBe "split"
        event.mdcPropertyMap[BusinessAttributes.CORPORATEACTION_OUTCOME] shouldBe "applied"
        metrics shouldNotContain BusinessTelemetry.CORPORATEACTION_RESOLVED
    }

    "resolving a zero-cost bonus applies the factor with a zero declared value" {
        coEvery { repository.fetchById(7) } returns
            action(
                creation = actionCreation(CorporateActionKind.BONUS_SHARES, ratio = null),
                status = CorporateActionStatus.NEEDS_REVIEW,
            )
        coEvery { repository.update(7, any(), CorporateActionStatus.APPLIED) } returns
            action(
                creation = actionCreation(
                    CorporateActionKind.BONUS_SHARES,
                    ratio = "0.02",
                    declaredValuePerShare = "0",
                ),
                status = CorporateActionStatus.APPLIED,
            )
        coEvery { attributions.fetchBy("PETR4") } returns listOf(
            Attribution("PETR4", strategyId = 1, quantity = BigDecimal("100")),
        )
        val saved = slot<CorporateActionCreation>()

        service.resolve(
            7,
            CorporateActionResolution(ratio = BigDecimal("0.02"), declaredValuePerShare = BigDecimal.ZERO),
        )

        coVerify { repository.update(7, capture(saved), CorporateActionStatus.APPLIED) }
        saved.captured.declaredValuePerShare?.compareTo(BigDecimal.ZERO) shouldBe 0
        coVerify { attributions.save(Attribution("PETR4", 1, BigDecimal("102"))) }
        coVerify(exactly = 1) { positionService.reproject("PETR4") }
    }

    "a bonus with a factor but no declared value still needs one" {
        coEvery { repository.fetchById(7) } returns
            action(
                creation = actionCreation(CorporateActionKind.BONUS_SHARES, ratio = null),
                status = CorporateActionStatus.NEEDS_REVIEW,
            )

        shouldThrow<InvalidCorporateActionResolutionException> {
            service.resolve(7, CorporateActionResolution(ratio = BigDecimal("0.02")))
        }

        coVerify(exactly = 0) { repository.update(any(), any(), any()) }
    }

    "resolving a parked event with no ex-date applies the supplied date" {
        coEvery { repository.fetchById(7) } returns
            action(
                creation = split(ratio = "2").copy(exDate = null),
                status = CorporateActionStatus.NEEDS_REVIEW,
            )
        coEvery { repository.update(7, any(), CorporateActionStatus.APPLIED) } returns
            action(creation = split(ratio = "2"), status = CorporateActionStatus.APPLIED)
        val resolved = slot<CorporateActionCreation>()

        service.resolve(7, CorporateActionResolution(exDate = date, ratio = BigDecimal("2")))

        coVerify { repository.update(7, capture(resolved), CorporateActionStatus.APPLIED) }
        resolved.captured.exDate shouldBe date
        coVerify(exactly = 1) { positionService.reproject("PETR4") }
    }

    "resolving a parked cash event records its per-share movement" {
        coEvery { repository.fetchById(7) } returns
            action(
                creation = cash(CorporateActionKind.CAPITAL_RETURN, perShare = "0"),
                status = CorporateActionStatus.NEEDS_REVIEW,
            )
        coEvery { repository.update(7, any(), CorporateActionStatus.APPLIED) } returns
            action(
                creation = cash(CorporateActionKind.CAPITAL_RETURN, perShare = "1.5"),
                status = CorporateActionStatus.APPLIED,
            )
        val movement = slot<CorporateCashMovement>()

        service.resolve(7, CorporateActionResolution(declaredValuePerShare = BigDecimal("1.5")))

        coVerify { repository.saveCashMovement(capture(movement)) }
        movement.captured.amount.compareTo(BigDecimal("150")) shouldBe 0
        movement.captured.taxNature shouldBe TaxNature.COST_REDUCTION
        coVerify(exactly = 1) { positionService.reproject("PETR4") }
    }

    "resolving a parked ticker change remaps the catalog with the supplied code" {
        coEvery { repository.fetchById(7) } returns
            action(
                creation = actionCreation(CorporateActionKind.TICKER_CHANGE),
                status = CorporateActionStatus.NEEDS_REVIEW,
            )
        coEvery { repository.update(7, any(), CorporateActionStatus.APPLIED) } returns
            action(
                creation = actionCreation(CorporateActionKind.TICKER_CHANGE, targetTicker = "VALE3"),
                status = CorporateActionStatus.APPLIED,
            )

        service.resolve(7, CorporateActionResolution(targetTicker = "VALE3"))

        coVerify { catalog.remapTicker("PETR4", "VALE3") }
    }

    // A rename whose source is absent from the catalog is not blocked: the owner supplies the new
    // code and the engine applies it, writing the alias edge without fabricating a catalog row.
    "resolving a ticker change whose source is absent from the catalog applies it" {
        val freshAliases = tickerAliasesRepository()
        val renaming = renamingService(freshAliases)
        coEvery { catalog.fetchBy(any()) } returns null
        coEvery { repository.fetchById(7) } returns
            action(
                creation = actionCreation(CorporateActionKind.TICKER_CHANGE, targetTicker = "VALE3"),
                status = CorporateActionStatus.NEEDS_REVIEW,
            )
        coEvery { repository.update(7, any(), CorporateActionStatus.APPLIED) } returns
            action(
                creation = actionCreation(CorporateActionKind.TICKER_CHANGE, targetTicker = "VALE3"),
                status = CorporateActionStatus.APPLIED,
            )

        renaming.resolve(7, CorporateActionResolution(targetTicker = "VALE3"))

        coVerify { repository.update(7, any(), CorporateActionStatus.APPLIED) }
        coVerify { catalog.remapTicker("PETR4", "VALE3") }
        freshAliases.fetchAll().single().canonicalTicker shouldBe "VALE3"
        coVerify(exactly = 1) { positionService.reproject("PETR4") }
    }

    // The one-off heal for renames the old rule parked only because their source was absent from the
    // catalog: a parked rename that already names its target is applied under the current rule with
    // no brapi call. A rename with no target (and a non-rename) stays untouched.
    "resettle applies a parked rename that names its target and leaves a target-less one parked" {
        val freshAliases = tickerAliasesRepository()
        val renaming = renamingService(freshAliases)
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.TICKER_CHANGE,
                id = 7,
                ticker = "OLD3",
                targetTicker = "NEW3",
                exDate = "2020-03-01",
                status = CorporateActionStatus.NEEDS_REVIEW,
            ),
            corporateAction(
                CorporateActionKind.TICKER_CHANGE,
                id = 8,
                ticker = "GHOST3",
                targetTicker = null,
                exDate = "2020-03-01",
                status = CorporateActionStatus.NEEDS_REVIEW,
            ),
            corporateAction(
                CorporateActionKind.SPLIT,
                id = 9,
                ratio = null,
                status = CorporateActionStatus.NEEDS_REVIEW,
            ),
        )
        coEvery { repository.update(7, any(), CorporateActionStatus.APPLIED) } answers {
            action(
                creation = actionCreation(
                    CorporateActionKind.TICKER_CHANGE,
                    ticker = "OLD3",
                    targetTicker = "NEW3",
                    exDate = "2020-03-01",
                ),
                status = CorporateActionStatus.APPLIED,
                id = 7,
            )
        }

        val result = renaming.resettleRenames()

        result.healed shouldBe 1
        result.remaining shouldBe 1
        coVerify { repository.update(7, any(), CorporateActionStatus.APPLIED) }
        coVerify(exactly = 0) { repository.update(8, any(), any()) }
        coVerify(exactly = 0) { repository.update(9, any(), any()) }
        freshAliases.fetchAll().single().let {
            it.oldTicker shouldBe "OLD3"
            it.canonicalTicker shouldBe "NEW3"
        }
        coVerify(exactly = 1) { positionService.reproject("OLD3") }
    }

    "resolving a parked incorporation converts the source position into the surviving code" {
        val freshAliases = tickerAliasesRepository()
        val conversion = renamingService(freshAliases)
        coEvery { repository.fetchById(7) } returns
            action(
                creation = actionCreation(
                    CorporateActionKind.INCORPORATION,
                    ticker = "RDOR3",
                    grantedQuantity = "103.31",
                ),
                status = CorporateActionStatus.NEEDS_REVIEW,
            )
        coEvery { positionService.positionBefore("SULA11", date) } returns
            Position("SULA11", BigDecimal("100"), BigDecimal("10"))
        coEvery { positionService.positionBefore("RDOR3", date) } returns
            Position("RDOR3", BigDecimal.ZERO, BigDecimal.ZERO)
        val saved = slot<CorporateActionCreation>()
        coEvery { repository.update(7, capture(saved), CorporateActionStatus.APPLIED) } answers {
            saved.captured.toModel(status = CorporateActionStatus.APPLIED)
        }
        coEvery { attributions.fetchBy("SULA11") } returns
            listOf(Attribution("SULA11", strategyId = 1, quantity = BigDecimal("60")))
        coEvery { attributions.fetchBy("RDOR3") } returns emptyList()
        val slice = slot<Attribution>()

        conversion.resolve(7, CorporateActionResolution(targetTicker = "SULA11"))

        // The conversion ratio makes the combined book become `existing surviving + granted`: here
        // the surviving book is empty, so it is granted / source = 103.31 / 100.
        saved.captured.ratio?.compareTo(BigDecimal("1.0331")) shouldBe 0
        coVerify { catalog.remapTicker("SULA11", "RDOR3") }
        freshAliases.fetchAll().single().oldTicker shouldBe "SULA11"
        freshAliases.fetchAll().single().canonicalTicker shouldBe "RDOR3"
        coVerify { attributions.save(capture(slice)) }
        // The merged whole-share rule floors the slice too: 60 × 1.0331 = 61.986 → 61.
        slice.captured.quantity.compareTo(BigDecimal("61")) shouldBe 0
        coVerify(exactly = 1) { positionService.reproject("RDOR3") }
        coVerify(exactly = 0) { repository.saveCashMovement(any()) }
    }

    "resolving an incorporation with no source position is rejected" {
        coEvery { repository.fetchById(7) } returns
            action(
                creation = actionCreation(
                    CorporateActionKind.INCORPORATION,
                    ticker = "RDOR3",
                    grantedQuantity = "103.31",
                ),
                status = CorporateActionStatus.NEEDS_REVIEW,
            )
        coEvery { positionService.positionBefore(any<String>(), any()) } returns
            Position("RDOR3", BigDecimal.ZERO, BigDecimal.ZERO)

        shouldThrow<InvalidCorporateActionResolutionException> {
            service.resolve(7, CorporateActionResolution(targetTicker = "SULA11"))
        }

        coVerify(exactly = 0) { repository.update(any(), any(), any()) }
    }

    "resolving a suspected restatement creates the survivor and its redeemable leg at the allocated cost" {
        val freshAliases = tickerAliasesRepository()
        val converting = renamingService(freshAliases)
        val parked = corporateAction(
            CorporateActionKind.OTHER,
            id = 7,
            ticker = "CPLE3",
            grantedQuantity = "100",
            rawType = "Atualização",
            fileHash = "file-1",
            status = CorporateActionStatus.NEEDS_REVIEW,
        )
        val sibling = corporateAction(
            CorporateActionKind.OTHER,
            id = 8,
            ticker = "CPLE7",
            grantedQuantity = "100",
            rawType = "Atualização",
            fileHash = "file-1",
            status = CorporateActionStatus.NEEDS_REVIEW,
        )
        coEvery { repository.fetchById(7) } returns parked
        coEvery { repository.fetchAll() } returns listOf(parked, sibling)
        coEvery { positionService.positionBefore("CPLE5", date) } returns
            Position("CPLE5", BigDecimal("100"), BigDecimal("10"))
        coEvery { positionService.positionBefore("CPLE3", date) } returns
            Position("CPLE3", BigDecimal.ZERO, BigDecimal.ZERO)
        val survivor = slot<CorporateActionCreation>()
        coEvery { repository.update(7, capture(survivor), CorporateActionStatus.APPLIED) } answers {
            survivor.captured.toModel(status = CorporateActionStatus.APPLIED, id = 7)
        }
        val outcome = slot<CorporateActionCreation>()
        coEvery { repository.save(capture(outcome), CorporateActionStatus.APPLIED) } answers {
            outcome.captured.toModel(status = CorporateActionStatus.APPLIED, id = 8)
        }

        val (convertedEvent, _) = capturedResolve {
            converting.resolve(7, CorporateActionResolution(targetTicker = "CPLE5"))
        }

        // The source's R$ 1.000 cost is carried across the two granted units, R$ 500 each.
        survivor.captured.kind shouldBe CorporateActionKind.CONVERSION
        survivor.captured.ticker shouldBe "CPLE3"
        survivor.captured.targetTicker shouldBe "CPLE5"
        survivor.captured.grantedQuantity?.compareTo(BigDecimal("100")) shouldBe 0
        survivor.captured.ratio?.compareTo(BigDecimal("1")) shouldBe 0
        survivor.captured.declaredValuePerShare?.compareTo(BigDecimal("5")) shouldBe 0
        (survivor.captured.conversionGroup != null) shouldBe true

        outcome.captured.ticker shouldBe "CPLE7"
        outcome.captured.kind shouldBe CorporateActionKind.CONVERSION
        outcome.captured.ratio shouldBe null
        outcome.captured.declaredValuePerShare?.compareTo(BigDecimal("5")) shouldBe 0
        outcome.captured.conversionGroup shouldBe survivor.captured.conversionGroup

        coVerify { catalog.remapTicker("CPLE5", "CPLE3") }
        freshAliases.fetchAll().single().let {
            it.oldTicker shouldBe "CPLE5"
            it.canonicalTicker shouldBe "CPLE3"
        }
        coVerify { repository.delete(8) }
        coVerify(exactly = 1) { positionService.reproject("CPLE3") }
        coVerify(exactly = 1) { positionService.reproject("CPLE7") }
        convertedEvent.mdcPropertyMap[BusinessAttributes.CORPORATEACTION_KIND] shouldBe "conversion"
        convertedEvent.mdcPropertyMap[BusinessAttributes.CORPORATEACTION_OUTCOME] shouldBe "converted"
    }

    "a conversion preserves units of the survivor already held and keeps its own cost" {
        val freshAliases = tickerAliasesRepository()
        val converting = renamingService(freshAliases)
        val parked = corporateAction(
            CorporateActionKind.OTHER,
            id = 7,
            ticker = "CPLE3",
            grantedQuantity = "100",
            rawType = "Atualização",
            fileHash = "file-1",
            status = CorporateActionStatus.NEEDS_REVIEW,
        )
        coEvery { repository.fetchById(7) } returns parked
        coEvery { repository.fetchAll() } returns listOf(parked)
        coEvery { positionService.positionBefore("CPLE5", date) } returns
            Position("CPLE5", BigDecimal("100"), BigDecimal("10"))
        // The holder already owns 50 CPLE3 at R$ 8 before the event.
        coEvery { positionService.positionBefore("CPLE3", date) } returns
            Position("CPLE3", BigDecimal("50"), BigDecimal("8"))
        val survivor = slot<CorporateActionCreation>()
        coEvery { repository.update(7, capture(survivor), CorporateActionStatus.APPLIED) } answers {
            survivor.captured.toModel(status = CorporateActionStatus.APPLIED, id = 7)
        }
        coEvery { repository.save(any(), CorporateActionStatus.APPLIED) } answers {
            firstArg<CorporateActionCreation>().toModel(status = CorporateActionStatus.APPLIED, id = 8)
        }

        converting.resolve(
            7,
            CorporateActionResolution(
                targetTicker = "CPLE5",
                outcomes = listOf(ConversionOutcomeInput("CPLE7", BigDecimal("100"))),
            ),
        )

        // Final survivor = 50 held + 100 granted = 150; its cost = own 400 + 100 × (source 1000 / 200
        // granted units) = 900, so 6,00 per unit. The ratio turns the combined 150-unit book into 150.
        survivor.captured.ratio?.compareTo(BigDecimal("1")) shouldBe 0
        survivor.captured.grantedQuantity?.compareTo(BigDecimal("100")) shouldBe 0
        survivor.captured.declaredValuePerShare?.compareTo(BigDecimal("6")) shouldBe 0
    }

    "a conversion with an invalid outcome is rejected before any write" {
        val parked = corporateAction(
            CorporateActionKind.OTHER,
            id = 7,
            ticker = "CPLE3",
            grantedQuantity = "100",
            rawType = "Atualização",
            fileHash = "file-1",
            status = CorporateActionStatus.NEEDS_REVIEW,
        )
        coEvery { repository.fetchById(7) } returns parked

        shouldThrow<InvalidCorporateActionResolutionException> {
            service.resolve(
                7,
                CorporateActionResolution(
                    targetTicker = "CPLE5",
                    outcomes = listOf(ConversionOutcomeInput("CPLE7", BigDecimal.ZERO)),
                ),
            )
        }
        coVerify(exactly = 0) { repository.update(any(), any(), any()) }
    }

    "retiring the restatement siblings spares a same-code row from another import" {
        val freshAliases = tickerAliasesRepository()
        val converting = renamingService(freshAliases)
        val parked = corporateAction(
            CorporateActionKind.OTHER,
            id = 7,
            ticker = "CPLE3",
            grantedQuantity = "100",
            rawType = "Atualização",
            fileHash = "file-1",
            status = CorporateActionStatus.NEEDS_REVIEW,
        )
        val sibling = corporateAction(
            CorporateActionKind.OTHER,
            id = 8,
            ticker = "CPLE7",
            grantedQuantity = "100",
            rawType = "Atualização",
            fileHash = "file-1",
            status = CorporateActionStatus.NEEDS_REVIEW,
        )
        val unrelated = corporateAction(
            CorporateActionKind.OTHER,
            id = 9,
            ticker = "CPLE7",
            grantedQuantity = "7",
            rawType = "Atualização",
            fileHash = "file-2",
            status = CorporateActionStatus.NEEDS_REVIEW,
        )
        coEvery { repository.fetchById(7) } returns parked
        coEvery { repository.fetchAll() } returns listOf(parked, sibling, unrelated)
        coEvery { positionService.positionBefore("CPLE5", date) } returns
            Position("CPLE5", BigDecimal("100"), BigDecimal("10"))
        coEvery { positionService.positionBefore("CPLE3", date) } returns
            Position("CPLE3", BigDecimal.ZERO, BigDecimal.ZERO)
        coEvery { repository.update(7, any(), CorporateActionStatus.APPLIED) } answers {
            parked.copy(kind = CorporateActionKind.CONVERSION)
        }
        coEvery { repository.save(any(), CorporateActionStatus.APPLIED) } answers {
            firstArg<CorporateActionCreation>().toModel(status = CorporateActionStatus.APPLIED, id = 8)
        }

        converting.resolve(7, CorporateActionResolution(targetTicker = "CPLE5"))

        coVerify(exactly = 1) { repository.delete(8) }
        coVerify(exactly = 0) { repository.delete(9) }
    }

    "a suspected restatement with no grant is surfaced as a conversion prompt on read" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.OTHER,
                ticker = "CPLE7",
                rawType = "Atualização",
                status = CorporateActionStatus.NEEDS_REVIEW,
            ),
        )

        service.fetchAll().single().reviewReason shouldBe "SUSPECTED_CONVERSION"
    }

    "a grant-bearing restatement is surfaced as a credit-or-conversion choice on read" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.OTHER,
                ticker = "MXRF11",
                rawType = "Atualização",
                grantedQuantity = "30",
                status = CorporateActionStatus.NEEDS_REVIEW,
            ),
        )

        service.fetchAll().single().reviewReason shouldBe "QUANTITY_CREDIT_OR_CONVERSION"
    }

    "resolving a quantity-bearing restatement as a credit applies the grant and reprojects" {
        coEvery { repository.fetchById(7) } returns
            corporateAction(
                CorporateActionKind.OTHER,
                id = 7,
                ticker = "MXRF11",
                grantedQuantity = "30",
                rawType = "Atualização",
                status = CorporateActionStatus.NEEDS_REVIEW,
            )
        val saved = slot<CorporateActionCreation>()
        coEvery { repository.update(7, capture(saved), CorporateActionStatus.APPLIED) } answers {
            saved.captured.toModel(status = CorporateActionStatus.APPLIED, id = 7)
        }

        val (creditEvent, _) = capturedResolve {
            service.resolve(7, CorporateActionResolution(applyAsCredit = true))
        }

        saved.captured.kind shouldBe CorporateActionKind.CREDIT
        saved.captured.ticker shouldBe "MXRF11"
        saved.captured.grantedQuantity?.compareTo(BigDecimal("30")) shouldBe 0
        saved.captured.declaredValuePerShare shouldBe null
        coVerify(exactly = 1) { positionService.reproject("MXRF11") }
        coVerify(exactly = 0) { repository.saveCashMovement(any()) }
        coVerify(exactly = 0) { attributions.save(any()) }
        creditEvent.mdcPropertyMap[BusinessAttributes.CORPORATEACTION_KIND] shouldBe "credit"
        creditEvent.mdcPropertyMap[BusinessAttributes.CORPORATEACTION_OUTCOME] shouldBe "credited"
    }

    "a paid subscription credit records its per-unit cost on the applied row" {
        coEvery { repository.fetchById(7) } returns
            corporateAction(
                CorporateActionKind.OTHER,
                id = 7,
                ticker = "MXRF11",
                grantedQuantity = "30",
                rawType = "Atualização",
                status = CorporateActionStatus.NEEDS_REVIEW,
            )
        val saved = slot<CorporateActionCreation>()
        coEvery { repository.update(7, capture(saved), CorporateActionStatus.APPLIED) } answers {
            saved.captured.toModel(status = CorporateActionStatus.APPLIED, id = 7)
        }

        service.resolve(
            7,
            CorporateActionResolution(applyAsCredit = true, declaredValuePerShare = BigDecimal("4")),
        )

        saved.captured.kind shouldBe CorporateActionKind.CREDIT
        saved.captured.declaredValuePerShare?.compareTo(BigDecimal("4")) shouldBe 0
    }

    "resolving a grant-bearing restatement with no decision is rejected" {
        coEvery { repository.fetchById(7) } returns
            corporateAction(
                CorporateActionKind.OTHER,
                id = 7,
                ticker = "MXRF11",
                grantedQuantity = "30",
                rawType = "Atualização",
                status = CorporateActionStatus.NEEDS_REVIEW,
            )

        shouldThrow<InvalidCorporateActionResolutionException> {
            service.resolve(7, CorporateActionResolution())
        }

        coVerify(exactly = 0) { repository.update(any(), any(), any()) }
    }

    "resolving both a credit and a conversion origin is rejected" {
        coEvery { repository.fetchById(7) } returns
            corporateAction(
                CorporateActionKind.OTHER,
                id = 7,
                ticker = "MXRF11",
                grantedQuantity = "30",
                rawType = "Atualização",
                status = CorporateActionStatus.NEEDS_REVIEW,
            )

        shouldThrow<InvalidCorporateActionResolutionException> {
            service.resolve(7, CorporateActionResolution(applyAsCredit = true, targetTicker = "CPLE5"))
        }

        coVerify(exactly = 0) { repository.update(any(), any(), any()) }
    }

    "applying a credit to a row that carries no grant is rejected" {
        coEvery { repository.fetchById(7) } returns
            corporateAction(
                CorporateActionKind.OTHER,
                id = 7,
                ticker = "MXRF11",
                rawType = "Atualização",
                status = CorporateActionStatus.NEEDS_REVIEW,
            )

        shouldThrow<InvalidCorporateActionResolutionException> {
            service.resolve(7, CorporateActionResolution(applyAsCredit = true))
        }

        coVerify(exactly = 0) { repository.update(any(), any(), any()) }
    }

    "applying a credit with a negative per-unit cost is rejected" {
        coEvery { repository.fetchById(7) } returns
            corporateAction(
                CorporateActionKind.OTHER,
                id = 7,
                ticker = "MXRF11",
                grantedQuantity = "30",
                rawType = "Atualização",
                status = CorporateActionStatus.NEEDS_REVIEW,
            )

        shouldThrow<InvalidCorporateActionResolutionException> {
            service.resolve(
                7,
                CorporateActionResolution(applyAsCredit = true, declaredValuePerShare = BigDecimal("-1")),
            )
        }

        coVerify(exactly = 0) { repository.update(any(), any(), any()) }
    }

    "an informational OTHER row with no grant is still acknowledged as handled" {
        coEvery { repository.fetchById(7) } returns
            corporateAction(
                CorporateActionKind.OTHER,
                id = 7,
                ticker = "PETR4",
                rawType = "CDB",
                status = CorporateActionStatus.NEEDS_REVIEW,
            )
        coEvery { repository.update(7, any(), CorporateActionStatus.APPLIED) } returns
            corporateAction(CorporateActionKind.OTHER, id = 7, rawType = "CDB", status = CorporateActionStatus.APPLIED)

        val (acknowledgedEvent, _) = capturedResolve {
            service.resolve(7, CorporateActionResolution())
        }

        coVerify { repository.update(7, any(), CorporateActionStatus.APPLIED) }
        coVerify(exactly = 0) { positionService.reproject(any()) }
        acknowledgedEvent.mdcPropertyMap[BusinessAttributes.CORPORATEACTION_KIND] shouldBe "other"
        acknowledgedEvent.mdcPropertyMap[BusinessAttributes.CORPORATEACTION_OUTCOME] shouldBe "acknowledged"
    }

    "resolving a manual review kind records it as handled without ledger effects" {
        coEvery { repository.fetchById(7) } returns
            action(creation = review(CorporateActionKind.RIGHTS_ISSUE), status = CorporateActionStatus.NEEDS_REVIEW)
        coEvery { repository.update(7, any(), CorporateActionStatus.APPLIED) } returns
            action(creation = review(CorporateActionKind.RIGHTS_ISSUE), status = CorporateActionStatus.APPLIED)

        service.resolve(7, CorporateActionResolution())

        coVerify { repository.update(7, any(), CorporateActionStatus.APPLIED) }
        coVerify(exactly = 0) { positionService.reproject(any()) }
        coVerify(exactly = 0) { repository.saveCashMovement(any()) }
        coVerify(exactly = 0) { attributions.save(any()) }
    }

    "resolving without the missing factor is rejected and nothing is written" {
        coEvery { repository.fetchById(7) } returns
            action(creation = split(ratio = null), status = CorporateActionStatus.NEEDS_REVIEW)
        val fixture = TelemetryFixture()
        val events = fixture.capture(LoggerFactory.getLogger(CorporateActionService::class.java) as Logger)
        try {
            shouldThrow<InvalidCorporateActionResolutionException> {
                service.resolve(7, CorporateActionResolution())
            }

            coVerify(exactly = 0) { repository.update(any(), any(), any()) }
            events.list.filter { it.message == BusinessTelemetry.CORPORATEACTION_RESOLVED }.shouldBeEmpty()
        } finally {
            fixture.close()
        }
    }

    "resolving an already applied event is rejected" {
        coEvery { repository.fetchById(7) } returns action(creation = split(ratio = "2"))

        shouldThrow<InvalidCorporateActionResolutionException> {
            service.resolve(7, CorporateActionResolution(ratio = BigDecimal("2")))
        }

        coVerify(exactly = 0) { repository.update(any(), any(), any()) }
    }

    "resolving an unknown id is rejected" {
        coEvery { repository.fetchById(7) } returns null

        shouldThrow<CorporateActionNotFoundException> {
            service.resolve(7, CorporateActionResolution())
        }
    }

    "a brapi event with no B3 counterpart is applied" {
        val saved = slot<CorporateActionCreation>()
        coEvery { repository.save(capture(saved), CorporateActionStatus.APPLIED) } answers {
            action(creation = firstArg(), status = CorporateActionStatus.APPLIED)
        }
        val brapi = actionCreation(CorporateActionKind.SPLIT, ratio = "2", source = CorporateActionSource.BRAPI)

        val result = service.applyBrapi(listOf(brapi))

        result.applied shouldBe 1
        result.parked shouldBe 0
        saved.captured.source shouldBe CorporateActionSource.BRAPI
        coVerify { attributions.fetchBy("PETR4") }
    }

    "B3 wins on the same natural key: an applied B3 row is never touched by brapi" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(CorporateActionKind.SPLIT, ratio = "3"),
        )
        val brapi = actionCreation(CorporateActionKind.SPLIT, ratio = "2", source = CorporateActionSource.BRAPI)

        val result = service.applyBrapi(listOf(brapi))

        result.applied shouldBe 0
        result.parked shouldBe 0
        coVerify(exactly = 0) { repository.save(any(), any()) }
        coVerify(exactly = 0) { repository.update(any(), any(), any()) }
    }

    "brapi enriches a parked B3 event with the missing column and applies it" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.SPLIT,
                id = 7,
                ratio = null,
                status = CorporateActionStatus.NEEDS_REVIEW,
            ),
        )
        val enriched = slot<CorporateActionCreation>()
        coEvery { repository.update(7, capture(enriched), any()) } answers {
            action(creation = secondArg(), status = CorporateActionStatus.APPLIED)
        }
        val brapi = actionCreation(CorporateActionKind.SPLIT, ratio = "2", source = CorporateActionSource.BRAPI)

        val result = service.applyBrapi(listOf(brapi))

        result.applied shouldBe 1
        enriched.captured.ratio?.compareTo(BigDecimal("2")) shouldBe 0
        enriched.captured.source shouldBe CorporateActionSource.B3_MOVEMENTS
        coVerify { attributions.fetchBy("PETR4") }
    }

    "enrichment keeps the B3 value and fills only the columns the export lacked" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.BONUS_SHARES,
                id = 7,
                ratio = null,
                declaredValuePerShare = "1.5",
                status = CorporateActionStatus.NEEDS_REVIEW,
            ),
        )
        val enriched = slot<CorporateActionCreation>()
        coEvery { repository.update(7, capture(enriched), any()) } answers {
            action(creation = secondArg(), status = CorporateActionStatus.APPLIED)
        }
        val brapi = actionCreation(
            CorporateActionKind.BONUS_SHARES,
            ratio = "0.1",
            declaredValuePerShare = "9.9",
            source = CorporateActionSource.BRAPI,
        )

        service.applyBrapi(listOf(brapi))

        enriched.captured.ratio?.compareTo(BigDecimal("0.1")) shouldBe 0
        enriched.captured.declaredValuePerShare?.compareTo(BigDecimal("1.5")) shouldBe 0
    }

    "an event with no ex-date is parked instead of guessed" {
        coEvery { repository.save(any(), CorporateActionStatus.NEEDS_REVIEW) } returns
            action(
                creation = actionCreation(CorporateActionKind.SPLIT, exDate = null, ratio = "2"),
                status = CorporateActionStatus.NEEDS_REVIEW,
            )

        val result = service.applyBrapi(
            listOf(
                actionCreation(
                    CorporateActionKind.SPLIT,
                    exDate = null,
                    ratio = "2",
                    source = CorporateActionSource.BRAPI,
                ),
            ),
        )

        result.parked shouldBe 1
        result.applied shouldBe 0
        coVerify { repository.save(any(), CorporateActionStatus.NEEDS_REVIEW) }
        coVerify(exactly = 0) { positionService.reproject(any()) }
    }

    "a parked event with no ex-date is enriched when a later payload supplies the date" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.SPLIT,
                id = 7,
                exDate = null,
                ratio = "2",
                source = CorporateActionSource.BRAPI,
                status = CorporateActionStatus.NEEDS_REVIEW,
            ),
        )
        val enriched = slot<CorporateActionCreation>()
        coEvery { repository.update(7, capture(enriched), any()) } answers {
            action(creation = secondArg(), status = CorporateActionStatus.APPLIED)
        }
        val dated = actionCreation(
            CorporateActionKind.SPLIT,
            exDate = "2020-01-10",
            ratio = "2",
            source = CorporateActionSource.BRAPI,
        )

        val result = service.applyBrapi(listOf(dated))

        result.applied shouldBe 1
        enriched.captured.exDate shouldBe LocalDate.parse("2020-01-10")
        coVerify(exactly = 0) { repository.save(any(), any()) }
    }

    "a re-run does not duplicate an already applied brapi event" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.SPLIT,
                ratio = "2",
                source = CorporateActionSource.BRAPI,
            ),
        )

        val result = service.applyBrapi(
            listOf(actionCreation(CorporateActionKind.SPLIT, ratio = "2", source = CorporateActionSource.BRAPI)),
        )

        result.applied shouldBe 0
        result.parked shouldBe 0
        coVerify(exactly = 0) { repository.save(any(), any()) }
    }

    "a brapi split dated near a parked B3 split enriches the B3 row instead of duplicating it" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.SPLIT,
                id = 7,
                exDate = "2026-10-20",
                ratio = null,
                status = CorporateActionStatus.NEEDS_REVIEW,
            ),
        )
        val enriched = slot<CorporateActionCreation>()
        coEvery { repository.update(7, capture(enriched), CorporateActionStatus.APPLIED) } answers {
            action(creation = secondArg(), status = CorporateActionStatus.APPLIED)
        }
        val brapi = actionCreation(
            CorporateActionKind.SPLIT,
            exDate = "2026-10-17",
            ratio = "4",
            source = CorporateActionSource.BRAPI,
        )

        val result = service.applyBrapi(listOf(brapi))

        result.applied shouldBe 1
        enriched.captured.exDate shouldBe LocalDate.parse("2026-10-20")
        enriched.captured.ratio?.compareTo(BigDecimal("4")) shouldBe 0
        coVerify(exactly = 0) { repository.save(any(), any()) }
    }

    "a brapi event near an already applied B3 event is a no-op, not a duplicate" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.SPLIT,
                exDate = "2026-10-20",
                ratio = "3",
                status = CorporateActionStatus.APPLIED,
            ),
        )

        val result = service.applyBrapi(
            listOf(
                actionCreation(
                    CorporateActionKind.SPLIT,
                    exDate = "2026-10-17",
                    ratio = "3",
                    source = CorporateActionSource.BRAPI,
                ),
            ),
        )

        result.applied shouldBe 0
        result.parked shouldBe 0
        coVerify(exactly = 0) { repository.save(any(), any()) }
        coVerify(exactly = 0) { repository.update(any(), any(), any()) }
    }

    // One applied conversion scales the attribution slices exactly once — the counterpart source's
    // event never settles, so it never scales them a second time.
    "an applied incorporation scales the attribution slices once" {
        coEvery { positionService.positionBefore(any<String>(), any()) } returns
            Position("PETR4", BigDecimal("100"), BigDecimal("10"))
        coEvery { repository.save(any(), CorporateActionStatus.APPLIED) } answers {
            action(creation = firstArg(), status = CorporateActionStatus.APPLIED)
        }
        coEvery { attributions.fetchBy("PETR4") } returns listOf(
            Attribution("PETR4", strategyId = 1, quantity = BigDecimal("60")),
            Attribution("PETR4", strategyId = 2, quantity = BigDecimal("40")),
        )

        service.importEvents(
            listOf(
                actionCreation(
                    CorporateActionKind.INCORPORATION,
                    ticker = "PETR4",
                    targetTicker = "SULA11",
                    grantedQuantity = "50",
                ),
            ),
        )

        // Ratio = (survivor 100 + grant 50) / combined 200 = 0.75, applied once to each slice.
        coVerify { attributions.save(Attribution("PETR4", 1, BigDecimal("45"))) }
        coVerify { attributions.save(Attribution("PETR4", 2, BigDecimal("30"))) }
        coVerify(exactly = 2) { attributions.save(any()) }
    }

    // The go-live order: B3's INCORPORATION lands through the Movimentação import, then the brapi
    // sync reaches the same conversion as a rename-with-ratio. B3 is authoritative, so brapi scales
    // nothing — a second application would floor the paper below the true single-conversion count.
    "a brapi rename-with-ratio matching an applied B3 incorporation is a no-op" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.INCORPORATION,
                id = 7,
                ticker = "RDOR3",
                targetTicker = "SULA11",
                ratio = "0.765",
                grantedQuantity = "765",
                exDate = "2022-12-27",
            ),
        )
        val brapi = actionCreation(
            CorporateActionKind.TICKER_CHANGE,
            ticker = "SULA11",
            targetTicker = "RDOR3",
            ratio = "0.765234",
            exDate = "2022-12-26",
            source = CorporateActionSource.BRAPI,
        )

        val result = service.applyBrapi(listOf(brapi))

        result.applied shouldBe 0
        result.parked shouldBe 0
        coVerify(exactly = 0) { repository.save(any(), any()) }
        coVerify(exactly = 0) { repository.update(any(), any(), any()) }
        coVerify(exactly = 0) { attributions.fetchBy(any()) }
    }

    "a brapi rename-with-ratio with no B3 counterpart still scales the conversion" {
        val saved = slot<CorporateActionCreation>()
        coEvery { repository.save(capture(saved), CorporateActionStatus.APPLIED) } answers {
            action(creation = firstArg(), status = CorporateActionStatus.APPLIED)
        }
        val brapi = actionCreation(
            CorporateActionKind.TICKER_CHANGE,
            ticker = "SULA11",
            targetTicker = "RDOR3",
            ratio = "0.765234",
            exDate = "2022-12-26",
            source = CorporateActionSource.BRAPI,
        )

        val result = service.applyBrapi(listOf(brapi))

        result.applied shouldBe 1
        saved.captured.targetTicker shouldBe "RDOR3"
        coVerify { attributions.fetchBy("SULA11") }
    }

    // B3 is authoritative for identity: when B3 already mapped this old code, a conflicting brapi
    // rename is superseded — it writes no alias, remaps no catalog and, even carrying a ratio, does
    // not scale the book.
    "a brapi rename superseded by a B3 edge neither overwrites the alias nor scales the book" {
        val freshAliases = tickerAliasesRepository(rename("OLD3", "B3TGT"))
        val renaming = renamingService(freshAliases)
        coEvery { repository.fetchAll() } returns emptyList()
        val brapi = actionCreation(
            CorporateActionKind.TICKER_CHANGE,
            ticker = "OLD3",
            targetTicker = "BRAPITGT",
            ratio = "2",
            source = CorporateActionSource.BRAPI,
        )

        val result = renaming.applyBrapi(listOf(brapi))

        result.applied shouldBe 0
        result.parked shouldBe 0
        coVerify(exactly = 0) { repository.save(any(), any()) }
        coVerify(exactly = 0) { catalog.remapTicker(any(), any()) }
        coVerify(exactly = 0) { attributions.fetchBy(any()) }
        coVerify(exactly = 0) { positionService.reproject(any()) }
        freshAliases.fetchAll().single().let {
            it.oldTicker shouldBe "OLD3"
            it.canonicalTicker shouldBe "B3TGT"
            it.source shouldBe CorporateActionSource.B3_MOVEMENTS
        }
    }

    "a brapi rename-with-ratio does not dedup an unrelated B3 incorporation" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.INCORPORATION,
                id = 7,
                ticker = "OUTRA3",
                targetTicker = "OUTRA11",
                ratio = "0.5",
                grantedQuantity = "500",
                exDate = "2022-12-27",
            ),
        )
        val saved = slot<CorporateActionCreation>()
        coEvery { repository.save(capture(saved), CorporateActionStatus.APPLIED) } answers {
            action(creation = firstArg(), status = CorporateActionStatus.APPLIED)
        }
        val brapi = actionCreation(
            CorporateActionKind.TICKER_CHANGE,
            ticker = "SULA11",
            targetTicker = "RDOR3",
            ratio = "0.765234",
            exDate = "2022-12-26",
            source = CorporateActionSource.BRAPI,
        )

        service.applyBrapi(listOf(brapi))

        saved.captured.ticker shouldBe "SULA11"
    }

    // The reverse order: brapi scaled the conversion first, then the B3 import reaches the same
    // event. The duplicate B3 row is not applied — exactly one application may scale the book.
    "a B3 incorporation is not applied when the brapi rename-with-ratio already scaled the conversion" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.TICKER_CHANGE,
                id = 7,
                ticker = "SULA11",
                targetTicker = "RDOR3",
                ratio = "0.765234",
                exDate = "2022-12-26",
                source = CorporateActionSource.BRAPI,
            ),
        )
        val b3 = actionCreation(
            CorporateActionKind.INCORPORATION,
            ticker = "RDOR3",
            targetTicker = "SULA11",
            grantedQuantity = "765",
            exDate = "2022-12-27",
        )

        val applied = service.importEvents(listOf(b3))

        applied shouldBe emptyList()
        coVerify(exactly = 0) { repository.save(any(), any()) }
        // The B3 row is deduped, so it neither applies nor scales the attribution slices again.
        coVerify(exactly = 0) { attributions.fetchBy(any()) }
    }

    "a B3 incorporation applies when the brapi rename-with-ratio is only parked" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.TICKER_CHANGE,
                id = 7,
                ticker = "SULA11",
                targetTicker = "RDOR3",
                ratio = "0.765234",
                exDate = "2022-12-26",
                source = CorporateActionSource.BRAPI,
                status = CorporateActionStatus.NEEDS_REVIEW,
            ),
        )
        val saved = slot<CorporateActionCreation>()
        coEvery { repository.save(capture(saved), CorporateActionStatus.APPLIED) } answers {
            action(creation = firstArg(), status = CorporateActionStatus.APPLIED)
        }
        val b3 = actionCreation(
            CorporateActionKind.INCORPORATION,
            ticker = "RDOR3",
            targetTicker = "SULA11",
            grantedQuantity = "765",
            exDate = "2022-12-27",
        )

        service.importEvents(listOf(b3))

        saved.captured.kind shouldBe CorporateActionKind.INCORPORATION
    }

    "a brapi event outside the match window stays a separate event" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.SPLIT,
                exDate = "2026-10-20",
                ratio = null,
                status = CorporateActionStatus.NEEDS_REVIEW,
            ),
        )
        val saved = slot<CorporateActionCreation>()
        coEvery { repository.save(capture(saved), CorporateActionStatus.APPLIED) } answers {
            action(creation = firstArg(), status = CorporateActionStatus.APPLIED)
        }
        val brapi = actionCreation(
            CorporateActionKind.SPLIT,
            exDate = "2026-09-01",
            ratio = "2",
            source = CorporateActionSource.BRAPI,
        )

        val result = service.applyBrapi(listOf(brapi))

        result.applied shouldBe 1
        saved.captured.exDate shouldBe LocalDate.parse("2026-09-01")
        coVerify(exactly = 0) { repository.update(any(), any(), any()) }
    }

    "enrichment keeps a parked bonus's zero declared value and fills only the factor" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.BONUS_SHARES,
                id = 7,
                exDate = "2026-10-20",
                ratio = null,
                declaredValuePerShare = "0",
                status = CorporateActionStatus.NEEDS_REVIEW,
            ),
        )
        val enriched = slot<CorporateActionCreation>()
        coEvery { repository.update(7, capture(enriched), any()) } answers {
            action(creation = secondArg(), status = thirdArg())
        }
        val brapi = actionCreation(
            CorporateActionKind.BONUS_SHARES,
            exDate = "2026-10-17",
            ratio = "0.02",
            source = CorporateActionSource.BRAPI,
        )

        val result = service.applyBrapi(listOf(brapi))

        enriched.captured.declaredValuePerShare?.compareTo(BigDecimal.ZERO) shouldBe 0
        enriched.captured.ratio?.compareTo(BigDecimal("0.02")) shouldBe 0
        result.applied shouldBe 1
    }

    "two brapi events matching one B3 row in a batch settle it once" {
        coEvery { repository.fetchAll() } returns listOf(
            corporateAction(
                CorporateActionKind.SPLIT,
                id = 7,
                exDate = "2026-10-20",
                ratio = null,
                status = CorporateActionStatus.NEEDS_REVIEW,
            ),
        )
        coEvery { repository.update(7, any(), CorporateActionStatus.APPLIED) } answers {
            action(creation = secondArg(), status = CorporateActionStatus.APPLIED)
        }
        val first = actionCreation(
            CorporateActionKind.SPLIT,
            exDate = "2026-10-17",
            ratio = "4",
            source = CorporateActionSource.BRAPI,
        )
        val second = actionCreation(
            CorporateActionKind.SPLIT,
            exDate = "2026-10-18",
            ratio = "4",
            source = CorporateActionSource.BRAPI,
        )

        val result = service.applyBrapi(listOf(first, second))

        result.applied shouldBe 1
        coVerify(exactly = 1) { repository.update(7, any(), CorporateActionStatus.APPLIED) }
    }
})

private val date = LocalDate.parse("2026-10-20")

private fun split(ratio: String?, ordinal: Int = 1) =
    actionCreation(CorporateActionKind.SPLIT, ratio = ratio, ordinal = ordinal)

private fun group(ratio: String) = actionCreation(CorporateActionKind.REVERSE_SPLIT, ratio = ratio)

private fun cash(kind: CorporateActionKind, perShare: String) =
    actionCreation(kind, declaredValuePerShare = perShare)

// The real allotment is keyed on the rights ticker it creates; `target_ticker` carries the
// underlying whose position and factor determine the grant.
private fun allotment(ratio: String?) = actionCreation(
    CorporateActionKind.RIGHTS_ALLOTMENT,
    ticker = "RBRP12",
    targetTicker = "RBRP11",
    ratio = ratio,
)

private fun review(kind: CorporateActionKind) = actionCreation(kind)

// One resolve driven through the shared harness: the emitted event and the metric names the run
// recorded, so a log-only event can prove it adds no series.
private suspend fun capturedResolve(block: suspend () -> Unit): Pair<ILoggingEvent, List<String>> {
    val fixture = TelemetryFixture()
    val events = fixture.capture(LoggerFactory.getLogger(CorporateActionService::class.java) as Logger)
    try {
        block()
        return events.list.single { it.message == BusinessTelemetry.CORPORATEACTION_RESOLVED } to
            fixture.metrics().map { it.name }
    } finally {
        fixture.close()
    }
}

private fun action(
    creation: CorporateActionCreation,
    status: CorporateActionStatus = CorporateActionStatus.APPLIED,
    id: Int = 7,
) = creation.toModel(status = status, id = id)

private val catalogEntry = CatalogEntry(
    ticker = "PETR4",
    shortName = "PETR4",
    bdiType = "02",
    isin = "BRPETRACNPR6",
    assetKind = AssetKind.STOCK,
    assetClass = AssetClass.ACOES,
    firstSeen = LocalDate.parse("2026-01-02"),
    lastSeen = LocalDate.parse("2026-10-01"),
)
