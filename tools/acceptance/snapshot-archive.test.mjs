import test from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { gzipSync } from "node:zlib";
import { parseReport, verifyArchive } from "./snapshot-archive.mjs";

// The archive verifier's verdict logic: the pass case and every way a stored archive can disagree
// with its run report or its own manifest. The full-plan run against the stub reads this same module,
// so its verdict is covered offline here.

const STDOUT = `snapshot: universe stocks=3 fiis=3 indexes=^BVSP,IFIX,IDIV,SMLL,IBXX treasury=3 funds=2/2
snapshot: funds 22.963.439/0001-52 Trend Ouro; 33.755.733/0001-95 Trend Pré
snapshot: chunks planned=37 fetched=37 skipped=0 failed=0 bytes=5201 duration=812ms`;

function sha256(bytes) {
  return createHash("sha256").update(bytes).digest("hex");
}

// A one-chunk archive on disk plus the run report that produced it. Mutations below disagree with it
// on exactly one axis so each failure mode is isolated.
function makeArchive({ raw = Buffer.from('{"ok":true}'), status = "OK", reportBytes } = {}) {
  const dir = mkdtempSync(join(tmpdir(), "snapshot-archive-"));
  const gz = gzipSync(raw);
  const entry = {
    key: "k1",
    dataset: "stock-list",
    endpoint: "api/quote/list",
    params: {},
    path: "stock-list/k1.json.gz",
    sha256: sha256(gz),
    status,
    bytes: gz.length,
    fetchedAt: "2026-12-13T10:00:00Z",
    error: null,
  };
  mkdirSync(join(dir, "stock-list"), { recursive: true });
  writeFileSync(join(dir, "stock-list", "k1.json.gz"), gz);
  writeFileSync(join(dir, "manifest.json"), JSON.stringify({ version: 1, chunks: [entry] }));
  const report = {
    planned: 1,
    fetched: status === "OK" ? 1 : 0,
    skipped: 0,
    failed: status === "OK" ? 0 : 1,
    bytes: reportBytes ?? raw.length,
  };
  return { dir, report, entry, raw, gz };
}

function withArchive(options, run) {
  const archive = makeArchive(options);
  try {
    return run(archive);
  } finally {
    rmSync(archive.dir, { recursive: true, force: true });
  }
}

test("parses the run report's chunk and byte counts", () => {
  assert.deepEqual(parseReport(STDOUT), {
    planned: 37,
    fetched: 37,
    skipped: 0,
    failed: 0,
    bytes: 5201,
    duration: 812,
  });
});

test("passes a clean archive whose report and manifest agree", async () => {
  await withArchive({}, async ({ dir, report }) => {
    const verdict = await verifyArchive(dir, { report });
    assert.equal(verdict.ok, true, JSON.stringify(verdict.problems));
  });
});

test("fails when the report's byte total disagrees with the archived payload", async () => {
  await withArchive({}, async ({ dir, report }) => {
    const verdict = await verifyArchive(dir, { report: { ...report, bytes: report.bytes + 1 } });
    assert.equal(verdict.ok, false);
    assert.ok(verdict.problems.some((problem) => problem.includes("byte")));
  });
});

test("fails when the manifest holds a failed chunk", async () => {
  await withArchive({ status: "FAILED" }, async ({ dir, report }) => {
    writeFileSync(join(dir, "manifest.json"), JSON.stringify({
      version: 1,
      chunks: [makeArchiveEntry({ status: "FAILED" })],
    }));
    const verdict = await verifyArchive(dir, { report });
    assert.equal(verdict.ok, false);
    assert.ok(verdict.problems.some((problem) => problem.includes("failed")));
  });
});

test("fails when a stored file's sha256 does not match the manifest", async () => {
  await withArchive({}, async ({ dir, report, entry }) => {
    writeFileSync(join(dir, "manifest.json"), JSON.stringify({
      version: 1,
      chunks: [{ ...entry, sha256: "0".repeat(64) }],
    }));
    const verdict = await verifyArchive(dir, { report });
    assert.equal(verdict.ok, false);
    assert.ok(verdict.problems.some((problem) => problem.includes("sha256")));
  });
});

test("fails when a manifest chunk's file is missing from disk", async () => {
  await withArchive({}, async ({ dir, report, entry }) => {
    rmSync(join(dir, "stock-list", "k1.json.gz"));
    writeFileSync(join(dir, "manifest.json"), JSON.stringify({ version: 1, chunks: [entry] }));
    const verdict = await verifyArchive(dir, { report });
    assert.equal(verdict.ok, false);
    assert.ok(verdict.problems.some((problem) => problem.includes("missing")));
  });
});

test("fails when the report planned a different number of chunks than the manifest holds", async () => {
  await withArchive({}, async ({ dir, report }) => {
    const verdict = await verifyArchive(dir, { report: { ...report, planned: 2 } });
    assert.equal(verdict.ok, false);
    assert.ok(verdict.problems.some((problem) => problem.includes("planned")));
  });
});

test("fails instead of throwing when a stored file is not valid gzip", async () => {
  await withArchive({}, async ({ dir, report, entry }) => {
    writeFileSync(join(dir, "stock-list", "k1.json.gz"), Buffer.from("not gzip"));
    writeFileSync(join(dir, "manifest.json"), JSON.stringify({ version: 1, chunks: [entry] }));
    const verdict = await verifyArchive(dir, { report });
    assert.equal(verdict.ok, false);
    assert.ok(verdict.problems.some((problem) => problem.includes("decompress")));
  });
});

test("passes a later-day run whose manifest accumulated a prior-day chunk", async () => {
  const dir = mkdtempSync(join(tmpdir(), "snapshot-archive-"));
  try {
    const priorRaw = Buffer.from('{"prior":true}');
    const todayRaw = Buffer.from('{"today":true}');
    const priorGz = gzipSync(priorRaw);
    const todayGz = gzipSync(todayRaw);
    mkdirSync(join(dir, "stock-list"), { recursive: true });
    writeFileSync(join(dir, "stock-list", "prior.json.gz"), priorGz);
    writeFileSync(join(dir, "stock-list", "today.json.gz"), todayGz);
    const base = { dataset: "stock-list", endpoint: "api/quote/list", fetchedAt: "2026-12-13T10:00:00Z", error: null };
    writeFileSync(join(dir, "manifest.json"), JSON.stringify({
      version: 1,
      chunks: [
        { ...base, key: "prior", params: { endDate: "2026-12-12" }, path: "stock-list/prior.json.gz", sha256: sha256(priorGz), status: "OK", bytes: priorGz.length },
        { ...base, key: "today", params: { endDate: "2026-12-13" }, path: "stock-list/today.json.gz", sha256: sha256(todayGz), status: "OK", bytes: todayGz.length },
      ],
    }));
    // Today's plan is one chunk; the manifest holds yesterday's windowed chunk too.
    const verdict = await verifyArchive(dir, {
      report: { planned: 1, fetched: 1, skipped: 0, failed: 0, bytes: todayRaw.length },
    });
    assert.equal(verdict.ok, true, JSON.stringify(verdict.problems));
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

function makeArchiveEntry({ status }) {
  return {
    key: "k1",
    dataset: "stock-list",
    endpoint: "api/quote/list",
    params: {},
    path: status === "OK" ? "stock-list/k1.json.gz" : null,
    sha256: null,
    status,
    bytes: null,
    fetchedAt: "2026-12-13T10:00:00Z",
    error: status === "OK" ? null : "boom",
  };
}
