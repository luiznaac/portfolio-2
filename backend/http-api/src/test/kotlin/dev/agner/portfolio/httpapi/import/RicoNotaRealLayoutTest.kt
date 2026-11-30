package dev.agner.portfolio.httpapi.import

import dev.agner.portfolio.usecase.listedasset.model.TradeSide
import dev.agner.portfolio.usecase.plain
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe

// A real Rico "nota de corretagem" export lays the trade table out differently from the synthetic
// resource fixtures the parser was first built against: the venue prints "B3 RV LISTADO" with the
// C/V column beside it (PDFBox merges it to "LISTADCO"), the prazo ("01/00") and the obs markers
// ("CI", "ER", "#") sit before the quantity, and the note number/date are a header whose values
// land on the next line. This pins the row and header regexes against the exact page text PDFBox
// yields from such a note — with no real note or personal data in git. The page text below is the
// extracted trade table and header labels only.
class RicoNotaRealLayoutTest : DescribeSpec({

    val parser = RicoNotaParser()

    describe("a real Rico note page with the header-style date and the B3 RV LISTADO table") {

        val page = """
            NOTA DE CORRETAGEM
            Nr. Nota Folha Data pregão
            253941 1 02/04/2018
            Rico Investimentos - Grupo XP
            Negócios realizados
            Q Negociação C/V Tipo mercado Prazo Especificação do título Obs. (*) Quantidade Preço / Ajuste Valor Operação / Ajuste D/C
            B3 RV LISTADCO VISTA 01/00 FII BC FFII CI # 3 87,450000 262,35 D
            B3 RV LISTADCO VISTA 01/00 FII KINEA RI CI  ER 1 105,460000 105,46 D
            B3 RV LISTADCO VISTA 01/00 FII KINEA RI CI  ER 1 105,460000 105,46 D
            B3 RV LISTADCO VISTA 01/00 FII MAXI REN CI  ER 2 10,480000 20,96 D
            B3 RV LISTADCO VISTA 01/00 FII MAXI REN CI  ER # 24 10,480000 251,52 D
        """.trimIndent()

        val rows = parser.parsePage(page)

        it("stages one row per trade line") {
            rows.size shouldBe 5
        }

        it("reads the note number and date from the header value line") {
            rows.map { it.noteNumber }.toSet() shouldBe setOf("253941")
            rows.map { it.date.toString() }.toSet() shouldBe setOf("2018-04-02")
        }

        it("keeps every row applicable") {
            rows.map { it.error } shouldBe List(5) { null }
        }

        it("reads the venue, side and gross price of each line") {
            rows.map { it.side }.toSet() shouldBe setOf(TradeSide.BUY)
            rows.map { it.venue }.toSet() shouldBe setOf("VISTA")
            rows.map { it.quantity.plain() } shouldBe listOf("3", "1", "1", "2", "24")
            rows.map { it.unitPrice.plain() } shouldBe
                listOf("87.45", "105.46", "105.46", "10.48", "10.48")
        }

        it("keeps the raw description for the alias lookup") {
            rows.map { it.rawDescription } shouldBe listOf(
                "FII BC FFII CI #",
                "FII KINEA RI CI  ER",
                "FII KINEA RI CI  ER",
                "FII MAXI REN CI  ER",
                "FII MAXI REN CI  ER #",
            )
        }
    }

    describe("a real Rico note page whose rows carry no prazo column") {

        val page = """
            NOTA DE CORRETAGEM
            Nr. Nota Folha Data pregão
            290235 1 16/04/2018
            Negócios realizados
            B3 RV LISTADCO VISTA FII MALLS BP CI 1 105,350000 105,35 D
            B3 RV LISTADCO VISTA FII XP MALLS CI 1 102,450000 102,45 D
        """.trimIndent()

        val rows = parser.parsePage(page)

        it("stages both rows with the note's date") {
            rows.map { it.noteNumber }.toSet() shouldBe setOf("290235")
            rows.map { it.date.toString() }.toSet() shouldBe setOf("2018-04-16")
            rows.map { it.rawDescription } shouldBe listOf("FII MALLS BP CI", "FII XP MALLS CI")
            rows.map { it.error } shouldBe List(2) { null }
        }
    }
})
