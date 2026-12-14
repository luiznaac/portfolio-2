import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { SNAPSHOT_FIXTURES, createBrapiSnapshotStub } from "./brapi-snapshot-stub.mjs";

// The snapshot stub serves the whole plan's universe discovery and every chunk endpoint from the
// committed brapi contracts, so a full-plan archive run reaches no paid provider and stores exactly
// the bytes a live run would parse.
const CONTRACTS_DIR = new URL("../../contracts/brapi/", import.meta.url);

function fixture(relativePath) {
  return readFileSync(new URL(relativePath, CONTRACTS_DIR));
}

async function withStub(run, options) {
  const server = createBrapiSnapshotStub(options);
  await new Promise((ready) => server.listen(0, "127.0.0.1", ready));
  try {
    return await run(`http://127.0.0.1:${server.address().port}`);
  } finally {
    await new Promise((closed) => server.close(closed));
  }
}

test("serves every planned chunk endpoint with its committed fixture bytes", async () => {
  await withStub(async (base) => {
    for (const [endpoint, file] of Object.entries(SNAPSHOT_FIXTURES)) {
      // Params are irrelevant to the stub: the chunk endpoint answers its fixture unchanged.
      const response = await fetch(`${base}/${endpoint}?symbols=PETR4&startDate=2018-01-01`);
      assert.equal(response.status, 200, endpoint);
      assert.match(response.headers.get("content-type") ?? "", /application\/json/, endpoint);
      assert.deepEqual(Buffer.from(await response.arrayBuffer()), fixture(file), endpoint);
    }
  });
});

test("serves the index history from the stock-history endpoint when the batch carries ^BVSP", async () => {
  await withStub(async (base) => {
    const response = await fetch(`${base}/api/v2/stocks/historical?symbols=%5EBVSP,IFIX,IDIV,SMLL,IBXX`);
    assert.equal(response.status, 200);
    assert.deepEqual(Buffer.from(await response.arrayBuffer()), fixture("index-historical.json"));
  });
});

test("pages the FII list and clears hasNextPage on the last page", async () => {
  await withStub(async (base) => {
    const first = await (await fetch(`${base}/api/v2/fii/list?page=1&limit=1000`)).json();
    assert.equal(first.pagination.hasNextPage, true);
    assert.ok(first.fiis.some((fii) => fii.symbol === "MXRF11"));

    const second = await (await fetch(`${base}/api/v2/fii/list?page=2&limit=1000`)).json();
    assert.equal(second.pagination.hasNextPage, false);
    assert.ok(second.fiis.some((fii) => fii.symbol === "XPML11"));
  });
});

test("resolves each funded CNPJ through the screener and answers an uncovered one empty", async () => {
  await withStub(async (base) => {
    const ouro = await (await fetch(`${base}/api/v2/funds/screener?assetType=unlisted&search=22.963.439`)).json();
    assert.equal(ouro.results[0].formattedCnpj, "22.963.439/0001-52");

    const pre = await (await fetch(`${base}/api/v2/funds/screener?assetType=unlisted&search=33.755.733`)).json();
    assert.equal(pre.results[0].formattedCnpj, "33.755.733/0001-95");

    const unknown = await (await fetch(`${base}/api/v2/funds/screener?assetType=unlisted&search=11.111.111`)).json();
    assert.deepEqual(unknown.results, []);
  });
});

test("serves the treasury title list discovery", async () => {
  await withStub(async (base) => {
    const response = await fetch(`${base}/api/v2/treasury/list?page=1&limit=100`);
    assert.equal(response.status, 200);
    const body = await response.json();
    assert.ok(body.results.some((entry) => entry.symbol === "tesouro-selic-01032031"));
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
    const response = await fetch(`${base}/api/v2/not-a-dataset`);
    assert.equal(response.status, 404);
    assert.equal((await response.json()).error, "not-found");
  });
});
