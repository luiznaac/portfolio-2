package dev.agner.portfolio.application

import dev.agner.portfolio.gateway.snapshot.BrapiSnapshotGateway
import dev.agner.portfolio.gateway.snapshot.FileArchiveStore
import dev.agner.portfolio.usecase.snapshot.BrapiSnapshotService
import dev.agner.portfolio.usecase.snapshot.model.SnapshotFund
import dev.agner.portfolio.usecase.snapshot.model.SnapshotReport
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import kotlin.system.exitProcess

// `bin/snapshot`: the brapi archive CLI. It runs outside the Spring context like `bin/migrate` — it
// needs no HTTP surface, no database and no ledger, only the brapi host/token from the environment
// and an explicit `--out` directory. Thin: it parses arguments, wires the source and file store, runs
// the service and prints the report. It never writes a database row or a ledger entry.
fun main(args: Array<String>) {
    exitProcess(runSnapshot(args) { name -> System.getenv(name) })
}

internal fun runSnapshot(args: Array<String>, env: (String) -> String?): Int = try {
    run(SnapshotConfig.resolve(args, env))
} catch (e: SnapshotUsageException) {
    System.err.println(e.message)
    EXIT_USAGE
} catch (e: Exception) {
    System.err.println("snapshot failed: ${e.message ?: e.javaClass.simpleName}")
    EXIT_FAILURE
}

private fun run(config: SnapshotConfig): Int {
    val client = HttpClient(CIO) {
        install(HttpTimeout) {
            requestTimeoutMillis = REQUEST_TIMEOUT_MILLIS
            connectTimeoutMillis = CONNECT_TIMEOUT_MILLIS
            socketTimeoutMillis = SOCKET_TIMEOUT_MILLIS
        }
    }
    return client.use {
        val service = BrapiSnapshotService(
            source = BrapiSnapshotGateway(client = it, host = config.host, token = config.token),
            store = FileArchiveStore(config.out),
        )
        val report = runBlocking { service.run() }
        printReport(report, System.out)
        if (report.succeeded) EXIT_SUCCESS else EXIT_FAILURE
    }
}

internal fun printReport(report: SnapshotReport, out: Appendable) {
    val universe = report.universe
    out.appendLine(
        "snapshot: universe stocks=${universe.stocks.size} fiis=${universe.fiis.size} " +
            "indexes=${universe.indexes.joinToString(separator = ",")} " +
            "treasury=${universe.treasurySymbols.size} " +
            "funds=${universe.archivedFunds.size}/${universe.funds.size}",
    )
    if (universe.funds.isNotEmpty()) {
        val funds = universe.funds.joinToString(separator = "; ") { fund ->
            when (fund) {
                is SnapshotFund.Resolved -> "${fund.cnpj} ${fund.name}"
                is SnapshotFund.Unresolved -> "${fund.cnpj} (uncovered)"
            }
        }
        out.appendLine("snapshot: funds $funds")
    }
    out.appendLine(
        "snapshot: chunks planned=${report.chunksPlanned} fetched=${report.chunksFetched} " +
            "skipped=${report.chunksSkipped} failed=${report.chunksFailed} " +
            "bytes=${report.bytes} duration=${report.durationMillis}ms",
    )
}

internal class SnapshotUsageException(message: String) : RuntimeException(message)

internal data class SnapshotConfig(val out: Path, val host: String, val token: String) {
    companion object {
        fun resolve(args: Array<String>, env: (String) -> String?): SnapshotConfig {
            val out = SnapshotArgs.parse(args).out
            val token = env("GATEWAYS_BRAPI_TOKEN")?.takeIf { it.isNotBlank() }
                ?: env("BRAPI_TOKEN")?.takeIf { it.isNotBlank() }
                ?: throw SnapshotUsageException(
                    "GATEWAYS_BRAPI_TOKEN or BRAPI_TOKEN must be set; the snapshot needs a brapi Pro token",
                )
            val host = env("GATEWAYS_BRAPI_HOST")?.takeIf { it.isNotBlank() } ?: DEFAULT_HOST
            return SnapshotConfig(out = out, host = host, token = token)
        }
    }
}

internal data class SnapshotArgs(val out: Path) {
    companion object {
        fun parse(args: Array<String>): SnapshotArgs {
            var out: String? = null
            var index = 0
            while (index < args.size) {
                if (args[index] == OUT_FLAG) {
                    val value = args.getOrNull(index + 1)
                    if (value == null || value.startsWith("--")) {
                        throw SnapshotUsageException("--out requires a directory")
                    }
                    out = value
                    index += 2
                } else {
                    index++
                }
            }
            val directory = out ?: throw SnapshotUsageException(
                "--out <dir> is required; the archive is never written into the repo",
            )
            return SnapshotArgs(Path.of(directory))
        }
    }
}

private const val OUT_FLAG = "--out"
private const val DEFAULT_HOST = "https://brapi.dev"
private const val REQUEST_TIMEOUT_MILLIS = 60_000L
private const val CONNECT_TIMEOUT_MILLIS = 30_000L
private const val SOCKET_TIMEOUT_MILLIS = 60_000L
private const val EXIT_SUCCESS = 0
private const val EXIT_FAILURE = 1
private const val EXIT_USAGE = 2
