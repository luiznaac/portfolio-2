package dev.agner.portfolio.gateway.sgs

import dev.agner.portfolio.gateway.configuration.transportErrorType
import dev.agner.portfolio.usecase.commons.BusinessTelemetry
import dev.agner.portfolio.usecase.commons.SourceFetchException
import dev.agner.portfolio.usecase.commons.brazilianLocalDateFormat
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.http.path
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.format
import java.math.BigDecimal

// The one BCB SGS response shape both adapters read.
internal data class SgsObservation(val data: String, val valor: BigDecimal)

// The one BCB SGS request both adapters share (`/dados/serie/bcdata.sgs.<code>/dados`): an absent
// series (404) is empty-as-designed, while a non-OK status, an unreadable payload or a transport
// failure is a classified [SourceFetchException].
internal suspend fun HttpClient.fetchSgsSeries(
    host: String,
    code: Int,
    from: LocalDate,
    to: LocalDate,
    label: String,
): List<SgsObservation> {
    val response = try {
        get(host) {
            url {
                path("/dados/serie/bcdata.sgs.$code/dados")
                parameter("formato", "json")
                parameter("dataInicial", from.format(brazilianLocalDateFormat))
                parameter("dataFinal", to.format(brazilianLocalDateFormat))
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SourceFetchException("$label could not be fetched", e.transportErrorType(), e)
    }

    return when (response.status) {
        HttpStatusCode.OK -> response.bodyOrFail(label)
        HttpStatusCode.NotFound -> emptyList()
        else -> throw SourceFetchException(
            "$label answered HTTP ${response.status.value}",
            BusinessTelemetry.errorTypeForStatus(response.status.value),
        )
    }
}

private suspend fun HttpResponse.bodyOrFail(label: String): List<SgsObservation> = try {
    body<List<SgsObservation>>()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    throw SourceFetchException(
        "$label returned an unreadable payload",
        BusinessTelemetry.ERROR_TYPE_INVALID_PAYLOAD,
        e,
    )
}
