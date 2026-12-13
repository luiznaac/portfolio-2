package dev.agner.portfolio.usecase.import

import dev.agner.portfolio.usecase.commons.BusinessAttributes
import dev.agner.portfolio.usecase.commons.BusinessTelemetry
import dev.agner.portfolio.usecase.commons.event
import dev.agner.portfolio.usecase.import.model.ImportApplyResult
import dev.agner.portfolio.usecase.import.model.ImportRowOutcome
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.metrics.Meter
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * The `imports.processed` counter family and the tail `imports.applied` event of one completed
 * apply. The counter records one series per row outcome class, keyed by the import destination, so
 * a rejected-row trend is visible without reading the UI; the INFO event carries the row counts an
 * operator reconciles one landing by. `docs/observability.md` §5 (Business metrics).
 */
class ImportTelemetry(
    meter: Meter,
    private val log: Logger = LoggerFactory.getLogger(ImportTelemetry::class.java),
) {

    private val processed = meter.counterBuilder(BusinessTelemetry.IMPORTS_PROCESSED)
        .setDescription("Import rows processed, one series per outcome class and destination")
        .setUnit(BusinessTelemetry.UNIT_ROWS)
        .build()

    fun record(result: ImportApplyResult) {
        val record = result.record
        val destination = record.destination.objectType.telemetryValue
        processed.add(result.applied.toLong(), outcomeAttributes(ImportRowOutcome.APPLIED, destination))
        processed.add(result.rejected.toLong(), outcomeAttributes(ImportRowOutcome.REJECTED, destination))
        processed.add(
            result.skippedDuplicate.toLong(),
            outcomeAttributes(ImportRowOutcome.SKIPPED_DUPLICATE, destination),
        )
        log.event(
            BusinessTelemetry.IMPORTS_APPLIED,
            BusinessAttributes.IMPORT_ID to record.id,
            BusinessAttributes.IMPORT_DESTINATION to destination,
            BusinessAttributes.IMPORT_SOURCE to record.source.telemetryValue,
            BusinessAttributes.IMPORT_ROWS_APPLIED to result.applied,
            BusinessAttributes.IMPORT_ROWS_REJECTED to result.rejected,
            BusinessAttributes.IMPORT_ROWS_SKIPPED to result.skippedDuplicate,
        )
    }

    private fun outcomeAttributes(outcome: ImportRowOutcome, destination: String) = Attributes.of(
        AttributeKey.stringKey(BusinessAttributes.IMPORT_OUTCOME),
        outcome.telemetryValue,
        AttributeKey.stringKey(BusinessAttributes.IMPORT_DESTINATION),
        destination,
    )
}

// The bounded telemetry spelling of any lane enum: lower snake (`trades`, `b3_trades`,
// `skipped_duplicate`). One rule backs the destination, source and outcome attribute values.
private val Enum<*>.telemetryValue: String
    get() = name.lowercase()
