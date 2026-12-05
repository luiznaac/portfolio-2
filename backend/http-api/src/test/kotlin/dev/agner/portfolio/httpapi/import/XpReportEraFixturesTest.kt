package dev.agner.portfolio.httpapi.import

import dev.agner.portfolio.httpapi.import.strategy.StrategyReportParserResolver
import dev.agner.portfolio.httpapi.import.strategy.XpEquityCarteiraParser
import dev.agner.portfolio.httpapi.import.strategy.XpFiiCarteiraParser
import dev.agner.portfolio.httpapi.import.strategy.XpGenericReportParser
import dev.agner.portfolio.httpapi.import.strategy.XpQuantCarteiraParser
import dev.agner.portfolio.usecase.strategy.EditionDiffCalculator
import dev.agner.portfolio.usecase.strategy.model.DiffChange
import dev.agner.portfolio.usecase.strategy.model.DiffWeight
import dev.agner.portfolio.usecase.strategy.model.EditionDiff
import dev.agner.portfolio.usecase.strategy.model.EditionEntry
import dev.agner.portfolio.usecase.strategy.model.ParsedStrategyReport
import dev.agner.portfolio.usecase.strategy.model.Rating
import dev.agner.portfolio.usecase.strategy.model.TargetCurrency
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.YearMonth
import java.math.BigDecimal

// The report era's acceptance fixtures: five XP report strategies, one file per month for Aug–Nov/26.
// Each file is pinned against the same resolver the running app uses, so a layout that stops being
// claimed, or an entry that drifts from the enumerated diff, fails here instead of as a red browser
// run. The set is PII-free and synthetic; it is what the report-era acceptance runbook uploads.
class XpReportEraFixturesTest : StringSpec({

    for (report in REPORTS) {
        "the ${report.file} is parsed by ${report.parser} for ${report.month}" {
            val fixture = loadAcceptanceFixture(report.file)

            val parsed = RESOLVER.resolve(fixture.name, fixture.bytes)

            parsed.parser shouldBe report.parser
            parsed.referenceMonth shouldBe YearMonth.parse(report.month)
            parsed.signature() shouldBe report.entries
        }
    }

    "the report set exercises an entered, exited and changed Edition diff across consecutive months" {
        val calculator = EditionDiffCalculator()
        val diffs = MONTHS.zipWithNext { before, after ->
            calculator.compute(parse("top-acoes", before), parse("top-acoes", after))
        }

        diffs[0].entered.weights() shouldBe emptyList()
        diffs[0].exited.weights() shouldBe emptyList()
        diffs[0].changedSignatures() shouldBe listOf(
            change("PETR4", bd("25"), bd("30"), Rating.BUY, Rating.BUY),
            change("VALE3", bd("25"), bd("20"), Rating.NEUTRAL, Rating.NEUTRAL),
            change("ITUB4", bd("20"), bd("20"), Rating.SELL, Rating.BUY),
        )

        // The Sep -> Oct pair is the one that both drops a name and adds a name.
        diffs[1].entered.weights() shouldBe listOf("CXSE3" to "10")
        diffs[1].exited.weights() shouldBe listOf("WEGE3" to "0")
        diffs[1].changedSignatures() shouldBe emptyList()

        diffs[2].entered.weights() shouldBe emptyList()
        diffs[2].exited.weights() shouldBe emptyList()
        diffs[2].changedSignatures() shouldBe listOf(
            change("PETR4", bd("30"), bd("25"), Rating.BUY, Rating.NEUTRAL),
            change("CXSE3", bd("10"), bd("15"), Rating.BUY, Rating.BUY),
        )
    }
})

private val MONTHS = listOf("2026-08", "2026-09", "2026-10", "2026-11")

private val RESOLVER = StrategyReportParserResolver(
    listOf(
        XpEquityCarteiraParser(),
        XpQuantCarteiraParser(),
        XpFiiCarteiraParser(),
        XpGenericReportParser(),
    ),
)

// One report entry as the pinned value: a null target is absent for the quant and FII layouts, which
// print no target price. Weights and prices are compared scale-insensitively.
private data class EntrySignature(
    val ticker: String,
    val weight: String,
    val rating: Rating?,
    val targetPrice: String?,
    val targetCurrency: TargetCurrency?,
)

// One changed entry of an Edition diff: the weight and rating on each side of the month boundary.
private data class ChangeSignature(
    val ticker: String,
    val weightBefore: String,
    val weightAfter: String,
    val ratingBefore: Rating?,
    val ratingAfter: Rating?,
)

private fun bd(value: String): BigDecimal = BigDecimal(value)

// Scales a weight or price to one canonical string, so 10, 10.0 and 1E+1 compare equal.
private fun BigDecimal.canonical(): String = stripTrailingZeros().toPlainString()

private fun entry(
    ticker: String,
    weight: BigDecimal,
    rating: Rating? = null,
    targetPrice: BigDecimal? = null,
    targetCurrency: TargetCurrency? = null,
): EntrySignature = EntrySignature(
    ticker = ticker,
    weight = weight.canonical(),
    rating = rating,
    targetPrice = targetPrice?.canonical(),
    targetCurrency = targetCurrency,
)

private fun change(
    ticker: String,
    weightBefore: BigDecimal,
    weightAfter: BigDecimal,
    ratingBefore: Rating?,
    ratingAfter: Rating?,
): ChangeSignature = ChangeSignature(
    ticker = ticker,
    weightBefore = weightBefore.canonical(),
    weightAfter = weightAfter.canonical(),
    ratingBefore = ratingBefore,
    ratingAfter = ratingAfter,
)

private fun parse(strategy: String, month: String): List<EditionEntry> {
    val fixture = loadAcceptanceFixture("xp-$strategy-$month.pdf")
    return RESOLVER.resolve(fixture.name, fixture.bytes).entries
}

private fun ParsedStrategyReport.signature(): List<EntrySignature> = entries.map { it.signature() }

private fun EditionEntry.signature(): EntrySignature = entry(
    ticker = ticker,
    weight = weight,
    rating = rating,
    targetPrice = targetPrice,
    targetCurrency = targetCurrency,
)

private fun List<DiffWeight>.weights(): List<Pair<String, String>> =
    map { it.ticker to it.weight.canonical() }

private fun EditionDiff.changedSignatures(): List<ChangeSignature> =
    changed.map { it.signature() }

private fun DiffChange.signature(): ChangeSignature = change(
    ticker = ticker,
    weightBefore = weightBefore,
    weightAfter = weightAfter,
    ratingBefore = ratingBefore,
    ratingAfter = ratingAfter,
)

private data class ExpectedReport(
    val strategy: String,
    val month: String,
    val parser: String,
    val entries: List<EntrySignature>,
) {
    val file: String get() = "xp-$strategy-$month.pdf"
}

private val REPORTS = listOf(
    ExpectedReport(
        strategy = "top-acoes",
        month = "2026-08",
        parser = "XpEquityCarteira",
        entries = listOf(
            entry("PETR4", bd("25"), Rating.BUY, bd("40"), TargetCurrency.BRL),
            entry("VALE3", bd("25"), Rating.NEUTRAL, bd("70"), TargetCurrency.BRL),
            entry("ITUB4", bd("20"), Rating.SELL, bd("30"), TargetCurrency.BRL),
            entry("B3SA3", bd("20"), Rating.BUY, bd("13"), TargetCurrency.BRL),
            entry("WEGE3", bd("10"), Rating.BUY, bd("50"), TargetCurrency.BRL),
        ),
    ),
    ExpectedReport(
        strategy = "top-acoes",
        month = "2026-09",
        parser = "XpEquityCarteira",
        entries = listOf(
            entry("PETR4", bd("30"), Rating.BUY, bd("42"), TargetCurrency.BRL),
            entry("VALE3", bd("20"), Rating.NEUTRAL, bd("70"), TargetCurrency.BRL),
            entry("ITUB4", bd("20"), Rating.BUY, bd("32"), TargetCurrency.BRL),
            entry("B3SA3", bd("20"), Rating.BUY, bd("13"), TargetCurrency.BRL),
            entry("WEGE3", bd("10"), Rating.BUY, bd("50"), TargetCurrency.BRL),
        ),
    ),
    ExpectedReport(
        strategy = "top-acoes",
        month = "2026-10",
        parser = "XpEquityCarteira",
        entries = listOf(
            entry("PETR4", bd("30"), Rating.BUY, bd("42"), TargetCurrency.BRL),
            entry("VALE3", bd("20"), Rating.NEUTRAL, bd("70"), TargetCurrency.BRL),
            entry("ITUB4", bd("20"), Rating.BUY, bd("32"), TargetCurrency.BRL),
            entry("B3SA3", bd("20"), Rating.BUY, bd("13"), TargetCurrency.BRL),
            entry("CXSE3", bd("10"), Rating.BUY, bd("20"), TargetCurrency.BRL),
        ),
    ),
    ExpectedReport(
        strategy = "top-acoes",
        month = "2026-11",
        parser = "XpEquityCarteira",
        entries = listOf(
            entry("PETR4", bd("25"), Rating.NEUTRAL, bd("42"), TargetCurrency.BRL),
            entry("VALE3", bd("20"), Rating.NEUTRAL, bd("70"), TargetCurrency.BRL),
            entry("ITUB4", bd("20"), Rating.BUY, bd("32"), TargetCurrency.BRL),
            entry("B3SA3", bd("20"), Rating.BUY, bd("13"), TargetCurrency.BRL),
            entry("CXSE3", bd("15"), Rating.BUY, bd("20"), TargetCurrency.BRL),
        ),
    ),
    ExpectedReport(
        strategy = "top-dividendos",
        month = "2026-08",
        parser = "XpEquityCarteira",
        entries = listOf(
            entry("ITSA4", bd("20"), Rating.BUY, bd("12"), TargetCurrency.BRL),
            entry("BBAS3", bd("20"), Rating.BUY, bd("28"), TargetCurrency.BRL),
            entry("TAEE11", bd("20"), Rating.BUY, bd("35"), TargetCurrency.BRL),
            entry("CPLE6", bd("20"), Rating.NEUTRAL, bd("10"), TargetCurrency.BRL),
            entry("EGIE3", bd("20"), Rating.BUY, bd("40"), TargetCurrency.BRL),
        ),
    ),
    ExpectedReport(
        strategy = "top-dividendos",
        month = "2026-09",
        parser = "XpEquityCarteira",
        entries = listOf(
            entry("ITSA4", bd("25"), Rating.BUY, bd("12"), TargetCurrency.BRL),
            entry("BBAS3", bd("20"), Rating.BUY, bd("28"), TargetCurrency.BRL),
            entry("TAEE11", bd("15"), Rating.BUY, bd("35"), TargetCurrency.BRL),
            entry("CPLE6", bd("20"), Rating.NEUTRAL, bd("10"), TargetCurrency.BRL),
            entry("EGIE3", bd("20"), Rating.BUY, bd("40"), TargetCurrency.BRL),
        ),
    ),
    ExpectedReport(
        strategy = "top-dividendos",
        month = "2026-10",
        parser = "XpEquityCarteira",
        entries = listOf(
            entry("ITSA4", bd("25"), Rating.BUY, bd("12"), TargetCurrency.BRL),
            entry("BBAS3", bd("20"), Rating.BUY, bd("28"), TargetCurrency.BRL),
            entry("TAEE11", bd("15"), Rating.BUY, bd("35"), TargetCurrency.BRL),
            entry("EGIE3", bd("20"), Rating.BUY, bd("40"), TargetCurrency.BRL),
            entry("CSMG3", bd("20"), Rating.BUY, bd("25"), TargetCurrency.BRL),
        ),
    ),
    ExpectedReport(
        strategy = "top-dividendos",
        month = "2026-11",
        parser = "XpEquityCarteira",
        entries = listOf(
            entry("ITSA4", bd("25"), Rating.BUY, bd("12"), TargetCurrency.BRL),
            entry("BBAS3", bd("25"), Rating.NEUTRAL, bd("28"), TargetCurrency.BRL),
            entry("TAEE11", bd("15"), Rating.BUY, bd("35"), TargetCurrency.BRL),
            entry("EGIE3", bd("20"), Rating.BUY, bd("40"), TargetCurrency.BRL),
            entry("CSMG3", bd("15"), Rating.BUY, bd("25"), TargetCurrency.BRL),
        ),
    ),
    ExpectedReport(
        strategy = "top-small-caps",
        month = "2026-08",
        parser = "XpEquityCarteira",
        entries = listOf(
            entry("ALOS3", bd("25"), Rating.BUY, bd("25"), TargetCurrency.BRL),
            entry("RENT3", bd("25"), Rating.BUY, bd("55"), TargetCurrency.BRL),
            entry("TEND3", bd("25"), Rating.BUY, bd("15"), TargetCurrency.BRL),
            entry("CURY3", bd("25"), Rating.BUY, bd("20"), TargetCurrency.BRL),
        ),
    ),
    ExpectedReport(
        strategy = "top-small-caps",
        month = "2026-09",
        parser = "XpEquityCarteira",
        entries = listOf(
            entry("ALOS3", bd("30"), Rating.BUY, bd("25"), TargetCurrency.BRL),
            entry("RENT3", bd("20"), Rating.BUY, bd("55"), TargetCurrency.BRL),
            entry("TEND3", bd("25"), Rating.BUY, bd("15"), TargetCurrency.BRL),
            entry("CURY3", bd("25"), Rating.BUY, bd("20"), TargetCurrency.BRL),
        ),
    ),
    ExpectedReport(
        strategy = "top-small-caps",
        month = "2026-10",
        parser = "XpEquityCarteira",
        entries = listOf(
            entry("ALOS3", bd("30"), Rating.BUY, bd("25"), TargetCurrency.BRL),
            entry("RENT3", bd("20"), Rating.BUY, bd("55"), TargetCurrency.BRL),
            entry("TEND3", bd("20"), Rating.BUY, bd("15"), TargetCurrency.BRL),
            entry("DIRR3", bd("30"), Rating.BUY, bd("30"), TargetCurrency.BRL),
        ),
    ),
    ExpectedReport(
        strategy = "top-small-caps",
        month = "2026-11",
        parser = "XpEquityCarteira",
        entries = listOf(
            entry("ALOS3", bd("25"), Rating.BUY, bd("25"), TargetCurrency.BRL),
            entry("RENT3", bd("25"), Rating.BUY, bd("55"), TargetCurrency.BRL),
            entry("TEND3", bd("20"), Rating.BUY, bd("15"), TargetCurrency.BRL),
            entry("DIRR3", bd("30"), Rating.BUY, bd("30"), TargetCurrency.BRL),
        ),
    ),
    ExpectedReport(
        strategy = "top-dividendos-plus",
        month = "2026-08",
        parser = "XpQuantCarteira",
        entries = quantEntries(
            "ALOS3",
            "BBDC4",
            "CURY3",
            "DIRR3",
            "IGTI11",
            "ITSA4",
            "PETR4",
            "RENT3",
            "TEND3",
            "ENGI11",
        ),
    ),
    ExpectedReport(
        strategy = "top-dividendos-plus",
        month = "2026-09",
        parser = "XpQuantCarteira",
        entries = quantEntries(
            "ALOS3",
            "BBDC4",
            "CURY3",
            "DIRR3",
            "IGTI11",
            "VALE3",
            "PETR4",
            "RENT3",
            "TEND3",
            "ENGI11",
        ),
    ),
    ExpectedReport(
        strategy = "top-dividendos-plus",
        month = "2026-10",
        parser = "XpQuantCarteira",
        entries = quantEntries(
            "ALOS3",
            "BBDC4",
            "CURY3",
            "DIRR3",
            "IGTI11",
            "VALE3",
            "PETR4",
            "ITUB4",
            "TEND3",
            "ENGI11",
        ),
    ),
    ExpectedReport(
        strategy = "top-dividendos-plus",
        month = "2026-11",
        parser = "XpQuantCarteira",
        entries = quantEntries(
            "ALOS3",
            "BBDC4",
            "CURY3",
            "DIRR3",
            "IGTI11",
            "RENT3",
            "PETR4",
            "ITUB4",
            "TEND3",
            "ENGI11",
        ),
    ),
    ExpectedReport(
        strategy = "fundamentalista-fii",
        month = "2026-08",
        parser = "XpFiiCarteira",
        entries = listOf(
            entry("MCCI11", bd("20"), Rating.BUY),
            entry("KNCR11", bd("20"), Rating.BUY),
            entry("BTLG11", bd("15"), Rating.BUY),
            entry("HGLG11", bd("15"), Rating.NEUTRAL),
            entry("XPML11", bd("15"), Rating.BUY),
            entry("VISC11", bd("15"), Rating.BUY),
        ),
    ),
    ExpectedReport(
        strategy = "fundamentalista-fii",
        month = "2026-09",
        parser = "XpFiiCarteira",
        entries = listOf(
            entry("MCCI11", bd("20"), Rating.BUY),
            entry("KNCR11", bd("20"), Rating.BUY),
            entry("BTLG11", bd("20"), Rating.BUY),
            entry("HGLG11", bd("15"), Rating.BUY),
            entry("XPML11", bd("15"), Rating.BUY),
            entry("VISC11", bd("10"), Rating.BUY),
        ),
    ),
    ExpectedReport(
        strategy = "fundamentalista-fii",
        month = "2026-10",
        parser = "XpFiiCarteira",
        entries = listOf(
            entry("MCCI11", bd("20"), Rating.BUY),
            entry("KNCR11", bd("20"), Rating.BUY),
            entry("BTLG11", bd("20"), Rating.BUY),
            entry("HGLG11", bd("15"), Rating.BUY),
            entry("XPML11", bd("15"), Rating.BUY),
            entry("RBRR11", bd("10"), Rating.BUY),
        ),
    ),
    ExpectedReport(
        strategy = "fundamentalista-fii",
        month = "2026-11",
        parser = "XpFiiCarteira",
        entries = listOf(
            entry("MCCI11", bd("25"), Rating.BUY),
            entry("KNCR11", bd("20"), Rating.BUY),
            entry("BTLG11", bd("20"), Rating.BUY),
            entry("HGLG11", bd("15"), Rating.BUY),
            entry("XPML11", bd("10"), Rating.BUY),
            entry("RBRR11", bd("10"), Rating.BUY),
        ),
    ),
)

private fun quantEntries(vararg tickers: String): List<EntrySignature> =
    tickers.map { entry(it, bd("10")) }
