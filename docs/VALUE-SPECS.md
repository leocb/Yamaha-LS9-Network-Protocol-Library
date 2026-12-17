# Value and scale specifications

The library sends raw wire values, but almost no control is a raw value to the
user. A fader is a 0..1023 index into a curve, a REV-X time is a 70-entry table,
a dynamics knee stops at raw 5 while the shared element allows 89, and an
effect parameter is an index into a per-program plist. Rediscovering those
mappings per application is how an editor ends up writing an out-of-range value
that the console silently ignores.

Two committed resources and their registries make the mapping queryable
offline:

| resource | rows | content |
|---|---:|---|
| `effect-parameters.csv` | 691 | every effect parameter of the 54 StageMix effect types, keyed by `effect_type` + `pIndex` |
| `effect-tables.csv` | 27 | the lookup tables those rows reference (including the 70-value REV-X time table) |
| `parameter-values.csv` | 366 | non-effect controls whose raw value is not the physical value (fader, pan/balance including `kMixBalance`, attenuator, HA, PEQ/GEQ and EQ Q grids, dynamics, delays, oscillator, monitor, scene fade) |

`ls9-parameters.csv` remains the authority for numeric min/max and the wire
address. These files only add the scale, display and audited range corrections.

## Query a spec

```java
Ls9EffectParameterRegistry effects = Ls9EffectParameterRegistry.get();

EffectParameterSpec time = effects.get(58, "revTime");   // REV-X HALL
time.minRaw();                 // 0
time.maxRaw();                 // 69
time.display(47);              // "1.72 s"
time.toPhysical(47);           // 1.72
time.toRaw(1.72);              // 47
time.source();                 // "ipa"
time.confidence();             // "observed"
time.tableName();              // "revxtime"

for (EffectParameterSpec spec : effects.forEffect(58)) {
    System.out.println(spec.key() + " = " + spec.display(spec.minRaw()));
}
```

The same command is available by `pIndex`:

```java
EffectParameterSpec same = effects.get(58, 11);
```

A key can repeat across faces: DUAL PITCH has two `pitch` rows (`pitch1`,
`pitch2`), MULTI FILTER three `frequency` rows. `get(type,key)` returns the
first, `findAll(type,key)` returns every row, and `find(type,key,face)` picks
one. `Ls9Effect.parameter(key)` refuses an ambiguous key and names the pIndexes
instead of silently sending to the wrong channel.

## Set a physical value

```java
try (Ls9Console ls9 = Ls9Console.connect("192.168.0.128")) {
    Ls9Effect fx = ls9.effect(0);                  // effect processor 5

    Ls9EffectParameter time = fx.parameter("revTime");
    time.setPhysical(1.72);                        // sends raw 47
    System.out.println(time.getPhysical());        // 47 -> 1.72

    // A parameter that does not have a physical scale has no setPhysical.
    Ls9EffectParameter bypass = fx.parameter("sync");
    bypass.setDisplay("ON");                       // enum label

    // The type can be passed explicitly to avoid the 0x0100/10 read.
    Ls9EffectParameter pan = fx.parameterForType(19, "pan");
    pan.setRaw(63);                                // display "C"
}
```

Non-effect parameters go through `Ls9Parameter`:

```java
Ls9Parameter fader = ls9.parameter("kInputFader", "kFader", 0);
fader.setPhysical(0.0);           // raw 823
fader.getPhysical();              // 0.0
fader.display(823);               // "0.00 dB"

Ls9Parameter peq = ls9.parameter("kInputEQ", "kEQ1G", 0);
peq.setPhysical(18.0);            // raw 180, display "+18.0 dB"

Ls9Parameter outport = ls9.parameter("kSetupOmniDelay", "kDelayTime", 0);
outport.setPhysical(500.0);       // raw 50000, display "500.00 ms"
```

Controls sharing one element/index on purpose expose a named variant:

```java
Ls9Parameter gain = ls9.parameter("kInputDynamics1", "kDynaGain", 0);
gain.valueSpec();                    // compressor/expander 0.0..+18.0 dB
gain.valueSpec("compander");         // COMPANDER H/S -18.0..0.0 dB

Ls9Parameter kneeOrWidth = ls9.parameter("kInputDynamics1", "kDynaKnee", 0);
kneeOrWidth.valueSpec();             // knee 0..5
kneeOrWidth.valueSpec("width");      // COMPANDER WIDTH 1..90 dB
kneeOrWidth.setPhysical(45.0, "width");   // raw 44
```

## Validation

High-level writes are strict by default:

* `Ls9Parameter.setRaw` / `set` and `Ls9EffectParameter.setRaw` / `set`
  validate first and throw `Ls9ValueOutOfRangeException`.
* The exception carries the address, semantic key, supplied value, allowed
  min/max and unit. It extends `Ls9Exception`, so existing `IOException`
  handling still compiles.
* `validateRaw(value)` checks without sending. `isValidRaw(value)` is the
  non-throwing form.
* The explicit unchecked path is `setRawUnchecked` / `setUnchecked` on both
  classes for calibration, a deliberate hardware trace, or restoring a known
  image.
* The low-level `Ls9Console.set(ParameterAddress, long)` and
  `setSigned(...)` are unchanged. Watchdog, bulk-dump, setup-bit and signed-pan
  internal writes never pass through the high-level validation.

The base range comes from `ls9-parameters.csv`. A value spec can narrow it
(the compressor knee stops at raw 5 although the shared index publishes 89)
and can widen the display (PEQ gain is 0.1 dB and +/-18 dB, not the XLS
comment's 12-step +/-15 dB). A physical value outside the audited range throws
before conversion; a physical value inside the range converts to the nearest
valid raw (tables use nearest entry, not truncation).

`setDisplay("1.72 s")`, `parsePhysical("1.72")` and the effect
`setDisplay("ON")` accept what the UI shows. `HOLD` raw 99 is a declared table
gap: it is inside the published range, `display(99)` returns `—`, and
`isTableGap(99)` is true. The console accepts the raw; there is simply no
published label.

## Provenance and confidence

Each effect row has two provenance fields:

* `source` — `ipa` (translator object in the StageMix IPA), `manual` (LS9
  Owner's Manual / published parameter sheet), `ipa+manual` (both agree or the
  manual settles an IPA role inference), or `app` (no authority at all).
* `confidence` — `observed` (translator table/class was read from the IPA),
  `derived` (role inference from the plist or manual) or `unknown`.

`observed` describes the translator, not the `(effect, pIndex)` binding: the
IPA keys translators by parameter class and the plist carries no reader, so the
binding is still a role inference even when the translator is real. The manual
is the tie-breaker wherever the IPA is shared with CL/QL/M7CL.

### The 13 rows with no authoritative binding

`COMP260/260S/276/276S` ratio, `FREEZE` recording delay and the six
`OPEN DECK` record/repro level/high/bias rows are kept exactly as the app had
them, with `source=app` and `confidence=unknown`. No hardware trace exists for
them in this repository. Do not "fix" them blind; a live
`min/maxParamValue`/`internalToString` trace is the acceptance step.

### Other unresolved values

* **Tempo notes (45 rows).** Console `EBEffectNoteTranslatorT13` is 0..14
  (15 values); the app exposes 14 (0..13). Raw 14 is unreachable and the
  T13/T14/T15 label split is not dumpable.
* **REV-X time.** The IPA table ends at raw 69 = 10.30 s. The manual prints
  27.94 s at ROOM SIZE 28, so the live table may extend further. The library
  caps at 69, like the app and the editor.
* **Classic reverb time.** The table runs 0.30..99.00 s per the manual; the
  LS9 Editor grid stops at 30 s. The live maximum is untraced.
* **REV-X LO. RATIO.** The IPA translator is identity 0..13; the manual says
  0.1..2.4. The library follows the IPA.
* **COMP260/260S attack.** Guessed 0..120 ms from the same family; neither an
  IPA class nor a manual section exists.

## Regeneration and drift detection

The effect resources are generated from an app dump plus the IPA/manual audit:

```bash
# 1. Refresh the app dump (needs the StageMix assets; no network)
node tools/dump_app_effect_specs.js

# 2. Regenerate the CSVs from tools/fixtures
python3 tools/generate_value_specs.py

# 3. Prove the app and the library agree
node tools/check_effect_specs.js            # live app when present, else fixture
node tools/check_effect_specs.js --fixture  # always the committed fixture
```

`tools/check_effect_specs.js` compares every `(type,pIndex)` row, the range,
step, unit, enum labels and every table entry, and exits non-zero naming the
drift. It never touches the network. `--refresh` rewrites the committed
fixture from the live app.

When the console's plist or `FX_EFFECT_SPEC` changes, the check fails until the
fixture and CSV are regenerated in the same change. When only a non-effect
scale changes, edit the rule in `tools/generate_value_specs.py`, regenerate,
and update this document.

## App consumption

The Android app does not keep a second hand-maintained scale table.
`ls9-remote-android/tools/generate_value_specs.js` reads these four resources
(`effect-parameters.csv`, `effect-tables.csv`, `parameter-values.csv` and
`value-tables.csv`) and emits `app/src/main/assets/js/value-specs.js` with
`window.LS9_EFFECT_VALUE_SPECS`, `window.LS9_PARAMETER_VALUE_SPECS`,
`window.LS9_VALUE_TABLES` and the 66 compiled non-effect display tables in
`window.LS9_LIB_TABLES`. `./build-lib.sh` runs the generator after building
the JAR. The app's conversion helpers (`libParamSpec`, `libParamPhysical`,
`libParamRaw`, `libParamDisplay`) resolve the generated parameter specs by
address/name, `tables.js` prefers `LS9_LIB_TABLES`, and
`node tools/value-spec-parity.test.js` fails when the committed generated file
or the legacy display-table fallback drifts from these CSVs. Mutating a
generated spec or table in `node tools/value-conversions.test.js` reproduces
the changed output through the real UI conversion paths, proving the app uses
the library values rather than a local copy.

## What is not covered

* No physical LS9 was attached. The console-side behaviour is validated
  against `ls9-virtual-console` and the disassembly, not hardware.
* Meter and fader display tables already live in `fader-table.csv`,
  `meter-table.csv` and `value-tables.csv`; the registries reference them by
  name instead of duplicating them.
* Enum labels for non-effect controls stay in `value-tables.csv`; the new
  `parameter-values.csv` only adds numeric scaling and audited numeric ranges.
