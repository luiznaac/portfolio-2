package dev.agner.portfolio.gateway.benchmark

import dev.agner.portfolio.gateway.sgs.fetchSgsSeries
import dev.agner.portfolio.usecase.commons.brazilianLocalDateFormat
import dev.agner.portfolio.usecase.performance.benchmark.BenchmarkIndex
import dev.agner.portfolio.usecase.performance.benchmark.BenchmarkObservation
import dev.agner.portfolio.usecase.performance.benchmark.BenchmarkSource
import dev.agner.portfolio.usecase.performance.gateway.IBenchmarkSeriesSource
import io.ktor.client.HttpClient
import kotlinx.datetime.LocalDate
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service

// BCB SGS: the official, free, key-less source for the rate indexes. `/dados/serie/bcdata.sgs.<code>/dados`
// returns `[{data, valor}]` for the requested interval. The index's own code (CDI 12, IPCA 433) comes
// from the domain enum so the URL is the only place the number appears. IBOV is not an SGS series.
@Service
class BcbSgsGateway(
    private val client: HttpClient,
    @param:Value("\${gateways.sgs.host}") private val host: String,
) : IBenchmarkSeriesSource {

    override val source = BenchmarkSource.SGS
    override val order = 10
    override val indexes = setOf(BenchmarkIndex.CDI, BenchmarkIndex.IPCA)

    override suspend fun fetchSeries(
        index: BenchmarkIndex,
        from: LocalDate,
        to: LocalDate,
    ): List<BenchmarkObservation> = client.fetchSgsSeries(host, index.sgsCode, from, to, "BCB SGS ${index.name} series")
        .map { BenchmarkObservation(date = brazilianLocalDateFormat.parse(it.data), value = it.valor) }
}
