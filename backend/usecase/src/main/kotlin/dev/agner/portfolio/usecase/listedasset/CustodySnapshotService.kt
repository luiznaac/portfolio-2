package dev.agner.portfolio.usecase.listedasset

import dev.agner.portfolio.usecase.catalog.model.normalizedTicker
import dev.agner.portfolio.usecase.commons.logger
import dev.agner.portfolio.usecase.commons.today
import dev.agner.portfolio.usecase.corporateaction.repository.ICorporateActionRepository
import dev.agner.portfolio.usecase.listedasset.model.CustodyPosition
import dev.agner.portfolio.usecase.listedasset.model.Gap
import dev.agner.portfolio.usecase.listedasset.model.GapCreation
import dev.agner.portfolio.usecase.listedasset.model.Position
import dev.agner.portfolio.usecase.listedasset.repository.IGapRepository
import dev.agner.portfolio.usecase.listedasset.repository.ITradeRepository
import dev.agner.portfolio.usecase.quotes.QuoteService
import kotlinx.datetime.LocalDate
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Clock

// The custody snapshot seam: custody minus the ledger becomes a GAP per ticker, and every ticker a
// gap explains is replayed so the stored projection equals the snapshot. Shared by the backfill's
// cross-check and the import assistant's POSITIONS apply — the two entry points that receive a B3
// Posição export. A divergence is recorded, never a blocker: pricing or replacing the GAP is
// reconciliation, a separate act. The caller owns the transaction; this service only reads, writes
// the gaps and replays.
@Service
class CustodySnapshotService(
    private val positions: PositionService,
    private val gaps: IGapRepository,
    private val trades: ITradeRepository,
    private val corporateActions: ICorporateActionRepository,
    private val quotes: QuoteService,
    private val clock: Clock = Clock.systemDefaultZone(),
) {

    private val log = logger()

    // Records the snapshot: each delta becomes a GAP and every ticker the new gaps explain is
    // replayed, so the current projection carries the correction. A ticker the snapshot cannot
    // explain is left untouched rather than replayed into a fabricated zero.
    //
    // `asOf` is the snapshot's own date. Given it, the delta is measured against the ledger replayed
    // *through* that day and the GAP is dated with it, so a trade after the snapshot never changes
    // the history the snapshot reports. Absent it, the comparison is the current stored projection
    // and the GAP is dated at the run date — the behaviour before dated snapshots existed.
    suspend fun apply(custody: List<CustodyPosition>, asOf: LocalDate? = null) {
        openGaps(custody, asOf).map { it.ticker }.distinct().forEach { positions.reproject(it) }
    }

    // The delta detection and its GAP writes: custody and ledger are compared over the union of
    // both sides, so a ticker the ledger holds but custody does not is drift too. An upward delta
    // is a missing buy priced at the market close (or the ledger average); a downward delta is a
    // missing sale whose proceeds are unknown, so it stays unpriced and its realized result
    // pending. A delta with no honest price stays unexplained — never a fabricated zero.
    suspend fun openGaps(custody: List<CustodyPosition>, asOf: LocalDate? = null): List<Gap> {
        if (custody.isEmpty()) return emptyList()

        val ledger = ledgerAt(asOf).associateBy { it.ticker }
        val tradeWatermark = trades.fetchAll().maxOfOrNull { it.id } ?: 0
        val actionWatermark = corporateActions.fetchAll().maxOfOrNull { it.id } ?: 0
        val custodyByTicker = custody
            .groupBy { it.ticker.normalizedTicker() }
            .mapValues { (_, rows) -> rows.map { it.quantity }.fold(BigDecimal.ZERO, BigDecimal::add) }
        val gapDate = asOf ?: LocalDate.today(clock)

        return (ledger.keys + custodyByTicker.keys).sorted().mapNotNull { ticker ->
            val delta = (custodyByTicker[ticker] ?: BigDecimal.ZERO) -
                (ledger[ticker]?.quantity ?: BigDecimal.ZERO)
            when {
                delta.signum() > 0 -> upwardGap(
                    ticker = ticker,
                    quantity = delta,
                    fallbackPrice = ledger[ticker]?.averagePrice,
                    gapDate = gapDate,
                    asOf = asOf,
                    tradeWatermark = tradeWatermark,
                    actionWatermark = actionWatermark,
                )
                delta.signum() < 0 -> downwardGap(ticker, delta.negate(), gapDate, tradeWatermark, actionWatermark)
                else -> null
            }
        }
    }

    // The ledger side of the comparison: a dated snapshot sees the book as it stood at the end of its
    // own day, while an undated one keeps the stored projection the owner reads today.
    private suspend fun ledgerAt(asOf: LocalDate?): List<Position> =
        asOf?.let { positions.fetchThrough(it) } ?: positions.fetchAll()

    private suspend fun upwardGap(
        ticker: String,
        quantity: BigDecimal,
        fallbackPrice: BigDecimal?,
        gapDate: LocalDate,
        asOf: LocalDate?,
        tradeWatermark: Int,
        actionWatermark: Int,
    ): Gap? {
        // The placeholder is a market price (D9: Preço de Fechamento). With no close and no ledger
        // average there is no honest cost: leave the delta unexplained rather than fabricating zero.
        // A dated GAP takes the close on its own day, never a later one — the delta belongs to that
        // day's history.
        val marketClose = asOf?.let { quotes.latestCloseOn(ticker, it) } ?: quotes.latestClose(ticker)
        val price = marketClose ?: fallbackPrice
        if (price == null || price.signum() == 0) {
            log.warn("No market price for {} — leaving the custody delta open instead of pricing it at zero", ticker)
            return null
        }

        return gaps.save(
            GapCreation.MissingBuy(
                ticker = ticker,
                date = gapDate,
                quantity = quantity,
                unitPrice = price,
                tradeWatermark = tradeWatermark,
                actionWatermark = actionWatermark,
            ),
        )
    }

    private suspend fun downwardGap(
        ticker: String,
        quantity: BigDecimal,
        gapDate: LocalDate,
        tradeWatermark: Int,
        actionWatermark: Int,
    ) = gaps.save(
        GapCreation.MissingSale(
            ticker = ticker,
            date = gapDate,
            quantity = quantity,
            tradeWatermark = tradeWatermark,
            actionWatermark = actionWatermark,
        ),
    )
}
