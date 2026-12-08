package dev.agner.portfolio.httpapi.import.strategy

import dev.agner.portfolio.httpapi.import.parsePtBrDecimal
import dev.agner.portfolio.usecase.catalog.model.normalizedTicker
import dev.agner.portfolio.usecase.strategy.model.EditionEntry
import org.springframework.stereotype.Component

// The Fundamentalista FII layout: a wide table whose rows print
// `peso% Segmento TICKER Recomendação Nome Liquidez Cota VP VM/VP No mês Em 12m DY 12m Risco`.
// The table appears twice (summary and detail pages); the first occurrence is read. The main table
// carries no target price — the per-fund cards do, but their labels are font-encoded
// inconsistently across samples, so the reviewer sets that override in the preview drawer.
// Cota and VP print a decimal comma from the Dec/26 report on (`91,6` / `93,1`), and a fund whose
// market columns are unavailable prints `N/A` in each of them (RBRR11), so the numeric tokens accept
// decimals and `N/A`; only the weight, ticker and rating are read into the Entry.
@Component
class XpFiiCarteiraParser : XpTableReportParser() {

    override val name = "XpFiiCarteira"
    override val order = 30

    override fun claimsPage(page: String): Boolean =
        page.contains("Recomenda") && page.contains("DY 12m")

    override fun toEntry(match: MatchResult) = EditionEntry(
        ticker = match.groupValues[3].normalizedTicker(),
        weight = parsePtBrDecimal(match.groupValues[1]),
        rating = parseRating(match.groupValues[4]),
    )

    override val row = Regex(
        "$WEIGHT_GROUP\\s+(\\S.*?)\\s+$TICKER_GROUP\\s+$RATING_GROUP\\s+" +
            // The fund name is optional: PDFBox sometimes lifts a long name to its own line,
            // leaving the row as `peso% Segmento TICKER Rating VM Cota VP ...`. The name is not part
            // of the Edition Entry, so the row must still match without it (issue reported on the
            // Aug/26 report, where "Patria Plus Multiestratégia Real Estate" wrapped away).
            // Liquidez keeps dots as thousands separators; Cota/VP add a decimal comma, and any of
            // the market/performance cells may be `N/A` when a fund's data is unavailable.
            "(?:(\\S.*?)\\s+)?([\\d.]+)\\s+([\\d.,]+|N/A)\\s+([\\d.,]+|N/A)\\s+([\\d.,]+%|N/A)\\s+" +
            "(-?[\\d.,]+%|N/A)\\s+(-?[\\d.,]+%|N/A)\\s+([\\d.,]+%|N/A)\\s+(\\d+)\\s*$",
        RegexOption.IGNORE_CASE,
    )
}
