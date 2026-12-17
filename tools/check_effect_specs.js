#!/usr/bin/env node
// Keep the committed effect spec in sync with the app's effective FX_EFFECT_SPEC.
//
//   node tools/check_effect_specs.js            # live app when present, else fixture
//   node tools/check_effect_specs.js --fixture  # compare against the committed dump
//   node tools/check_effect_specs.js --refresh  # regenerate the fixture from the app
//
// Exit code 1 names every drifting row. No network is used.
'use strict';
const fs = require('fs');
const path = require('path');
const dump = require(path.resolve(__dirname, 'dump_app_effect_specs.js'));

const ROOT = path.resolve(__dirname, '..');
const RES = path.join(ROOT, 'src', 'main', 'resources', 'io', 'github', 'leocb', 'ls9');
const args = process.argv.slice(2);

function parseCsv(text) {
  const rows = [];
  let row = [];
  let field = '';
  let quoted = false;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (quoted) {
      if (c === '"') {
        if (text[i + 1] === '"') { field += '"'; i++; }
        else quoted = false;
      } else field += c;
    } else if (c === '"') quoted = true;
    else if (c === ',') { row.push(field); field = ''; }
    else if (c === '\n') { row.push(field); rows.push(row); row = []; field = ''; }
    else if (c !== '\r') field += c;
  }
  if (field.length || row.length) { row.push(field); rows.push(row); }
  return rows;
}

function readCsv(name) {
  const rows = parseCsv(fs.readFileSync(path.join(RES, name), 'utf8'));
  const header = rows.shift();
  return rows.filter(r => r.length >= header.length && r[0] !== '')
    .map(r => Object.fromEntries(header.map((h, i) => [h, r[i]])));
}

function fmt(v) {
  if (v == null) return '';
  if (typeof v === 'number') return Number.isInteger(v) ? String(v) : String(v);
  return String(v);
}

function sameNumber(a, b) {
  return Math.abs(Number(a) - Number(b)) <= 1e-9;
}

const live = dump.appAssetsPresent();
const useFixture = args.includes('--fixture') || !live;
if (args.includes('--refresh')) {
  if (!live) {
    console.error('cannot refresh: StageMix app assets not found (set LS9_APP_JS)');
    process.exit(2);
  }
  const out = dump.build();
  fs.writeFileSync(dump.fixturePath, JSON.stringify(out));
  console.log('refreshed ' + dump.fixturePath + ' (' + Object.keys(out).length + ' rows)');
  process.exit(0);
}

const app = useFixture
  ? JSON.parse(fs.readFileSync(dump.fixturePath, 'utf8'))
  : dump.build();
const rows = readCsv('effect-parameters.csv');
const tables = Object.fromEntries(readCsv('effect-tables.csv')
  .map(r => [r.table_name, r.values.split(',').map(Number)]));
const noteNames = JSON.parse(fs.readFileSync(path.join(__dirname, 'fixtures', 'effect-note-names.json'), 'utf8'));

const errors = [];
const seen = new Set();
for (const [id, v] of Object.entries(app)) {
  const csv = rows.find(r => r.effect_type === String(v.type) && r.pIndex === String(v.pIndex));
  if (!csv) {
    errors.push(id + ': missing from effect-parameters.csv');
    continue;
  }
  seen.add(csv.effect_type + ':' + csv.pIndex);
  const where = id + ' (' + csv.effect_name + ' ' + csv.key + ')';
  const check = (name, expected, actual) => {
    if (fmt(expected) !== fmt(actual)) {
      errors.push(where + ' ' + name + ': app=' + fmt(expected) + ' csv=' + fmt(actual));
    }
  };
  check('key', v.key, csv.key);
  check('face', v.face || '', csv.face);
  check('kind', v.kind, csv.kind);
  check('raw_min', v.min, csv.raw_min);
  check('raw_max', v.max, csv.raw_max);
  check('step', v.step, csv.raw_step);
  check('offset', v.offset == null ? 0 : v.offset, csv.offset);
  check('unit', v.unit || '', csv.unit);
  check('decimals', v.decimals || 0, csv.decimals);
  check('table_name', v.tableName || '', csv.table_name);
  if (v.kind === 'enum') {
    const values = v.specValues || v.values || ['OFF', 'ON'];
    check('enum_values', values.join('|'), csv.enum_values);
  }
  if (v.kind === 'note') {
    check('note_values', noteNames.join('|'), csv.enum_values);
  }
  if (v.tableName) {
    const table = tables[v.tableName];
    if (!table) {
      errors.push(where + ' table ' + v.tableName + ' missing from effect-tables.csv');
    } else {
      if (table.length !== v.table.length) {
        errors.push(where + ' table length: app=' + v.table.length + ' csv=' + table.length);
      }
      const n = Math.min(table.length, v.table.length);
      for (let i = 0; i < n; i++) {
        if (!sameNumber(table[i], v.table[i])) {
          errors.push(where + ' table ' + v.tableName + '[' + i + ']: app=' + v.table[i] + ' csv=' + table[i]);
          break;
        }
      }
    }
    // The compact inline copy must agree with the authoritative table file.
    if (csv.table_values && !csv.table_values.startsWith('@')) {
      const inline = csv.table_values.split(',').map(Number);
      if (inline.length !== v.table.length) {
        errors.push(where + ' inline table length: app=' + v.table.length + ' csv=' + inline.length);
      } else {
        for (let i = 0; i < inline.length; i++) {
          if (!sameNumber(inline[i], v.table[i])) {
            errors.push(where + ' inline table[' + i + ']: app=' + v.table[i] + ' csv=' + inline[i]);
            break;
          }
        }
      }
    }
  }
}
for (const r of rows) {
  const id = r.effect_type + ':' + r.pIndex;
  if (!seen.has(id)) errors.push(id + ': not produced by the app any more');
}

if (errors.length) {
  console.error('DRIFT: ' + errors.length + ' mismatch(es) against '
    + (useFixture ? 'the committed fixture' : 'the live app'));
  for (const e of errors.slice(0, 40)) console.error('  ' + e);
  if (errors.length > 40) console.error('  ... ' + (errors.length - 40) + ' more');
  process.exit(1);
}
console.log('OK: ' + rows.length + ' effect rows match '
  + (useFixture ? 'the committed app fixture' : 'the live app'));
