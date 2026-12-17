# Value-spec fixtures

These files let the library regenerate and verify its value tables without the
StageMix app or network access.

| file | origin |
|---|---|
| `effect-app-specs.json` | effective `FX_EFFECT_SPEC` for all 691 `(type,pIndex)` rows, `node tools/dump_app_effect_specs.js` |
| `effect-audit-map.csv` | IPA/manual audit of every effect row (`work/value-audit/03-ipa-effect-map.csv` in the analysis tree) |
| `effect-gaps.csv` | pre-correction row audit (`work/value-audit/04-fx-gaps.csv`) used for provenance and the 13 UNKNOWN rows |
| `effect-note-names.json` | StageMix tempo-note labels |
| `app-harness.js` | loads the app's browser scripts in a stubbed DOM; `LS9_APP_JS` selects the assets folder |
| `dump-app-specs.js` | original audit dump script, kept for provenance |

Do not treat the JSON dump as a runtime resource. The library loads only the
CSVs under `src/main/resources/io/github/leocb/ls9/`.
