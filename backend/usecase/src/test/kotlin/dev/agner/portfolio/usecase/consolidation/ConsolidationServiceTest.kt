package dev.agner.portfolio.usecase.consolidation

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import dev.agner.portfolio.usecase.InlineTransaction
import dev.agner.portfolio.usecase.TelemetryFixture
import dev.agner.portfolio.usecase.commons.BusinessAttributes
import dev.agner.portfolio.usecase.commons.BusinessTelemetry
import dev.agner.portfolio.usecase.commons.SourceFetchException
import dev.agner.portfolio.usecase.schedule.ScheduleService
import dev.agner.portfolio.usecase.schedule.gateway.IScheduleGateway
import dev.agner.portfolio.usecase.schedule.model.ScheduleContext
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.metrics.Meter
import org.slf4j.LoggerFactory

class ConsolidationServiceTest : StringSpec({

    "records one scheduled counter per accepted job and a per-type event with the count" {
        val fixture = TelemetryFixture()
        val events = fixture.capture(LoggerFactory.getLogger(ConsolidationService::class.java) as Logger)
        val gateway = RecordingScheduleGateway()
        val service = service(
            meter = fixture.meter,
            consolidators = listOf(
                RecordingConsolidator(ProductType.BOND, listOf(1, 2)),
                RecordingConsolidator(ProductType.CHECKING_ACCOUNT, emptyList()),
            ),
            scheduleService = ScheduleService(gateway, HOST),
        )
        try {
            service.scheduleConsolidations() shouldBe mapOf(
                ProductType.BOND to listOf(1, 2),
                ProductType.CHECKING_ACCOUNT to emptyList(),
            )

            gateway.endpoints shouldContainExactlyInAnyOrder
                listOf("/consolidations/BOND/1", "/consolidations/BOND/2")
            val points = fixture.metric(BusinessTelemetry.CONSOLIDATIONS_SCHEDULED).longSumData.points
            points.single().value shouldBe 2
            points.single().attributes.get(PRODUCT_TYPE) shouldBe "bond"

            val typeEvents = events.list.filter { it.message == BusinessTelemetry.CONSOLIDATIONS_SCHEDULED }
            typeEvents.size shouldBe 2
            typeEvents.forEach { it.level shouldBe Level.INFO }
            typeEvents.single { it.mdcPropertyMap[BusinessAttributes.PRODUCT_TYPE] == "bond" }
                .mdcPropertyMap[BusinessAttributes.PRODUCTS_SCHEDULED] shouldBe "2"
            typeEvents.single { it.mdcPropertyMap[BusinessAttributes.PRODUCT_TYPE] == "checking_account" }
                .mdcPropertyMap[BusinessAttributes.PRODUCTS_SCHEDULED] shouldBe "0"
        } finally {
            fixture.close()
        }
    }

    "records no scheduled signal when the gateway rejects a registration" {
        val fixture = TelemetryFixture()
        val events = fixture.capture(LoggerFactory.getLogger(ConsolidationService::class.java) as Logger)
        val service = service(
            meter = fixture.meter,
            consolidators = listOf(RecordingConsolidator(ProductType.BOND, listOf(1))),
            scheduleService = ScheduleService(RejectingScheduleGateway(), HOST),
        )
        try {
            shouldThrow<SourceFetchException> { service.scheduleConsolidations() }

            events.list.filter { it.message == BusinessTelemetry.CONSOLIDATIONS_SCHEDULED }.shouldBeEmpty()
            fixture.metrics().filter { it.name == BusinessTelemetry.CONSOLIDATIONS_SCHEDULED }.shouldBeEmpty()
        } finally {
            fixture.close()
        }
    }

    "records one completed counter and INFO event per consolidation after the transaction commits" {
        val fixture = TelemetryFixture()
        val events = fixture.capture(LoggerFactory.getLogger(ConsolidationService::class.java) as Logger)
        val consolidated = mutableListOf<Int>()
        val service = service(
            meter = fixture.meter,
            consolidators = listOf(
                RecordingConsolidator(ProductType.BOND, emptyList()) { consolidated += it },
            ),
            scheduleService = ScheduleService(RecordingScheduleGateway(), HOST),
        )
        try {
            service.consolidateProduct(42, ProductType.BOND)

            consolidated shouldContainExactly listOf(42)
            val points = fixture.metric(BusinessTelemetry.CONSOLIDATIONS_COMPLETED).longSumData.points
            points.single().value shouldBe 1
            points.single().attributes.get(PRODUCT_TYPE) shouldBe "bond"
            val event = events.list.single { it.message == BusinessTelemetry.CONSOLIDATIONS_COMPLETED }
            event.level shouldBe Level.INFO
            event.mdcPropertyMap[BusinessAttributes.PRODUCT_TYPE] shouldBe "bond"
            event.mdcPropertyMap[BusinessAttributes.PRODUCT_ID] shouldBe "42"
        } finally {
            fixture.close()
        }
    }

    "records no completed signal when the consolidation fails before commit" {
        val fixture = TelemetryFixture()
        val events = fixture.capture(LoggerFactory.getLogger(ConsolidationService::class.java) as Logger)
        val failing = object : ProductConsolidator<Int> {
            override val type = ProductType.BOND
            override suspend fun getConsolidatableIds() = emptyList<Int>()
            override suspend fun buildContext(productId: Int) = productId
            override suspend fun consolidate(ctx: Int): Unit = throw IllegalStateException("rollback")
        }
        val service = service(
            meter = fixture.meter,
            consolidators = listOf(failing),
            scheduleService = ScheduleService(RecordingScheduleGateway(), HOST),
        )
        try {
            shouldThrow<IllegalStateException> { service.consolidateProduct(42, ProductType.BOND) }

            events.list.filter { it.message == BusinessTelemetry.CONSOLIDATIONS_COMPLETED }.shouldBeEmpty()
            fixture.metrics().filter { it.name == BusinessTelemetry.CONSOLIDATIONS_COMPLETED }.shouldBeEmpty()
        } finally {
            fixture.close()
        }
    }
})

private fun service(
    meter: Meter,
    consolidators: List<ProductConsolidator<*>>,
    scheduleService: ScheduleService,
) = ConsolidationService(
    consolidators = consolidators.toSet(),
    scheduleService = scheduleService,
    transaction = InlineTransaction(),
    meter = meter,
)

private class RecordingConsolidator(
    override val type: ProductType,
    private val ids: List<Int>,
    private val onConsolidate: (Int) -> Unit = {},
) : ProductConsolidator<Int> {

    override suspend fun getConsolidatableIds(): List<Int> = ids

    override suspend fun buildContext(productId: Int): Int = productId

    override suspend fun consolidate(ctx: Int) {
        onConsolidate(ctx)
    }
}

private class RecordingScheduleGateway : IScheduleGateway {

    val endpoints = mutableListOf<String>()

    override suspend fun scheduleOneTimeJob(context: ScheduleContext) {
        endpoints += context.endpoint
    }
}

private class RejectingScheduleGateway : IScheduleGateway {

    override suspend fun scheduleOneTimeJob(context: ScheduleContext) {
        throw SourceFetchException("chameidor rejected the one-time job registration", "502")
    }
}

private val PRODUCT_TYPE = AttributeKey.stringKey(BusinessAttributes.PRODUCT_TYPE)
private const val HOST = "portfolio:8080"
