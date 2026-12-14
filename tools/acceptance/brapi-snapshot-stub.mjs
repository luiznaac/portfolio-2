// A local stand-in for the full brapi snapshot plan, for the archive acceptance run. The archive
// reaches a paid provider in production, so this fixture server answers every discovery call and
// every planned chunk endpoint with the committed brapi contracts under `contracts/brapi/`, ignoring
// the bearer token. A run against it stores exactly the bytes a live run would parse, with zero
// failed chunks, so the archive and its manifest can be verified end to end without the paid feed.
//
// It stubs discovery (`quote/list`, the paginated `fii/list`, the funds screener and the treasury
// title list) so `bin/snapshot` resolves the same universe the gateway contract tests pin, then
// serves each chunk endpoint from the fixture its plan requests.
//
// Run standalone: node tools/acceptance/brapi-snapshot-stub.mjs --port 8787
//      (or PORT=8787 / BRAPI_SNAPSHOT_STUB_PORT=8787)
// One-command run:  node tools/acceptance/snapshot-archive.mjs --run --binary <bin/snapshot> --out <dir>

import { createServer } from "node:http";
import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..", "..");
const CONTRACTS = resolve(ROOT, "contracts", "brapi");

// The planned chunk endpoints — every dataset in `SnapshotPlanner` — mapped to the committed fixture
// each stores. Exported so the test iterates the same map the server serves. Discovery endpoints
// (`fii/list`, `funds/screener`) resolve per request in `discoveryFixture`, not through this map.
export const SNAPSHOT_FIXTURES = {
  "api/quote/list": "quote-list.json",
  "api/v2/stocks/quote": "stocks-quote.json",
  "api/v2/stocks/historical": "stocks-historical.json",
  "api/v2/indexes/composition": "index-composition.json",
  "api/v2/fii/historical": "fii-historical.json",
  "api/v2/stocks/dividends": "stock-dividends.json",
  "api/v2/fii/dividends": "fii-dividends.json",
  "api/v2/tickers/renames": "ticker-renames.json",
  "api/v2/stocks/profile": "fundamentals/profile.json",
  "api/v2/stocks/statistics": "fundamentals/statistics.json",
  "api/v2/stocks/financial-data": "fundamentals/financial-data.json",
  "api/v2/stocks/balance-sheet": "fundamentals/balance-sheet.json",
  "api/v2/stocks/income-statement": "fundamentals/income-statement.json",
  "api/v2/stocks/cash-flow": "fundamentals/cash-flow.json",
  "api/v2/stocks/shares": "fundamentals/shares.json",
  "api/v2/stocks/shareholders": "fundamentals/shareholders.json",
  "api/v2/stocks/ownership-network": "fundamentals/ownership-network.json",
  "api/v2/stocks/value-added": "fundamentals/value-added.json",
  "api/v2/stocks/insider-transactions": "fundamentals/insider-transactions.json",
  "api/v2/revenue-sources": "fundamentals/revenue-sources.json",
  "api/v2/fii/indicators": "fii-indicators.json",
  "api/v2/fii/indicators/history": "fii-indicator-history.json",
  "api/v2/fii/properties": "fii-properties.json",
  "api/v2/treasury/list": "treasury-list.json",
  "api/v2/treasury/indicators": "treasury-indicators.json",
  "api/v2/treasury/indicators/history": "treasury-history.json",
  "api/v2/funds/profile": "funds-profile.json",
  "api/v2/funds/indicators": "funds-indicators.json",
  "api/v2/funds/nav/history": "funds-nav-history.json",
  "api/v2/funds/portfolio": "funds-portfolio.json",
  "api/v2/funds/holdings": "funds-holdings.json",
  "api/v2/funds/exposure": "funds-exposure.json",
};

export function createBrapiSnapshotStub({ contractsDir = CONTRACTS } = {}) {
  return createServer((request, response) => {
    const url = new URL(request.url ?? "/", "http://brapi-snapshot-stub");
    const path = url.pathname.replace(/^\/+|\/+$/g, "");

    if (path === "health") {
      return sendJson(response, 200, { status: "ok" });
    }

    const file = resolveFixture(path, url.searchParams);
    if (file === undefined) {
      return sendJson(response, 404, { error: "not-found", path });
    }

    try {
      const body = readFileSync(resolve(contractsDir, file), "utf8");
      response.writeHead(200, { "content-type": "application/json" });
      response.end(body);
    } catch (error) {
      sendJson(response, 500, { error: "contract-unreadable", file, message: error.message });
    }
  });
}

// Discovery resolves the universe the plan then archives: the FII list is served page by page (the
// adapter walks it until `hasNextPage` clears) and the funds screener answers the CNPJ root the
// gateway searches for, so both named funds resolve to a funded dataset set.
function discoveryFixture(path, params) {
  if (path === "api/v2/fii/list") {
    const page = Number(params.get("page") ?? "1");
    return page <= 1 ? "fii-list-1.json" : "fii-list-2.json";
  }
  if (path === "api/v2/funds/screener") {
    const search = params.get("search") ?? "";
    if (search.startsWith("22.963.439")) return "funds-screener-22963439.json";
    if (search.startsWith("33.755.733")) return "funds-screener-33755733.json";
    return "funds-screener-empty.json";
  }
  return undefined;
}

// The plan's index history reuses the stock-history endpoint for the five index codes (its symbols
// carry `^BVSP`), pinning a different committed fixture; every other chunk endpoint answers its
// static fixture unchanged.
function resolveFixture(path, params) {
  const discovery = discoveryFixture(path, params);
  if (discovery !== undefined) return discovery;
  if (path === "api/v2/stocks/historical" && (params.get("symbols") ?? "").includes("^BVSP")) {
    return "index-historical.json";
  }
  return SNAPSHOT_FIXTURES[path];
}

function sendJson(response, status, payload) {
  const body = JSON.stringify(payload);
  response.writeHead(status, { "content-type": "application/json" });
  response.end(body);
}

// A standalone run for the runbook: start the stub, point `bin/snapshot` at it, shut it down by hand.
if (import.meta.url === pathToFileURL(process.argv[1] ?? "").href) {
  const port = Number(process.env.BRAPI_SNAPSHOT_STUB_PORT ?? process.env.PORT ?? portArg(process.argv) ?? 8787);
  const server = createBrapiSnapshotStub();
  server.listen(port, "127.0.0.1", () => {
    process.stdout.write(`brapi snapshot stub listening on http://127.0.0.1:${port}\n`);
  });
}

function portArg(argv) {
  const index = argv.indexOf("--port");
  return index >= 0 ? argv[index + 1] : undefined;
}
