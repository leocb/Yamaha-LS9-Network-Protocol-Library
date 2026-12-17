#!/usr/bin/env node
// Dump the app's effective FX_EFFECT_SPEC for every (effect type, pIndex).
//
// Requires the StageMix app assets. Point LS9_APP_JS at the assets/js folder
// or place the app repository next to ls9-java (the default). The library does
// not need the app at runtime; the dump is only for regenerating and checking
// the committed resources.
//
//   node tools/dump_app_effect_specs.js [--out tools/fixtures/effect-app-specs.json]
'use strict';
const fs = require('fs');
const path = require('path');

function build() {
  const A = require(path.resolve(__dirname, 'fixtures', 'app-harness.js'));
  const out = {};
  for (let t = 0; t <= 80; t++) {
    const meta = A.fxMeta(t);
    if (!meta) continue;
    const seen = new Map();
    for (const face of meta.faces) {
      for (const p of face.params) {
        const idx = p.pIndex - 11;
        if (!seen.has(idx)) seen.set(idx, { p, face: face.key });
      }
    }
    for (const [idx, { p, face }] of seen) {
      const spec = A.fxSpecFor(t, p);
      const ov = A.FX_EFFECT_SPEC[t];
      const source = p.type === 'string' || p.type === 'bool' ? 'enum'
        : A.fxIsNoteKey(p.key) ? 'note'
          : (ov && ov[p.key]) ? 'override' : A.FX_KEY_SPEC[p.key] ? 'key' : 'fallback';
      out[t + ':' + p.pIndex] = {
        source,
        type: t, typeKey: meta.key, face, pIndex: p.pIndex, index: p.pIndex - 11,
        key: p.key, name: p.name, plistType: p.type, values: p.values || null,
        kind: spec.kind, min: spec.min, max: spec.max, step: spec.step, offset: spec.offset,
        unit: spec.unit, decimals: spec.decimals, suffix: spec.suffix || null,
        signed: !!spec.signed, midi: !!spec.midi,
        tableLen: spec.table ? spec.table.length : null,
        tableName: spec.table ? (Object.keys(A.FX_TABLES).find(k => A.FX_TABLES[k] === spec.table) || '?') : null,
        table: spec.table || null,
        tableFirst: spec.table ? spec.table.slice(0, 6) : null,
        tableLast: spec.table ? spec.table.slice(-4) : null,
        specValues: spec.values || null,
        displayMin: spec.kind === 'num' ? A.fxFormatSpec(spec, spec.min) : null,
        displayMax: spec.kind === 'num' ? A.fxFormatSpec(spec, spec.max) : null
      };
    }
  }
  return out;
}

function appAssetsPresent() {
  const dir = process.env.LS9_APP_JS
    || path.resolve(__dirname, '../..', 'ls9-remote-android/app/src/main/assets/js');
  return fs.existsSync(path.join(dir, 'app.js'));
}

if (require.main === module) {
  const args = process.argv.slice(2);
  const outIndex = args.indexOf('--out');
  const outPath = outIndex >= 0 && args[outIndex + 1]
    ? path.resolve(args[outIndex + 1])
    : path.resolve(__dirname, 'fixtures', 'effect-app-specs.json');
  const out = build();
  fs.mkdirSync(path.dirname(outPath), { recursive: true });
  fs.writeFileSync(outPath, JSON.stringify(out));
  console.log('dumped ' + Object.keys(out).length + ' rows to ' + outPath);
}

module.exports = { build, appAssetsPresent, fixturePath: path.resolve(__dirname, 'fixtures', 'effect-app-specs.json') };
