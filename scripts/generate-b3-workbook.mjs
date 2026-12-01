#!/usr/bin/env node
// Builds a valid B3 "Negociação" XLSX of a whole-window byte size without committing a multi-MB
// binary: the rows are real (the same headers B3NegotiationParser reads) and each row carries a
// high-entropy "Observação" column the parser ignores, so a few hundred rows inflate the workbook
// past nginx's 1m default while staying fast to stage and apply. Used by the acceptance runbook's
// whole-window upload scenario (#483) and the deploy nginx-limit test.
//
//   node scripts/generate-b3-workbook.mjs --out build/acceptance/whole-window-negociacao.xlsx
//
// Defaults: 700 rows, 2500 padding chars/row ≈ 1.7 MB (over nginx's 1m default).
import { deflateRawSync } from "node:zlib";
import { mkdirSync, writeFileSync } from "node:fs";
import { dirname } from "node:path";

const HEADERS = [
  "Data",
  "Tipo de Movimentação",
  "Mercado",
  "Código de Negociação",
  "Quantidade",
  "Preço Unitário",
  "Valor Bruto",
  "Instituição",
  "Observação",
];

// A tiny deterministic PRNG so the artifact is byte-reproducible from its arguments.
function mulberry32(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

const ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";

function columnLetter(index) {
  let n = index;
  let letters = "";
  while (n > 0) {
    const remainder = (n - 1) % 26;
    letters = String.fromCharCode(65 + remainder) + letters;
    n = Math.floor((n - 1) / 26);
  }
  return letters;
}

const escapeXml = (value) =>
  value.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;");

function numericCell(reference, value) {
  return `<c r="${reference}" t="n"><v>${value}</v></c>`;
}

function stringCell(reference, value) {
  return `<c r="${reference}" t="inlineStr"><is><t xml:space="preserve">${escapeXml(value)}</t></is></c>`;
}

function sheetXml(rows, padLength, seed) {
  const random = mulberry32(seed);
  const base = Date.UTC(2021, 0, 4); // B3's first trading Monday of 2021, so the window opens early.
  const parts = [
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>',
    '<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>',
    '<row r="1">' +
      HEADERS.map((header, i) => stringCell(`${columnLetter(i + 1)}1`, header)).join("") +
      "</row>",
  ];
  for (let i = 0; i < rows; i += 1) {
    const r = i + 2;
    // Ascending calendar days starting with a buy, so the buys always precede their sells and the
    // applied ledger never sells a position it has not yet bought.
    const date = new Date(base + i * 86_400_000).toISOString().slice(0, 10);
    const side = i % 2 === 0 ? "C" : "V";
    let padding = "";
    for (let p = 0; p < padLength; p += 1) {
      padding += ALPHABET[Math.floor(random() * ALPHABET.length)];
    }
    parts.push(
      `<row r="${r}">` +
        stringCell(`A${r}`, date) +
        stringCell(`B${r}`, side) +
        stringCell(`C${r}`, "VISTA") +
        stringCell(`D${r}`, "PETR4") +
        numericCell(`E${r}`, 100) +
        numericCell(`F${r}`, "10.00") +
        numericCell(`G${r}`, "1000.00") +
        stringCell(`H${r}`, "XP INVESTIMENTOS") +
        stringCell(`I${r}`, padding) +
        "</row>",
    );
  }
  parts.push("</sheetData></worksheet>");
  return Buffer.from(parts.join(""), "utf8");
}

// --- Minimal ZIP writer (store method) so the script needs no dependency -----------------------

const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n += 1) {
    let c = n;
    for (let k = 0; k < 8; k += 1) {
      c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    table[n] = c >>> 0;
  }
  return table;
})();

function crc32(buffer) {
  let crc = 0xffffffff;
  for (const byte of buffer) {
    crc = CRC_TABLE[(crc ^ byte) & 0xff] ^ (crc >>> 8);
  }
  return (crc ^ 0xffffffff) >>> 0;
}

function zipStore(entries) {
  const locals = [];
  const centrals = [];
  let offset = 0;
  for (const { name, data } of entries) {
    const nameBytes = Buffer.from(name, "utf8");
    const checksum = crc32(data);
    const local = Buffer.alloc(30 + nameBytes.length);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt16LE(0, 6);
    local.writeUInt16LE(0, 8); // store
    local.writeUInt16LE(0, 10);
    local.writeUInt16LE(0, 12);
    local.writeUInt32LE(checksum, 14);
    local.writeUInt32LE(data.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(nameBytes.length, 26);
    local.writeUInt16LE(0, 28);
    nameBytes.copy(local, 30);
    locals.push(local, data);

    const central = Buffer.alloc(46 + nameBytes.length);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4);
    central.writeUInt16LE(20, 6);
    central.writeUInt16LE(0, 8);
    central.writeUInt16LE(0, 10); // store
    central.writeUInt16LE(0, 12);
    central.writeUInt16LE(0, 14);
    central.writeUInt32LE(checksum, 16);
    central.writeUInt32LE(data.length, 20);
    central.writeUInt32LE(data.length, 24);
    central.writeUInt16LE(nameBytes.length, 28);
    central.writeUInt16LE(0, 30);
    central.writeUInt16LE(0, 32);
    central.writeUInt16LE(0, 34);
    central.writeUInt16LE(0, 36);
    central.writeUInt32LE(0, 38);
    central.writeUInt32LE(offset, 42);
    nameBytes.copy(central, 46);
    centrals.push(central);

    offset += local.length + data.length;
  }
  const centralBuffer = Buffer.concat(centrals);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0);
  end.writeUInt16LE(0, 4);
  end.writeUInt16LE(0, 6);
  end.writeUInt16LE(entries.length, 8);
  end.writeUInt16LE(entries.length, 10);
  end.writeUInt32LE(centralBuffer.length, 12);
  end.writeUInt32LE(offset, 16);
  end.writeUInt16LE(0, 20);
  return Buffer.concat([...locals, centralBuffer, end]);
}

function buildWorkbook({ rows, pad, seed }) {
  const contentTypes =
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">' +
    '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>' +
    '<Default Extension="xml" ContentType="application/xml"/>' +
    '<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>' +
    '<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>' +
    "</Types>";
  const rootRels =
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">' +
    '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>' +
    "</Relationships>";
  const workbook =
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">' +
    '<sheets><sheet name="Negociacao" sheetId="1" r:id="rId1"/></sheets></workbook>';
  const workbookRels =
    '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' +
    '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">' +
    '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>' +
    "</Relationships>";
  return zipStore([
    { name: "[Content_Types].xml", data: Buffer.from(contentTypes, "utf8") },
    { name: "_rels/.rels", data: Buffer.from(rootRels, "utf8") },
    { name: "xl/workbook.xml", data: Buffer.from(workbook, "utf8") },
    { name: "xl/_rels/workbook.xml.rels", data: Buffer.from(workbookRels, "utf8") },
    { name: "xl/worksheets/sheet1.xml", data: sheetXml(rows, pad, seed) },
  ]);
}

function parseArgs(argv) {
  const args = { rows: 700, pad: 2500, seed: 424242, out: null };
  for (let i = 0; i < argv.length; i += 1) {
    const [flag, inline] = argv[i].split("=");
    const value = inline ?? argv[i + 1];
    if (flag === "--rows") args.rows = Number(value);
    else if (flag === "--pad") args.pad = Number(value);
    else if (flag === "--seed") args.seed = Number(value);
    else if (flag === "--out") args.out = value;
    if (inline === undefined && ["--rows", "--pad", "--seed", "--out"].includes(flag)) i += 1;
  }
  return args;
}

const args = parseArgs(process.argv.slice(2));
if (!args.out) {
  console.error("usage: node scripts/generate-b3-workbook.mjs --out <file.xlsx> [--rows N] [--pad N] [--seed N]");
  process.exit(2);
}
const workbook = buildWorkbook(args);
mkdirSync(dirname(args.out), { recursive: true });
writeFileSync(args.out, workbook);
console.log(`${args.out}: ${workbook.length} bytes (${args.rows} rows)`);
