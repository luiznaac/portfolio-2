package dev.agner.portfolio.usecase.order

import dev.agner.portfolio.usecase.catalog.model.AssetClass
import dev.agner.portfolio.usecase.classTarget
import dev.agner.portfolio.usecase.commons.defaultScale
import dev.agner.portfolio.usecase.fixedincome.model.FixedIncomeSubClass
import dev.agner.portfolio.usecase.order.model.EquitiesOrderPlan
import dev.agner.portfolio.usecase.order.model.FixedIncomeOrderPlan
import dev.agner.portfolio.usecase.order.model.FixedIncomeOrderSide
import dev.agner.portfolio.usecase.order.model.OrderPlan
import dev.agner.portfolio.usecase.order.model.OrderPlanPhase
import dev.agner.portfolio.usecase.order.model.OrderSide
import dev.agner.portfolio.usecase.plain
import dev.agner.portfolio.usecase.portfolio.TargetChainCalculator
import dev.agner.portfolio.usecase.portfolio.model.ClassTarget
import dev.agner.portfolio.usecase.portfolio.model.StrategyTarget
import dev.agner.portfolio.usecase.portfolio.model.SubClassTarget
import dev.agner.portfolio.usecase.portfolio.model.Targets
import dev.agner.portfolio.usecase.portfolio.model.TickerWeight
import dev.agner.portfolio.usecase.portfolio.targetedTickers
import dev.agner.portfolio.usecase.strategy.model.StrategyTicker
import dev.agner.portfolio.usecase.strategyTarget
import dev.agner.portfolio.usecase.subClassTarget
import dev.agner.portfolio.usecase.tickerWeight
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.YearMonth
import java.math.BigDecimal

// The order engine's arithmetic, pinned on the rebalancing spec's worked example (the ITUB4 case):
// the ideal chain scales the Investable Capital (Capital minus the cash Floor) at every rung, and the
// leaf target is the sum of its strategy slices' whole-unit floors. No repositories reach this seam.
class OrderPlanCalculatorTest : StringSpec({

    "computes the ideal chain from the Investable Capital and the ITUB4 ticker target" {
        val plan = compute(
            chain = chain(
                strategies = listOf(
                    strategyTarget(AssetClass.ACOES, "Top", "50"),
                    strategyTarget(AssetClass.ACOES, "Dividendos", "25"),
                    strategyTarget(AssetClass.ACOES, "Dividendos Plus", "25"),
                ),
                tickers = listOf(
                    weight("Top", "ITUB4", "10"),
                    weight("Dividendos", "ITUB4", "15"),
                    weight("Dividendos Plus", "ITUB4", "10"),
                ),
            ),
            positions = mapOf("ITUB4" to "76"),
            prices = mapOf("ITUB4" to "42.62"),
        )

        plan.phase shouldBe OrderPlanPhase.CANDIDATES
        plan.investableCapital.plain() shouldBe "33075"

        val acoes = plan.classes.filterIsInstance<EquitiesOrderPlan>()
            .single { it.assetClass == AssetClass.ACOES }
        acoes.ideal.plain() shouldBe "33075"
        acoes.strategies.map { it.ideal.plain() } shouldBe listOf("16537.5", "8268.75", "8268.75")
        acoes.strategies.map { it.tickers.single().targetQuantity!!.plain() } shouldBe listOf("38", "29", "19")

        val candidate = plan.candidates.single()
        candidate.ticker shouldBe "ITUB4"
        candidate.side shouldBe OrderSide.BUY
        candidate.quantity.plain() shouldBe "10"
        candidate.targetQuantity.plain() shouldBe "86"
        candidate.positionQuantity.plain() shouldBe "76"
        candidate.price!!.plain() shouldBe "42.62"
        candidate.amount!!.plain() shouldBe "426.2"
        candidate.deficit!!.plain() shouldBe "481.82"

        plan.classes.sumOf { it.ideal }.add(plan.floor).plain() shouldBe plan.capital.plain()
    }

    "previews the chain without candidates in the ideals phase" {
        val plan = compute(
            chain = chain(tickers = listOf(weight("Top", "ITUB4", "10"))),
            prices = mapOf("ITUB4" to "42.62"),
            phase = OrderPlanPhase.IDEALS,
        )

        val ticker = plan.classes.filterIsInstance<EquitiesOrderPlan>()
            .single { it.assetClass == AssetClass.ACOES }
            .strategies.single()
            .tickers.single()
        ticker.targetQuantity!!.plain() shouldBe "77"
        plan.candidates shouldBe emptyList()
    }

    "opens a NEW_ENTRY when the position is zero" {
        val plan = compute(
            capital = "10000",
            floor = "0",
            chain = chain(tickers = listOf(weight("Top", "VALE3", "100"))),
            prices = mapOf("VALE3" to "30"),
        )

        val candidate = plan.candidates.single()
        candidate.ticker shouldBe "VALE3"
        candidate.side shouldBe OrderSide.NEW_ENTRY
        candidate.quantity.plain() shouldBe "333"
        candidate.amount!!.plain() shouldBe "9990"
        candidate.deficit!!.plain() shouldBe "10000"
    }

    "floors a BUY to whole units, leaving the remainder idle" {
        val plan = compute(
            capital = "10000",
            floor = "0",
            chain = chain(tickers = listOf(weight("Top", "VALE3", "100"))),
            positions = mapOf("VALE3" to "10"),
            prices = mapOf("VALE3" to "30"),
        )

        val candidate = plan.candidates.single()
        candidate.side shouldBe OrderSide.BUY
        candidate.quantity.plain() shouldBe "323"
    }

    "leaves a shortfall under one whole unit idle" {
        val plan = compute(
            capital = "1000",
            floor = "0",
            chain = chain(tickers = listOf(weight("Top", "VALE3", "100"))),
            positions = mapOf("VALE3" to "25.9"),
            prices = mapOf("VALE3" to "38"),
        )

        plan.candidates shouldBe emptyList()
    }

    "floors a fractional position's net to whole units" {
        val plan = compute(
            capital = "1000",
            floor = "0",
            chain = chain(tickers = listOf(weight("Top", "VALE3", "100"))),
            positions = mapOf("VALE3" to "20.9"),
            prices = mapOf("VALE3" to "38"),
        )

        plan.candidates.single().quantity.plain() shouldBe "5"
    }

    "holds a surplus position and reports dropped tickers outside the strategy" {
        val plan = compute(
            capital = "10000",
            floor = "0",
            chain = chain(
                tickers = listOf(
                    weight("Top", "VALE3", "100"),
                    weight("Top", "ITUB4", "0"),
                ),
            ),
            positions = mapOf(
                "VALE3" to "400",
                "ITUB4" to "7",
                "MXRF11" to "25",
            ),
            prices = mapOf(
                "VALE3" to "30",
                "ITUB4" to "20",
                "MXRF11" to "10",
            ),
        )

        plan.candidates shouldBe emptyList()
        plan.outsideStrategy.associate { it.ticker to it.quantity.plain() } shouldBe mapOf(
            "ITUB4" to "7",
            "MXRF11" to "25",
        )
        plan.outsideStrategy.single { it.ticker == "MXRF11" }.amount!!.plain() shouldBe "250"
        plan.outsideStrategy.single { it.ticker == "ITUB4" }.suggestedExitQuantity.plain() shouldBe "7"
    }

    "keeps a manually attributed holding inside the strategy instead of reporting it outside" {
        val plan = compute(
            capital = "10000",
            floor = "0",
            chain = chain(tickers = listOf(weight("Top", "VALE3", "100"))),
            positions = mapOf(
                "VALE3" to "400",
                "MXRF11" to "25",
            ),
            prices = mapOf(
                "VALE3" to "30",
                "MXRF11" to "10",
            ),
            attributionBySlice = mapOf(StrategyTicker("Legado", "MXRF11") to BigDecimal("25")),
            manualStrategies = setOf("Legado"),
        )

        plan.outsideStrategy shouldBe emptyList()
        plan.unclassified shouldBe emptyList()
        plan.candidates shouldBe emptyList()
    }

    "keeps a target-and-manual ticker inside and buys only the shortfall" {
        val plan = compute(
            capital = "1000",
            floor = "0",
            chain = chain(tickers = listOf(weight("Top", "VALE3", "100"))),
            positions = mapOf("VALE3" to "80"),
            prices = mapOf("VALE3" to "10"),
            attributionBySlice = mapOf(StrategyTicker("Legado", "VALE3") to BigDecimal("30")),
            manualStrategies = setOf("Legado"),
        )

        val candidate = plan.candidates.single()
        candidate.side shouldBe OrderSide.BUY
        candidate.quantity.plain() shouldBe "20"
        plan.outsideStrategy shouldBe emptyList()
    }

    "keeps an inert report-driven attribution outside" {
        val plan = compute(
            capital = "10000",
            floor = "0",
            chain = chain(tickers = listOf(weight("Top", "VALE3", "100"))),
            positions = mapOf("MXRF11" to "25"),
            prices = mapOf("MXRF11" to "10"),
            attributionBySlice = mapOf(StrategyTicker("Top", "MXRF11") to BigDecimal("25")),
            manualStrategies = setOf("Legado"),
        )

        plan.outsideStrategy.single().ticker shouldBe "MXRF11"
        plan.unclassified shouldBe emptyList()
    }

    "lists an unclassified holding apart from the outside holdings" {
        val plan = compute(
            capital = "10000",
            floor = "0",
            chain = chain(tickers = listOf(weight("Top", "VALE3", "100"))),
            positions = mapOf(
                "VALE3" to "400",
                "PETR4" to "10",
            ),
            prices = mapOf(
                "VALE3" to "30",
                "PETR4" to "40",
            ),
            unclassifiedTickers = setOf("PETR4"),
        )

        plan.outsideStrategy shouldBe emptyList()
        val unclassified = plan.unclassified.single()
        unclassified.ticker shouldBe "PETR4"
        unclassified.quantity.plain() shouldBe "10"
        unclassified.amount!!.plain() shouldBe "400"
        plan.candidates shouldBe emptyList()
    }

    "emits no order for an unclassified ticker even when a Target names it" {
        val plan = compute(
            capital = "10000",
            floor = "0",
            chain = chain(tickers = listOf(weight("Top", "PETR4", "100"))),
            positions = mapOf("PETR4" to "10"),
            prices = mapOf("PETR4" to "40"),
            unclassifiedTickers = setOf("PETR4"),
        )

        plan.candidates shouldBe emptyList()
        plan.outsideStrategy shouldBe emptyList()
        plan.unclassified.single().ticker shouldBe "PETR4"
    }

    "lists a held FII outside the strategy without emitting an order" {
        val plan = compute(
            capital = "10000",
            floor = "0",
            chain = chain(
                assetClass = AssetClass.FIIS,
                tickers = listOf(weight("Top", "BTLG11", "100")),
            ),
            positions = mapOf(
                "MXRF11" to "300",
                "RBRP11" to "35",
                "VILG11" to "25",
            ),
            prices = mapOf(
                "MXRF11" to "10",
                "RBRP11" to "40",
                "VILG11" to "100",
            ),
        )

        val outside = plan.outsideStrategy.associateBy { it.ticker }
        outside.keys shouldBe setOf("MXRF11", "RBRP11", "VILG11")
        outside.getValue("MXRF11").suggestedExitQuantity.plain() shouldBe "300"
        outside.getValue("RBRP11").amount!!.plain() shouldBe "1400"
        plan.candidates shouldBe emptyList()
    }

    "keeps an unpriced outside-strategy holding without an amount" {
        val plan = compute(
            capital = "10000",
            floor = "0",
            chain = chain(tickers = listOf(weight("Top", "VALE3", "100"))),
            positions = mapOf("MXRF11" to "25"),
        )

        val holding = plan.outsideStrategy.single()
        holding.ticker shouldBe "MXRF11"
        holding.price shouldBe null
        holding.amount shouldBe null
    }

    "floors a manual EXIT default to whole units" {
        val plan = compute(
            capital = "10000",
            floor = "0",
            chain = chain(tickers = listOf(weight("Top", "VALE3", "100"))),
            positions = mapOf(
                "VALE3" to "400",
                "MXRF11" to "25.9",
            ),
            prices = mapOf(
                "VALE3" to "30",
                "MXRF11" to "10",
            ),
        )

        val holding = plan.outsideStrategy.single()
        holding.quantity.plain() shouldBe "25.9"
        holding.suggestedExitQuantity.plain() shouldBe "25"
    }

    "sizes a Renda Fixa order per targeted sub-class at the full phase" {
        val plan = compute(
            capital = "100000",
            floor = "0",
            phase = OrderPlanPhase.FULL,
            chain = spec(
                classes = listOf(classTarget(AssetClass.RENDA_FIXA, "100")),
                strategies = emptyList(),
                subClasses = listOf(
                    subClassTarget(FixedIncomeSubClass.FLOATING_RATE, "60"),
                    subClassTarget(FixedIncomeSubClass.INFLATION_LINKED, "40"),
                ),
            ),
            fixedIncomeActualBySubClass = mapOf(
                FixedIncomeSubClass.FLOATING_RATE to BigDecimal("50000"),
                FixedIncomeSubClass.INFLATION_LINKED to BigDecimal("45000"),
            ),
        )

        val orders = plan.classes.filterIsInstance<FixedIncomeOrderPlan>()
            .single()
            .subClasses
            .associate { subClass -> subClass.subClass to subClass.orders.singleOrNull() }

        val floating = orders.getValue(FixedIncomeSubClass.FLOATING_RATE)
        floating!!.side shouldBe FixedIncomeOrderSide.CONTRIBUTE
        floating.amount.plain() shouldBe "10000"

        val inflation = orders.getValue(FixedIncomeSubClass.INFLATION_LINKED)
        inflation!!.side shouldBe FixedIncomeOrderSide.REDEEM
        inflation.amount.plain() shouldBe "5000"

        orders.getValue(FixedIncomeSubClass.FIXED_RATE) shouldBe null
    }

    "computes the RF sub-class ideals without leaf orders" {
        val plan = compute(
            capital = "100000",
            floor = "20000",
            chain = spec(
                classes = listOf(classTarget(AssetClass.RENDA_FIXA, "100")),
                strategies = emptyList(),
                subClasses = listOf(
                    subClassTarget(FixedIncomeSubClass.FLOATING_RATE, "60"),
                    subClassTarget(FixedIncomeSubClass.INFLATION_LINKED, "40"),
                ),
            ),
        )

        val fixedIncome = plan.classes.filterIsInstance<FixedIncomeOrderPlan>().single()
        fixedIncome.ideal.plain() shouldBe "80000"
        fixedIncome.subClasses.single { it.subClass == FixedIncomeSubClass.FLOATING_RATE }
            .ideal.plain() shouldBe "48000"
        fixedIncome.subClasses.single { it.subClass == FixedIncomeSubClass.INFLATION_LINKED }
            .ideal.plain() shouldBe "32000"
        fixedIncome.subClasses.single { it.subClass == FixedIncomeSubClass.FIXED_RATE }
            .ideal.plain() shouldBe "0"
        plan.candidates shouldBe emptyList()
    }

    "keeps the ideal but emits no order for a ticker without a quote" {
        val plan = compute(
            capital = "10000",
            floor = "0",
            chain = chain(tickers = listOf(weight("Top", "VALE3", "100"))),
        )

        val ticker = plan.classes.filterIsInstance<EquitiesOrderPlan>()
            .single { it.assetClass == AssetClass.ACOES }
            .strategies.single()
            .tickers.single()
        ticker.ideal.plain() shouldBe "10000"
        ticker.price shouldBe null
        ticker.targetQuantity shouldBe null
        plan.candidates shouldBe emptyList()
    }

    "blocks the buy for a NEUTRO slice and reports its deficit unfunded" {
        val plan = compute(
            capital = "8262.60",
            floor = "0",
            chain = chain(
                strategies = listOf(strategyTarget(AssetClass.ACOES, "Dividendos", "100")),
                tickers = listOf(weight("Dividendos", "B3SA3", "10")),
            ),
            prices = mapOf("B3SA3" to "17.58"),
            neutroSlices = setOf(StrategyTicker("Dividendos", "B3SA3")),
        )

        val slice = plan.classes.filterIsInstance<EquitiesOrderPlan>()
            .single { it.assetClass == AssetClass.ACOES }
            .strategies.single()
            .tickers.single()
        slice.neutro shouldBe true
        slice.targetQuantity!!.plain() shouldBe "47"
        slice.deficit!!.plain() shouldBe "826.26"
        plan.candidates shouldBe emptyList()
    }

    "keeps a NEUTRO holding out of a sibling slice's buy sizing" {
        val plan = compute(
            capital = "1000",
            floor = "0",
            chain = chain(
                strategies = listOf(
                    strategyTarget(AssetClass.ACOES, "Top", "50"),
                    strategyTarget(AssetClass.ACOES, "Dividendos", "50"),
                ),
                tickers = listOf(
                    weight("Top", "VALE3", "100"),
                    weight("Dividendos", "VALE3", "100"),
                ),
            ),
            positions = mapOf("VALE3" to "100"),
            prices = mapOf("VALE3" to "10"),
            neutroSlices = setOf(StrategyTicker("Dividendos", "VALE3")),
            attributionBySlice = mapOf(StrategyTicker("Dividendos", "VALE3") to BigDecimal("100")),
        )

        val candidate = plan.candidates.single()
        candidate.side shouldBe OrderSide.BUY
        candidate.quantity.plain() shouldBe "50"
    }

    "leaves the non-NEUTRO slices of a ticker buyable" {
        val plan = compute(
            capital = "2000",
            floor = "0",
            chain = chain(
                strategies = listOf(
                    strategyTarget(AssetClass.ACOES, "Top", "50"),
                    strategyTarget(AssetClass.ACOES, "Dividendos", "50"),
                ),
                tickers = listOf(
                    weight("Top", "ITUB4", "10"),
                    weight("Dividendos", "ITUB4", "10"),
                ),
            ),
            prices = mapOf("ITUB4" to "10"),
            neutroSlices = setOf(StrategyTicker("Top", "ITUB4")),
        )

        val candidate = plan.candidates.single()
        candidate.side shouldBe OrderSide.NEW_ENTRY
        candidate.quantity.plain() shouldBe "10"
        candidate.targetQuantity.plain() shouldBe "10"
    }
})

private fun compute(
    capital: String = "49075",
    floor: String = "16000",
    chain: ChainSpec,
    positions: Map<String, String> = emptyMap(),
    prices: Map<String, String> = emptyMap(),
    phase: OrderPlanPhase = OrderPlanPhase.CANDIDATES,
    neutroSlices: Set<StrategyTicker> = emptySet(),
    attributionBySlice: Map<StrategyTicker, BigDecimal> = emptyMap(),
    fixedIncomeActualBySubClass: Map<FixedIncomeSubClass, BigDecimal> = emptyMap(),
    manualStrategies: Set<String> = emptySet(),
    unclassifiedTickers: Set<String> = emptySet(),
): OrderPlan {
    val positionByTicker = positions.mapValues { BigDecimal(it.value) }
    val targetChain = TargetChainCalculator.compute(
        capital = (BigDecimal(capital) - BigDecimal(floor)).defaultScale(),
        targets = chain.targets,
        tickerWeights = chain.tickerWeights,
    )
    return OrderPlanCalculator.compute(
        OrderPlanContext(
            period = YearMonth.parse("2026-10"),
            phase = phase,
            capital = BigDecimal(capital),
            floor = BigDecimal(floor),
            chain = targetChain,
            positions = positionByTicker,
            prices = prices.mapValues { BigDecimal(it.value) },
            neutroSlices = neutroSlices,
            attributionBySlice = attributionBySlice,
            fixedIncomeActualBySubClass = fixedIncomeActualBySubClass,
            placement = PlacementCalculator.compute(
                positions = positionByTicker,
                targetedTickers = targetChain.targetedTickers(),
                ledger = attributionBySlice,
                manualStrategies = manualStrategies,
                unclassifiedTickers = unclassifiedTickers,
            ),
        ),
    )
}

private data class ChainSpec(val targets: Targets, val tickerWeights: Map<String, List<TickerWeight>>)

private data class Weight(val strategy: String, val ticker: String, val percentage: String)

private fun weight(strategy: String, ticker: String, percentage: String) = Weight(strategy, ticker, percentage)

private fun spec(
    classes: List<ClassTarget>,
    strategies: List<StrategyTarget>,
    subClasses: List<SubClassTarget>,
) = ChainSpec(Targets(classes, strategies, subClasses), emptyMap())

private fun chain(
    assetClass: AssetClass = AssetClass.ACOES,
    strategies: List<StrategyTarget> = listOf(strategyTarget(assetClass, "Top", "100")),
    tickers: List<Weight>,
) = ChainSpec(
    targets = Targets(
        classes = listOf(classTarget(assetClass, "100")),
        strategies = strategies,
        subClasses = emptyList(),
    ),
    tickerWeights = tickers.groupBy { it.strategy }
        .mapValues { (_, rows) -> rows.map { tickerWeight(it.ticker, it.percentage) } },
)
