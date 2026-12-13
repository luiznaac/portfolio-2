package dev.agner.portfolio.gateway.index

import dev.agner.portfolio.gateway.sgs.fetchSgsSeries
import dev.agner.portfolio.usecase.commons.brazilianLocalDateFormat
import dev.agner.portfolio.usecase.index.gateway.IIndexValueGateway
import dev.agner.portfolio.usecase.index.model.IndexId
import dev.agner.portfolio.usecase.index.model.TheirIndexValue
import io.ktor.client.HttpClient
import kotlinx.datetime.LocalDate
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service

@Service
class BacenGateway(
    private val client: HttpClient,
    @param:Value("\${gateways.bacen.host}") private val host: String,
) : IIndexValueGateway {

    override suspend fun getIndexValuesForDateRange(indexId: IndexId, from: LocalDate, to: LocalDate) =
        client.fetchSgsSeries(host, indexId.getBacenCode(), from, to, "BCB SGS ${indexId.name} series")
            .map { TheirIndexValue(date = brazilianLocalDateFormat.parse(it.data), observation = it.valor) }
}

private fun IndexId.getBacenCode() = when (this) {
    IndexId.CDI -> 11
    IndexId.IPCA -> 433
    IndexId.SELIC -> 12
}
