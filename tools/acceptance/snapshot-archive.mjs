// Verify a `bin/snapshot` run: reconcile the run report against the archive's `manifest.json`, check
// every stored gzip's sha256 and byte count against its manifest entry, and re-verify the report's
// chunk and byte totals. With `--run` it also starts the local brapi snapshot stub, points the CLI at
// it and captures the report in one command, so a full-plan run reaches no paid provider.
//
// The manifest records each chunk's gzipped size and sha256 of the gzipped bytes; the run report's
// `bytes` is the raw payload fetched. So the checks are: the report's planned/fetched/failed counts
// match the manifest's chunk set, every stored file matches its entry's sha256 and gzip size, and a
// fresh run (nothing skipped) reports a raw-byte total equal to the sum of the decompressed files.
//
// Run: node tools/acceptance/snapshot-archive.mjs --run --binary <bin/snapshot> --out <dir>
//      node tools/acceptance/snapshot-archive.mjs --verify --out <dir> [--report <captured-stdout>]

import { spawn } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { gunzipSync } from "node:zlib";
import { createBrapiSnapshotStub } from "./brapi-snapshot-stub.mjs";

const CHUNK_LINE =
  /^snapshot: chunks planned=(\d+) fetched=(\d+) skipped=(\d+) failed=(\d+) bytes=(\d+) duration=(\d+)ms$/m;

export function parseReport(stdout) {
  const match = CHUNK_LINE.exec(stdout);
  if (!match) {
    throw new Error("no `snapshot: chunks ...` report line in the output");
  }
  const [, planned, fetched, skipped, failed, bytes, duration] = match;
  return {
    planned: Number(planned),
    fetched: Number(fetched),
    skipped: Number(skipped),
    failed: Number(failed),
    bytes: Number(bytes),
    duration: Number(duration),
  };
}

function sha256(bytes) {
  return createHash("sha256").update(bytes).digest("hex");
}

// Reads the manifest and measures every stored file: its sha256 and gzip size (what the manifest
// records) and its decompressed size (what the run report's `bytes` totals).
function measureArchive(outDir, entries) {
  const measurements = new Map();
  for (const entry of entries) {
    if (!entry.path) continue;
    const file = resolve(outDir, entry.path);
    if (!existsSync(file)) continue;
    const gzipped = readFileSync(file);
    let rawBytes = null;
    try {
      rawBytes = gunzipSync(gzipped).length;
    } catch {
      // A corrupt gzip is reported as a problem below, never thrown: its sha256 still measures the
      // bytes on disk and it fails the integrity check like any other disagreement.
    }
    measurements.set(entry.key, { sha256: sha256(gzipped), gzipBytes: gzipped.length, rawBytes });
  }
  return measurements;
}

// The pure verdict: the pass case and each disagreement named as a problem. `report` may be absent
// when only on-disk integrity is being checked, in which case the report-total checks are skipped.
export function reconcile({ report, entries, measurements }) {
  const problems = [];

  if (report) {
    if (report.failed !== 0) {
      problems.push(`report records ${report.failed} failed chunk(s)`);
    }
    // The manifest accumulates across days (a later-day run widens the window and adds chunks
    // beside the stored ones), so it holds at least this run's plan, not exactly it. A same-day run
    // of one plan has the two equal; a later-day run has the manifest larger.
    if (entries.length < report.planned) {
      problems.push(`report planned ${report.planned} chunk(s) but the manifest holds only ${entries.length}`);
    }
    const stored = entries.filter((entry) => entry.status === "OK");
    if (stored.length < report.fetched + report.skipped) {
      problems.push(
        `report fetched+skipped ${report.fetched + report.skipped} but the manifest holds only ${stored.length} OK chunk(s)`,
      );
    }
  }

  for (const entry of entries) {
    if (entry.status !== "OK") {
      problems.push(`chunk ${entry.dataset} (${entry.key}) is ${entry.status} in the manifest`);
      continue;
    }
    const measured = measurements.get(entry.key);
    if (!measured) {
      problems.push(`chunk ${entry.dataset} (${entry.key}) is missing its stored file`);
      continue;
    }
    if (measured.sha256 !== entry.sha256) {
      problems.push(`chunk ${entry.dataset} (${entry.key}) sha256 disagrees with the manifest`);
    }
    if (measured.gzipBytes !== entry.bytes) {
      problems.push(
        `chunk ${entry.dataset} (${entry.key}) gzip bytes ${measured.gzipBytes} disagree with the manifest's ${entry.bytes}`,
      );
    }
    if (measured.rawBytes === null) {
      problems.push(`chunk ${entry.dataset} (${entry.key}) cannot be decompressed`);
    }
  }

  const rawTotal = [...measurements.values()].reduce((sum, measure) => sum + (measure.rawBytes ?? 0), 0);
  const gzipTotal = [...measurements.values()].reduce((sum, measure) => sum + measure.gzipBytes, 0);

  // A fresh run that stores exactly the plan fetched everything, so the report's raw-byte total
  // equals the archived payload. A resumed run (chunks skipped) or a later-day run (the manifest
  // holds earlier days' chunks too) reports only the newly fetched bytes, so its total is bounded by
  // the payload instead.
  if (report) {
    if (report.skipped === 0 && entries.length === report.planned && report.bytes !== rawTotal) {
      problems.push(`report bytes ${report.bytes} disagree with the archived payload's ${rawTotal} bytes`);
    } else if (report.bytes > rawTotal) {
      problems.push(`report bytes ${report.bytes} exceed the archived payload's ${rawTotal} bytes`);
    }
  }

  return {
    ok: problems.length === 0,
    problems,
    summary: {
      chunks: entries.length,
      rawBytes: rawTotal,
      gzipBytes: gzipTotal,
    },
  };
}

export async function verifyArchive(outDir, { report } = {}) {
  const manifestPath = resolve(outDir, "manifest.json");
  if (!existsSync(manifestPath)) {
    throw new Error(`no manifest.json under ${outDir}`);
  }
  const manifest = JSON.parse(readFileSync(manifestPath, "utf8"));
  const measurements = measureArchive(outDir, manifest.chunks);
  return reconcile({ report, entries: manifest.chunks, measurements });
}

function runProcess(binary, args, env) {
  return new Promise((done, fail) => {
    const child = spawn(binary, args, { env, stdio: ["ignore", "pipe", "pipe"] });
    let stdout = "";
    let stderr = "";
    child.stdout.on("data", (chunk) => (stdout += chunk));
    child.stderr.on("data", (chunk) => (stderr += chunk));
    child.on("error", fail);
    child.on("close", (code) => done({ code, stdout, stderr }));
  });
}

async function runFullPlan({ binary, out, token }) {
  const server = createBrapiSnapshotStub();
  await new Promise((ready) => server.listen(0, "127.0.0.1", ready));
  const host = `http://127.0.0.1:${server.address().port}`;
  try {
    const result = await runProcess(binary, ["--out", out], {
      ...process.env,
      GATEWAYS_BRAPI_HOST: host,
      GATEWAYS_BRAPI_TOKEN: token,
    });
    process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    if (result.code !== 0) {
      throw new Error(`bin/snapshot exited ${result.code}`);
    }
    const report = parseReport(result.stdout);
    return { report, verdict: await verifyArchive(out, { report }) };
  } finally {
    await new Promise((closed) => server.close(closed));
  }
}

function printVerdict({ report, verdict }) {
  if (report) {
    process.stdout.write(
      `report: planned=${report.planned} fetched=${report.fetched} skipped=${report.skipped} ` +
        `failed=${report.failed} bytes=${report.bytes}\n`,
    );
  }
  process.stdout.write(
    `archive: chunks=${verdict.summary.chunks} payload=${verdict.summary.rawBytes}B gzip=${verdict.summary.gzipBytes}B\n`,
  );
  if (verdict.ok) {
    process.stdout.write("archive: VERIFIED\n");
  } else {
    process.stdout.write("archive: FAILED\n");
    verdict.problems.forEach((problem) => process.stdout.write(`  - ${problem}\n`));
  }
  return verdict.ok ? 0 : 1;
}

function parseArgs(argv) {
  const args = { run: false, verify: false };
  for (let index = 0; index < argv.length; index++) {
    const arg = argv[index];
    if (arg === "--run") args.run = true;
    else if (arg === "--verify") args.verify = true;
    else if (arg === "--binary") args.binary = argv[++index];
    else if (arg === "--out") args.out = argv[++index];
    else if (arg === "--report") args.report = argv[++index];
    else if (arg === "--token") args.token = argv[++index];
  }
  return args;
}

const USAGE =
  "usage: snapshot-archive.mjs --run --binary <bin/snapshot> --out <dir> [--token <stub-token>]\n" +
  "       snapshot-archive.mjs --verify --out <dir> [--report <captured-stdout>]";

async function main(argv) {
  const args = parseArgs(argv);
  if (!args.out) {
    process.stderr.write(USAGE + "\n");
    return 2;
  }
  if (args.run) {
    if (!args.binary) {
      process.stderr.write(USAGE + "\n");
      return 2;
    }
    return printVerdict(await runFullPlan({ binary: args.binary, out: args.out, token: args.token ?? "dev-brapi-stub-token" }));
  }
  const report = args.report ? parseReport(readFileSync(args.report, "utf8")) : undefined;
  return printVerdict({ report, verdict: await verifyArchive(args.out, { report }) });
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? "").href) {
  main(process.argv.slice(2))
    .then((code) => process.exit(code))
    .catch((error) => {
      process.stderr.write(`snapshot archive verification failed: ${error.message}\n`);
      process.exit(1);
    });
}
