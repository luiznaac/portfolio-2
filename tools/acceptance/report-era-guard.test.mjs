import test from "node:test";
import assert from "node:assert/strict";
import {
  boundaryValueProblems,
  editionProblems,
  editionTargetProblems,
  handoffProblems,
  handoffTargetProblems,
  previousPeriod,
  seriesProblems,
  snapshotProblems,
} from "./report-era-guard.mjs";

// The guard's pure checks are the ticket's acceptance criteria in code: the report-era boundary, the
// edition timeline and the Aug handoff. The live runners fetch and hand these functions data; pinning
// the rules here keeps a regression from only surfacing as a red browser run.

test("previousPeriod walks a month backwards across the year boundary", () => {
  assert.equal(previousPeriod("2026-08"), "2026-07");
  assert.equal(previousPeriod("2026-01"), "2025-12");
  assert.equal(previousPeriod("2026-12"), "2026-11");
});

test("seriesProblems accepts a computed era that hands straight into the snapshots", () => {
  const months = [
    { period: "2026-06", source: "computed" },
    { period: "2026-07", source: "computed" },
    { period: "2026-08", source: "snapshot" },
    { period: "2026-09", source: "snapshot" },
    { period: "2026-10", source: "snapshot" },
  ];
  assert.deepEqual(seriesProblems(months), []);
});

test("seriesProblems rejects a gap, a snapshot-first series and a missing boundary", () => {
  assert.match(
    seriesProblems([
      { period: "2026-06", source: "computed" },
      { period: "2026-08", source: "snapshot" },
    ]).join("\n"),
    /gap/,
  );
  assert.match(
    seriesProblems([{ period: "2026-08", source: "snapshot" }]).join("\n"),
    /computed/,
  );
  assert.match(
    seriesProblems([
      { period: "2026-07", source: "computed" },
      { period: "2026-09", source: "snapshot" },
    ]).join("\n"),
    /boundary|gap/,
  );
});

test("editionProblems accepts four active editions with diffs after the first", () => {
  const editions = [
    { reference_month: "2026-08", status: "ACTIVE", diff_from_previous: undefined },
    { reference_month: "2026-09", status: "ACTIVE", diff_from_previous: diff() },
    { reference_month: "2026-10", status: "ACTIVE", diff_from_previous: diff() },
    { reference_month: "2026-11", status: "ACTIVE", diff_from_previous: diff() },
  ];
  assert.deepEqual(editionProblems(editions, ["2026-08", "2026-09", "2026-10", "2026-11"]), []);
});

test("editionProblems rejects a staged edition, a missing month and a missing diff", () => {
  assert.match(
    editionProblems(
      [
        { reference_month: "2026-08", status: "ACTIVE" },
        { reference_month: "2026-09", status: "STAGED", diff_from_previous: diff() },
      ],
      ["2026-08", "2026-09"],
    ).join("\n"),
    /STAGED/,
  );
  assert.match(
    editionProblems([{ reference_month: "2026-08", status: "ACTIVE" }], ["2026-08", "2026-09"]).join("\n"),
    /month/,
  );
  assert.match(
    editionProblems(
      [
        { reference_month: "2026-08", status: "ACTIVE" },
        { reference_month: "2026-09", status: "ACTIVE", diff_from_previous: null },
      ],
      ["2026-08", "2026-09"],
    ).join("\n"),
    /diff/,
  );
});

test("handoffProblems accepts a bucket that gave its units to the report slices", () => {
  const transfers = [
    { ticker: "PETR4", from_strategy_id: 1, to_strategy_id: 2, quantity: 135 },
    { ticker: "PETR4", from_strategy_id: 1, to_strategy_id: 3, quantity: 27 },
  ];
  const summaries = {
    PETR4: {
      custody_quantity: 167,
      slices: [
        { strategy_id: 1, quantity: 5 },
        { strategy_id: 2, quantity: 135 },
        { strategy_id: 3, quantity: 27 },
      ],
    },
  };
  assert.deepEqual(handoffProblems({ transfers, summaries }), []);
});

test("handoffProblems rejects units left in the bucket or missing at the destination", () => {
  const transfers = [{ ticker: "PETR4", from_strategy_id: 1, to_strategy_id: 2, quantity: 135 }];
  assert.match(
    handoffProblems({
      transfers,
      summaries: {
        PETR4: {
          custody_quantity: 167,
          slices: [
            { strategy_id: 1, quantity: 5 },
            { strategy_id: 2, quantity: 135 },
          ],
        },
      },
    }).join("\n"),
    /bucket|1/,
  );
  assert.match(
    handoffProblems({
      transfers,
      summaries: {
        PETR4: {
          custody_quantity: 167,
          slices: [
            { strategy_id: 1, quantity: 32 },
            { strategy_id: 2, quantity: 100 },
          ],
        },
      },
    }).join("\n"),
    /2/,
  );
});

test("handoffTargetProblems accepts report slices that match the plan's whole-unit targets", () => {
  const leaves = [
    { ticker: "PETR4", strategy: "Top Ações", target_quantity: 135 },
    { ticker: "PETR4", strategy: "Top Dividendos Plus", target_quantity: 27 },
    { ticker: "VALE3", strategy: "Top Ações", target_quantity: null },
  ];
  const summaries = {
    PETR4: {
      slices: [
        { strategy_name: "Top Ações", quantity: 135 },
        { strategy_name: "Top Dividendos Plus", quantity: 27 },
      ],
    },
  };
  assert.deepEqual(handoffTargetProblems({ leaves, summaries }), []);
});

test("handoffTargetProblems rejects a report slice short of its Aug target", () => {
  const leaves = [{ ticker: "PETR4", strategy: "Top Ações", target_quantity: 135 }];
  const summaries = { PETR4: { slices: [{ strategy_name: "Top Ações", quantity: 100 }] } };
  assert.match(handoffTargetProblems({ leaves, summaries }).join("\n"), /135/);
});

test("snapshotProblems accepts a closed book whose totals reconcile", () => {
  const snapshot = {
    period: "2026-08",
    holdings: [{ ticker: "PETR4", quantity: 167, average_price: 40 }],
    classes: [{ asset_class: "ACOES", actual: 6680 }],
    attributions: [{ ticker: "PETR4", quantity: 167 }],
    strategies: [{ value_end: 6680 }],
  };
  assert.deepEqual(snapshotProblems([snapshot], ["2026-08"]), []);
});

test("snapshotProblems rejects a missing month, an empty book and a broken reconciliation", () => {
  assert.match(snapshotProblems([], ["2026-08"]).join("\n"), /missing/);
  const empty = {
    period: "2026-08",
    holdings: [],
    classes: [],
    attributions: [],
    strategies: [],
  };
  assert.match(snapshotProblems([empty], ["2026-08"]).join("\n"), /holdings|classes|Strategy/);
  const broken = {
    period: "2026-08",
    holdings: [{ ticker: "PETR4", quantity: 167, average_price: 40 }],
    classes: [{ asset_class: "ACOES", actual: 1000 }],
    attributions: [{ ticker: "PETR4", quantity: 100 }],
    strategies: [{ value_end: 1000 }],
  };
  assert.match(snapshotProblems([broken], ["2026-08"]).join("\n"), /class actuals|attributes/);
});

test("editionTargetProblems accepts a target chain that restates the Edition", () => {
  const editions = [
    {
      name: "Top Ações",
      edition: { entries: [{ ticker: "PETR4", weight: 25 }, { ticker: "VALE3", weight: 75 }] },
    },
  ];
  const targets = {
    tickers: [
      { strategy: "Top Ações", ticker: "PETR4", percentage: 25 },
      { strategy: "Top Ações", ticker: "VALE3", percentage: 75 },
    ],
  };
  assert.deepEqual(editionTargetProblems({ editions, targets }), []);
});

test("editionTargetProblems rejects a drifted weight or a different ticker set", () => {
  const editions = [
    { name: "Top Ações", edition: { entries: [{ ticker: "PETR4", weight: 25 }, { ticker: "VALE3", weight: 75 }] } },
  ];
  assert.match(
    editionTargetProblems({
      editions,
      targets: {
        tickers: [
          { strategy: "Top Ações", ticker: "PETR4", percentage: 20 },
          { strategy: "Top Ações", ticker: "VALE3", percentage: 80 },
        ],
      },
    }).join("\n"),
    /25/,
  );
  assert.match(
    editionTargetProblems({
      editions,
      targets: { tickers: [{ strategy: "Top Ações", ticker: "PETR4", percentage: 100 }] },
    }).join("\n"),
    /cover/,
  );
});

test("boundaryValueProblems accepts a computed era that hands into the first snapshot's book", () => {
  assert.deepEqual(
    boundaryValueProblems({ lastComputedValue: 114520, firstSnapshot: { capital: 120000, caixa: 5480 } }),
    [],
  );
  assert.match(
    boundaryValueProblems({ lastComputedValue: 114520, firstSnapshot: { capital: 130000, caixa: 5480 } }).join("\n"),
    /boundary value/,
  );
  assert.match(boundaryValueProblems({ lastComputedValue: null, firstSnapshot: {} }).join("\n"), /computed/);
});

function diff() {
  return { entered: [{ ticker: "X", weight: 1 }], exited: [], changed: [] };
}
