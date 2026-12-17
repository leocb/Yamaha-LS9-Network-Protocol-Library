package io.github.leocb.ls9.value;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import io.github.leocb.ls9.sysex.ParameterAddress;

/**
 * One effect parameter, keyed by the StageMix effect type and Yamaha's
 * {@code pIndex}. Every row writes element {@code 0x0100}, index
 * {@code pIndex}, channel {@code rack - 4} (effect processors 5..8 are racks
 * 0..3).
 *
 * <p>Effect parameters are not in Yamaha's main parameter list: the app
 * resolves them from {@code FX_EFFECT_SPEC} and the IPA plists. The committed
 * {@code effect-parameters.csv} is the audited result; see
 * {@code docs/VALUE-SPECS.md} for the provenance and the 13 rows that have no
 * dumpable binding.
 */
public final class EffectParameterSpec {

    public enum Kind {
        NUM, ENUM, NOTE
    }

    public static final int EFFECT_ELEMENT = 0x0100;

    private final int effectType;
    private final String effectName;
    private final int pIndex;
    private final int appIndex;
    private final String key;
    private final String paramName;
    private final String face;
    private final Kind kind;
    private final long rawMin;
    private final long rawMax;
    private final double rawStep;
    private final double offset;
    private final String unit;
    private final int decimals;
    private final String tableName;
    private final String[] enumValues;
    private final String[] flags;
    private final String suffix;
    private final String source;
    private final String confidence;
    private final String notes;
    private final ValueScale scale;

    EffectParameterSpec(int effectType, String effectName, int pIndex, int appIndex,
                        String key, String paramName, String face, Kind kind,
                        long rawMin, long rawMax, double rawStep, double offset,
                        String unit, int decimals, String tableName,
                        String[] enumValues, String[] flags, String suffix,
                        String source, String confidence, String notes,
                        ValueScale scale) {
        this.effectType = effectType;
        this.effectName = effectName;
        this.pIndex = pIndex;
        this.appIndex = appIndex;
        this.key = key;
        this.paramName = paramName;
        this.face = face == null ? "" : face;
        this.kind = kind;
        this.rawMin = rawMin;
        this.rawMax = rawMax;
        this.rawStep = rawStep;
        this.offset = offset;
        this.unit = unit == null ? "" : unit;
        this.decimals = decimals;
        this.tableName = tableName == null ? "" : tableName;
        this.enumValues = enumValues == null ? new String[0] : enumValues.clone();
        this.flags = flags == null ? new String[0] : flags.clone();
        this.suffix = suffix == null ? "" : suffix;
        this.source = source == null ? "" : source;
        this.confidence = confidence == null ? "" : confidence;
        this.notes = notes == null ? "" : notes;
        this.scale = scale;
    }

    public int effectType() {
        return effectType;
    }

    public String effectName() {
        return effectName;
    }

    public int pIndex() {
        return pIndex;
    }

    /** The app's zero-based index inside the effect face ({@code pIndex - 11}). */
    public int appIndex() {
        return appIndex;
    }

    public String key() {
        return key;
    }

    public String paramName() {
        return paramName;
    }

    /**
     * The app face that owns this control, for example {@code timeLevel} or
     * {@code bottomPanel}. The same key can appear in more than one face of a
     * multi-channel effect (DUAL PITCH channel 1/2); use {@code pIndex} when
     * addressing the console.
     */
    public String face() {
        return face;
    }

    public Kind kind() {
        return kind;
    }

    public long minRaw() {
        return rawMin;
    }

    public long maxRaw() {
        return rawMax;
    }

    /** Increment in physical units per raw count for linear specs; 1 for tables. */
    public double rawStep() {
        return rawStep;
    }

    public double offset() {
        return offset;
    }

    public String unit() {
        return unit;
    }

    public int decimals() {
        return decimals;
    }

    public String tableName() {
        return tableName;
    }

    public boolean hasTable() {
        return !tableName.isEmpty();
    }

    public List<String> enumValues() {
        return Collections.unmodifiableList(Arrays.asList(enumValues));
    }

    public List<String> flags() {
        return Collections.unmodifiableList(Arrays.asList(flags));
    }

    public boolean hasFlag(String flag) {
        for (String f : flags) {
            if (f.equals(flag)) {
                return true;
            }
        }
        return false;
    }

    public String suffix() {
        return suffix;
    }

    /** {@code ipa}, {@code manual}, {@code ipa+manual} or {@code app} (no authority). */
    public String source() {
        return source;
    }

    /** {@code observed}, {@code derived} or {@code unknown}. */
    public String confidence() {
        return confidence;
    }

    public String notes() {
        return notes;
    }

    public ValueScale scale() {
        return scale;
    }

    /** TRUE when the raw value is inside the published range. */
    public boolean isValidRaw(long raw) {
        return scale.isValidRaw(raw);
    }

    public double toPhysical(long raw) {
        return scale.toPhysical(raw);
    }

    /**
     * @throws IllegalArgumentException when the physical value is outside the
     *         published range
     */
    public long toRaw(double physical) {
        return scale.toRaw(physical);
    }

    public String display(long raw) {
        return scale.format(raw);
    }

    public String displayPhysical(double physical) {
        return scale.formatPhysical(physical);
    }

    public ParameterAddress address(int rack) {
        if (rack < 0 || rack > 3) {
            throw new IllegalArgumentException("effect rack must be 0..3: " + rack);
        }
        return ParameterAddress.of(EFFECT_ELEMENT, pIndex, rack);
    }

    /** e.g. {@code effect 5 (REV-X HALL) revTime}. */
    public String label(int rack) {
        return "effect " + (rack + 5) + " (" + effectName + ") " + key;
    }

    @Override
    public String toString() {
        return "effect " + effectType + " " + effectName + " pIndex=" + pIndex
                + " " + key + " (" + paramName + ") raw=" + rawMin + ".." + rawMax
                + (unit.isEmpty() ? "" : " " + unit)
                + (tableName.isEmpty() ? "" : " table=" + tableName);
    }
}
