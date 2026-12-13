package dev.agner.portfolio.gateway.configuration

import dev.agner.portfolio.usecase.commons.BusinessTelemetry
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException as KtorSocketTimeoutException

// The bounded `error.type` for a transport failure: a timeout is `timeout`, and every other
// unreachable or aborted exchange is `connection`. Adapters wrap the thrown exception in their
// typed source-fetch failure with this value; the raw message never reaches the vocabulary.
internal fun Throwable.transportErrorType(): String =
    if (isTimeout()) BusinessTelemetry.ERROR_TYPE_TIMEOUT else BusinessTelemetry.ERROR_TYPE_CONNECTION

private fun Throwable.isTimeout(): Boolean = when (this) {
    is HttpRequestTimeoutException,
    is ConnectTimeoutException,
    is KtorSocketTimeoutException,
    is java.net.SocketTimeoutException,
    -> true

    else -> cause?.isTimeout() == true
}
