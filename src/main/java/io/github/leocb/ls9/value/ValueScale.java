package io.github.leocb.ls9.value;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import io.github.leocb.ls9.model.Ls9FaderTable;
import io.github.leocb.ls9.sysex.Ls9ValueTable;

/**
 * How one console parameter maps between its raw wire value and the physical
 * value a user sees.
 *
 * <p>Four shapes cover every published LS9 control:
 * <ul>
 *   <li>{@link Kind#LINEAR} — {@code physical = raw * factor + offset}
 *       (faders use a table instead);</li>
 *   <li>{@link Kind#TABLE} — the raw value indexes a lookup table
 *       (REV-X time, EQ frequency, dynamics release, ...);</li>
 *   <li>{@link Kind#FADER} — the 0..1023 console fader curve;</li>
 *   <li>{@link Kind#PAN} — signed -63..63 normalised to -1..+1;</li>
 *   <li>{@link Kind#ENUM} / {@link Kind#NOTE} — display labels, raw ordinal.</li>
 * </ul>
 *
 * <p>A scale is immutable and serializable-free; the registries build it from
 * the committed CSVs. {@link #toRaw(double)} never clamps silently: a physical
 * value outside the published range throws, so a caller cannot send an
 * out-of-range value by accident.
 */
public final class ValueScale {

    public enum Kind {
        LINEAR, TABLE, FADER, PAN, ENUM, NOTE
    }

    private final Kind kind;
    private final String name;
    private final long minRaw;
    private final long maxRaw;
    private final double factor;
    private final double offset;
    private final int decimals;
    private final String unit;
    private final boolean signed;
    private final boolean panLabel;
    private final String suffix;
    private final double minPhysical;
    private final double maxPhysical;
    private final double[] table;
    private final String[] labels;
    private final Ls9ValueTable displayTable;
    private final Set<Long> tableGaps;
    private final String notes;

    private ValueScale(Kind kind, String name, long minRaw, long maxRaw,
                       double factor, double offset, int decimals, String unit,
                       boolean signed, boolean panLabel, String suffix,
                       double minPhysical, double maxPhysical,
                       double[] table, String[] labels, Ls9ValueTable displayTable,
                       Set<Long> tableGaps, String notes) {
        this.kind = kind;
        this.name = name;
        this.minRaw = minRaw;
        this.maxRaw = maxRaw;
        this.factor = factor;
        this.offset = offset;
        this.decimals = decimals;
        this.unit = unit == null ? "" : unit;
        this.signed = signed;
        this.panLabel = panLabel;
        this.suffix = suffix == null ? "" : suffix;
        this.minPhysical = minPhysical;
        this.maxPhysical = maxPhysical;
        this.table = table;
        this.labels = labels;
        this.displayTable = displayTable;
        this.tableGaps = tableGaps == null
                ? Collections.emptySet() : Collections.unmodifiableSet(new LinkedHashSet<>(tableGaps));
        this.notes = notes == null ? "" : notes;
    }

    public static ValueScale linear(String name, long minRaw, long maxRaw, double factor,
                                     double offset, String unit, int decimals,
                                     boolean signed, boolean panLabel, String suffix,
                                     String notes) {
        double a = minRaw * factor + offset;
        double b = maxRaw * factor + offset;
        return new ValueScale(Kind.LINEAR, name, minRaw, maxRaw, factor, offset, decimals,
                unit, signed, panLabel, suffix, Math.min(a, b), Math.max(a, b),
                null, null, null, null, notes);
    }

    public static ValueScale table(String name, long minRaw, long maxRaw, double[] values,
                                    String unit, int decimals, String suffix, String notes) {
        return table(name, minRaw, maxRaw, values, unit, decimals, suffix, null, notes);
    }

    public static ValueScale table(String name, long minRaw, long maxRaw, double[] values,
                                    String unit, int decimals, String suffix,
                                    Ls9ValueTable displayTable, String notes) {
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        for (long raw = Math.max(0, minRaw); raw <= maxRaw && raw < values.length; raw++) {
            double v = values[(int) raw];
            if (!Double.isNaN(v)) {
                lo = Math.min(lo, v);
                hi = Math.max(hi, v);
            }
        }
        if (lo == Double.POSITIVE_INFINITY) {
            lo = 0;
            hi = 0;
        }
        return new ValueScale(Kind.TABLE, name, minRaw, maxRaw, 1, 0, decimals,
                unit, false, false, suffix, lo, hi, values.clone(), null, displayTable,
                null, notes);
    }

    public static ValueScale fader(String name, long minRaw, long maxRaw) {
        return new ValueScale(Kind.FADER, name, minRaw, maxRaw, 1, 0, 2,
                "dB", true, false, "", Double.NEGATIVE_INFINITY, 10,
                null, null, null, null, "Official LS9 fader curve (PRM TABLE #03)");
    }

    public static ValueScale pan(String name, long minRaw, long maxRaw, Ls9ValueTable table,
                                  String notes) {
        return new ValueScale(Kind.PAN, name, minRaw, maxRaw, 1.0 / 63.0, 0, 0,
                "", true, true, "", -1, 1, null, null, table, null, notes);
    }

    public static ValueScale enumeration(String name, long minRaw, long maxRaw,
                                          String[] labels, Ls9ValueTable displayTable,
                                          Kind kind, String notes) {
        Kind actual = kind == Kind.NOTE ? Kind.NOTE : Kind.ENUM;
        return new ValueScale(actual, name, minRaw, maxRaw, 1, 0, 0, "",
                false, false, "", minRaw, maxRaw, null, labels, displayTable, null, notes);
    }

    /** Returns a copy of {@code base} with the declared unpublished table gaps. */
    public static ValueScale withTableGaps(ValueScale base, Set<Long> gaps) {
        return new ValueScale(base.kind, base.name, base.minRaw, base.maxRaw,
                base.factor, base.offset, base.decimals, base.unit, base.signed,
                base.panLabel, base.suffix, base.minPhysical, base.maxPhysical,
                base.table, base.labels, base.displayTable, gaps, base.notes);
    }

    public Kind kind() {
        return kind;
    }

    /** Semantic key, such as {@code kInputFader.kFader} or the effect key. */
    public String name() {
        return name;
    }

    public long minRaw() {
        return minRaw;
    }

    public long maxRaw() {
        return maxRaw;
    }

    public double minPhysical() {
        return minPhysical;
    }

    public double maxPhysical() {
        return maxPhysical;
    }

    public String unit() {
        return unit;
    }

    public int decimals() {
        return decimals;
    }

    public String notes() {
        return notes;
    }

    public Set<Long> tableGaps() {
        return tableGaps;
    }

    public boolean isTableGap(long raw) {
        return tableGaps.contains(raw);
    }

    public boolean isValidRaw(long raw) {
        return raw >= minRaw && raw <= maxRaw;
    }

    public boolean hasTable() {
        return kind == Kind.TABLE;
    }

    /** Numeric table entry, or NaN when the scale has no table or the row is a gap. */
    public double tableValue(long raw) {
        if (table == null || raw < 0 || raw >= table.length) {
            return Double.NaN;
        }
        return table[(int) raw];
    }

    /** Enum or note labels, empty for a numeric scale. */
    public java.util.List<String> labels() {
        if (labels == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(java.util.Arrays.asList(labels));
    }

    /** The PRM TABLE that supplies the display strings, when this scale uses one. */
    public java.util.Optional<Ls9ValueTable> displayTable() {
        return displayTable == null
                ? java.util.Optional.empty() : java.util.Optional.of(displayTable);
    }

    /** Raw wire value to physical value (dB, seconds, Hz, normalised pan, ...). */
    public double toPhysical(long raw) {
        switch (kind) {
            case LINEAR:
                return raw * factor + offset;
            case TABLE:
                if (raw < 0 || raw >= table.length) {
                    return Double.NaN;
                }
                return table[(int) raw];
            case FADER:
                return Ls9FaderTable.get().toDb((int) raw);
            case PAN:
                return raw / 63.0;
            case ENUM:
            case NOTE:
            default:
                return raw;
        }
    }

    /**
     * Physical value to the nearest raw wire value.
     *
     * @throws IllegalArgumentException when the value is outside the published
     *         physical range or is not a valid enum/note ordinal
     */
    public long toRaw(double physical) {
        if (Double.isNaN(physical)) {
            throw new IllegalArgumentException("NaN is not a valid physical value for " + name);
        }
        switch (kind) {
            case LINEAR: {
                checkPhysical(physical);
                double raw = Math.round((physical - offset) / factor);
                long value = (long) raw;
                if (!isValidRaw(value)) {
                    throw new IllegalArgumentException("physical value " + physical
                            + " converts outside the raw range " + minRaw + ".." + maxRaw
                            + " for " + name);
                }
                return value;
            }
            case TABLE: {
                double tolerance = Double.isInfinite(maxPhysical) || Double.isInfinite(minPhysical)
                        ? 1e-9 : Math.max(1e-9, Math.abs(maxPhysical - minPhysical) * 1e-9);
                if (physical < minPhysical - tolerance || physical > maxPhysical + tolerance) {
                    throw new IllegalArgumentException("physical value " + physical
                            + " is outside " + minPhysical + ".." + maxPhysical
                            + " for " + name);
                }
                long best = Long.MIN_VALUE;
                if (physical == Double.POSITIVE_INFINITY) {
                    for (long raw = minRaw; raw <= maxRaw && raw < table.length; raw++) {
                        if (table[(int) raw] == Double.POSITIVE_INFINITY) {
                            return raw;
                        }
                    }
                }
                double delta = Double.POSITIVE_INFINITY;
                for (long raw = minRaw; raw <= maxRaw && raw < table.length; raw++) {
                    if (isTableGap(raw)) {
                        continue;
                    }
                    double candidate = table[(int) raw];
                    if (Double.isNaN(candidate)) {
                        continue;
                    }
                    double d = Math.abs(candidate - physical);
                    if (d < delta) {
                        delta = d;
                        best = raw;
                    }
                }
                if (best == Long.MIN_VALUE) {
                    throw new IllegalArgumentException("no table entry for " + name);
                }
                return best;
            }
            case FADER: {
                if (physical > maxPhysical) {
                    throw new IllegalArgumentException("fader value " + physical
                            + " is above " + maxPhysical + " dB");
                }
                // The curve's raw 0 step is -Infinity; everything at or below
                // the first finite step maps to 0.
                Ls9FaderTable faders = Ls9FaderTable.get();
                if (Double.isInfinite(physical) && physical > 0) {
                    throw new IllegalArgumentException("positive infinity is not a fader value");
                }
                return faders.toRaw(physical);
            }
            case PAN: {
                if (physical < -1 || physical > 1) {
                    throw new IllegalArgumentException("pan " + physical + " is outside -1..+1");
                }
                return Math.round(physical * 63.0);
            }
            case ENUM:
            case NOTE: {
                long value = Math.round(physical);
                if (Math.abs(physical - value) > 1e-9 || !isValidRaw(value)) {
                    throw new IllegalArgumentException("value " + physical
                            + " is not an ordinal in " + minRaw + ".." + maxRaw + " for " + name);
                }
                return value;
            }
            default:
                throw new IllegalStateException("unknown scale kind " + kind);
        }
    }

    private void checkPhysical(double physical) {
        if (physical < minPhysical || physical > maxPhysical) {
            throw new IllegalArgumentException("physical value " + physical + " is outside "
                    + minPhysical + ".." + maxPhysical + " for " + name);
        }
    }

    /** Human-readable value for a raw wire value. Never throws on a table gap. */
    public String format(long raw) {
        switch (kind) {
            case LINEAR: {
                double physical = raw * factor + offset;
                if (panLabel) {
                    return formatPan(physical);
                }
                return formatNumber(physical) + suffixOrUnit();
            }
            case TABLE: {
                if (isTableGap(raw) || raw < 0 || raw >= table.length
                        || Double.isNaN(table[(int) raw])) {
                    return "—";
                }
                if (displayTable != null) {
                    return displayTable.display((int) raw).trim();
                }
                return formatNumber(table[(int) raw]) + suffixOrUnit();
            }
            case FADER:
                return Ls9FaderTable.get().format((int) raw);
            case PAN:
                if (displayTable != null) {
                    return displayTable.display((int) raw).trim();
                }
                return formatPan(raw);
            case ENUM:
            case NOTE: {
                int index = (int) raw;
                if (labels != null && index >= 0 && index < labels.length) {
                    return labels[index];
                }
                if (displayTable != null) {
                    return displayTable.display(index).trim();
                }
                return Long.toString(raw);
            }
            default:
                return Long.toString(raw);
        }
    }

    /** The value shown for {@code physical}, rounded through its raw index. */
    public String formatPhysical(double physical) {
        return format(toRaw(physical));
    }

    private String formatNumber(double physical) {
        if (physical == Double.NEGATIVE_INFINITY) {
            return "-∞";
        }
        if (physical == Double.POSITIVE_INFINITY) {
            return "Inf";
        }
        String text;
        if (decimals <= 0) {
            text = Long.toString(Math.round(physical));
        } else {
            text = String.format(Locale.ROOT, "%." + decimals + "f", physical);
        }
        if (signed && physical > 0 && !text.startsWith("+")) {
            text = "+" + text;
        }
        return text;
    }

    private String suffixOrUnit() {
        if (!suffix.isEmpty()) {
            return suffix;
        }
        return unit.isEmpty() ? "" : " " + unit;
    }

    private static String formatPan(double physical) {
        long value = Math.round(physical);
        if (value == 0) {
            return "C";
        }
        return value < 0 ? "L" + (-value) : "R" + value;
    }

    @Override
    public String toString() {
        return "ValueScale[" + kind + " " + name + " raw " + minRaw + ".." + maxRaw
                + " physical " + minPhysical + ".." + maxPhysical
                + (unit.isEmpty() ? "" : " " + unit) + "]";
    }
}
