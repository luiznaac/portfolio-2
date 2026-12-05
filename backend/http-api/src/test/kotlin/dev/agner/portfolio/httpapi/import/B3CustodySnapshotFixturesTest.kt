package dev.agner.portfolio.httpapi.import

import dev.agner.portfolio.usecase.commons.brazilianLocalDateFormat
import dev.agner.portfolio.usecase.listedasset.model.CustodyPosition
import dev.agner.portfolio.usecase.plain
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.WorkbookFactory

// The two dated custody snapshots the report-era acceptance runbook uploads: one at 2019-11-01 (the
// start of the B3 custody series) and one at the window's end. Each carries its as-of date in a title
// row — the B3 export's own place for it — so the dated reconciliation can compare the ledger through
// that date and stamp its gaps with it. Pinned against the same parser the running app uses.
class B3CustodySnapshotFixturesTest : DescribeSpec({

    val parser = B3PositionParser()

    describe("the 2019-11 custody snapshot") {
        val fixture = loadAcceptanceFixture("posicao-custodia-2019-11.xlsx")

        it("is claimed by the B3 position parser") {
            parser.shouldExecute(fixture.name, fixture.bytes) shouldBe true
        }

        it("carries the as-of date the dated reconciliation dates its gaps with") {
            asOf(fixture.bytes) shouldBe LocalDate.parse("2019-11-01")
        }

        it("reads the holdings the ledger must match through that date") {
            parser.parse(fixture.name, fixture.bytes).signature() shouldBe listOf(
                "PETR4" to "800",
                "VALE3" to "500",
                "ITSA4" to "1000",
                "HGLG11" to "120",
                "KNCR11" to "90",
                "XPML11" to "60",
            )
        }
    }

    describe("the end-of-window custody snapshot") {
        val fixture = loadAcceptanceFixture("posicao-custodia-2026-11.xlsx")

        it("is claimed by the B3 position parser") {
            parser.shouldExecute(fixture.name, fixture.bytes) shouldBe true
        }

        it("carries the as-of date the dated reconciliation dates its gaps with") {
            asOf(fixture.bytes) shouldBe LocalDate.parse("2026-11-30")
        }

        it("reads the report-era holdings the ledger must match through that date") {
            parser.parse(fixture.name, fixture.bytes).signature() shouldBe listOf(
                "PETR4" to "1000",
                "VALE3" to "600",
                "ITUB4" to "500",
                "B3SA3" to "400",
                "WEGE3" to "200",
                "CXSE3" to "300",
                "MCCI11" to "100",
                "KNCR11" to "150",
                "BTLG11" to "80",
                "HGLG11" to "70",
                "XPML11" to "50",
                "RBRR11" to "60",
            )
        }
    }
})

private fun List<CustodyPosition>.signature(): List<Pair<String, String>> =
    map { it.ticker to it.quantity.plain() }

// Reads the snapshot's as-of date from the export's title cell, the same text the dated
// reconciliation parses to date the comparison and its gaps.
private fun asOf(bytes: ByteArray): LocalDate {
    WorkbookFactory.create(bytes.inputStream()).use { workbook ->
        for (sheetIndex in 0..<workbook.numberOfSheets) {
            val sheet = workbook.getSheetAt(sheetIndex)
            for (rowIndex in 0..sheet.lastRowNum) {
                val row = sheet.getRow(rowIndex) ?: continue
                for (cellIndex in 0..<row.lastCellNum) {
                    val cell = row.getCell(cellIndex) ?: continue
                    if (cell.cellType != CellType.STRING) continue
                    AS_OF.find(cell.stringCellValue)?.let { match ->
                        return LocalDate.parse(match.groupValues[1], brazilianLocalDateFormat)
                    }
                }
            }
        }
    }
    error("the custody export carries no 'Posição de carteira em <date>' title")
}

private val AS_OF = Regex("Posi[çc][ãa]o de carteira em (\\d{2}/\\d{2}/\\d{4})")
