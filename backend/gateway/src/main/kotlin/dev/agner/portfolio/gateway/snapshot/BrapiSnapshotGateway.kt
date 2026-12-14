package dev.agner.portfolio.gateway.snapshot

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import dev.agner.portfolio.usecase.snapshot.SnapshotFetchException
import dev.agner.portfolio.usecase.snapshot.SnapshotPlanner
import dev.agner.portfolio.usecase.snapshot.gateway.IBrapiSnapshotSource
import dev.agner.portfolio.usecase.snapshot.gateway.SnapshotPayload
import dev.agner.portfolio.usecase.snapshot.model.SnapshotDiscovery
import dev.agner.portfolio.usecase.snapshot.model.SnapshotFund
import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import java.time.Clock
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

// brapi.dev's snapshot source: it resolves the catalog universe (the token-free stock list, the
// paginated FII list and the funds screener for the named funds) and returns each archive chunk's
// raw response bytes unchanged. A CLI-only adapter, constructed by `bin/snapshot` rather than a
// Spring bean — the archive never runs inside the app.
class BrapiSnapshotGateway(
    private val client: HttpClient,
    private val host: String,
    private val token: String,
    private val discovery: SnapshotDiscovery = SnapshotDiscovery(),
    private val clock: Clock = Clock.systemUTC(),
) : IBrapiSnapshotSource {

    // The provider's payload is camelCase; the app's shared mapper is SNAKE_CASE, so brapi gets its
    // own reader. Only discovery parses — the archived chunk bytes are never decoded.
    private val mapper = ObjectMapper()
        .registerKotlinModule()
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)

    override suspend fun discover(): SnapshotUniverse {
        val stocks = decode<QuoteListResponse>(
            STOCK_LIST_ENDPOINT,
            mapOf(SnapshotPlanner.TYPE_PARAM to SnapshotPlanner.STOCK_TYPE),
            "quote/list",
        )
            .stocks.orEmpty()
            .filter { it.isCanonicalStock() }
            .mapNotNull { it.stock }
        if (stocks.isEmpty()) {
            throw SnapshotFetchException("brapi quote/list returned no canonical stocks")
        }
        return SnapshotUniverse(
            stocks = stocks.distinct().sorted(),
            fiis = fetchFiiSymbols().distinct().sorted(),
            indexes = discovery.indexCodes,
            funds = discovery.fundCnpjs.map { resolveFund(it) },
            treasurySymbols = fetchTreasurySymbols().distinct().sorted(),
        )
    }

    override suspend fun fetchRaw(endpoint: String, params: Map<String, String>): SnapshotPayload {
        val response = try {
            client.get(host) {
                url {
                    appendPathSegments(*endpoint.split('/').toTypedArray())
                    params.forEach { (name, value) -> parameter(name, value) }
                }
                // The stock list is the one token-free endpoint; every other call carries the Pro
                // token, so omitting the header there keeps the "token-free" contract honest.
                if (token.isNotBlank() && endpoint != STOCK_LIST_ENDPOINT) {
                    header(HttpHeaders.Authorization, "Bearer $token")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw SnapshotFetchException(
                reason = "brapi request to $endpoint failed: ${e.message ?: e.javaClass.simpleName}",
                cause = e,
            )
        }
        if (!response.status.isSuccess()) throw response.failure(endpoint)
        return SnapshotPayload(status = response.status.value, bytes = response.bodyAsBytes())
    }

    // brapi's `quote/list?type=stock` mixes canonical equities with fractional market codes
    // (`PETR4F`), mislabeled BDR/ETF codes (`BSDG39`), units listed as stocks (`ONCO11`) and stray
    // codes (`BRAX`); the stock-only endpoints reject those, so discovery keeps only canonical B3
    // share and unit shapes.
    private fun QuoteListStock.isCanonicalStock(): Boolean {
        val symbol = stock ?: return false
        return type == SnapshotPlanner.STOCK_TYPE &&
            when (subType) {
                "stock" -> CANONICAL_SHARE_CODE.matches(symbol)
                "unit" -> CANONICAL_UNIT_CODE.matches(symbol)
                else -> false
            }
    }

    private suspend fun fetchFiiSymbols(): List<String> = fetchSymbolPages(
        pageSize = FII_PAGE_SIZE,
        maxPages = MAX_FII_PAGES,
        fetch = { params -> decode<FiiListResponse>(FII_LIST_ENDPOINT, params, "fii/list") },
        symbols = { it.fiis.orEmpty().map { fii -> fii.symbol } },
        hasNext = { it.hasNextPage },
    )

    // The Tesouro Direto title list is the source of the per-title indicators and history codes; the
    // archive itself fetches the current curves, so discovery only needs each title's `symbol`.
    private suspend fun fetchTreasurySymbols(): List<String> = fetchSymbolPages(
        pageSize = TREASURY_PAGE_SIZE,
        maxPages = MAX_TREASURY_PAGES,
        fetch = { params -> decode<TreasuryListResponse>(TREASURY_LIST_ENDPOINT, params, "treasury/list") },
        symbols = { it.results.orEmpty().map { item -> item.symbol } },
        hasNext = { it.hasNextPage },
    )

    // Drives a paginated symbol list to its last page, bounded by `maxPages` so a provider that never
    // clears `hasNextPage` cannot loop forever. Shared by the FII list and the treasury title list.
    private suspend fun <T> fetchSymbolPages(
        pageSize: Int,
        maxPages: Int,
        fetch: suspend (Map<String, String>) -> T,
        symbols: (T) -> List<String?>,
        hasNext: (T) -> Boolean,
    ): List<String> = buildList {
        var page = 1
        do {
            val response = fetch(mapOf(PAGE_PARAM to page.toString(), LIMIT_PARAM to pageSize.toString()))
            addAll(symbols(response).mapNotNull { it })
            page++
        } while (hasNext(response) && page <= maxPages)
    }

    private suspend fun resolveFund(cnpj: String): SnapshotFund {
        val response = decode<FundScreenerResponse>(
            endpoint = FUNDS_SCREENER_ENDPOINT,
            params = mapOf(ASSET_TYPE_PARAM to UNLISTED_ASSET_TYPE, SEARCH_PARAM to cnpj.substringBefore('/')),
            path = "funds/screener",
        )
        val name = response.results.orEmpty().firstOrNull()?.name
        return if (name != null) SnapshotFund.Resolved(cnpj, name) else SnapshotFund.Unresolved(cnpj)
    }

    private suspend inline fun <reified T> decode(
        endpoint: String,
        params: Map<String, String>,
        path: String,
    ): T {
        val payload = fetchRaw(endpoint, params)
        return try {
            mapper.readValue(String(payload.bytes, Charsets.UTF_8), T::class.java)
        } catch (e: Exception) {
            throw SnapshotFetchException(reason = "brapi returned an unreadable $path payload", cause = e)
        }
    }

    private fun HttpResponse.failure(endpoint: String): SnapshotFetchException = SnapshotFetchException(
        reason = "brapi returned ${status.value} for $endpoint",
        status = status.value,
        retryAfterSeconds = retryAfterSeconds(headers[HttpHeaders.RetryAfter]),
    )

    // `Retry-After` is either a delay-seconds integer or an HTTP-date; both are honoured so a 429
    // never silently falls back to the exponential default when the provider states a wait.
    private fun retryAfterSeconds(value: String?): Long? = value?.let {
        it.trim().toLongOrNull()
            ?: runCatching {
                val target = ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
                Duration.between(clock.instant(), target).seconds.coerceAtLeast(0)
            }.getOrNull()
    }

    private companion object {
        const val STOCK_LIST_ENDPOINT = "api/quote/list"
        val CANONICAL_SHARE_CODE = Regex("^[A-Z0-9]{4}[3-9]B?$")
        val CANONICAL_UNIT_CODE = Regex("^[A-Z]{4}11$")
        const val FII_LIST_ENDPOINT = "api/v2/fii/list"
        const val FUNDS_SCREENER_ENDPOINT = "api/v2/funds/screener"
        const val TREASURY_LIST_ENDPOINT = "api/v2/treasury/list"
        const val PAGE_PARAM = "page"
        const val LIMIT_PARAM = "limit"
        const val FII_PAGE_SIZE = 1000
        const val MAX_FII_PAGES = 100
        const val TREASURY_PAGE_SIZE = 100
        const val MAX_TREASURY_PAGES = 100
        const val ASSET_TYPE_PARAM = "assetType"
        const val SEARCH_PARAM = "search"
        const val UNLISTED_ASSET_TYPE = "unlisted"
    }
}

private data class QuoteListResponse(val stocks: List<QuoteListStock>? = null)

private data class QuoteListStock(val stock: String? = null, val type: String? = null, val subType: String? = null)

private data class FiiListResponse(val fiis: List<FiiListEntry>? = null, val pagination: FiiPagination? = null) {
    val hasNextPage: Boolean get() = pagination?.hasNextPage == true
}

private data class FiiListEntry(val symbol: String? = null)

private data class FiiPagination(val hasNextPage: Boolean? = null)

private data class FundScreenerResponse(val results: List<FundScreenerResult>? = null)

private data class FundScreenerResult(val name: String? = null)

private data class TreasuryListResponse(
    val results: List<TreasuryListEntry>? = null,
    val pagination: TreasuryPagination? = null,
) {
    val hasNextPage: Boolean get() = pagination?.hasNextPage == true
}

private data class TreasuryListEntry(val symbol: String? = null)

private data class TreasuryPagination(val hasNextPage: Boolean? = null)
