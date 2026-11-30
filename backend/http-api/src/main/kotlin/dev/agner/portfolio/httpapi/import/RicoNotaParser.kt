package dev.agner.portfolio.httpapi.import

import dev.agner.portfolio.usecase.commons.brazilianLocalDateFormat
import dev.agner.portfolio.usecase.import.UnsupportedImportFileException
import dev.agner.portfolio.usecase.import.model.ImportDestinationObject
import dev.agner.portfolio.usecase.import.model.ImportRowPayload
import dev.agner.portfolio.usecase.listedasset.model.TradeSide
import kotlinx.datetime.LocalDate
import org.springframework.stereotype.Component

// The Rico Investimentos "nota de corretagem" layout: one text PDF may carry several notes (one per
// page), each with a trade table and a fee summary. The note prints an asset *description* instead
// of a ticker, so the parser keeps the raw description and leaves the ticker for the Broker Asset
// Alias lookup at staging. Note-level clearing, emolumentos, ISS, corretagem and IRRF are ignored:
// trades keep the gross price and no fee, matching the B3 import's behaviour.
@Component
class RicoNotaParser : IImportParser {

    override val destination = ImportDestinationObject.TRADES

    // A page is claimed by the Rico header, never by the filename. A PDF that cannot be opened, or
    // that is another broker's report, is simply not ours — no throw.
    override fun shouldExecute(fileName: String, content: ByteArray): Boolean =
        pdfPagesOrNull(content)?.any(::isRicoPage) ?: false

    override fun parse(fileName: String, content: ByteArray): List<ImportRowPayload> {
        val pages = pdfPagesOrNull(content) ?: throw UnsupportedImportFileException(fileName)
        // A page with no trade rows (a cover or summary-only page) is skipped, so it contributes no
        // empty note to the staged record.
        return pages.filter(::isRicoPage).flatMap(::parsePage)
    }

    private fun isRicoPage(page: String): Boolean =
        page.contains("RICO", ignoreCase = true) && page.contains("Nota de Corretagem", ignoreCase = true)

    // Internal so a unit test can pin the row and header regexes against the exact page text a real
    // Rico export yields, without a committed PDF of personal data.
    internal fun parsePage(page: String): List<ImportRowPayload> {
        val noteNumber = NOTE_NUMBER.find(page)?.groupValues?.get(1)
        val noteDate = NOTE_DATE.find(page)
            ?.groupValues
            ?.get(1)
            ?.let { raw -> runCatching { LocalDate.parse(raw, brazilianLocalDateFormat) }.getOrNull() }

        return page.lineSequence()
            .mapNotNull { line -> TRADE_ROW.find(line)?.toPayload(noteNumber, noteDate) }
            .toList()
    }

    private fun MatchResult.toPayload(noteNumber: String?, noteDate: LocalDate?): ImportRowPayload {
        val type = groupValues[1].uppercase()
        val separatedDirection = groupValues[2].uppercase()
        val venue = venueFrom(groupValues[3])
        val rawDescription = groupValues[4].trim()
        val quantity = parsePtBrDecimal(groupValues[5])
        val unitPrice = parsePtBrDecimal(groupValues[6])
        val gross = parsePtBrDecimal(groupValues[7])
        val direction = groupValues[8].uppercase()
        val side = if (direction == "D") TradeSide.BUY else TradeSide.SELL

        // Every row-level problem stages the row with an `error`; none blocks the file. The C/V
        // marker is the trade side and D/C is the note's cash direction, so a row that names the
        // other side is a misread line, not a trade to write.
        val declaredSide = typeSide(type, separatedDirection)
        val error = when {
            noteDate == null -> "Missing note date"
            rawDescription.isEmpty() -> "Missing asset description"
            quantity.signum() <= 0 -> "Quantity must be positive"
            declaredSide != null && declaredSide != side -> "$type disagrees with $direction"
            else -> grossMismatch(gross, quantity, unitPrice)
        }

        return ImportRowPayload(
            date = noteDate,
            side = side,
            venue = venue,
            ticker = null,
            quantity = quantity,
            unitPrice = unitPrice,
            institutionName = INSTITUTION,
            error = error,
            rawDescription = rawDescription,
            noteNumber = noteNumber,
        )
    }

    private fun venueFrom(raw: String): String {
        val venue = raw.uppercase()
        return if (venue == "FRACIONÁRIO" || venue == "FRACIONARIO") "FRACIONARIO" else venue
    }

    // The C/V marker is merged into the venue token by PDFBox ("LISTADCO"/"LISTADVO") or printed as
    // its own column ("LISTADO C"); the trailing D/C is the cash direction. A line with no marker is
    // read from D/C alone. `null` means "no marker to disagree", not a side.
    private fun typeSide(type: String, separatedDirection: String): TradeSide? {
        val markers = type + separatedDirection
        return when {
            'V' in markers -> TradeSide.SELL
            'C' in markers -> TradeSide.BUY
            else -> null
        }
    }

    private companion object {
        const val INSTITUTION = "RICO INVESTIMENTOS"

        // The note number prints as "Número da nota: 500001" in the synthetic layout, or as a
        // "Nr. Nota / Folha / Data pregão" header whose values sit on the next line
        // ("253941 1 02/04/2018"); the first digits after the label are the note number.
        val NOTE_NUMBER = Regex(
            "(?i)(?:n[uú]mero\\s+da\\s+nota|nr\\.?\\s*nota)[\\s\\S]{0,40}?(\\d+)",
        )

        // The trade date follows "Data pregão" on the same line ("Data pregao: 05/03/2018") or on
        // the header's value line, after the note number and folio ("253941 1 02/04/2018").
        val NOTE_DATE = Regex(
            "(?i)data\\s+(?:do\\s+)?preg[aã]o[\\s\\S]{0,40}?(\\d{2}/\\d{2}/\\d{4})",
        )

        // Q | Negociação | C/V | Tipo mercado | Prazo | Especificação do título | Obs. | Quantidade
        // | Preço | Valor | D/C. A resource-generated synthetic row reads "1 LISTADOC VISTA ...",
        // while a real Rico note prints "B3 RV LISTADO" with the C/V column beside it, which PDFBox
        // merges into "LISTADCO"/"LISTADVO" (observed) or keeps as a separate "C"/"V" token. The
        // prazo ("01/00") and obs markers ("CI", "ER", "#") are optional noise before the quantity.
        // The description is lazy so a description that ends in a number (a rights row prints
        // "DM 88,27") still leaves the three numeric columns and the direction at the line's tail.
        val TRADE_ROW = Regex(
            "^\\s*(?:B3\\s+RV\\s+)?(?:\\d+\\s+)?(LISTAD[CV]?O[CV]?)(?:\\s+([CV])\\s+)?\\s+" +
                "([A-Za-zÀ-ÿ]+)(?:\\s+\\d{2}/\\d{2})?\\s+(.+?)\\s+" +
                "(\\d+(?:[.,]\\d+)?)\\s+([\\d.,]+)\\s+([\\d.,]+)\\s+([DC])\\s*$",
            RegexOption.IGNORE_CASE,
        )
    }
}
