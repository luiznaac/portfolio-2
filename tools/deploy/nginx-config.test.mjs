// The shipped image serves the SPA and reverse-proxies /api through nginx
// (deploy/nginx.conf.template). These tests pin the proxy's upload-limit contract (#483): the /api
// location accepts a whole-window B3 workbook (well over nginx's 1m default) behind a bounded cap,
// the cap is scoped to /api only, and the proxy's security headers are still set — so a future edit
// cannot silently reintroduce a 413 at the edge or weaken the proxy.

import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const template = readFileSync(new URL("../../deploy/nginx.conf.template", import.meta.url), "utf8");

// Returns the text between a location's opening `{` and its matching `}` (nginx blocks balance).
function locationBlock(prefix) {
  const anchor = template.indexOf(`location ${prefix} {`);
  assert.notEqual(anchor, -1, `expected a "location ${prefix}" block`);
  const open = template.indexOf("{", anchor);
  let depth = 0;
  for (let i = open; i < template.length; i += 1) {
    if (template[i] === "{") depth += 1;
    else if (template[i] === "}") {
      depth -= 1;
      if (depth === 0) return template.slice(open + 1, i);
    }
  }
  throw new Error(`unbalanced braces in "location ${prefix}"`);
}

const api = locationBlock("/api/");

function clientMaxBodySize(block) {
  const match = block.match(/client_max_body_size\s+([^;]+);/);
  return match?.[1]?.trim() ?? null;
}

test("the /api proxy raises the upload limit above nginx's 1m default", () => {
  const value = clientMaxBodySize(api);
  assert.notEqual(value, null, "the /api location must set client_max_body_size");
  const megabytes = /^(\d+)m$/.exec(value);
  assert.notEqual(megabytes, null, `expected a bounded megabyte cap, got "${value}"`);
  assert.ok(
    Number(megabytes[1]) >= 16,
    `the cap (${value}) must clear a multi-MB whole-window B3 export`,
  );
});

test("the cap is bounded, never unlimited", () => {
  assert.notEqual(clientMaxBodySize(api), "0", "client_max_body_size 0 would accept unbounded bodies");
});

test("the upload limit is scoped to /api, not the whole server", () => {
  assert.equal(clientMaxBodySize(locationBlock("/assets/")), null);
  assert.equal(clientMaxBodySize(locationBlock("/")), null);
});

test("the /api proxy still forwards the security headers", () => {
  for (const header of ["Host", "X-Real-IP", "X-Forwarded-For", "X-Forwarded-Proto"]) {
    assert.match(api, new RegExp(`proxy_set_header\\s+${header}\\s`), `missing proxy_set_header ${header}`);
  }
});

test("the /api proxy still targets the app's API_PORT", () => {
  assert.match(api, /proxy_pass\s+http:\/\/127\.0\.0\.1:\$\{API_PORT\}\//);
});
