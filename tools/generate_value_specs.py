#!/usr/bin/env python3
"""Regenerate the value/scale resources used by io.github.leocb.ls9.value.

Inputs (all committed, so this runs without the app repository or network):

  tools/fixtures/effect-app-specs.json   effective FX_EFFECT_SPEC dump
  tools/fixtures/effect-audit-map.csv    IPA/manual audit of every effect row
  tools/fixtures/effect-gaps.csv         pre-correction audit status/confidence
  tools/fixtures/effect-note-names.json  StageMix tempo note names
  src/main/resources/io/github/leocb/ls9/ls9-parameters.csv
  src/main/resources/io/github/leocb/ls9/value-tables.csv

Outputs:

  src/main/resources/io/github/leocb/ls9/effect-tables.csv
  src/main/resources/io/github/leocb/ls9/effect-parameters.csv
  src/main/resources/io/github/leocb/ls9/parameter-values.csv

The app dump is refreshed by tools/dump_app_effect_specs.js (requires the
StageMix assets) and is compared by tools/check_effect_specs.js.
"""

from __future__ import annotations

import csv
import json
import math
import os
import re
import sys
from collections import OrderedDict

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FIXTURES = os.path.join(ROOT, "tools", "fixtures")
RES = os.path.join(ROOT, "src", "main", "resources", "io", "github", "leocb", "ls9")


def read_csv(path):
    with open(path, newline="", encoding="utf-8-sig") as fh:
        return list(csv.DictReader(fh))


def write_csv(path, columns, rows):
    with open(path, "w", newline="", encoding="utf-8") as fh:
        writer = csv.DictWriter(fh, fieldnames=columns, lineterminator="\n")
        writer.writeheader()
        for row in rows:
            writer.writerow({c: row.get(c, "") for c in columns})


def fmt_num(value):
    if value is None:
        return ""
    if isinstance(value, bool):
        return "1" if value else "0"
    if abs(value - round(value)) < 1e-12:
        return str(int(round(value)))
    return ("%.10f" % value).rstrip("0").rstrip(".")


def table_ref(name, values):
    """Inline compact tables, reference larger ones in effect-tables.csv."""
    if values is None:
        return ""
    if len(values) <= 200:
        return ",".join(fmt_num(v) for v in values)
    return "@effect-tables.csv:" + name


def parse_int(text):
    text = str(text).strip()
    if text.lower().startswith("0x"):
        return int(text, 16)
    return int(float(text))


def first_number(text):
    s = str(text).strip()
    if re.search(r"\bInf\b", s, re.IGNORECASE):
        return float("inf")
    m = re.search(r"-?(?:\d+(?:\.\d*)?|\.\d+)", s)
    return float(m.group(0)) if m else None


def extra_note(row, status):
    key = row["key"]
    t = row["type"]
    notes = []
    if status == "UNKNOWN":
        notes.append("UNKNOWN: no dumpable binding; value kept from the app and must not be changed without a live trace")
    if re.match(r"^(dlyNote|fbNote|modNote)", key):
        notes.append("tempo note: console T13 has 15 values 0..14, app exposes 0..13 (15th value unresolved)")
    if key in ("revTime", "revDly") and t in (58, 59, 60):
        notes.append("REV-X 70-value table 0.10..10.30 s; manual prints 27.94 s at ROOM SIZE 28, live max untraced")
    elif key == "revTime":
        notes.append("classic reverb table 0.30..99.00 s; LS9 Editor grid ends at 30 s, live max untraced")
    if key == "loRatio" and t in (58, 59, 60):
        notes.append("IPA identity 0..13 vs manual 0.1..2.4; library follows the IPA (unresolved)")
    if t in (54, 55) and key == "attack":
        notes.append("COMP260/260S attack is the 0..120 ms family guess; no IPA class or manual section (needs trace)")
    if key == "hold":
        notes.append("PRM TABLE #04 44.1 kHz column; raw 99 is an unpublished table gap")
    if key in ("decay", "release") and row.get("tableName") in ("decayrel",):
        notes.append("PRM TABLE #05 44.1 kHz column")
    if key in ("highfreq", "lowfreq", "mid1freq", "mid2freq", "mid3freq", "mid4freq"):
        notes.append("EQ601 frequency table has 137 entries but the published maximum raw is 124 (20 kHz)")
    if key == "miditrigger":
        notes.append("8 states OFF, C1..C6, ALL; the plist's MIDI-note table is not used by the console")
    if key in ("eqq", "EQQ"):
        notes.append("ascending quality table; raw 0 = Q 0.10, raw 40 = Q 10.0")
    if key in ("diffusion", "liveness", "offset", "resonance", "noisegate"):
        notes.append("range follows the Owner's Manual; the IPA Percent role inference was wrong")
    if key == "outlevel":
        notes.append("uniform 0.2 dB grid, -20.0..+40.0 dB")
    if key == "pan":
        notes.append("EBEffectPanTranslator raw 0..126, centre 63 (L63..C..R63)")
    if t == 40 and key == "frequency":
        notes.append("MULTI FILTER frequency is audio-rate (audiofreq table), not an LFO")
    if key in ("cmpAtk", "limAtk"):
        notes.append("Owner's Manual attack 0..120 ms")
    if key in ("cmpRel", "expRel", "limRel"):
        notes.append("Owner's Manual release 6 ms..46 s (decayrel table)")
    if key in ("cmpThre", "cmpThreLow", "cmpThreMid", "cmpThreHigh"):
        notes.append("Owner's Manual threshold -24.0..0.0 dB")
    if key == "limThre":
        notes.append("Owner's Manual limiter threshold -12.0..0.0 dB")
    if key == "expThre":
        notes.append("EBEffectMDynaExpThreshTranslator -54.0..-24.0 dB")
    if key == "roomSize" and t in (58, 59, 60):
        notes.append("REV-X ROOM SIZE 0..28")
    if key == "decay" and t in (58, 59, 60):
        notes.append("REV-X DECAY 0..53")
    if key == "mode":
        notes.append("Owner's Manual MODE 1..10 (raw 0..9 + 1)")
    if key == "oscillatorfreq":
        notes.append("RING MOD OSC FREQ 0.0..5000.0 Hz")
    if key == "triggermask":
        notes.append("FREEZE TRG MASK 0..1000 ms")
    if key in ("start", "end", "loop"):
        notes.append("FREEZE time at 44.1 kHz; a 48 kHz console scales by Fs/44100")
    seen = []
    for n in notes:
        if n not in seen:
            seen.append(n)
    return " | ".join(seen)


def effect_source(gap_row):
    if gap_row.get("status") == "UNKNOWN":
        return "app"
    e = gap_row.get("evidence", "") or ""
    tokens = [t.strip().lower() for t in re.split(r"[;|,]", e)]
    has_ipa = "ipa" in e
    has_manual = "manual" in e
    if has_ipa and has_manual:
        return "ipa+manual"
    if has_manual:
        return "manual"
    if has_ipa:
        return "ipa"
    if "plist" in e:
        return "plist"
    if "table" in e:
        return "ipa"
    return "ipa"


def generate_effect_parameters():
    with open(os.path.join(FIXTURES, "effect-app-specs.json"), encoding="utf-8") as fh:
        app = json.load(fh)
    key_to_type = {v["typeKey"]: int(v["type"]) for v in app.values()}
    audit = OrderedDict()
    for r in read_csv(os.path.join(FIXTURES, "effect-audit-map.csv")):
        audit[(key_to_type[r["effect_type"]], int(r["pIndex"]))] = r
    gaps = {}
    for r in read_csv(os.path.join(FIXTURES, "effect-gaps.csv")):
        gaps[(key_to_type[r["effect_type"]], int(r["pIndex"]))] = r
    with open(os.path.join(FIXTURES, "effect-note-names.json"), encoding="utf-8") as fh:
        note_names = json.load(fh)

    # type -> display name, from the audit (the app's typeKey is camelCase).
    names = {}
    for (t, _), r in audit.items():
        names[t] = r["effect_name"]

    tables = OrderedDict()
    table_source = {}
    rows = []
    for key, v in sorted(app.items(), key=lambda kv: (kv[1]["type"], kv[1]["pIndex"])):
        t = int(v["type"])
        p = int(v["pIndex"])
        audit_row = audit.get((t, p), {})
        gap_row = gaps.get((t, p), {})
        status = gap_row.get("status", "")
        kind = v["kind"]
        spec_min = int(v["min"]) if v.get("min") is not None else 0
        spec_max = int(v["max"]) if v.get("max") is not None else 0
        table = v.get("table")
        table_name = v.get("tableName") or ""
        if table:
            tables.setdefault(table_name, table)
            table_source.setdefault(table_name, audit_row.get("evidence", ""))
            raw_step = 1
            offset = 0
        else:
            raw_step = v.get("step", 1) or 1
            offset = v.get("offset") or 0
        enum_values = v.get("specValues") or v.get("values") or []
        if kind == "enum" and not enum_values:
            enum_values = ["OFF", "ON"]
        if kind == "note":
            enum_values = note_names
        flags = []
        if v.get("signed"):
            flags.append("signed")
        if v.get("midi"):
            flags.append("midi")
        if v.get("key") == "pan" and t not in (58, 59, 60):
            flags.append("pan")
        confidence = "unknown"
        if status != "UNKNOWN":
            confidence = "observed" if gap_row.get("confidence") == "obs" else "derived"
        rows.append({
            "effect_type": t,
            "effect_name": names.get(t, v.get("typeKey", "")),
            "pIndex": p,
            "app_index": p - 11,
            "key": v.get("key", ""),
            "param_name": v.get("name", ""),
            "face": v.get("face", ""),
            "kind": kind,
            "raw_min": spec_min,
            "raw_max": spec_max,
            "raw_step": fmt_num(raw_step),
            "offset": fmt_num(offset),
            "unit": v.get("unit", ""),
            "decimals": v.get("decimals", 0),
            "table_name": table_name,
            "table_values": table_ref(table_name, table) if table else "",
            "enum_values": "|".join(str(x) for x in enum_values),
            "flags": "|".join(flags),
            "suffix": v.get("suffix") or "",
            "source": effect_source(gap_row),
            "confidence": confidence,
            "notes": extra_note({"type": t, "key": v.get("key", ""), "tableName": table_name}, status),
        })

    table_rows = []
    for name, values in tables.items():
        ev = table_source.get(name, "")
        if name == "revxtime":
            note = "REV-X time translator: 70 non-uniform values; raw 69 = 10.30 s"
            src, conf = "ipa", "observed"
        elif name == "qualityrev10":
            note = "Ascending Q 0.1..10; raw 0 = 0.10, raw 40 = 10.0"
            src, conf = "ipa", "observed"
        elif "manual" in ev and "ipa" in ev:
            note = "Cross-checked against the Owner's Manual and the IPA; values agree"
            src, conf = "ipa+manual", "observed"
        elif "manual" in ev:
            note = "Owner's Manual / PRM TABLE value grid"
            src, conf = "manual", "derived"
        else:
            note = "IPA translator table"
            src, conf = "ipa", "observed"
        table_rows.append({
            "table_name": name,
            "length": len(values),
            "values": ",".join(fmt_num(x) for x in values),
            "source": src,
            "confidence": conf,
            "notes": note,
        })

    columns = ["effect_type", "effect_name", "pIndex", "app_index", "key", "param_name",
               "face", "kind", "raw_min", "raw_max", "raw_step", "offset", "unit", "decimals",
               "table_name", "table_values", "enum_values", "flags", "suffix",
               "source", "confidence", "notes"]
    write_csv(os.path.join(RES, "effect-parameters.csv"), columns, rows)
    write_csv(os.path.join(RES, "effect-tables.csv"),
              ["table_name", "length", "values", "source", "confidence", "notes"], table_rows)
    return rows, table_rows


# ---------------------------------------------------------------------------
# Non-effect parameter value scales
# ---------------------------------------------------------------------------

DYNAMICS_ELEMENTS = {0x0037, 0x003A, 0x0052, 0x0063, 0x0071}
PEQ_ELEMENTS = {0x003D, 0x0054, 0x0065, 0x0073}
PEQ_GAIN_INDICES = {0x000A, 0x000E, 0x0012, 0x0016}
ATT_ELEMENTS = {0x0034, 0x004F, 0x0060, 0x006E, 0x0208}
FADE_ELEMENTS = {0x002D, 0x004A, 0x005B, 0x0069}
DELAY_ELEMENTS = {0x021E, 0x021F, 0x0220, 0x0221, 0x0222}
OSC_LEVEL_INDICES = {0x0002, 0x0003}
OSC_FREQ_INDICES = {0x0004, 0x0005, 0x0007, 0x0009}
OSC_WIDTH, OSC_INTERVAL = 0x000A, 0x000B


def load_value_tables():
    tables = {}
    names = {}
    for r in read_csv(os.path.join(RES, "value-tables.csv")):
        tid = int(r["table_id"])
        names.setdefault(tid, r["table_name"])
        tables.setdefault(tid, {})[int(r["value"])] = r["display"]
    return tables, names


def numeric_table(values):
    out = []
    for raw in sorted(values):
        n = first_number(values[raw])
        if n is None:
            return None
        out.append(n)
    return out


def parameter_row(r, **kw):
    base = {
        "element_hex": r["element_hex"],
        "index_hex": r["index_hex"],
        "index_name": r["index_name"],
        "key": r["element"] + "." + r["index_name"],
        "kind": "linear",
        "raw_min": r["min"],
        "raw_max": r["max"],
        "raw_step": "1",
        "offset": "0",
        "unit": "",
        "decimals": "0",
        "table_name": "",
        "table_shift": "0",
        "min_physical": "",
        "max_physical": "",
        "signed": "1" if str(r["min"]).strip().startswith("-") else "0",
        "pan": "0",
        "suffix": "",
        "variant": "",
        "table_gaps": "",
        "source": "manual",
        "confidence": "derived",
        "notes": "",
    }
    base.update(kw)
    return base


def generate_parameter_values():
    params = read_csv(os.path.join(RES, "ls9-parameters.csv"))
    value_tables, table_names = load_value_tables()
    by_key = {}
    for r in params:
        by_key.setdefault((int(r["element_hex"], 16), int(r["index_hex"], 16)), []).append(r)

    rows = []
    seen = set()

    def emit(r, **kw):
        ident = (int(r["element_hex"], 16), int(r["index_hex"], 16), kw.get("variant", ""))
        if ident in seen:
            return
        seen.add(ident)
        rows.append(parameter_row(r, **kw))

    # 1. All parameters whose published value table supplies a display grid.
    for r in params:
        vt = int(r["value_table"] or 0)
        if vt == 0:
            continue
        values = value_tables.get(vt)
        if not values:
            continue
        table_name = "value-table:%d" % vt
        if vt == 3:
            emit(r, kind="fader", table_name="fader-table.csv", unit="dB", decimals="2",
                 min_physical="-inf", max_physical="10",
                 source="manual", confidence="observed",
                 notes="Official fader curve (PRM TABLE #03)")
        elif vt == 2:
            emit(r, kind="pan", table_name=table_name, unit="", decimals="0",
                 min_physical="-1", max_physical="1",
                 source="manual", confidence="observed",
                 notes="Signed pan/balance -63..63; display L63..C..R63")
        elif vt in (4, 5, 6, 7, 8, 9, 10):
            if vt == 9:
                # PRM TABLE #09 holds Q values on raw 0..40 (10.0 down to
                # 0.10) followed by RAW filter-type labels at 41..44. Only the
                # numeric rows are part of the value scale.
                q_values = {raw: values[raw] for raw in values if 0 <= raw <= 40}
                q_numeric = numeric_table(q_values)
                if q_numeric is None:
                    continue
                emit(r, kind="table", table_name=table_name, unit="", decimals="2",
                     raw_min="0", raw_max="40",
                     min_physical=fmt_num(min(q_numeric)),
                     max_physical=fmt_num(max(q_numeric)),
                     source="manual", confidence="observed",
                     notes="PRM TABLE #09 EQ Q grid (raw 0..40; raw 41..44 are filter labels)")
                continue
            numeric = numeric_table(values)
            if numeric is None:
                continue
            if vt == 8:
                # Table 8 merges the knee block (raw 0..5) and the compander
                # width block (raw 0..89). Emit both variants explicitly.
                emit(r, kind="enum", table_name=table_name, unit="", decimals="0",
                     raw_min="0", raw_max="5", variant="",
                     min_physical="0", max_physical="5",
                     source="manual", confidence="observed",
                     notes="PRM TABLE #08 knee block: HARD, 1.0..5.0")
                emit(r, kind="linear", table_name="", unit="dB", decimals="0",
                     raw_min="0", raw_max="89", raw_step="1", offset="1", variant="width",
                     min_physical="1", max_physical="90",
                     source="manual", confidence="observed",
                     notes="PRM TABLE #08 compander width block: 1..90 dB (raw+1)")
            elif vt == 7:
                emit(r, kind="table", table_name=table_name, unit="dB", decimals="1",
                     min_physical="0", max_physical="18", variant="",
                     source="manual", confidence="observed",
                     notes="PRM TABLE #07 positive gain block 0.0..+18.0 dB")
                emit(r, kind="table", table_name=table_name, table_shift="-18",
                     unit="dB", decimals="1", min_physical="-18", max_physical="0",
                     variant="compander", source="manual", confidence="observed",
                     notes="PRM TABLE #07 negative COMPANDER H/S gain block -18.0..0.0 dB")
            elif vt == 6:
                emit(r, kind="table", table_name=table_name, unit="", decimals="1",
                     suffix=":1", min_physical=str(numeric[0]),
                     max_physical=str(numeric[-1]),
                     source="manual", confidence="observed", notes="PRM TABLE #06 ratio grid")
            elif vt == 4:
                emit(r, kind="table", table_name=table_name, unit="ms", decimals="0",
                     raw_max="215", table_gaps="99",
                     min_physical="0.02", max_physical="2130",
                     source="manual", confidence="observed",
                     notes="PRM TABLE #04 44.1 kHz hold grid; raw 99 is unpublished")
            elif vt == 5:
                emit(r, kind="table", table_name=table_name, unit="ms", decimals="0",
                     raw_max="159", min_physical="6", max_physical="46000",
                     source="manual", confidence="observed",
                     notes="PRM TABLE #05 44.1 kHz decay/release grid")
            elif vt == 10:
                emit(r, kind="table", table_name=table_name, unit="Hz", decimals="0",
                     min_physical=str(numeric[0]), max_physical=str(numeric[-1]),
                     source="manual", confidence="observed", notes="PRM TABLE #10 EQ frequency grid")
        else:
            numeric = numeric_table(values)
            emit(r, kind="table" if numeric is not None else "enum",
                 table_name=table_name, unit="", decimals="0",
                 min_physical=str(numeric[0]) if numeric else str(parse_int(r["min"])),
                 max_physical=str(numeric[-1]) if numeric else str(parse_int(r["max"])),
                 source="manual", confidence="derived",
                 notes="Display table PRM TABLE #%d" % vt)

    # 2. Explicit numeric scales that have no value table or need a manual
    #    range correction.
    for r in params:
        el = int(r["element_hex"], 16)
        idx = int(r["index_hex"], 16)
        if el in ATT_ELEMENTS and idx == 0x0001 or (el == 0x0208 and idx == 0):
            emit(r, kind="linear", raw_min="-960", raw_max="240", offset="0", raw_step="0.1",
                 unit="dB", decimals="1", min_physical="-96", max_physical="24",
                 source="manual", confidence="observed",
                 notes="Owner's Manual -96.0..+24.0 dB in 0.1 dB steps")
        if el in (0x002A, 0x032D) and idx == 0x0001:
            emit(r, kind="linear", raw_min="0", raw_max="72", offset="10", raw_step="-1",
                 unit="dB", decimals="0", min_physical="-62", max_physical="10", signed="1",
                 source="manual", confidence="observed",
                 notes="HA gain: raw = 10 - dB (10 = 0 dB, 72 = -62 dB)")
        if el in (0x0123,) and 0x0005 <= idx <= 0x000C:
            emit(r, kind="linear", raw_min="0", raw_max="72", offset="10", raw_step="-1",
                 unit="dB", decimals="0", min_physical="-62", max_physical="10", signed="1",
                 source="manual", confidence="observed",
                 notes="AD8HR/AD824 external HA gain: raw = 10 - dB")
        if el in PEQ_ELEMENTS and idx in PEQ_GAIN_INDICES:
            emit(r, kind="linear", raw_min="-180", raw_max="180", offset="0", raw_step="0.1",
                 unit="dB", decimals="1", min_physical="-18", max_physical="18",
                 source="manual", confidence="observed",
                 notes="PEQ gain 0.1 dB/count; Owner's Manual +/-18.0 dB (CSV comment says +/-15)")
        if el == 0x007F and 0x0009 <= idx <= 0x0046:
            emit(r, kind="linear", raw_min="-150", raw_max="150", offset="0", raw_step="0.1",
                 unit="dB", decimals="1", min_physical="-15", max_physical="15",
                 source="manual", confidence="observed", notes="GEQ gain 0.1 dB/count")
        if el in DYNAMICS_ELEMENTS:
            if idx == 0x0009:
                emit(r, kind="linear", raw_min="0", raw_max="120", offset="0", raw_step="1",
                     unit="ms", decimals="0", min_physical="0", max_physical="120",
                     source="manual", confidence="observed",
                     notes="Owner's Manual ATTACK 0..120 ms")
            elif idx == 0x000A:
                emit(r, kind="linear", raw_min="-70", raw_max="0", offset="0", raw_step="1",
                     unit="dB", decimals="1", min_physical="-inf", max_physical="0",
                     source="manual", confidence="observed",
                     notes="RANGE: raw -70 is -infinity, otherwise dB")
            elif idx == 0x0010:
                emit(r, kind="linear", raw_min="-540", raw_max="0", offset="0", raw_step="0.1",
                     unit="dB", decimals="1", min_physical="-54", max_physical="0",
                     source="manual", confidence="observed",
                     notes="Dynamics threshold 0.1 dB/count, -54.0..0.0 dB")
            elif idx == 0x000B:
                emit(r, kind="table", table_name="value-table:4", raw_min="0", raw_max="215",
                     unit="ms", decimals="0", table_gaps="99",
                     min_physical="0.02", max_physical="2130",
                     source="manual", confidence="observed",
                     notes="PRM TABLE #04 HOLD; raw 99 is an unpublished table gap")
            elif idx == 0x000C:
                emit(r, kind="table", table_name="value-table:5", raw_min="0", raw_max="159",
                     unit="ms", decimals="0", min_physical="6", max_physical="46000",
                     source="manual", confidence="observed",
                     notes="PRM TABLE #05 DECAY/RELEASE")
            elif idx == 0x000D:
                emit(r, kind="table", table_name="value-table:6", raw_min="0", raw_max="15",
                     unit="", decimals="1", min_physical="1", max_physical="20",
                     source="manual", confidence="observed",
                     notes="PRM TABLE #06 RATIO")
            elif idx == 0x000E:
                emit(r, kind="table", table_name="value-table:7", raw_min="0", raw_max="180",
                     unit="dB", decimals="1", min_physical="0", max_physical="18",
                     variant="", source="manual", confidence="observed",
                     notes="PRM TABLE #07 positive gain block 0.0..+18.0 dB")
                emit(r, kind="table", table_name="value-table:7", table_shift="-18",
                     raw_min="0", raw_max="180", unit="dB", decimals="1",
                     min_physical="-18", max_physical="0", variant="compander",
                     source="manual", confidence="observed",
                     notes="COMPANDER H/S negative gain block -18.0..0.0 dB")
            elif idx == 0x000F:
                emit(r, kind="enum", table_name="value-table:8", raw_min="0", raw_max="5",
                     unit="", decimals="0", min_physical="0", max_physical="5",
                     variant="", source="manual", confidence="observed",
                     notes="PRM TABLE #08 knee block stops at raw 5")
                emit(r, kind="linear", raw_min="0", raw_max="89", offset="1", raw_step="1",
                     unit="dB", decimals="0", min_physical="1", max_physical="90",
                     variant="width", source="manual", confidence="observed",
                     notes="COMPANDER WIDTH shares index 0x000F: raw+1 dB, 1..90")
        if el in FADE_ELEMENTS and idx in (0x0001, 0x0002):
            emit(r, kind="linear", raw_min="0", raw_max="600", offset="0", raw_step="0.1",
                 unit="s", decimals="1", min_physical="0", max_physical="60",
                 source="manual", confidence="observed",
                 notes="Scene fade time/start offset, 0.1 s steps, 0.0..60.0 s")
        if el == 0x0003 and idx == 0x0003:
            emit(r, kind="linear", raw_min="0", raw_max="600", offset="0", raw_step="0.1",
                 unit="s", decimals="1", min_physical="0", max_physical="60",
                 source="manual", confidence="observed",
                 notes="Master scene fade time, 0.1 s steps")
        if el == 0x001C and idx == 0x0001:
            emit(r, kind="linear", raw_min="0", raw_max="990", offset="0", raw_step="0.5",
                 unit="s", decimals="1", min_physical="0", max_physical="495",
                 source="manual", confidence="derived",
                 notes="Scene link delay, 0.5 s precision")
        if el in DELAY_ELEMENTS and idx == 0x0002:
            emit(r, kind="linear", raw_min="0", raw_max="60000", offset="0", raw_step="0.01",
                 unit="ms", decimals="2", min_physical="0", max_physical="600",
                 source="manual", confidence="observed",
                 notes="Out-port/monitor/cue delay: 1 count = 0.01 ms, 0..600.00 ms")
        if el == 0x021B:
            if idx in OSC_LEVEL_INDICES:
                emit(r, kind="linear", raw_min="-96", raw_max="0", offset="0", raw_step="1",
                     unit="dB", decimals="0", min_physical="-96", max_physical="0",
                     source="manual", confidence="observed", notes="Oscillator level -96..0 dB")
            elif idx == OSC_WIDTH:
                emit(r, kind="linear", raw_min="1", raw_max="100", offset="0", raw_step="0.1",
                     unit="s", decimals="1", min_physical="0.1", max_physical="10",
                     source="manual", confidence="observed", notes="Oscillator width 0.1..10.0 s")
            elif idx == OSC_INTERVAL:
                emit(r, kind="linear", raw_min="1", raw_max="30", offset="0", raw_step="1",
                     unit="s", decimals="0", min_physical="1", max_physical="30",
                     source="manual", confidence="observed", notes="Oscillator interval 1..30 s")
        if el == 0x021C and idx == 0x000A:
            emit(r, kind="linear", raw_min="-96", raw_max="0", offset="0", raw_step="1",
                 unit="dB", decimals="0", min_physical="-96", max_physical="0",
                 source="manual", confidence="observed", notes="Monitor dim level -96..0 dB")
        if el == 0x013D and idx == 0x0004:
            emit(r, kind="linear", raw_min="-96", raw_max="0", offset="0", raw_step="1",
                 unit="dB", decimals="0", min_physical="-96", max_physical="0",
                 source="manual", confidence="observed", notes="Talkback dim level -96..0 dB")
        if el == 0x015D and idx in (0x0008, 0x0009, 0x000A):
            emit(r, kind="linear", raw_min="0", raw_max="30", offset="-20", raw_step="1",
                 unit="dB", decimals="0", min_physical="-20", max_physical="10", signed="1",
                 source="manual", confidence="derived", notes="Cue trim -20..+10 dB, 1 dB step")

        if el == 0x004D and idx == 0x0000:
            emit(r, kind="pan", table_name="value-table:2", raw_min="-63", raw_max="63",
                 min_physical="-1", max_physical="1",
                 source="manual", confidence="observed",
                 notes="kMixBalance shares PRM TABLE #02 pan/balance encoding -63..63")

    columns = ["element_hex", "index_hex", "index_name", "key", "kind", "raw_min",
               "raw_max", "raw_step", "offset", "unit", "decimals", "table_name",
               "table_shift", "min_physical", "max_physical", "signed", "pan", "suffix", "variant",
               "table_gaps", "source", "confidence", "notes"]
    rows.sort(key=lambda r: (int(r["element_hex"], 16), int(r["index_hex"], 16), r["variant"]))
    write_csv(os.path.join(RES, "parameter-values.csv"), columns, rows)
    return rows


def main():
    effects, tables = generate_effect_parameters()
    params = generate_parameter_values()
    print("effect-parameters.csv: %d rows, %d effect types, %d tables" % (
        len(effects), len({r["effect_type"] for r in effects}), len(tables)))
    print("parameter-values.csv: %d rows" % len(params))


if __name__ == "__main__":
    sys.exit(main())
