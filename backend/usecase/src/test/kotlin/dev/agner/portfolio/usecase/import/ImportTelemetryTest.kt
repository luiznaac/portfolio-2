package dev.agner.portfolio.usecase.import

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import dev.agner.portfolio.usecase.TelemetryFixture
import dev.agner.portfolio.usecase.commons.BusinessAttributes
import dev.agner.portfolio.usecase.commons.BusinessTelemetry
import dev.agner.portfolio.usecase.commons.TelemetryAttributes
import dev.agner.portfolio.usecase.import.model.Import
import dev.agner.portfolio.usecase.import.model.ImportApplyResult
import dev.agner.portfolio.usecase.import.model.ImportDestination
import dev.agner.portfolio.usecase.import.model.ImportDestinationObject
import dev.agner.portfolio.usecase.import.model.ImportSource
import dev.agner.portfolio.usecase.import.model.ImportStatus
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.opentelemetry.api.common.AttributeKey
import kotlinx.datetime.LocalDateTime
import org.slf4j.LoggerFactory

private val outcomeKey = AttributeKey.stringKey(BusinessAttributes.IMPORT_OUTCOME)
private val destinationKey = AttributeKey.stringKey(BusinessAttributes.IMPORT_DESTINATION)

class ImportTelemetryTest : StringSpec({

    lateinit var fixture: TelemetryFixture
    lateinit var telemetry: ImportTelemetry
    lateinit var logger: Logger
    lateinit var events: ListAppender<ILoggingEvent>

    beforeTest {
        fixture = TelemetryFixture()
        telemetry = ImportTelemetry(fixture.meter)
        val context = LoggerFactory.getILoggerFactory() as LoggerContext
        logger = context.getLogger(ImportTelemetry::class.java)
        events = fixture.capture(logger)
    }

    afterTest {
        fixture.close()
    }

    "records imports.processed once per outcome class with the row count and destination" {
        telemetry.record(result(ImportDestinationObject.TRADES, applied = 2, rejected = 1, skipped = 1))

        val metric = fixture.metric(BusinessTelemetry.IMPORTS_PROCESSED)
        metric.unit shouldBe BusinessTelemetry.UNIT_ROWS
        val byOutcome = metric.longSumData.points.associate { point ->
            point.attributes.get(outcomeKey) to (point.attributes.get(destinationKey) to point.value)
        }
        byOutcome shouldBe mapOf(
            "applied" to ("trades" to 2L),
            "rejected" to ("trades" to 1L),
            "skipped_duplicate" to ("trades" to 1L),
        )
    }

    "keys the processed series by the import destination" {
        telemetry.record(result(ImportDestinationObject.POSITIONS, applied = 3, rejected = 0, skipped = 0))

        val destinations = fixture.metric(BusinessTelemetry.IMPORTS_PROCESSED)
            .longSumData.points
            .map { it.attributes.get(destinationKey) }
            .toSet()

        destinations shouldBe setOf("positions")
    }

    "logs one imports.applied INFO event with the id, destination, source and row counts" {
        telemetry.record(
            result(
                ImportDestinationObject.POSITIONS,
                applied = 3,
                rejected = 1,
                skipped = 2,
                id = 42,
                source = ImportSource.B3_POSITION,
            ),
        )

        val event = events.list.single()
        event.level shouldBe Level.INFO
        event.message shouldBe BusinessTelemetry.IMPORTS_APPLIED
        event.mdcPropertyMap[TelemetryAttributes.EVENT_NAME] shouldBe BusinessTelemetry.IMPORTS_APPLIED
        event.mdcPropertyMap[BusinessAttributes.IMPORT_ID] shouldBe "42"
        event.mdcPropertyMap[BusinessAttributes.IMPORT_DESTINATION] shouldBe "positions"
        event.mdcPropertyMap[BusinessAttributes.IMPORT_SOURCE] shouldBe "b3_position"
        event.mdcPropertyMap[BusinessAttributes.IMPORT_ROWS_APPLIED] shouldBe "3"
        event.mdcPropertyMap[BusinessAttributes.IMPORT_ROWS_REJECTED] shouldBe "1"
        event.mdcPropertyMap[BusinessAttributes.IMPORT_ROWS_SKIPPED] shouldBe "2"
    }

    "keeps the processed series bounded to outcome times destination" {
        val destinations = ImportDestinationObject.entries
        for (destination in destinations) {
            telemetry.record(result(destination, applied = 1, rejected = 1, skipped = 1))
        }

        val series = fixture.metric(BusinessTelemetry.IMPORTS_PROCESSED)
            .longSumData.points
            .map { it.attributes.get(outcomeKey) to it.attributes.get(destinationKey) }
            .toSet()

        series.map { it.first }.toSet() shouldBe setOf("applied", "rejected", "skipped_duplicate")
        series.map { it.second }.toSet() shouldBe
            setOf("trades", "positions", "income", "strategy_edition", "corporate_actions")
        series.size shouldBe 15
    }
})

private fun result(
    destination: ImportDestinationObject,
    applied: Int,
    rejected: Int,
    skipped: Int,
    id: Int = 1,
    source: ImportSource = ImportSource.B3_TRADES,
) = ImportApplyResult(
    record = Import(
        id = id,
        source = source,
        fileName = "neg.xlsx",
        fileHash = "a1b2c3",
        status = ImportStatus.APPLIED,
        destination = ImportDestination(destination),
        hasOriginal = true,
        createdAt = LocalDateTime.parse("2026-10-14T10:00:00"),
    ),
    applied = applied,
    rejected = rejected,
    skippedDuplicate = skipped,
)
