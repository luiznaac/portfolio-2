package dev.agner.portfolio.usecase.commons

/**
 * The single lane-owned vocabulary every business metric and structured event is written through.
 * The names cannot drift because the wiring and its tests read one constant, and no business name
 * lives in the scaffold-owned [MetricCatalog]/[TelemetryAttributes], which a propagation pass
 * rewrites. A notable success pairs its counter with an INFO event of the same token; the shared
 * counter/event tokens are the same constant, reused at both call sites.
 *
 * `backend/docs/observability.md` is the normative standard; this module only lists this lane's
 * catalog.
 */
object BusinessTelemetry {

    // Counters. The token is also the paired INFO event's name where both record one transition.
    const val CATALOG_REFRESHED = "catalog.refreshed"
    const val INDEX_HYDRATED = "index.hydrated"
    const val BENCHMARK_REFRESHED = "benchmark.refreshed"
    const val DATA_SOURCE_FAILED = "data.source.failed"
    const val IMPORTS_PROCESSED = "imports.processed"
    const val MONTH_CLOSED = "month.closed"
    const val CONSOLIDATIONS_SCHEDULED = "consolidations.scheduled"
    const val CONSOLIDATIONS_COMPLETED = "consolidations.completed"

    // Event-only names: no counter, because volume is better answered by the database or the event
    // records a human audit rather than a machine pipeline.
    const val IMPORTS_APPLIED = "imports.applied"
    const val BACKFILL_COMPLETED = "backfill.completed"
    const val CORPORATEACTION_RESOLVED = "corporateaction.resolved"

    // The bounded `corporateaction.outcome` vocabulary: the branch the owner's decision took.
    const val CORPORATEACTION_OUTCOME_APPLIED = "applied"
    const val CORPORATEACTION_OUTCOME_CREDITED = "credited"
    const val CORPORATEACTION_OUTCOME_CONVERTED = "converted"
    const val CORPORATEACTION_OUTCOME_ACKNOWLEDGED = "acknowledged"

    // The brapi one-off sync's events, shipped before this catalog existed and unchanged by it.
    const val BRAPI_SYNC = "brapi.sync"
    const val BRAPI_BATCH_FAILED = "brapi.batch_failed"

    // Units: `{event}` for a run or transition, `{row}` for a row outcome.
    const val UNIT_EVENTS = "{event}"
    const val UNIT_ROWS = "{row}"

    // Bounded attribute values the catalog fixes: an outcome, a benchmark mode and a data source.
    const val OUTCOME_SUCCESS = "success"
    const val OUTCOME_PARTIAL = "partial"

    const val MODE_REFRESH = "refresh"
    const val MODE_BACKFILL = "backfill"

    const val SOURCE_COTAHIST_DAILY = "cotahist-daily"
    const val SOURCE_COTAHIST_ANNUAL = "cotahist-annual"
    const val SOURCE_BACEN_SGS = "bacen-sgs"
    const val SOURCE_BRAPI = "brapi"
    const val SOURCE_YAHOO = "yahoo"

    // The bounded `error.type` vocabulary. A response's numeric status is its error type; the
    // remaining values name the failure when no usable response arrived.
    const val ERROR_TYPE_TIMEOUT = "timeout"
    const val ERROR_TYPE_CONNECTION = "connection"
    const val ERROR_TYPE_INVALID_PAYLOAD = "invalid_payload"
    const val ERROR_TYPE_NOT_PUBLISHED = "not_published"

    fun errorTypeForStatus(status: Int): String = status.toString()

    // Every declared business counter and its bounded attribute set. The catalog-invariant test
    // reads this list, so a new instrument cannot ship an unbounded or log-only dimension.
    val COUNTERS = listOf(
        BusinessCounter(CATALOG_REFRESHED, UNIT_EVENTS, setOf(BusinessAttributes.OUTCOME)),
        BusinessCounter(INDEX_HYDRATED, UNIT_EVENTS, setOf(BusinessAttributes.INDEX_ID)),
        BusinessCounter(BENCHMARK_REFRESHED, UNIT_EVENTS, setOf(BusinessAttributes.MODE)),
        BusinessCounter(DATA_SOURCE_FAILED, UNIT_EVENTS, setOf(BusinessAttributes.SOURCE)),
        BusinessCounter(
            IMPORTS_PROCESSED,
            UNIT_ROWS,
            setOf(BusinessAttributes.IMPORT_OUTCOME, BusinessAttributes.IMPORT_DESTINATION),
        ),
        BusinessCounter(MONTH_CLOSED, UNIT_EVENTS, emptySet()),
        BusinessCounter(CONSOLIDATIONS_SCHEDULED, UNIT_EVENTS, setOf(BusinessAttributes.PRODUCT_TYPE)),
        BusinessCounter(CONSOLIDATIONS_COMPLETED, UNIT_EVENTS, setOf(BusinessAttributes.PRODUCT_TYPE)),
    )
}

/** One declared business counter: its name, unit and the bounded attributes it may carry. */
data class BusinessCounter(
    val name: String,
    val unit: String,
    val attributes: Set<String>,
)

/**
 * Every lane attribute key, metric and event alike. `error.type` deliberately stays in
 * [TelemetryAttributes] and is reused, never re-declared here.
 */
object BusinessAttributes {

    // Metric attributes: bounded value sets, at most five per counter.
    const val OUTCOME = "outcome"
    const val INDEX_ID = "index.id"
    const val MODE = "mode"
    const val SOURCE = "source"
    const val IMPORT_OUTCOME = "import.outcome"
    const val IMPORT_DESTINATION = "import.destination"
    const val PRODUCT_TYPE = "product.type"

    // Log-only attributes: a finer grain, an unbounded id, or a date-like dimension.
    const val CATALOG_ROWS = "catalog.rows"
    const val QUOTES_ROWS = "quotes.rows"
    const val QUOTES_AS_OF = "quotes.as_of"
    const val CATALOG_UNPRICED = "catalog.unpriced"
    const val CATALOG_UNCLASSIFIED = "catalog.unclassified"
    const val COTAHIST_YEAR = "cotahist.year"
    const val INDEX_DAYS = "index.days"
    const val BENCHMARK_POINTS = "benchmark.points"
    const val BACKFILL_ABSORBED = "backfill.absorbed"
    const val BACKFILL_ADJUSTED = "backfill.adjusted"
    const val BACKFILL_GAPS_CREATED = "backfill.gaps_created"
    const val BACKFILL_GAPS_REPLACED = "backfill.gaps_replaced"
    const val BACKFILL_POSITIONS_REPROJECTED = "backfill.positions_reprojected"
    const val IMPORT_ID = "import.id"
    const val IMPORT_SOURCE = "import.source"
    const val IMPORT_ROWS_APPLIED = "import.rows_applied"
    const val IMPORT_ROWS_REJECTED = "import.rows_rejected"
    const val IMPORT_ROWS_SKIPPED = "import.rows_skipped"
    const val MONTH_PERIOD = "month.period"
    const val MONTH_HOLDING_COUNT = "month.holding_count"
    const val PRODUCTS_SCHEDULED = "products.scheduled"
    const val PRODUCT_ID = "product.id"
    const val CORPORATEACTION_ID = "corporateaction.id"
    const val CORPORATEACTION_KIND = "corporateaction.kind"
    const val CORPORATEACTION_OUTCOME = "corporateaction.outcome"

    // The brapi one-off sync's run and batch attributes.
    const val BRAPI_TICKER_COUNT = "brapi.ticker_count"
    const val BRAPI_FETCHED = "brapi.fetched"
    const val BRAPI_APPLIED = "brapi.applied"
    const val BRAPI_PARKED = "brapi.parked"
    const val BRAPI_INCOME = "brapi.income"
    const val BRAPI_FAILED_COUNT = "brapi.failed_count"
    const val BRAPI_ENDPOINT = "brapi.endpoint"
    const val BRAPI_TICKERS = "brapi.tickers"
    const val BRAPI_REASON = "brapi.reason"
}
