package dev.agner.portfolio.httpapi.import.strategy

import dev.agner.portfolio.usecase.strategy.InvalidStrategyReportException
import dev.agner.portfolio.usecase.strategy.UnsupportedStrategyReportException
import dev.agner.portfolio.usecase.strategy.model.EditionEntry
import dev.agner.portfolio.usecase.strategy.model.Rating
import dev.agner.portfolio.usecase.strategy.model.TargetCurrency
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.YearMonth
import java.math.BigDecimal

class XpStrategyReportParserTest : StringSpec({
    val equity = XpEquityCarteiraParser()
    val quant = XpQuantCarteiraParser()
    val fii = XpFiiCarteiraParser()
    val generic = XpGenericReportParser()
    val resolver = StrategyReportParserResolver(listOf(equity, quant, fii, generic))

    "the reference month is the edition label, not an earlier publication date" {
        // XP issues the next month's report at the end of the current one: "31 de outubro de 2026"
        // is the publication date, "Novembro 2026" the edition month.
        val cover = """
            Carteira Top Dividendos Plus 31 de outubro de 2026
            Novembro 2026
        """.trimIndent()

        parseReferenceMonth(cover) shouldBe YearMonth.parse("2026-11")
    }

    "an older month named in the cover prose does not shadow the edition month" {
        // The cover's performance prose names past months; the edition month is the latest one.
        val cover = """
            Carteira Top Dividendos XP 1 de outubro de 2026
            Setembro 2026
            retorno entre outubro de 2020 e fevereiro de 2022
        """.trimIndent()

        parseReferenceMonth(cover) shouldBe YearMonth.parse("2026-10")
    }

    "the equity parser reads the Top Dividendos portfolio table" {
        val report = equity.parse("top-dividendos.pdf", pages("top-dividendos.txt"))

        report.referenceMonth shouldBe YearMonth.parse("2026-09")
        report.entries.size shouldBe 11
        report.entries.first { it.ticker == "PETR4" } shouldBe
            EditionEntry(
                ticker = "PETR4",
                weight = BigDecimal("12.5"),
                rating = Rating.BUY,
                targetPrice = BigDecimal("63.00"),
                targetCurrency = TargetCurrency.BRL,
            )
        report.entries.first { it.ticker == "B3SA3" } shouldBe
            EditionEntry(
                ticker = "B3SA3",
                weight = BigDecimal("10.0"),
                rating = Rating.NEUTRAL,
                targetPrice = BigDecimal("16.00"),
                targetCurrency = TargetCurrency.BRL,
            )
        weightSum(report) shouldBe BigDecimal("100.0")
    }

    "the equity parser does not read the performance table's stale weights" {
        val report = equity.parse("top-dividendos.pdf", pages("top-dividendos.txt"))

        // Page 3 still lists ITUB4 at 15,00% (last month's weight); only page 1's table is read.
        report.entries.first { it.ticker == "ITUB4" }.weight shouldBe BigDecimal("10.0")
    }

    "the quant parser reads the Dividendos Plus equal-weight table without a rating" {
        val report = quant.parse("plus.pdf", pages("top-dividendos-plus.txt"))

        report.referenceMonth shouldBe YearMonth.parse("2026-09")
        report.entries.size shouldBe 10
        report.entries.first { it.ticker == "ALOS3" } shouldBe
            EditionEntry(ticker = "ALOS3", weight = BigDecimal("10"), rating = null, targetPrice = null)
        report.entries.all { it.rating == null && it.targetPrice == null } shouldBe true
        weightSum(report) shouldBe BigDecimal("100")
    }

    "the FII parser reads the Fundamentalista table" {
        val report = fii.parse("fii.pdf", pages("fundamentalista-fii.txt"))

        report.referenceMonth shouldBe YearMonth.parse("2026-09")
        report.entries.size shouldBe 16
        report.entries.first { it.ticker == "MCCI11" } shouldBe
            EditionEntry(ticker = "MCCI11", weight = BigDecimal("9.00"), rating = Rating.BUY, targetPrice = null)
        weightSum(report) shouldBe BigDecimal("100.00")
    }

    "the FII parser reads a Restrito row instead of dropping it" {
        val page = """
            Carteira Fundamentalista de Fundos Imobiliários 1 de outubro de 2026
            Peso % Segmento Ticker Recomendação Nome DY 12m Risco
            10,50% Shoppings XPML11 RESTRITO XP Malls 6.408 100 110 90% -1,2% 5,0% 11,1% 17
            89,50% FOF/Multiestratégia RBRX11 COMPRA Patria Plus Multiestratégia Real Estate 1.051 7 9 78% -0,8% 4,3% 15,0% 21
        """.trimIndent()

        val report = fii.parse("restrito.pdf", listOf(page))

        report.entries.map { it.ticker } shouldBe listOf("XPML11", "RBRX11")
        report.entries.first { it.ticker == "XPML11" }.rating shouldBe Rating.RESTRICTED
        weightSum(report) shouldBe BigDecimal("100.00")
    }

    "the FII parser reads a row whose fund name wrapped to its own line" {
        val page = """
            Carteira Fundamentalista de Fundos Imobiliários 1 de agosto de 2026
            Peso % Segmento Ticker Recomendação Nome DY 12m Risco
            Patria Plus Multiestratégia Real Estate
            9,00% FOF/Multiestratégia RBRX11 COMPRA 1.118 8 9 82% -4,3% 13,5% 14,1% 21
            91,00% Recebíveis KNCR11 COMPRA Kinea Rendimentos 11.573 108 102 105% 1,2% 18,3% 12,2% 17
        """.trimIndent()

        val report = fii.parse("wrapped-name.pdf", listOf(page))

        report.entries.map { it.ticker } shouldBe listOf("RBRX11", "KNCR11")
        report.entries.first { it.ticker == "RBRX11" }.rating shouldBe Rating.BUY
        weightSum(report) shouldBe BigDecimal("100.00")
    }

    "each concrete parser claims only its own layout" {
        val equityPages = pages("top-dividendos.txt")
        val quantPages = pages("top-dividendos-plus.txt")
        val fiiPages = pages("fundamentalista-fii.txt")

        equity.claims(equityPages) shouldBe true
        equity.claims(quantPages) shouldBe false
        equity.claims(fiiPages) shouldBe false

        quant.claims(quantPages) shouldBe true
        quant.claims(equityPages) shouldBe false
        quant.claims(fiiPages) shouldBe false

        fii.claims(fiiPages) shouldBe true
        fii.claims(equityPages) shouldBe false
        fii.claims(quantPages) shouldBe false
    }

    "each parser stamps its report with the layout's display name" {
        equity.parse("top-dividendos.pdf", pages("top-dividendos.txt")).parser shouldBe "XpEquityCarteira"
        quant.parse("plus.pdf", pages("top-dividendos-plus.txt")).parser shouldBe "XpQuantCarteira"
        fii.parse("fii.pdf", pages("fundamentalista-fii.txt")).parser shouldBe "XpFiiCarteira"
        generic.parse("unknown.pdf", listOf("Carteira Nova de setembro de 2026\nABCX11 100%"))
            .parser shouldBe "XpGeneric"
    }

    "the equity parser reads a row whose target price is quoted in dollars" {
        val page = """
            Carteira Top Ações 1 de novembro de 2026
            Companhia Ticker Peso Rating Preço-Alvo
            Petrobras PETR4 92,5% Compra R$ 63,00
            JBS JBSS32 7,5% Compra US$ 20,30
        """.trimIndent()

        val report = equity.parse("top-acoes.pdf", listOf(page))

        report.entries.map { it.ticker } shouldBe listOf("PETR4", "JBSS32")
        report.entries.first { it.ticker == "JBSS32" } shouldBe
            EditionEntry(
                ticker = "JBSS32",
                weight = BigDecimal("7.5"),
                rating = Rating.BUY,
                targetPrice = BigDecimal("20.30"),
                targetCurrency = TargetCurrency.USD,
            )
        weightSum(report) shouldBe BigDecimal("100.0")
    }

    "a report whose weights do not sum to 100 fails loudly" {
        val page = """
            Carteira Top Dividendos 1 de setembro de 2026
            Companhia Ticker Peso Rating Preço-Alvo
            Petrobras PETR4 10,0% Compra R$ 63,00
        """.trimIndent()

        shouldThrow<InvalidStrategyReportException> {
            equity.parse("broken.pdf", listOf(page))
        }
    }

    "a report with no reference month fails loudly" {
        val page = """
            Companhia Ticker Peso Rating Preço-Alvo
            Petrobras PETR4 100,0% Compra R$ 63,00
        """.trimIndent()

        shouldThrow<InvalidStrategyReportException> {
            equity.parse("undated.pdf", listOf(page))
        }
    }

    "the generic fallback reads an unknown layout's ticker and weight pairs" {
        val page = """
            Carteira Nova de setembro de 2026
            ABCX11 25%
            DEFY3 35,5%
            GHIW11 39,5%
        """.trimIndent()

        val report = generic.parse("unknown.pdf", listOf(page))

        report.referenceMonth shouldBe YearMonth.parse("2026-09")
        report.entries.map { it.ticker to it.weight } shouldBe listOf(
            "ABCX11" to BigDecimal("25"),
            "DEFY3" to BigDecimal("35.5"),
            "GHIW11" to BigDecimal("39.5"),
        )
    }

    "the generic fallback keeps a dollar-quoted target price's currency" {
        val page = "Carteira Nova de setembro de 2026\nABCX11 100% Compra US$ 20,30"

        val entry = generic.parse("unknown.pdf", listOf(page)).entries.single()

        entry.targetPrice shouldBe BigDecimal("20.30")
        entry.targetCurrency shouldBe TargetCurrency.USD
    }

    "the resolver dispatches each real layout to its parser" {
        resolver.resolvePages("top-dividendos.pdf", pages("top-dividendos.txt")).entries.size shouldBe 11
        resolver.resolvePages("plus.pdf", pages("top-dividendos-plus.txt")).entries.size shouldBe 10
        resolver.resolvePages("fii.pdf", pages("fundamentalista-fii.txt")).entries.size shouldBe 16
    }

    "the resolver falls back to the generic parser for an unknown layout" {
        val page = "Carteira Nova de setembro de 2026\nABCX11 100%"

        resolver.resolvePages("unknown.pdf", listOf(page)).entries.single().ticker shouldBe "ABCX11"
    }

    "the resolver rejects a file that is not a report at all" {
        shouldThrow<UnsupportedStrategyReportException> {
            resolver.resolvePages("notes.pdf", listOf("Some unrelated prose with no tickers."))
        }
    }

    "the FII parser reads the December/26 layout with decimal Cota/VP and N/A cells" {
        // The Dec/26 Carteira Fundamentalista prints Cota and VP with a decimal comma (91,6 / 93,1)
        // and blanks a fund's market columns as "N/A" (RBRR11). The old row shape assumed integers
        // and a full numeric grid, so it matched zero rows and rejected the file as empty.
        val cover = """
            Carteira Fundamentalista
            Fundos Imobiliários
            Dezembro 2026
        """.trimIndent()
        val table = """
            Fundos Imobiliários 3 de dezembro de 2026
            Por Ticker Segmento Ticker Recomendação Nome (R$ milhões) (R$) (R$/Cota) % No mês Em 12m DY 12m (pts.)
            10,25% Recebíveis MCCI11 COMPRA Mauá Capital Recebíveis 6.190 91,6 93,1 98% 3,2% 18,7% 13,1% 21
            10,25% Recebíveis KNCR11 COMPRA Kinea Rendimentos 29.192 104,6 102,2 102% 0,7% 11,9% 12,6% 17
            8,75% Recebíveis XPCI11 COMPRA XP Crédito Imobiliário 1.687 76,4 87,7 87% 0,6% 7,2% 12,9% 21
            8,00% Recebíveis RBRR11 COMPRA Patria Rendimento High Grade 3.493 N/A 93,0 N/A N/A N/A N/A 21
            4,50% Recebíveis PCIP11 COMPRA Patria Crédito Imobiliário IP 3.428 70,0 93,5 75% 2,5% -4,2% 12,5% 21
            5,0% Recebíveis MXRF11 COMPRA Maxi Renda 24.174 9,0 9,2 98% 2,0% 5,5% 12,7% 17
            9,75% Ativos Logísticos XPLG11 COMPRA XP Logística 8.568 92,0 104,3 88% 1,8% -2,6% 10,7% 21
            4,50% Ativos Logísticos BTLG11 COMPRA BTG Logística 23.906 98,0 106,1 92% 0,9% 4,2% 9,9% 17
            4,00% Ativos Logísticos BRCO11 COMPRA Bresco Logística 8.415 108,1 114,6 94% 3,5% 1,7% 10,1% 21
            3,50% Lajes Corporat. PVBI11 COMPRA VBI Prime Offices 5.328 68,0 104,8 65% 12,2% -9,0% 6,5% 17
            11,00% Shoppings XPML11 COMPRA XP Malls 26.355 90,2 104,6 86% -6,0% -6,4% 10,6% 17
            2,00% Shoppings HGBS11 COMPRA Hedge Brasil Shopping 7.301 17,9 20,7 86% -0,1% -1,0% 11,4% 21
            1,00% Shoppings HSML11 COMPRA HSI Malls 5.986 83,0 99,4 84% 5,0% 3,7% 10,8% 21
            9,00% FOF/Multiestratégia RBRX11 COMPRA Patria Plus Multiestratégia Real Estate 2.559 6,9 9,2 75% 4,3% 0,7% 14,0% 21
            8,50% FOF/Multiestratégia CPTS11 COMPRA Capitânia Securities 7.016 7,0 8,4 84% 1,9% 7,9% 15,3% 17
        """.trimIndent()

        val report = fii.parse("dez.pdf", listOf(cover, table))

        report.referenceMonth shouldBe YearMonth.parse("2026-12")
        report.entries.size shouldBe 15
        report.entries.first { it.ticker == "MCCI11" } shouldBe
            EditionEntry(ticker = "MCCI11", weight = BigDecimal("10.25"), rating = Rating.BUY, targetPrice = null)
        report.entries.first { it.ticker == "RBRR11" }.rating shouldBe Rating.BUY
        weightSum(report) shouldBe BigDecimal("100.00")
    }
})

private fun weightSum(report: dev.agner.portfolio.usecase.strategy.model.ParsedStrategyReport): BigDecimal =
    report.entries.fold(BigDecimal.ZERO) { total, entry -> total + entry.weight }

private fun pages(resource: String): List<String> =
    requireNotNull(object {}.javaClass.getResourceAsStream("/xp/$resource")) {
        "missing fixture /xp/$resource"
    }
        .bufferedReader()
        .readText()
        .split(Regex("(?m)^===== PAGE \\d+ =====\\s*$"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
