package dev.agner.portfolio.gateway.snapshot

import dev.agner.portfolio.gateway.benchmark.jsonHeaders
import dev.agner.portfolio.gateway.clientWith
import dev.agner.portfolio.usecase.snapshot.SnapshotFetchException
import dev.agner.portfolio.usecase.snapshot.model.SnapshotDiscovery
import dev.agner.portfolio.usecase.snapshot.model.SnapshotFund
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class BrapiSnapshotGatewayTest : StringSpec({

    "discovers the stock, FII, index and fund universe" {
        val requests = mutableListOf<HttpRequestData>()
        val universe = gateway { request ->
            requests += request
            discoveryResponse(request)
        }.discover()

        universe.stocks shouldBe listOf("PETR4", "VALE3")
        universe.fiis shouldBe listOf("HGLG11", "MXRF11", "XPML11")
        universe.indexes shouldBe SnapshotDiscovery.DEFAULT_INDEXES
        universe.funds.map { it.cnpj } shouldBe listOf("22.963.439/0001-52", "33.755.733/0001-95")
        universe.funds.all { it is SnapshotFund.Resolved } shouldBe true
        (universe.funds.first() as SnapshotFund.Resolved).name shouldContain "TREND OURO"
        universe.treasurySymbols shouldBe listOf(
            "tesouro-ipca-15082040",
            "tesouro-prefixado-01012029",
            "tesouro-selic-01032031",
        )

        val stockList = requests.filter { it.url.encodedPath == "/api/quote/list" }
        stockList shouldHaveSize 1
        stockList.single().url.parameters["type"] shouldBe "stock"
        stockList.single().headers[HttpHeaders.Authorization] shouldBe null

        val screener = requests.filter { it.url.encodedPath == "/api/v2/funds/screener" }
        screener.map { it.url.parameters["search"] } shouldBe listOf("22.963.439", "33.755.733")
        screener.forEach { it.url.parameters["assetType"] shouldBe "unlisted" }

        val treasury = requests.filter { it.url.encodedPath == "/api/v2/treasury/list" }
        treasury shouldHaveSize 1
        treasury.single().headers[HttpHeaders.Authorization] shouldBe "Bearer $TOKEN"
        treasury.single().url.parameters["limit"] shouldBe "100"
    }

    "drops fractional and stray codes from the discovered stock universe" {
        val quoteList = """
            {"stocks":[
              {"stock":"PETR4","type":"stock","subType":"stock"},
              {"stock":"PETR4F","type":"stock","subType":"stock"},
              {"stock":"SANB11","type":"stock","subType":"unit"},
              {"stock":"EQMA3B","type":"stock","subType":"stock"},
              {"stock":"ONCO11","type":"stock","subType":"stock"},
              {"stock":"BRAX","type":"stock","subType":"stock"},
              {"stock":"BSDG39","type":"stock","subType":"stock"},
              {"stock":"RAIZ55","type":"stock","subType":"stock"},
              {"stock":"AZUL97","type":"stock","subType":"unit"},
              {"stock":"MXRF11","type":"fund","subType":"fii"}
            ]}
        """.trimIndent()
        val universe = gateway { request ->
            if (request.url.encodedPath == "/api/quote/list") {
                respond(quoteList, HttpStatusCode.OK, jsonHeaders())
            } else {
                discoveryResponse(request)
            }
        }.discover()

        universe.stocks shouldBe listOf("EQMA3B", "PETR4", "SANB11")
    }

    "fails discovery loudly when no stock in the quote list is canonical" {
        val quoteList = """
            {"stocks":[
              {"stock":"PETR4F","type":"stock","subType":"stock"},
              {"stock":"MXRF11","type":"fund","subType":"fii"}
            ]}
        """.trimIndent()
        val gateway = gateway { request ->
            if (request.url.encodedPath == "/api/quote/list") {
                respond(quoteList, HttpStatusCode.OK, jsonHeaders())
            } else {
                discoveryResponse(request)
            }
        }

        shouldThrow<SnapshotFetchException> { gateway.discover() }
    }

    "paginates the FII list and pins the bearer on its requests" {
        val requests = mutableListOf<HttpRequestData>()
        gateway { request ->
            requests += request
            discoveryResponse(request)
        }.discover()

        val fiiRequests = requests.filter { it.url.encodedPath == "/api/v2/fii/list" }
        fiiRequests.map { it.url.parameters["page"] } shouldBe listOf("1", "2")
        for (request in fiiRequests) {
            request.url.parameters["limit"] shouldBe "1000"
            request.headers[HttpHeaders.Authorization] shouldBe "Bearer $TOKEN"
        }
    }

    "resolves an uncovered fund as a surfaced status, not an error" {
        val discovery = SnapshotDiscovery(fundCnpjs = listOf("11.111.111/0001-11", "33.755.733/0001-95"))
        val universe = gateway(discovery = discovery) { request ->
            if (request.url.encodedPath == "/api/v2/funds/screener" &&
                request.url.parameters["search"] == "11.111.111"
            ) {
                respond(fixtureText("brapi/funds-screener-empty.json"), HttpStatusCode.OK, jsonHeaders())
            } else {
                discoveryResponse(request)
            }
        }.discover()

        universe.funds.first() shouldBe SnapshotFund.Unresolved(cnpj = "11.111.111/0001-11")
        universe.uncoveredFunds.map { it.cnpj } shouldBe listOf("11.111.111/0001-11")
    }

    "pins the quote request URL, params and bearer and returns the raw bytes unchanged" {
        val requests = mutableListOf<HttpRequestData>()
        val expected = fixtureBytes("brapi/stocks-quote.json")
        val gateway = gateway { request ->
            requests += request
            respond(expected, HttpStatusCode.OK, jsonHeaders())
        }

        val payload = gateway.fetchRaw("api/v2/stocks/quote", mapOf("symbols" to "PETR4,VALE3"))

        val request = requests.single()
        request.url.encodedPath shouldBe "/api/v2/stocks/quote"
        request.url.parameters["symbols"] shouldBe "PETR4,VALE3"
        request.headers[HttpHeaders.Authorization] shouldBe "Bearer $TOKEN"
        payload.status shouldBe 200
        payload.bytes.contentEquals(expected) shouldBe true
    }

    "pins the current FII indicators request and returns the stored bytes unchanged" {
        val requests = mutableListOf<HttpRequestData>()
        val expected = fixtureBytes("brapi/fii-indicators.json")
        val gateway = gateway { request ->
            requests += request
            respond(expected, HttpStatusCode.OK, jsonHeaders())
        }

        val payload = gateway.fetchRaw("api/v2/fii/indicators", mapOf("symbols" to "HGLG11,MXRF11"))

        val request = requests.single()
        request.url.encodedPath shouldBe "/api/v2/fii/indicators"
        request.url.parameters["symbols"] shouldBe "HGLG11,MXRF11"
        request.headers[HttpHeaders.Authorization] shouldBe "Bearer $TOKEN"
        payload.status shouldBe 200
        payload.bytes.contentEquals(expected) shouldBe true
    }

    "pins the FII indicator history window and returns the stored bytes unchanged" {
        val requests = mutableListOf<HttpRequestData>()
        val expected = fixtureBytes("brapi/fii-indicator-history.json")
        val gateway = gateway { request ->
            requests += request
            respond(expected, HttpStatusCode.OK, jsonHeaders())
        }

        val params = mapOf(
            "symbols" to "HGLG11,MXRF11",
            "startDate" to "2016-09-01",
            "endDate" to "2026-12-13",
        )
        val payload = gateway.fetchRaw("api/v2/fii/indicators/history", params)

        val request = requests.single()
        request.url.encodedPath shouldBe "/api/v2/fii/indicators/history"
        request.url.parameters["symbols"] shouldBe "HGLG11,MXRF11"
        request.url.parameters["startDate"] shouldBe "2016-09-01"
        request.url.parameters["endDate"] shouldBe "2026-12-13"
        request.headers[HttpHeaders.Authorization] shouldBe "Bearer $TOKEN"
        payload.status shouldBe 200
        payload.bytes.contentEquals(expected) shouldBe true
    }

    "pins the FII properties reference date and returns the stored bytes unchanged" {
        val requests = mutableListOf<HttpRequestData>()
        val expected = fixtureBytes("brapi/fii-properties.json")
        val gateway = gateway { request ->
            requests += request
            respond(expected, HttpStatusCode.OK, jsonHeaders())
        }

        val params = mapOf("symbols" to "HGLG11,MXRF11", "referenceDate" to "2026-09-30")
        val payload = gateway.fetchRaw("api/v2/fii/properties", params)

        val request = requests.single()
        request.url.encodedPath shouldBe "/api/v2/fii/properties"
        request.url.parameters["symbols"] shouldBe "HGLG11,MXRF11"
        request.url.parameters["referenceDate"] shouldBe "2026-09-30"
        request.headers[HttpHeaders.Authorization] shouldBe "Bearer $TOKEN"
        payload.status shouldBe 200
        payload.bytes.contentEquals(expected) shouldBe true
    }

    "reads the token-free stock list without a bearer even when a token is configured" {
        val requests = mutableListOf<HttpRequestData>()
        val gateway = gateway { request ->
            requests += request
            respond(fixtureText("brapi/quote-list.json"), HttpStatusCode.OK, jsonHeaders())
        }

        val payload = gateway.fetchRaw("api/quote/list", emptyMap())

        payload.status shouldBe 200
        requests.single().headers[HttpHeaders.Authorization] shouldBe null
    }

    "pins each market-history request's URL, params and bearer against its committed fixture" {
        val cases = listOf(
            EndpointCase(
                fixture = "brapi/stocks-historical.json",
                endpoint = "api/v2/stocks/historical",
                params = mapOf(
                    "symbols" to "PETR4,VALE3",
                    "startDate" to "2018-01-01",
                    "endDate" to "2026-12-13",
                    "interval" to "1d",
                    "includeRaw" to "true",
                ),
            ),
            EndpointCase(
                fixture = "brapi/fii-historical.json",
                endpoint = "api/v2/fii/historical",
                params = mapOf(
                    "symbols" to "MXRF11,HGLG11",
                    "startDate" to "2018-01-01",
                    "endDate" to "2026-12-13",
                ),
            ),
            EndpointCase(
                fixture = "brapi/stock-dividends.json",
                endpoint = "api/v2/stocks/dividends",
                params = mapOf(
                    "symbols" to "PETR4",
                    "startDate" to "2018-01-01",
                    "endDate" to "2026-12-13",
                    "includeRaw" to "true",
                ),
            ),
            EndpointCase(
                fixture = "brapi/fii-dividends.json",
                endpoint = "api/v2/fii/dividends",
                params = mapOf(
                    "symbols" to "MXRF11",
                    "startDate" to "2018-01-01",
                    "endDate" to "2026-12-13",
                ),
            ),
            EndpointCase(
                fixture = "brapi/ticker-renames.json",
                endpoint = "api/v2/tickers/renames",
                params = mapOf("startDate" to "2018-01-01", "endDate" to "2026-12-13"),
            ),
        )

        for (case in cases) {
            assertPinned(case)
        }
    }

    "pins the index history symbols and composition params against the committed fixtures" {
        val cases = listOf(
            EndpointCase(
                endpoint = "api/v2/stocks/historical",
                params = mapOf(
                    "symbols" to "^BVSP,IFIX,IDIV,SMLL,IBXX",
                    "startDate" to "2018-01-01",
                    "endDate" to "2026-12-13",
                    "interval" to "1d",
                    "includeRaw" to "true",
                ),
                fixture = "brapi/index-historical.json",
            ),
            EndpointCase(
                endpoint = "api/v2/indexes/composition",
                params = mapOf("symbols" to "IBOV,IDIV,SMLL,IBXX", "limit" to "500"),
                fixture = "brapi/index-composition.json",
            ),
        )

        for (case in cases) {
            assertPinned(case)
        }
    }

    "pins the Tesouro Direto endpoints' URLs, params and bearer and returns the raw bytes unchanged" {
        val treasurySymbols = "tesouro-selic-01032031,tesouro-ipca-15082040"
        val cases = listOf(
            EndpointCase(
                endpoint = "api/v2/treasury/list",
                params = mapOf("limit" to "1000"),
                fixture = "brapi/treasury-list.json",
            ),
            EndpointCase(
                endpoint = "api/v2/treasury/indicators",
                params = mapOf("symbols" to treasurySymbols),
                fixture = "brapi/treasury-indicators.json",
            ),
            EndpointCase(
                endpoint = "api/v2/treasury/indicators/history",
                params = mapOf("symbols" to treasurySymbols, "startDate" to "2018-01-01"),
                fixture = "brapi/treasury-history.json",
            ),
        )

        for (case in cases) {
            assertPinned(case)
        }
    }

    "pins each funds endpoint's URL, params and bearer and returns the raw bytes unchanged" {
        val cnpj = "22963439000152"
        val cases = listOf(
            EndpointCase("api/v2/funds/profile", mapOf("cnpjs" to cnpj), "brapi/funds-profile.json"),
            EndpointCase("api/v2/funds/indicators", mapOf("cnpjs" to cnpj), "brapi/funds-indicators.json"),
            EndpointCase(
                "api/v2/funds/nav/history",
                mapOf("cnpjs" to cnpj, "startDate" to "2018-01-01", "limit" to "1000"),
                "brapi/funds-nav-history.json",
            ),
            EndpointCase(
                "api/v2/funds/portfolio",
                mapOf("cnpjs" to cnpj, "limit" to "1000"),
                "brapi/funds-portfolio.json",
            ),
            EndpointCase(
                "api/v2/funds/holdings",
                mapOf("cnpjs" to cnpj, "limit" to "500"),
                "brapi/funds-holdings.json",
            ),
            EndpointCase(
                "api/v2/funds/exposure",
                mapOf("positions" to "$cnpj:10000", "limit" to "500"),
                "brapi/funds-exposure.json",
            ),
        )

        for (case in cases) {
            assertPinned(case)
        }
    }

    "a 429 carries the Retry-After so the service can back off" {
        val headers = Headers.build {
            append(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            append(HttpHeaders.RetryAfter, "3")
        }
        val gateway = gateway { respond("", HttpStatusCode.TooManyRequests, headers) }

        val error = shouldThrow<SnapshotFetchException> {
            gateway.fetchRaw("api/v2/stocks/quote", mapOf("symbols" to "PETR4"))
        }

        error.status shouldBe 429
        error.retryAfterSeconds shouldBe 3
        error.retryable shouldBe true
    }

    "honours an HTTP-date Retry-After" {
        val fixed = Instant.parse("2026-12-13T00:00:00Z")
        val clock = Clock.fixed(fixed, ZoneOffset.UTC)
        val retryAt = DateTimeFormatter.RFC_1123_DATE_TIME.format(
            ZonedDateTime.ofInstant(fixed.plusSeconds(7), ZoneOffset.UTC),
        )
        val headers = Headers.build {
            append(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            append(HttpHeaders.RetryAfter, retryAt)
        }
        val gateway = gateway(clock = clock) { respond("", HttpStatusCode.TooManyRequests, headers) }

        val error = shouldThrow<SnapshotFetchException> {
            gateway.fetchRaw("api/v2/stocks/quote", mapOf("symbols" to "PETR4"))
        }

        error.retryAfterSeconds shouldBe 7
    }

    "a 403 is a non-retryable failure" {
        val gateway = gateway { respondError(HttpStatusCode.Forbidden) }

        val error = shouldThrow<SnapshotFetchException> { gateway.fetchRaw("api/quote/list", emptyMap()) }

        error.status shouldBe 403
        error.retryable shouldBe false
    }

    "a transport failure is a retryable fetch failure" {
        val gateway = gateway { throw IOException("connection reset") }

        val error = shouldThrow<SnapshotFetchException> { gateway.fetchRaw("api/quote/list", emptyMap()) }

        error.status shouldBe null
        error.retryable shouldBe true
    }
})

private const val HOST = "https://brapi.dev"
private const val TOKEN = "secret"

private fun gateway(
    token: String = TOKEN,
    discovery: SnapshotDiscovery = SnapshotDiscovery(),
    clock: Clock = Clock.systemUTC(),
    handler: MockRequestHandler,
) = BrapiSnapshotGateway(clientWith(handler), HOST, token, discovery, clock)

private fun MockRequestHandleScope.discoveryResponse(request: HttpRequestData): HttpResponseData {
    val parameters = request.url.parameters
    return when {
        request.url.encodedPath == "/api/quote/list" ->
            respond(fixtureText("brapi/quote-list.json"), HttpStatusCode.OK, jsonHeaders())

        request.url.encodedPath == "/api/v2/fii/list" && parameters["page"] == "1" ->
            respond(fixtureText("brapi/fii-list-1.json"), HttpStatusCode.OK, jsonHeaders())

        request.url.encodedPath == "/api/v2/fii/list" ->
            respond(fixtureText("brapi/fii-list-2.json"), HttpStatusCode.OK, jsonHeaders())

        request.url.encodedPath == "/api/v2/funds/screener" && parameters["search"] == "22.963.439" ->
            respond(fixtureText("brapi/funds-screener-22963439.json"), HttpStatusCode.OK, jsonHeaders())

        request.url.encodedPath == "/api/v2/funds/screener" && parameters["search"] == "33.755.733" ->
            respond(fixtureText("brapi/funds-screener-33755733.json"), HttpStatusCode.OK, jsonHeaders())

        request.url.encodedPath == "/api/v2/treasury/list" ->
            respond(fixtureText("brapi/treasury-list.json"), HttpStatusCode.OK, jsonHeaders())

        else -> respondError(HttpStatusCode.NotFound)
    }
}

private data class EndpointCase(
    val endpoint: String,
    val params: Map<String, String>,
    val fixture: String,
)

private suspend fun assertPinned(case: EndpointCase) {
    val requests = mutableListOf<HttpRequestData>()
    val expected = fixtureBytes(case.fixture)
    val payload = gateway { request ->
        requests += request
        respond(expected, HttpStatusCode.OK, jsonHeaders())
    }.fetchRaw(case.endpoint, case.params)

    withClue(case.fixture) {
        val request = requests.single()
        request.url.encodedPath shouldBe "/${case.endpoint}"
        case.params.forEach { (name, value) -> request.url.parameters[name] shouldBe value }
        request.headers[HttpHeaders.Authorization] shouldBe "Bearer $TOKEN"
        payload.status shouldBe 200
        payload.bytes.contentEquals(expected) shouldBe true
    }
}
private fun fixtureFile(path: String): File = File(
    System.getProperty("contractsDir")
        ?: error("contractsDir system property is not set; see backend/build.gradle.kts"),
).resolve(path)

private fun fixtureText(path: String): String = fixtureFile(path).readText()

private fun fixtureBytes(path: String): ByteArray = fixtureFile(path).readBytes()
