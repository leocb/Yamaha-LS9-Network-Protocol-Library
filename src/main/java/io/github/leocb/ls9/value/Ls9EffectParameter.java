package io.github.leocb.ls9.value;

import java.io.IOException;
import java.util.List;
import io.github.leocb.ls9.sysex.ParameterAddress;

/**
 * One effect parameter bound to a console and an effect processor.
 *
 * <p>Writes are validated against the audited range by default. The raw
 * low-level {@link io.github.leocb.ls9.Ls9Console#set(ParameterAddress, long)}
 * remains untouched for bulk, watchdog and calibration paths.
 */
public final class Ls9EffectParameter {

    private final Ls9Effect effect;
    private final EffectParameterSpec spec;

    Ls9EffectParameter(Ls9Effect effect, EffectParameterSpec spec) {
        this.effect = effect;
        this.spec = spec;
    }

    public Ls9Effect effect() {
        return effect;
    }

    public EffectParameterSpec spec() {
        return spec;
    }

    public int effectType() {
        return spec.effectType();
    }

    public String effectName() {
        return spec.effectName();
    }

    public String key() {
        return spec.key();
    }

    public int pIndex() {
        return spec.pIndex();
    }

    public ParameterAddress address() {
        return spec.address(effect.rack());
    }

    public long getRaw() throws IOException {
        return effect.console().get(address());
    }

    public long get() throws IOException {
        return getRaw();
    }

    /**
     * Sends a raw value after validating the audited range.
     *
     * @throws Ls9ValueOutOfRangeException when the value is outside the range
     */
    public void setRaw(long value) throws IOException {
        validateRaw(value);
        effect.console().set(address(), value);
    }

    /** Sends a raw value without validation, for calibration or a deliberate trace. */
    public void setRawUnchecked(long value) throws IOException {
        effect.console().set(address(), value);
    }

    public void set(long value) throws IOException {
        setRaw(value);
    }

    public void setUnchecked(long value) throws IOException {
        setRawUnchecked(value);
    }

    /** Current value in its physical unit (s, ms, Hz, dB, ...). */
    public double getPhysical() throws IOException {
        return spec.toPhysical(getRaw());
    }

    /**
     * Converts a physical value to the nearest raw index and validates it.
     *
     * @throws Ls9ValueOutOfRangeException when the value is outside the range
     */
    public void setPhysical(double physical) throws IOException {
        long raw;
        try {
            raw = spec.toRaw(physical);
        } catch (IllegalArgumentException e) {
            throw new Ls9ValueOutOfRangeException(address(), label(), key(), physical,
                    spec.scale().minPhysical(), spec.scale().maxPhysical(), spec.unit());
        }
        setRaw(raw);
    }

    public void validateRaw(long value) throws Ls9ValueOutOfRangeException {
        if (!spec.isValidRaw(value)) {
            throw new Ls9ValueOutOfRangeException(address(), label(), key(), value,
                    spec.minRaw(), spec.maxRaw(), spec.unit());
        }
    }

    public boolean isValidRaw(long value) {
        return spec.isValidRaw(value);
    }

    public long minRaw() {
        return spec.minRaw();
    }

    public long maxRaw() {
        return spec.maxRaw();
    }

    public String unit() {
        return spec.unit();
    }

    public String display(long raw) {
        return spec.display(raw);
    }

    public String getDisplay() throws IOException {
        return display(getRaw());
    }

    /** Accepts an enum label, a note name or a physical value such as {@code "1.72"}. */
    public void setDisplay(String text) throws IOException {
        Long raw = parseDisplay(text);
        if (raw == null) {
            throw new IllegalArgumentException("cannot parse '" + text + "' for " + label());
        }
        setRaw(raw);
    }

    public Long parseDisplay(String text) {
        if (text == null) {
            return null;
        }
        String needle = text.trim();
        List<String> labels = spec.enumValues();
        for (int i = 0; i < labels.size(); i++) {
            if (labels.get(i).equalsIgnoreCase(needle)) {
                return (long) i;
            }
        }
        if (spec.kind() == EffectParameterSpec.Kind.ENUM
                || spec.kind() == EffectParameterSpec.Kind.NOTE) {
            try {
                long ordinal = Long.parseLong(needle);
                return spec.isValidRaw(ordinal) ? ordinal : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }
        String cleaned = needle.replace("dB", "").replace("Hz", "")
                .replace("ms", "").replace("s", "").replace("°", "")
                .replace("%", "").replace("st", "").replace("cent", "")
                .replace(":", "").replace(" ", "").trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        try {
            return spec.toRaw(Double.parseDouble(cleaned));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public String label() {
        return spec.label(effect.rack());
    }

    @Override
    public String toString() {
        return label() + " " + spec.paramName() + " raw " + spec.minRaw() + ".." + spec.maxRaw()
                + (spec.unit().isEmpty() ? "" : " " + spec.unit());
    }
}
