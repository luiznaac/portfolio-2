package dev.agner.portfolio.usecase.commons

import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.metrics.LongCounter
import io.opentelemetry.api.metrics.Meter
import kotlinx.datetime.LocalDate
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * The data-pipeline ingest signals, emitted by the usecase services at their boundary: the combined
 * catalog-and-quotes refresh, index hydration and the benchmark series. A notable success pairs its
 * counter with an INFO event of the same token; a source that cannot serve its window is recorded
 * once here, never logged-and-rethrown at the adapter. Names come from [BusinessTelemetry], so the
 * wiring and its tests read one constant.
 */
class IngestTelemetry(
    meter: Meter,
    private val log: Logger = LoggerFactory.getLogger(IngestTelemetry::class.java),
) {

    private val catalogRefreshedCounter: LongCounter = meter.counterBuilder(BusinessTelemetry.CATALOG_REFRESHED)
        .setDescription("Combined catalog-and-quotes refreshes that returned")
        .setUnit(BusinessTelemetry.UNIT_EVENTS)
        .build()

    private val indexHydratedCounter: LongCounter = meter.counterBuilder(BusinessTelemetry.INDEX_HYDRATED)
        .setDescription("Successful index hydrations")
        .setUnit(BusinessTelemetry.UNIT_EVENTS)
        .build()

    private val benchmarkRefreshedCounter: LongCounter = meter.counterBuilder(BusinessTelemetry.BENCHMARK_REFRESHED)
        .setDescription("Explicit benchmark refreshes and backfills that returned")
        .setUnit(BusinessTelemetry.UNIT_EVENTS)
        .build()

    private val sourceFailedCounter: LongCounter = meter.counterBuilder(BusinessTelemetry.DATA_SOURCE_FAILED)
        .setDescription("Source fetches that could not serve their window")
        .setUnit(BusinessTelemetry.UNIT_EVENTS)
        .build()

    fun catalogRefreshed(
        clean: Boolean,
        catalogRows: Int,
        quoteRows: Int,
        asOf: LocalDate?,
        unpriced: Int,
        unclassified: Int,
    ) {
        val outcome = if (clean) BusinessTelemetry.OUTCOME_SUCCESS else BusinessTelemetry.OUTCOME_PARTIAL
        catalogRefreshedCounter.add(1, attribute(BusinessAttributes.OUTCOME, outcome))

        // Only a clean refresh pairs the counter with its INFO event; a partial one is explained by
        // the per-file failure records and the result the caller already receives.
        if (!clean) return

        log.event(
            BusinessTelemetry.CATALOG_REFRESHED,
            BusinessAttributes.CATALOG_ROWS to catalogRows,
            BusinessAttributes.QUOTES_ROWS to quoteRows,
            BusinessAttributes.QUOTES_AS_OF to asOf,
            BusinessAttributes.CATALOG_UNPRICED to unpriced,
            BusinessAttributes.CATALOG_UNCLASSIFIED to unclassified,
        )
    }

    fun indexHydrated(indexId: String, days: Int) {
        indexHydratedCounter.add(1, attribute(BusinessAttributes.INDEX_ID, indexId))
        log.event(
            BusinessTelemetry.INDEX_HYDRATED,
            BusinessAttributes.INDEX_ID to indexId,
            BusinessAttributes.INDEX_DAYS to days,
        )
    }

    fun benchmarkRefreshed(mode: String, points: Int) {
        benchmarkRefreshedCounter.add(1, attribute(BusinessAttributes.MODE, mode))
        log.event(
            BusinessTelemetry.BENCHMARK_REFRESHED,
            BusinessAttributes.MODE to mode,
            BusinessAttributes.BENCHMARK_POINTS to points,
        )
    }

    /** One source failure, recorded once at the boundary. `year` is log-only (an annual COTAHIST file). */
    fun sourceFailed(source: String, errorType: String, year: Int? = null) {
        sourceFailedCounter.add(1, attribute(BusinessAttributes.SOURCE, source))
        log.event(
            BusinessTelemetry.DATA_SOURCE_FAILED,
            BusinessAttributes.SOURCE to source,
            TelemetryAttributes.ERROR_TYPE to errorType,
            BusinessAttributes.COTAHIST_YEAR to year,
            level = EventLevel.WARN,
        )
    }

    private fun attribute(key: String, value: String): Attributes =
        Attributes.of(AttributeKey.stringKey(key), value)
}
