package dev.agner.portfolio.gateway.index

import dev.agner.portfolio.gateway.benchmark.jsonHeaders
import dev.agner.portfolio.gateway.clientWith
import dev.agner.portfolio.usecase.commons.BusinessTelemetry
import dev.agner.portfolio.usecase.commons.SourceFetchException
import dev.agner.portfolio.usecase.index.model.IndexId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.LocalDate
import java.io.IOException
import java.math.BigDecimal

class BacenGatewayTest : StringSpec({

    val from = LocalDate.parse("2026-01-01")
    val to = LocalDate.parse("2026-01-31")

    "reads the SELIC series 12 as domain values" {
        val requested = mutableListOf<String>()
        val gateway = BacenGateway(
            clientWith { request ->
                requested += request.url.toString()
                respond(
                    """[{"data":"02/01/2026","valor":"0.05"},{"data":"03/01/2026","valor":"0.06"}]""",
                    HttpStatusCode.OK,
                    jsonHeaders(),
                )
            },
            HOST,
        )

        val values = gateway.getIndexValuesForDateRange(IndexId.SELIC, from, to)

        requested.single().startsWith("$HOST/dados/serie/bcdata.sgs.12/dados") shouldBe true
        values.map { it.date } shouldBe listOf(LocalDate.parse("2026-01-02"), LocalDate.parse("2026-01-03"))
        values.first().observation.compareTo(BigDecimal("0.05")) shouldBe 0
    }

    "an absent series is an empty list, not a failure" {
        val gateway = BacenGateway(clientWith { respondError(HttpStatusCode.NotFound) }, HOST)

        gateway.getIndexValuesForDateRange(IndexId.IPCA, from, to) shouldBe emptyList()
    }

    "a non-OK status is a classified failure" {
        val gateway = BacenGateway(clientWith { respondError(HttpStatusCode.BadGateway) }, HOST)

        shouldThrow<SourceFetchException> {
            gateway.getIndexValuesForDateRange(IndexId.IPCA, from, to)
        }.errorType shouldBe "502"
    }

    "a transport failure is a connection failure" {
        val gateway = BacenGateway(clientWith { throw IOException("connection refused") }, HOST)

        shouldThrow<SourceFetchException> {
            gateway.getIndexValuesForDateRange(IndexId.CDI, from, to)
        }.errorType shouldBe BusinessTelemetry.ERROR_TYPE_CONNECTION
    }
})

private const val HOST = "https://api.bcb.gov.br"
