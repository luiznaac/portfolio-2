import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { CONTRACTS, createBrapiStub } from "./brapi-stub.mjs";

// The committed 2018-2021 brapi scenario contracts: the same bytes the go-live sync would parse from
// the paid provider, served verbatim so the acceptance stack never reaches brapi.dev.
const CONTRACTS_DIR = new URL("../../contracts/brapi/scenario-2018-2021/", import.meta.url);

async function withStub(run, options) {
  const server = createBrapiStub(options);
  await new Promise((ready) => server.listen(0, "127.0.0.1", ready));
  try {
    return await run(`http://127.0.0.1:${server.address().port}`);
  } finally {
    await new Promise((closed) => server.close(closed));
  }
}

test("serves each corporate-action endpoint with its committed scenario contract", async () => {
  await withStub(async (base) => {
    for (const [path, file] of Object.entries(CONTRACTS)) {
      // Auth is the sync's own concern; the stub ignores it and answers the contract.
      const response = await fetch(`${base}${path}?symbols=PETR4&startDate=2018-01-01`, {
        headers: { Authorization: "Bearer stub" },
      });
      assert.equal(response.status, 200, path);
      assert.match(response.headers.get("content-type") ?? "", /application\/json/, path);
      assert.deepEqual(
        await response.json(),
        JSON.parse(readFileSync(new URL(file, CONTRACTS_DIR), "utf8")),
        path,
      );
    }
  });
});

test("refuses a whole batch that names a designated bad symbol, like brapi's 400", async () => {
  await withStub(async (base) => {
    const response = await fetch(`${base}/api/v2/stocks/dividends?symbols=AAAA3,BAD3,BBBB3`);

    assert.equal(response.status, 400);
    assert.deepEqual(await response.json(), { error: "invalid-symbol", symbols: ["BAD3"] });
  }, { rejectSymbols: ["BAD3"] });
});

test("serves a batch that does not name a rejected symbol", async () => {
  await withStub(async (base) => {
    const response = await fetch(`${base}/api/v2/stocks/dividends?symbols=AAAA3,BBBB3`);

    assert.equal(response.status, 200);
  }, { rejectSymbols: ["BAD3"] });
});

test("answers the benchmark quote path with an empty result list", async () => {
  await withStub(async (base) => {
    const response = await fetch(`${base}/api/quote/%5EBVSP?range=max&interval=1d`);
    assert.equal(response.status, 200);
    assert.deepEqual(await response.json(), { results: [] });
  });
});

test("exposes /health for the runbook's ready probe", async () => {
  await withStub(async (base) => {
    const response = await fetch(`${base}/health`);
    assert.equal(response.status, 200);
    assert.deepEqual(await response.json(), { status: "ok" });
  });
});

test("rejects an unknown path with 404", async () => {
  await withStub(async (base) => {
    const response = await fetch(`${base}/api/unknown`);
    assert.equal(response.status, 404);
    assert.equal((await response.json()).error, "not-found");
  });
});
