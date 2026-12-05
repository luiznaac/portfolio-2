# Repair runbook — a conversion scaled twice (issue #521)

A one-off for a live book that a cross-source conversion already scaled twice: brapi reported the
conversion as a rename carrying a `conversionRatio` (`TICKER_CHANGE`, keyed on the old code) and B3
reported the same event as an `INCORPORATION`/`CONVERSION` (keyed on the surviving code). Both rows
are applied, so the paper is scaled twice and each application floors it below the true count. The
custody snapshot (A8) reconciles to the single application, which is how the divergence surfaces.

The forward fix dedups the pair at ingest, so a fresh book never double-scales. This runbook is for a
book the defect already touched: it neutralises the redundant row in the log and reprojects the book.
It is safe to run twice — the neutralise guard matches nothing on a re-run and a reproject from an
empty position is a replay.

## 1. Neutralise the duplicate in the log (idempotent)

The two rows are one real event. Null the brapi rename's scaling ratio so the replay no longer scales
the paper twice; the row and its alias edge stay for provenance. The guard on `ratio IS NOT NULL`
makes a re-run a no-op (0 rows updated).

Find the brapi duplicate (a rename carrying a ratio that is not 1) and cross-check it against the B3
row with the mirror ticker/target and a nearby `ex_date`. A paper is only affected when both rows
exist; the join below lists each brapi rename beside its B3 counterpart:

```sql
SELECT b.id AS brapi_id, b.ticker, b.target_ticker, b.ratio, b.ex_date,
       i.id AS b3_id, i.kind, i.ex_date AS b3_ex_date
FROM corporate_action b
JOIN corporate_action i
  ON i.source = 'B3_MOVEMENTS'
 AND i.kind IN ('INCORPORATION', 'CONVERSION')
 AND i.status = 'APPLIED'
 AND i.ticker = b.target_ticker
 AND i.target_ticker = b.ticker
WHERE b.source = 'BRAPI' AND b.kind = 'TICKER_CHANGE' AND b.status = 'APPLIED'
  AND b.ratio IS NOT NULL AND b.ratio <> 1
  AND ABS(DATEDIFF(b.ex_date, i.ex_date)) <= 15;
```

Neutralise each listed `brapi_id` (one statement per row, or an `IN (...)` list):

```sql
UPDATE corporate_action
SET ratio = NULL
WHERE id = <brapi_id> AND source = 'BRAPI' AND kind = 'TICKER_CHANGE' AND ratio IS NOT NULL;
```

## 2. Reproject the book

`POST /positions/reproject` replays every paper from its ledger. With the brapi rename no longer
carrying a ratio, the replay applies the single B3 conversion, so the position quantity and average
price (cost basis) are restored.

```sh
curl -fsS -X POST "http://localhost:${API_PORT}/positions/reproject"
```

Verify against the custody snapshot: the held quantity and average price for the survivor must match
the single conversion, and any A8 divergence on the paper must clear.

## 3. Reconcile strategy attributions

The double application also scaled any attribution slice it touched twice, and the replay does not
rewrite stored attributions. Open Atribuição for the survivor: the summed attribution must not exceed
the reprojected position. If it does, rebalance the slices there (or move the surplus to Não
atribuído). If attributions were created after the conversion date they were never scaled and this
step is a no-op.
