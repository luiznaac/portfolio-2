package dev.agner.portfolio.usecase.snapshot.model

// One off-exchange fund the snapshot resolves through the funds screener. A resolved fund carries
// its screener identity; an unresolved one is a surfaced status, never a run failure — a fund brapi
// does not cover is a fact the report must state, not a reason to abort.
sealed interface SnapshotFund {

    val cnpj: String

    data class Resolved(override val cnpj: String, val name: String) : SnapshotFund

    data class Unresolved(override val cnpj: String) : SnapshotFund
}

// brapi addresses a fund by its bare 14-digit CNPJ on every funds endpoint; the screener answers the
// punctuated form, so the digits are derived here rather than in each request.
val SnapshotFund.cnpjDigits: String
    get() = cnpj.filter { it.isDigit() }

// The B3 catalog a snapshot covers: the token-free stock list, the FII list, the discovered Tesouro
// Direto titles, the fixed index set and the named funds. The symbol lists are sorted and
// deduplicated by the adapter so the derived chunk keys are deterministic across runs.
data class SnapshotUniverse(
    val stocks: List<String>,
    val fiis: List<String>,
    val indexes: List<String>,
    val funds: List<SnapshotFund>,
    val treasurySymbols: List<String> = emptyList(),
) {
    val uncoveredFunds: List<SnapshotFund.Unresolved> = funds.filterIsInstance<SnapshotFund.Unresolved>()

    // The funds whose datasets the plan archives: a fund the screener did not cover is absent from
    // the archive, kept only in the report as a surfaced status. Sorted by CNPJ so a re-run keys the
    // same chunks.
    val archivedFunds: List<SnapshotFund.Resolved> = funds
        .filterIsInstance<SnapshotFund.Resolved>()
        .sortedBy { it.cnpjDigits }

    // The symbols the quote snapshot batches: the stock and FII catalog, deduplicated and sorted so
    // a re-run addresses the exact chunks a prior run wrote.
    val quoteSymbols: List<String> = (stocks + fiis).distinct().sorted()
}

// The fixed discovery inputs the archive is built from — the five B3 index codes the archive tracks
// and the two off-exchange funds resolved through the funds screener, from the brapi paid-window
// spec (#562). Kept here, in the domain, so the adapter receives them instead of hard-coding them.
data class SnapshotDiscovery(
    val indexCodes: List<String> = DEFAULT_INDEXES,
    val fundCnpjs: List<String> = DEFAULT_FUNDS,
) {
    companion object {
        val DEFAULT_INDEXES: List<String> = listOf("^BVSP", "IFIX", "IDIV", "SMLL", "IBXX")
        val DEFAULT_FUNDS: List<String> = listOf("22.963.439/0001-52", "33.755.733/0001-95")
    }
}
