package dev.agner.portfolio.usecase.commons

import dev.agner.portfolio.usecase.TelemetryFixture
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.opentelemetry.api.common.Attributes

// The catalog is the one place a business signal is named, so this invariant runs over the whole
// declared counter set: a bounded unit and attribute set, and none of the log-only keys a counter
// must never carry (`error.type`, a request id, or an entity id).
class BusinessTelemetryTest : StringSpec({

    "every business counter is bounded and carries no error.type, request.id or entity id" {
        for (counter in BusinessTelemetry.COUNTERS) {
            withClue(counter.name) {
                val units = setOf(BusinessTelemetry.UNIT_EVENTS, BusinessTelemetry.UNIT_ROWS)
                withClue("unit ${counter.unit}") { (counter.unit in units) shouldBe true }

                withClue("at most $MAX_METRIC_ATTRIBUTES attributes") {
                    (counter.attributes.size <= MAX_METRIC_ATTRIBUTES) shouldBe true
                }

                counter.attributes shouldNotContain TelemetryAttributes.ERROR_TYPE
                counter.attributes shouldNotContain TelemetryAttributes.REQUEST_ID
                withClue("entity ids stay log-only") {
                    counter.attributes
                        .filter { it.endsWith(ID_SUFFIX) && it != BusinessAttributes.INDEX_ID } shouldBe emptyList()
                }
            }
        }
    }

    "every declared counter records through the shared harness with exactly its declared attributes" {
        val fixture = TelemetryFixture()
        try {
            for (counter in BusinessTelemetry.COUNTERS) {
                val attributes = Attributes.builder().apply {
                    for (key in counter.attributes) put(key, "x")
                }.build()
                fixture.meter.counterBuilder(counter.name)
                    .setUnit(counter.unit)
                    .build()
                    .add(1, attributes)
            }

            for (counter in BusinessTelemetry.COUNTERS) {
                val metric = fixture.metric(counter.name)
                withClue(counter.name) {
                    metric.unit shouldBe counter.unit
                    metric.longSumData.points.single()
                        .attributes.asMap().keys.map { it.key }.toSet() shouldBe counter.attributes
                }
            }
        } finally {
            fixture.close()
        }
    }
})

private const val MAX_METRIC_ATTRIBUTES = 5
private const val ID_SUFFIX = ".id"
