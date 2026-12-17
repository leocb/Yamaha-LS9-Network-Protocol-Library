// Dump the app's effective effect spec for every (type, pIndex), using the real
// app.js code through harness.js. Read-only audit helper.
const fs = require('fs');
const A = require('./harness.js');
const out = {};
const ALL = [];
for (let t = 0; t <= 80; t++) if (A.fxMeta(t)) ALL.push({ index: t });
for (const t of ALL.map(e => e.index)) {
  const meta = A.fxMeta(t);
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
    const rec = {
      source,
      type: t, typeKey: meta.key, face, pIndex: p.pIndex, index: p.pIndex - 11,
      key: p.key, name: p.name, plistType: p.type, values: p.values || null,
      kind: spec.kind, min: spec.min, max: spec.max, step: spec.step, offset: spec.offset,
      unit: spec.unit, decimals: spec.decimals, suffix: spec.suffix || null, signed: !!spec.signed,
      midi: !!spec.midi, tableLen: spec.table ? spec.table.length : null,
      tableName: spec.table ? (Object.keys(A.FX_TABLES).find(k => A.FX_TABLES[k] === spec.table) || '?') : null,
      table: spec.table || null,
      tableFirst: spec.table ? spec.table.slice(0, 6) : null,
      tableLast: spec.table ? spec.table.slice(-4) : null,
      displayMin: spec.kind === 'num' ? A.fxFormatSpec(spec, spec.min) : null,
      displayMax: spec.kind === 'num' ? A.fxFormatSpec(spec, spec.max) : null
    };
    out[t + ':' + p.pIndex] = rec;
  }
}
fs.writeFileSync(__dirname + '/04-app-specs.json', JSON.stringify(out, null, 0));
console.log('rows', Object.keys(out).length);
