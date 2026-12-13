package dev.agner.portfolio.application

import dev.agner.portfolio.usecase.snapshot.model.SnapshotDiscovery
import dev.agner.portfolio.usecase.snapshot.model.SnapshotFund
import dev.agner.portfolio.usecase.snapshot.model.SnapshotReport
import dev.agner.portfolio.usecase.snapshot.model.SnapshotUniverse
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists

class SnapshotCliTest : StringSpec({

    "rejects a run without an output directory" {
        shouldThrow<SnapshotUsageException> { SnapshotArgs.parse(arrayOf()) }
            .message shouldBe "--out <dir> is required; the archive is never written into the repo"
    }

    "rejects --out with no value" {
        shouldThrow<SnapshotUsageException> { SnapshotArgs.parse(arrayOf("--out")) }
            .message shouldBe "--out requires a directory"
    }

    "parses an explicit output directory" {
        SnapshotArgs.parse(arrayOf("--out", "/tmp/archive")).out shouldBe Path.of("/tmp/archive")
    }

    "exits non-zero without writing anything when --out is absent" {
        runSnapshot(arrayOf()) { null } shouldBe 2
    }

    "exits non-zero without creating the archive when the token is missing" {
        val root = Files.createTempDirectory("snapshot-cli")
        val out = root.resolve("archive")
        try {
            runSnapshot(arrayOf("--out", out.toString())) { null } shouldBe 2
            out.exists() shouldBe false
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    "prints the universe, the uncovered funds and the chunk totals" {
        val out = StringBuilder()

        printReport(report(), out)

        out.toString() shouldContain "stocks=2 fiis=1 indexes=^BVSP,IFIX,IDIV,SMLL,IBXX treasury=2 funds=1/2"
        out.toString() shouldContain "22.963.439/0001-52 Trend Ouro"
        out.toString() shouldContain "33.755.733/0001-95 (uncovered)"
        out.toString() shouldContain "fetched=2 skipped=1 failed=0"
    }
})

private fun report() = SnapshotReport(
    universe = SnapshotUniverse(
        stocks = listOf("PETR4", "VALE3"),
        fiis = listOf("MXRF11"),
        indexes = SnapshotDiscovery.DEFAULT_INDEXES,
        funds = listOf(
            SnapshotFund.Resolved(cnpj = "22.963.439/0001-52", name = "Trend Ouro"),
            SnapshotFund.Unresolved(cnpj = "33.755.733/0001-95"),
        ),
        treasurySymbols = listOf("tesouro-selic-01032031", "tesouro-ipca-15082040"),
    ),
    chunksPlanned = 3,
    chunksFetched = 2,
    chunksSkipped = 1,
    chunksFailed = 0,
    bytes = 1024,
    durationMillis = 42,
    failures = emptyList(),
)
