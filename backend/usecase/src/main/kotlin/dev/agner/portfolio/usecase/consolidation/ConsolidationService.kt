package dev.agner.portfolio.usecase.consolidation

import dev.agner.portfolio.usecase.commons.BusinessAttributes
import dev.agner.portfolio.usecase.commons.BusinessTelemetry
import dev.agner.portfolio.usecase.commons.event
import dev.agner.portfolio.usecase.commons.logger
import dev.agner.portfolio.usecase.commons.mapAsync
import dev.agner.portfolio.usecase.commons.mapAsyncDeferred
import dev.agner.portfolio.usecase.configuration.ITransactionTemplate
import dev.agner.portfolio.usecase.schedule.ScheduleService
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.metrics.Meter
import kotlinx.coroutines.awaitAll
import org.springframework.stereotype.Service

@Service
class ConsolidationService(
    private val consolidators: Set<ProductConsolidator<*>>,
    private val scheduleService: ScheduleService,
    private val transaction: ITransactionTemplate,
    meter: Meter,
) {

    private val log = logger()

    private val scheduled = meter.counterBuilder(BusinessTelemetry.CONSOLIDATIONS_SCHEDULED)
        .setDescription("One-time consolidation jobs the chameidor gateway accepted")
        .setUnit(BusinessTelemetry.UNIT_EVENTS)
        .build()

    private val completed = meter.counterBuilder(BusinessTelemetry.CONSOLIDATIONS_COMPLETED)
        .setDescription("Consolidations that persisted their product")
        .setUnit(BusinessTelemetry.UNIT_EVENTS)
        .build()

    suspend fun scheduleConsolidations(): Map<ProductType, List<Int>> =
        consolidators
            .mapAsync { it.type to it.getConsolidatableIds() }
            .mapAsyncDeferred { (type, ids) -> type to scheduleType(type, ids) }
            .awaitAll()
            .toMap()

    // One counter per accepted registration; the per-type event lands only after every one of the
    // type's registrations completed. A registration the gateway rejects raises, so its own increment
    // never happens and the type gets no summary event.
    private suspend fun scheduleType(type: ProductType, ids: List<Int>): List<Int> {
        ids.mapAsync { id ->
            scheduleService.scheduleProductConsolidation(id, type)
            scheduled.add(1, productAttributes(type))
        }.awaitAll()
        log.event(
            BusinessTelemetry.CONSOLIDATIONS_SCHEDULED,
            BusinessAttributes.PRODUCT_TYPE to type.token(),
            BusinessAttributes.PRODUCTS_SCHEDULED to ids.size,
        )
        return ids
    }

    // The signal rides the return, never the transaction body: a rollback emits nothing.
    suspend fun consolidateProduct(productId: Int, type: ProductType) {
        transaction.execute {
            with(consolidators.first { it.type == type }) {
                consolidate(buildContext(productId))
            }
        }
        completed.add(1, productAttributes(type))
        log.event(
            BusinessTelemetry.CONSOLIDATIONS_COMPLETED,
            BusinessAttributes.PRODUCT_TYPE to type.token(),
            BusinessAttributes.PRODUCT_ID to productId,
        )
    }

    private fun productAttributes(type: ProductType) = Attributes.of(PRODUCT_TYPE, type.token())
}

// The bounded `product.type` value the catalog declares.
private fun ProductType.token() = name.lowercase()

private val PRODUCT_TYPE = AttributeKey.stringKey(BusinessAttributes.PRODUCT_TYPE)
