// Loads the app's browser scripts in a stubbed DOM and exposes the pure
// conversion helpers so the audit can compute conversion chains exactly.
const fs = require('fs');
const vm = require('vm');
const path = require('path');

const JS = process.env.LS9_APP_JS || path.resolve(__dirname, '../../..', 'ls9-remote-android/app/src/main/assets/js');

const stub = `
const __listeners = {};
var window = globalThis;
var document = {
  addEventListener(){}, querySelector(){return null}, querySelectorAll(){return []},
  getElementById(){return null}, createElement(){return {style:{},setAttribute(){},appendChild(){}}},
  body:{appendChild(){},classList:{add(){},remove(){},toggle(){}}},
  activeElement:null, documentElement:{style:{setProperty(){}}}, visibilityState:'visible'
};
var localStorage = { getItem(){return null}, setItem(){}, removeItem(){} };
var location = { protocol:'http:', host:'localhost' };
var navigator = { userAgent:'node' };
var WebSocket = function(){ return { addEventListener(){}, send(){} }; };
var requestAnimationFrame = function(){ return 0; };
var cancelAnimationFrame = function(){};
var getComputedStyle = function(){ return { top:'0px' }; };
var performance = { now:()=>0 };
`;

const files = ['fader.js', 'meter.js', 'tables.js', 'effects.js', 'app.js'];
let src = stub;
for (const f of files) src += '\n;' + fs.readFileSync(path.join(JS, f), 'utf8');
src += `
;globalThis.__API = {
  faderDb, faderRawFromDb, tableDisplay, tableNumber, tableValue,
  attDbText, attInputText, panLabel, fmtGainDb, haFmtDb, haUnitGainDb,
  delayMs, delayUnitsFromMs, delayUnitsToValue, delayUnitsFromValue, delayText,
  delayScaleInfo, delayStripLines, OUTPORT_MAX_UNITS, FALLBACK_FS,
  dynParamDisplay, dynTimeMs, dynParamRange, tableRawForNumber,
  fxSpecFor, fxSpecPhysical, fxSpecRaw, fxFormatSpec, fxValueLabel, fxParamSpec,
  FX_KEY_SPEC, FX_EFFECT_SPEC, FX_TABLES, FX_DEFAULT_PHYSICAL,
  fxMeta, fxFaceParams, fxSliderFaces, fxNoteTimeInfo, fxIsNoteKey,
  fxLin, fxTab, fxMs, FX_NOTE_INFO, FX_NOTE_NAMES, fxMidiNoteName,
  clamp, clampSafeMode, RECALL_SAFE_MAX, FOCUS_RECALL, MONITOR_LIMITS,
  MONITOR_INDEX, MONITOR_DEFAULTS, MONITOR_FIELDS, RECALL_MODE_FLAGS
};
`;

const ctx = vm.createContext({ console, JSON, Math, Number, String, Date, Array, Object, Error, Set, Map, Promise, parseInt, parseFloat, isNaN, RegExp, Boolean });
vm.runInContext(src, ctx, { filename: 'app-audit.js' });
module.exports = ctx.__API;
