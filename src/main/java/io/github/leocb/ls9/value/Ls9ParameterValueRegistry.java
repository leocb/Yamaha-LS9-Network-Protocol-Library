package io.github.leocb.ls9.value;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import io.github.leocb.ls9.internal.Csv;
import io.github.leocb.ls9.internal.Io;
import io.github.leocb.ls9.internal.Text;
import io.github.leocb.ls9.sysex.Ls9ValueTable;
import io.github.leocb.ls9.sysex.Ls9ValueTableRegistry;

/**
 * Lazy registry of non-effect value scales: fader curve, pan, attenuator,
 * HA gain, PEQ/GEQ gain, dynamics fields, out-port delays, oscillator,
 * monitor and scene fade.
 *
 * <p>Numeric min/max in {@code ls9-parameters.csv} is the base authority. This
 * registry only adds the scaling and the audited manual overrides where the
 * published comment is wrong (PEQ gain is 0.1 dB and +/-18 dB, not a 12-step
 * +/-15 dB scale).
 */
public final class Ls9ParameterValueRegistry {

    private static final String RESOURCE = "/io/github/leocb/ls9/parameter-values.csv";
    private static final Pattern NUMBER = Pattern.compile("-?(?:\\d+(?:\\.\\d*)?|\\.\\d+)");

    private static volatile Ls9ParameterValueRegistry instance;

    private final Map<Integer, Map<Integer, Map<String, ParameterValueSpec>>> byAddress;
    private final List<ParameterValueSpec> all;

    private Ls9ParameterValueRegistry(
            Map<Integer, Map<Integer, Map<String, ParameterValueSpec>>> byAddress,
            List<ParameterValueSpec> all) {
        this.byAddress = Collections.unmodifiableMap(byAddress);
        this.all = Collections.unmodifiableList(all);
    }

    public static Ls9ParameterValueRegistry get() {
        Ls9ParameterValueRegistry local = instance;
        if (local == null) {
            synchronized (Ls9ParameterValueRegistry.class) {
                local = instance;
                if (local == null) {
                    local = load();
                    instance = local;
                }
            }
        }
        return local;
    }

    private static Ls9ParameterValueRegistry load() {
        Map<Integer, Map<Integer, Map<String, ParameterValueSpec>>> byAddress = new LinkedHashMap<>();
        List<ParameterValueSpec> all = new ArrayList<>();
        try (InputStream in = Ls9ParameterValueRegistry.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + RESOURCE);
            }
            String text = new String(Io.readAll(in), StandardCharsets.UTF_8);
            int[] rowIndex = {0};
            Csv.forEachRow(text, row -> {
                if (rowIndex[0]++ == 0) {
                    return;
                }
                if (row.size() < 23 || row.get(0).trim().isEmpty()) {
                    return;
                }
                int element = parseHex(row.get(0));
                int index = parseHex(row.get(1));
                String indexName = row.get(2).trim();
                String key = row.get(3).trim();
                String kind = row.get(4).trim();
                long rawMin = parseLong(row.get(5));
                long rawMax = parseLong(row.get(6));
                double rawStep = parseDouble(row.get(7));
                double offset = parseDouble(row.get(8));
                String unit = row.get(9).trim();
                int decimals = row.get(10).trim().isEmpty()
                        ? 0 : Integer.parseInt(row.get(10).trim());
                String tableName = row.get(11).trim();
                double tableShift = parseDouble(row.get(12));
                boolean signed = "1".equals(row.get(15).trim());
                boolean pan = "1".equals(row.get(16).trim());
                String suffix = row.get(17).trim();
                String variant = row.get(18).trim();
                Set<Long> gaps = parseGaps(row.get(19));
                String source = row.get(20).trim();
                String confidence = row.get(21).trim();
                String notes = row.get(22).trim();

                ValueScale scale;
                if ("fader".equals(kind)) {
                    scale = ValueScale.fader(key, rawMin, rawMax);
                } else if ("pan".equals(kind)) {
                    scale = ValueScale.pan(key, rawMin, rawMax, valueTable(2), notes);
                } else if ("table".equals(kind)) {
                    Ls9ValueTable table = valueTable(parseTableId(tableName));
                    if (table == null) {
                        throw new IllegalStateException("missing value table " + tableName
                                + " for " + key);
                    }
                    double[] values = tableValues(table, unit, rawMax);
                    if (tableShift != 0) {
                        // COMPANDER H/S OUT GAIN is the negative block of the
                        // same PRM TABLE #07 gain grid.
                        for (int i = 0; i < values.length; i++) {
                            if (!Double.isNaN(values[i])) {
                                values[i] += tableShift;
                            }
                        }
                    }
                    scale = withGaps(ValueScale.table(tableName, rawMin, rawMax, values,
                            unit, decimals, suffix,
                            tableShift == 0 ? table : null, notes), gaps);
                } else if ("enum".equals(kind)) {
                    scale = ValueScale.enumeration(key, rawMin, rawMax, null,
                            valueTable(parseTableId(tableName)), ValueScale.Kind.ENUM, notes);
                } else {
                    scale = ValueScale.linear(key, rawMin, rawMax, rawStep, offset, unit,
                            decimals, signed, pan, suffix, notes);
                }
                ParameterValueSpec spec = new ParameterValueSpec(element, index, indexName,
                        key, variant, scale, source, confidence, notes);
                byAddress.computeIfAbsent(element, k -> new LinkedHashMap<>())
                        .computeIfAbsent(index, k -> new LinkedHashMap<>())
                        .put(variant, spec);
                all.add(spec);
            });
        } catch (IOException e) {
            throw new IllegalStateException("cannot load " + RESOURCE, e);
        }
        return new Ls9ParameterValueRegistry(byAddress, all);
    }

    private static ValueScale withGaps(ValueScale scale, Set<Long> gaps) {
        if (gaps.isEmpty()) {
            return scale;
        }
        // ValueScale's gap set is immutable; rebuild with the same values and
        // the generator's declared gaps. Only HOLD raw 99 uses this today.
        return ValueScale.withTableGaps(scale, gaps);
    }

    private static Ls9ValueTable valueTable(int id) {
        Optional<Ls9ValueTable> table = Ls9ValueTableRegistry.get().get(id);
        return table.orElse(null);
    }

    private static int parseTableId(String text) {
        int colon = text.lastIndexOf(':');
        if (colon < 0) {
            return 0;
        }
        return Integer.parseInt(text.substring(colon + 1).trim());
    }

    /**
     * Turns a PRM TABLE display grid into physical numbers in the row's unit.
     * Time tables mix {@code m s} and {@code s}; those are converted to ms.
     */
    private static double[] tableValues(Ls9ValueTable table, String unit, long rawMax) {
        int size = (int) rawMax + 1;
        for (Integer raw : table.values().keySet()) {
            size = Math.max(size, raw + 1);
        }
        double[] out = new double[size];
        java.util.Arrays.fill(out, Double.NaN);
        for (Map.Entry<Integer, String> e : table.values().entrySet()) {
            int raw = e.getKey();
            if (raw < 0 || raw >= out.length) {
                continue;
            }
            String text = e.getValue() == null ? "" : e.getValue().trim();
            String compact = text.replaceAll("\\s+", "");
            if (compact.isEmpty() || compact.equalsIgnoreCase("HARD")) {
                continue;
            }
            if (compact.toLowerCase(java.util.Locale.ROOT).contains("inf")) {
                out[raw] = Double.POSITIVE_INFINITY;
                continue;
            }
            Matcher m = NUMBER.matcher(compact);
            if (!m.find()) {
                continue;
            }
            double value = Double.parseDouble(m.group());
            if (compact.endsWith("kHz")) {
                value *= 1000.0;
            } else if ("ms".equals(unit)) {
                if (compact.endsWith("ms")) {
                    // already milliseconds
                } else if (compact.endsWith("s")) {
                    value *= 1000.0;
                }
            }
            out[raw] = value;
        }
        return out;
    }

    private static Set<Long> parseGaps(String text) {
        if (text == null || Text.isBlank(text)) {
            return Collections.emptySet();
        }
        Set<Long> out = new LinkedHashSet<>();
        for (String part : text.split(",")) {
            String p = part.trim();
            if (!p.isEmpty()) {
                out.add(parseLong(p));
            }
        }
        return out;
    }

    private static int parseHex(String text) {
        String t = text.trim();
        if (t.startsWith("0x") || t.startsWith("0X")) {
            return Integer.parseInt(t.substring(2), 16);
        }
        return Integer.parseInt(t);
    }

    private static long parseLong(String text) {
        String t = text == null ? "" : text.trim();
        if (t.startsWith("0x") || t.startsWith("0X")) {
            return Long.parseLong(t.substring(2), 16);
        }
        if (t.contains(".")) {
            return (long) Double.parseDouble(t);
        }
        return Long.parseLong(t);
    }

    private static double parseDouble(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) {
            return 0;
        }
        return Double.parseDouble(t);
    }

    /** Spec for one element/index, default variant. */
    public Optional<ParameterValueSpec> find(int elementHex, int indexHex) {
        return find(elementHex, indexHex, "");
    }

    public Optional<ParameterValueSpec> find(int elementHex, int indexHex, String variant) {
        Map<Integer, Map<String, ParameterValueSpec>> indices = byAddress.get(elementHex);
        if (indices == null) {
            return Optional.empty();
        }
        Map<String, ParameterValueSpec> variants = indices.get(indexHex);
        if (variants == null) {
            return Optional.empty();
        }
        ParameterValueSpec exact = variants.get(variant == null ? "" : variant);
        if (exact == null && (variant == null || variant.isEmpty())) {
            // A control that only exists as a named variant (dynamics KNEE /
            // WIDTH) still has a sensible first row.
            exact = variants.values().iterator().next();
        }
        return Optional.ofNullable(exact);
    }

    /** All variants of one element/index, default first. */
    public List<ParameterValueSpec> variants(int elementHex, int indexHex) {
        Map<Integer, Map<String, ParameterValueSpec>> indices = byAddress.get(elementHex);
        if (indices == null) {
            return Collections.emptyList();
        }
        Map<String, ParameterValueSpec> variants = indices.get(indexHex);
        if (variants == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<>(variants.values()));
    }

    public ParameterValueSpec get(int elementHex, int indexHex) {
        return find(elementHex, indexHex).orElseThrow(() -> new IllegalArgumentException(
                "no value spec for " + String.format("0x%04X/0x%04X", elementHex, indexHex)));
    }

    public ParameterValueSpec get(int elementHex, int indexHex, String variant) {
        return find(elementHex, indexHex, variant).orElseThrow(() -> new IllegalArgumentException(
                "no value spec for " + String.format("0x%04X/0x%04X", elementHex, indexHex)
                        + (variant == null || variant.isEmpty() ? "" : " variant " + variant)));
    }

    public List<ParameterValueSpec> all() {
        return all;
    }

    public int size() {
        return all.size();
    }
}
