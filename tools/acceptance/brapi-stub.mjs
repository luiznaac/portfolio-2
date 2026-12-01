// A local stand-in for the brapi.dev corporate-action and quote feeds, for the go-live acceptance.
// The acceptance stack stubs brapi because it is a paid third party: this server answers the three
// corporate-action endpoints with the committed 2018-2021 scenario contracts (the rename, the splits
// and the pre-2019-11-12 income) and an empty result for the benchmark quote path, ignoring the
// query string and the bearer token. It is a test fixture server, not part of the app.
//
// Run: node tools/acceptance/brapi-stub.mjs --port 8787   (or PORT=8787)

import { createServer } from "node:http";
import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..", "..");
const SCENARIO = resolve(ROOT, "contracts", "brapi", "scenario-2018-2021");

// The endpoint -> contract file map. Each response is the contract's exact bytes, so the sync parses
// what the gateway test pins and no second copy of the payload lives under docs. Exported so the test
// iterates the same map the server serves.
export const CONTRACTS = {
  "/api/v2/tickers/renames": "ticker-renames.json",
  "/api/v2/stocks/dividends": "stock-dividends.json",
  "/api/v2/fii/dividends": "fii-dividends.json",
};

export function createBrapiStub({ contractsDir = SCENARIO } = {}) {
  return createServer((request, response) => {
    const path = new URL(request.url ?? "/", "http://brapi-stub").pathname;

    if (path === "/health") {
      return send(response, 200, { status: "ok" });
    }
    // The benchmark chain reads ^BVSP through the same host; an empty quote history keeps the read
    // offline without pretending the index has a series.
    if (path.startsWith("/api/quote")) {
      return send(response, 200, { results: [] });
    }
    const contract = CONTRACTS[path];
    if (contract === undefined) {
      return send(response, 404, { error: "not-found", path });
    }
    try {
      const body = readFileSync(resolve(contractsDir, contract), "utf8");
      response.writeHead(200, { "content-type": "application/json" });
      response.end(body);
    } catch (error) {
      send(response, 500, { error: "contract-unreadable", file: contract, message: error.message });
    }
  });
}

function send(response, status, payload) {
  response.writeHead(status, { "content-type": "application/json" });
  response.end(JSON.stringify(payload));
}

function portFrom(argv, env) {
  const flag = argv.indexOf("--port");
  const raw = flag >= 0 ? argv[flag + 1] : env.PORT;
  const port = Number(raw ?? 8787);
  return Number.isInteger(port) && port > 0 && port <= 65535 ? port : 8787;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = portFrom(process.argv.slice(2), process.env);
  const server = createBrapiStub();
  server.listen(port, "0.0.0.0", () => {
    console.log(`brapi stub listening on 0.0.0.0:${port} (contracts: ${SCENARIO})`);
  });
}
