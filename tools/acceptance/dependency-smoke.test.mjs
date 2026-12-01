// The committed dependency-smoke manifest drives the core import → positions/portfolio journey on a
// freshly booted stack. These tests keep it honest: the runbook and every upload fixture it names
// must exist in the repo, and — where the shared browser capability is installed — the manifest must
// validate against its single schema (v2). The capability is a machine-local install, so a runner
// without it skips the schema check rather than failing; the path and fixture checks still run.

import { test } from "node:test";
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const repoRoot = resolve(fileURLToPath(new URL("../..", import.meta.url)));
const manifestPath = join(repoRoot, "docs/acceptance/dependency-smoke.json");
const manifest = JSON.parse(readFileSync(manifestPath, "utf8"));

test("the dependency-smoke manifest is a v2 envelope with intents", () => {
  assert.equal(manifest.manifest_version, 2);
  assert.ok(Array.isArray(manifest.intents) && manifest.intents.length > 0);
  assert.equal(typeof manifest.start_url, "string");
  assert.equal(typeof manifest.runbook, "string");
});

test("the runbook and every upload fixture the manifest names exist", () => {
  assert.ok(existsSync(join(repoRoot, manifest.runbook)), `runbook ${manifest.runbook} is missing`);
  for (const intent of manifest.intents) {
    if (intent.action?.type !== "upload") continue;
    const fixture = resolve(repoRoot, intent.action.value);
    assert.ok(existsSync(fixture), `intent ${intent.id} upload fixture ${intent.action.value} is missing`);
  }
});

test("the manifest validates against the shared browser-capability schema", async (t) => {
  const schemaPath = join(homedir(), ".agents/browser/schema.mjs");
  if (!existsSync(schemaPath)) {
    t.skip("shared browser capability is not installed on this runner");
    return;
  }
  const schema = await import(pathToFileURL(schemaPath).href);
  const validated = schema.validateManifest(manifest);
  assert.equal(validated.intents.length, manifest.intents.length);
});
