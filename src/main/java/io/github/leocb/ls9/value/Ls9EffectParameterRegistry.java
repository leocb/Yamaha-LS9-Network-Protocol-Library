package io.github.leocb.ls9.value;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import io.github.leocb.ls9.internal.Csv;
import io.github.leocb.ls9.internal.Io;
import io.github.leocb.ls9.internal.Text;

/**
 * Lazy registry of the audited effect parameter specs.
 *
 * <p>Loads {@code effect-parameters.csv} and {@code effect-tables.csv} from the
 * JAR on first use. No network, no external dependency: an Android client can
 * query the exact StageMix mapping offline.
 */
public final class Ls9EffectParameterRegistry {

    private static final String PARAMETERS = "/io/github/leocb/ls9/effect-parameters.csv";
    private static final String TABLES = "/io/github/leocb/ls9/effect-tables.csv";

    private static volatile Ls9EffectParameterRegistry instance;

    private final Map<Integer, Map<String, EffectParameterSpec>> byKey;
    private final Map<Integer, Map<String, List<EffectParameterSpec>>> byKeyAll;
    private final Map<Integer, Map<Integer, EffectParameterSpec>> byPIndex;
    private final Map<Integer, String> effectNames;
    private final List<EffectParameterSpec> all;
    private final Map<String, double[]> tables;

    private Ls9EffectParameterRegistry(Map<Integer, Map<String, EffectParameterSpec>> byKey,
                                       Map<Integer, Map<String, List<EffectParameterSpec>>> byKeyAll,
                                       Map<Integer, Map<Integer, EffectParameterSpec>> byPIndex,
                                       Map<Integer, String> effectNames,
                                       List<EffectParameterSpec> all,
                                       Map<String, double[]> tables) {
        this.byKey = Collections.unmodifiableMap(byKey);
        this.byKeyAll = Collections.unmodifiableMap(byKeyAll);
        this.byPIndex = Collections.unmodifiableMap(byPIndex);
        this.effectNames = Collections.unmodifiableMap(effectNames);
        this.all = Collections.unmodifiableList(all);
        this.tables = Collections.unmodifiableMap(tables);
    }

    public static Ls9EffectParameterRegistry get() {
        Ls9EffectParameterRegistry local = instance;
        if (local == null) {
            synchronized (Ls9EffectParameterRegistry.class) {
                local = instance;
                if (local == null) {
                    local = load();
                    instance = local;
                }
            }
        }
        return local;
    }

    private static Ls9EffectParameterRegistry load() {
        Map<String, double[]> tables = loadTables();
        Map<Integer, Map<String, EffectParameterSpec>> byKey = new TreeMap<>();
        Map<Integer, Map<String, List<EffectParameterSpec>>> byKeyAll = new TreeMap<>();
        Map<Integer, Map<Integer, EffectParameterSpec>> byPIndex = new TreeMap<>();
        Map<Integer, String> names = new TreeMap<>();
        List<EffectParameterSpec> all = new ArrayList<>();
        try (InputStream in = Ls9EffectParameterRegistry.class.getResourceAsStream(PARAMETERS)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + PARAMETERS);
            }
            String text = new String(Io.readAll(in), StandardCharsets.UTF_8);
            int[] rowIndex = {0};
            Csv.forEachRow(text, row -> {
                if (rowIndex[0]++ == 0) {
                    return;
                }
                if (row.size() < 22 || row.get(0).trim().isEmpty()) {
                    return;
                }
                int effectType = Integer.parseInt(row.get(0).trim());
                String effectName = row.get(1).trim();
                int pIndex = Integer.parseInt(row.get(2).trim());
                int appIndex = Integer.parseInt(row.get(3).trim());
                String key = row.get(4).trim();
                String paramName = row.get(5).trim();
                String face = row.get(6).trim();
                EffectParameterSpec.Kind kind =
                        EffectParameterSpec.Kind.valueOf(row.get(7).trim().toUpperCase(Locale.ROOT));
                long rawMin = Long.parseLong(row.get(8).trim());
                long rawMax = Long.parseLong(row.get(9).trim());
                double rawStep = parseDouble(row.get(10));
                double offset = parseDouble(row.get(11));
                String unit = row.get(12).trim();
                int decimals = row.get(13).trim().isEmpty() ? 0 : Integer.parseInt(row.get(13).trim());
                String tableName = row.get(14).trim();
                String[] enumValues = split(row.get(16));
                String[] flags = split(row.get(17));
                String suffix = row.get(18).trim();
                String source = row.get(19).trim();
                String confidence = row.get(20).trim();
                String notes = row.get(21).trim();

                ValueScale scale;
                if (kind == EffectParameterSpec.Kind.ENUM) {
                    scale = ValueScale.enumeration(key, rawMin, rawMax, enumValues, null,
                            ValueScale.Kind.ENUM, notes);
                } else if (kind == EffectParameterSpec.Kind.NOTE) {
                    scale = ValueScale.enumeration(key, rawMin, rawMax, enumValues, null,
                            ValueScale.Kind.NOTE, notes);
                } else if (!tableName.isEmpty()) {
                    double[] values = tables.get(tableName);
                    if (values == null) {
                        throw new IllegalStateException("effect parameter " + effectType + "/"
                                + pIndex + " references missing table " + tableName);
                    }
                    scale = ValueScale.table(tableName, rawMin, rawMax, values, unit,
                            decimals, suffix, notes);
                } else {
                    scale = ValueScale.linear(key, rawMin, rawMax, rawStep, offset, unit,
                            decimals, hasFlag(flags, "signed"), hasFlag(flags, "pan"),
                            suffix, notes);
                }
                EffectParameterSpec spec = new EffectParameterSpec(effectType, effectName,
                        pIndex, appIndex, key, paramName, face, kind, rawMin, rawMax, rawStep,
                        offset, unit, decimals, tableName, enumValues, flags, suffix,
                        source, confidence, notes, scale);
                // A key can repeat across faces (DUAL PITCH channel 1/2,
                // MULTI FILTER band 1/2/3). Keep every occurrence for
                // findAll(), and a first-wins map for the simple lookup.
                byKey.computeIfAbsent(effectType, k -> new LinkedHashMap<>()).putIfAbsent(key, spec);
                byKeyAll.computeIfAbsent(effectType, k -> new LinkedHashMap<>())
                        .computeIfAbsent(key, k -> new ArrayList<>()).add(spec);
                byPIndex.computeIfAbsent(effectType, k -> new LinkedHashMap<>()).put(pIndex, spec);
                names.putIfAbsent(effectType, effectName);
                all.add(spec);
            });
        } catch (IOException e) {
            throw new IllegalStateException("cannot load " + PARAMETERS, e);
        }
        return new Ls9EffectParameterRegistry(byKey, byKeyAll, byPIndex, names, all, tables);
    }

    private static Map<String, double[]> loadTables() {
        Map<String, double[]> tables = new LinkedHashMap<>();
        try (InputStream in = Ls9EffectParameterRegistry.class.getResourceAsStream(TABLES)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + TABLES);
            }
            String text = new String(Io.readAll(in), StandardCharsets.UTF_8);
            int[] rowIndex = {0};
            Csv.forEachRow(text, row -> {
                if (rowIndex[0]++ == 0) {
                    return;
                }
                if (row.size() < 3 || row.get(0).trim().isEmpty()) {
                    return;
                }
                String[] parts = row.get(2).split(",");
                double[] values = new double[parts.length];
                for (int i = 0; i < parts.length; i++) {
                    String p = parts[i].trim();
                    values[i] = p.isEmpty() ? Double.NaN : Double.parseDouble(p);
                }
                tables.put(row.get(0).trim(), values);
            });
        } catch (IOException e) {
            throw new IllegalStateException("cannot load " + TABLES, e);
        }
        return tables;
    }

    private static double parseDouble(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) {
            return 0;
        }
        return Double.parseDouble(t);
    }

    private static String[] split(String text) {
        if (text == null || Text.isBlank(text)) {
            return new String[0];
        }
        return text.split("\\|", -1);
    }

    private static boolean hasFlag(String[] flags, String wanted) {
        for (String flag : flags) {
            if (flag.equals(wanted)) {
                return true;
            }
        }
        return false;
    }

    /** Specs are ordered by effect type and pIndex. */
    public List<EffectParameterSpec> all() {
        return all;
    }

    public int size() {
        return all.size();
    }

    public Optional<EffectParameterSpec> find(int effectType, String key) {
        Map<String, EffectParameterSpec> map = byKey.get(effectType);
        return map == null ? Optional.empty() : Optional.ofNullable(map.get(key));
    }

    public Optional<EffectParameterSpec> find(int effectType, int pIndex) {
        Map<Integer, EffectParameterSpec> map = byPIndex.get(effectType);
        return map == null ? Optional.empty() : Optional.ofNullable(map.get(pIndex));
    }

    /**
     * Every row with a repeated key. DUAL PITCH has two {@code pitch} rows,
     * MULTI FILTER three {@code frequency} rows; the console address is the
     * pIndex, never the key alone.
     */
    public List<EffectParameterSpec> findAll(int effectType, String key) {
        Map<String, List<EffectParameterSpec>> map = byKeyAll.get(effectType);
        if (map == null) {
            return Collections.emptyList();
        }
        List<EffectParameterSpec> specs = map.get(key);
        return specs == null ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(specs));
    }

    /** Looks a repeated key up by its app face, for example {@code channel1}. */
    public Optional<EffectParameterSpec> find(int effectType, String key, String face) {
        for (EffectParameterSpec spec : findAll(effectType, key)) {
            if (spec.face().equals(face)) {
                return Optional.of(spec);
            }
        }
        return Optional.empty();
    }

    public EffectParameterSpec get(int effectType, String key) {
        return find(effectType, key).orElseThrow(() -> new IllegalArgumentException(
                "unknown effect parameter " + effectType + "." + key));
    }

    public EffectParameterSpec get(int effectType, int pIndex) {
        return find(effectType, pIndex).orElseThrow(() -> new IllegalArgumentException(
                "unknown effect parameter " + effectType + " pIndex " + pIndex));
    }

    /** Every spec of one effect type, ordered by pIndex. */
    public List<EffectParameterSpec> forEffect(int effectType) {
        Map<Integer, EffectParameterSpec> map = byPIndex.get(effectType);
        if (map == null) {
            return Collections.emptyList();
        }
        List<EffectParameterSpec> out = new ArrayList<>(map.values());
        return Collections.unmodifiableList(out);
    }

    /** Effect types present in the resource, ascending. */
    public List<Integer> effectTypes() {
        return Collections.unmodifiableList(new ArrayList<>(byPIndex.keySet()));
    }

    public String effectName(int effectType) {
        return effectNames.getOrDefault(effectType, "");
    }

    public boolean hasEffect(int effectType) {
        return byPIndex.containsKey(effectType);
    }

    /** A named effect lookup table, for example {@code revxtime}. */
    public java.util.Optional<double[]> table(String name) {
        double[] values = tables.get(name);
        return values == null ? java.util.Optional.empty()
                : java.util.Optional.of(values.clone());
    }

    public List<String> tableNames() {
        return Collections.unmodifiableList(new ArrayList<>(tables.keySet()));
    }
}
