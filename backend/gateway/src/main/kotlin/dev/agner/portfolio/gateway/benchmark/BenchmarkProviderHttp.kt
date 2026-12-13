package dev.agner.portfolio.gateway.benchmark

import dev.agner.portfolio.gateway.configuration.transportErrorType
import dev.agner.portfolio.usecase.commons.BusinessTelemetry
import dev.agner.portfolio.usecase.commons.SourceFetchException
import dev.agner.portfolio.usecase.performance.benchmark.BenchmarkIndex
import dev.agner.portfolio.usecase.performance.benchmark.BenchmarkObservation
import dev.agner.portfolio.usecase.performance.benchmark.BenchmarkSource
import io.ktor.client.call.body
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

// A provider window plus the identity used in its failure message, so the two HTTP chain adapters
// share the same "a window the provider cannot serve is a classified failure, an empty payload is
// not" rule.
internal data class ProviderWindow(
    val source: BenchmarkSource,
    val index: BenchmarkIndex,
    val from: LocalDate,
    val to: LocalDate,
)

// The typed failure a chain adapter raises when the request itself cannot complete. The store
// records `data.source.failed` once at its boundary and lets the remaining sources continue.
internal suspend fun <T> fetchBenchmarkWindow(label: String, block: suspend () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: SourceFetchException) {
    throw e
} catch (e: Exception) {
    throw SourceFetchException("$label could not be fetched", e.transportErrorType(), e)
}

internal suspend inline fun <reified T> HttpResponse.benchmarkObservationsOrFail(
    window: ProviderWindow,
    parse: (T) -> List<BenchmarkObservation>,
): List<BenchmarkObservation> = when (status) {
    HttpStatusCode.OK -> try {
        parse(body())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SourceFetchException(
            "${window.source} returned an unreadable payload for ${window.index}",
            BusinessTelemetry.ERROR_TYPE_INVALID_PAYLOAD,
            e,
        )
    }

    else -> throw SourceFetchException(
        "${window.source} answered HTTP ${status.value} for ${window.index} between ${window.from} and ${window.to}",
        BusinessTelemetry.errorTypeForStatus(status.value),
    )
}

@OptIn(ExperimentalTime::class)
internal fun epochSecondsToUtcDate(seconds: Long): LocalDate =
    Instant.fromEpochSeconds(seconds).toLocalDateTime(TimeZone.UTC).date
