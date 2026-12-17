package io.github.leocb.ls9;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import io.github.leocb.ls9.internal.Text;
import io.github.leocb.ls9.sysex.Ls9ValueTable;
import io.github.leocb.ls9.sysex.Ls9ValueTableRegistry;
import io.github.leocb.ls9.sysex.ParameterAddress;
import io.github.leocb.ls9.sysex.ParameterSpec;
import io.github.leocb.ls9.value.Ls9ParameterValueRegistry;
import io.github.leocb.ls9.value.Ls9ValueOutOfRangeException;
import io.github.leocb.ls9.value.ParameterValueSpec;

/**
 * A parameter bound to a console and a channel. This is the generic,
 * fully-generated access path for every entry in Yamaha's parameter list.
 */
public final class Ls9Parameter {

    private final Ls9Console console;
    private final ParameterSpec spec;
    private final int channel;
    private final Map<String, Integer> inlineEnum;

    Ls9Parameter(Ls9Console console, ParameterSpec spec, int channel) {
        this.console = console;
        this.spec = spec;
        this.channel = channel;
        this.inlineEnum = buildInlineEnum(spec.comment());
    }

    public ParameterSpec spec() {
        return spec;
    }

    public ParameterAddress address() {
        return spec.address(channel);
    }

    public int channel() {
        return channel;
    }

    public long getRaw() throws IOException {
        return console.get(address());
    }

    /**
     * Sends a raw value after validating it against the published range.
     *
     * @throws Ls9ValueOutOfRangeException when the value is outside the range
     */
    public void setRaw(long value) throws IOException {
        validateRaw(value);
        console.set(address(), value);
    }

    /** Sends a raw value without range validation, for calibration and bulk restore paths. */
    public void setRawUnchecked(long value) throws IOException {
        console.set(address(), value);
    }

    public long get() throws IOException {
        return getRaw();
    }

    public void set(long value) throws IOException {
        setRaw(value);
    }

    public void setUnchecked(long value) throws IOException {
        setRawUnchecked(value);
    }

    /** The current value converted to its physical unit (dB, seconds, Hz, ...). */
    public double getPhysical() throws IOException {
        ParameterValueSpec spec = valueSpecOrNull();
        long raw = getRaw();
        return spec == null ? raw : spec.scale().toPhysical(raw);
    }

    /**
     * Converts a physical value to the nearest raw value and validates it.
     *
     * @throws Ls9ValueOutOfRangeException when the value is outside the range
     */
    public void setPhysical(double physical) throws IOException {
        ParameterValueSpec spec = valueSpecOrNull();
        if (spec == null) {
            throw new IllegalStateException("no physical value specification for " + this);
        }
        long raw;
        try {
            raw = spec.scale().toRaw(physical);
        } catch (IllegalArgumentException e) {
            throw new Ls9ValueOutOfRangeException(address(), target(), key(), physical,
                    spec.scale().minPhysical(), spec.scale().maxPhysical(), spec.scale().unit());
        }
        setRaw(raw);
    }

    public double getPhysical(String variant) throws IOException {
        ParameterValueSpec spec = valueSpec(variant).orElse(null);
        if (spec == null) {
            throw new IllegalArgumentException("no value spec for " + target() + " variant " + variant);
        }
        return spec.scale().toPhysical(getRaw());
    }

    /** Physical write using a named variant, for example {@code width} or {@code compander}. */
    public void setPhysical(double physical, String variant) throws IOException {
        ParameterValueSpec spec = valueSpec(variant).orElse(null);
        if (spec == null) {
            throw new IllegalArgumentException("no value spec for " + target() + " variant " + variant);
        }
        long raw;
        try {
            raw = spec.scale().toRaw(physical);
        } catch (IllegalArgumentException e) {
            throw new Ls9ValueOutOfRangeException(address(), target() + "[" + variant + "]",
                    key(), physical, spec.scale().minPhysical(), spec.scale().maxPhysical(),
                    spec.scale().unit());
        }
        if (!spec.scale().isValidRaw(raw)) {
            throw new Ls9ValueOutOfRangeException(address(), target() + "[" + variant + "]",
                    spec.key(), raw, spec.minRaw(), spec.maxRaw(), spec.scale().unit());
        }
        console.set(address(), raw);
    }

    /** Raw write validated against a named variant, for example COMPANDER {@code width}. */
    public void setRaw(long value, String variant) throws IOException {
        validateRaw(value, variant);
        console.set(address(), value);
    }

    public void validateRaw(long value, String variant) throws Ls9ValueOutOfRangeException {
        ParameterValueSpec spec = valueSpec(variant).orElse(null);
        if (spec == null) {
            throw new IllegalArgumentException("no value spec for " + target() + " variant " + variant);
        }
        if (!spec.scale().isValidRaw(value)) {
            throw new Ls9ValueOutOfRangeException(address(), target() + "[" + variant + "]",
                    spec.key(), value, spec.minRaw(), spec.maxRaw(), spec.scale().unit());
        }
    }

    public String display(long raw, String variant) {
        ParameterValueSpec spec = valueSpec(variant).orElse(null);
        return spec == null ? display(raw) : spec.scale().format(raw);
    }

    /**
     * Validates a raw value without sending it. The value spec's audited range
     * wins over the XLS row when the two disagree (for example the compressor
     * knee stops at raw 5 although the shared element/index allows 89).
     */
    public void validateRaw(long value) throws Ls9ValueOutOfRangeException {
        ParameterValueSpec spec = valueSpecOrNull();
        Long min;
        Long max;
        String unit;
        String key;
        if (spec != null) {
            min = spec.minRaw();
            max = spec.maxRaw();
            unit = spec.scale().unit();
            key = spec.key();
        } else {
            min = specMin();
            max = specMax();
            unit = "";
            key = key();
        }
        if (min != null && value < min || max != null && value > max) {
            throw new Ls9ValueOutOfRangeException(address(), target(), key, value,
                    min == null ? Long.MIN_VALUE : min,
                    max == null ? Long.MAX_VALUE : max, unit);
        }
    }

    public boolean isValidRaw(long value) {
        ParameterValueSpec spec = valueSpecOrNull();
        if (spec != null) {
            return spec.scale().isValidRaw(value);
        }
        Long min = specMin();
        Long max = specMax();
        return (min == null || value >= min) && (max == null || value <= max);
    }

    public Long minRaw() {
        ParameterValueSpec spec = valueSpecOrNull();
        return spec != null ? spec.minRaw() : specMin();
    }

    public Long maxRaw() {
        ParameterValueSpec spec = valueSpecOrNull();
        return spec != null ? spec.maxRaw() : specMax();
    }

    public String unit() {
        ParameterValueSpec spec = valueSpecOrNull();
        return spec != null ? spec.scale().unit() : "";
    }

    /** Audited scaling for this element/index, if one is needed. */
    public Optional<ParameterValueSpec> valueSpec() {
        return Ls9ParameterValueRegistry.get().find(spec.elementHex(), spec.indexHex());
    }

    /** A named variant, for example {@code width} or {@code compander}. */
    public Optional<ParameterValueSpec> valueSpec(String variant) {
        return Ls9ParameterValueRegistry.get().find(spec.elementHex(), spec.indexHex(), variant);
    }

    private ParameterValueSpec valueSpecOrNull() {
        return valueSpec().orElse(null);
    }

    private Long specMin() {
        return spec.minValue();
    }

    private Long specMax() {
        return spec.maxValue();
    }

    public String key() {
        return spec.element() + "." + spec.indexName();
    }

    public String target() {
        return key() + " channel " + channel;
    }

    public Long min() {
        return spec.minValue();
    }

    public Long max() {
        return spec.maxValue();
    }

    public Long defaultValue() {
        return spec.defaultValueAsLong();
    }

    /** Human-readable value using the audited value scale, PRM TABLE or inline enum. */
    public String display(long raw) {
        ParameterValueSpec valueSpec = valueSpecOrNull();
        if (valueSpec != null) {
            return valueSpec.scale().format(raw);
        }
        if (spec.valueTable() > 0) {
            Ls9ValueTable table = Ls9ValueTableRegistry.get().get(spec.valueTable()).orElse(null);
            if (table != null) {
                return table.display((int) raw);
            }
        }
        if (!inlineEnum.isEmpty()) {
            Integer key = (int) raw;
            String value = inlineEnumByValue.get(key);
            if (value != null) {
                return value;
            }
        }
        return Long.toString(raw);
    }

    /** Reads the current value and renders it through {@link #display(long)}. */
    public String getDisplay() throws IOException {
        return display(getRaw());
    }

    /** Parses a display string and sends the corresponding raw value. */
    public void setDisplay(String text) throws IOException {
        Long raw = parseDisplay(text);
        if (raw == null) {
            throw new IllegalArgumentException("cannot parse '" + text + "' for " + spec);
        }
        setRaw(raw);
    }

    public Long parseDisplay(String text) {
        if (text == null) {
            return null;
        }
        if (spec.valueTable() > 0) {
            Ls9ValueTable table = Ls9ValueTableRegistry.get().get(spec.valueTable()).orElse(null);
            if (table != null) {
                Integer v = table.parse(text);
                if (v != null) {
                    return (long) v;
                }
            }
        }
        String key = normalize(text);
        Integer v = inlineEnum.get(key);
        if (v != null) {
            return (long) v;
        }
        try {
            return Long.parseLong(text.trim());
        } catch (NumberFormatException e) {
            // Values typed as "0.0 dB" or "1.72 s" are physical, not raw.
            return parsePhysical(text);
        }
    }

    /** Parses a physical value ("0.0 dB", "1.72 s", "40.00 Hz") to its raw index. */
    public Long parsePhysical(String text) {
        if (text == null) {
            return null;
        }
        ParameterValueSpec valueSpec = valueSpecOrNull();
        if (valueSpec == null) {
            return null;
        }
        String cleaned = text.trim().replace("dB", "").replace("Hz", "")
                .replace("ms", "").replace("s", "").replace("°", "")
                .replace("%", "").replace("st", "").replace("cent", "")
                .replace(":", "").replace(" ", "").trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        try {
            double physical = Double.parseDouble(cleaned);
            return valueSpec.scale().toRaw(physical);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private final Map<Integer, String> inlineEnumByValue = new LinkedHashMap<>();

    private Map<String, Integer> buildInlineEnum(String comment) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (comment == null || Text.isBlank(comment) || comment.contains("default:")) {
            return out;
        }
        String[] parts = comment.split(",");
        if (parts.length < 2 || parts.length > 24) {
            return out;
        }
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            if (p.isEmpty() || p.equals("-") || p.toLowerCase(Locale.ROOT).contains("db")) {
                return Collections.emptyMap();
            }
            if (!p.matches("[A-Za-z][A-Za-z0-9 _/()+.\\-]*")) {
                return Collections.emptyMap();
            }
            out.putIfAbsent(normalize(p), i);
            inlineEnumByValue.putIfAbsent(i, p);
        }
        return out;
    }

    private static String normalize(String s) {
        return s.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    @Override
    public String toString() {
        return spec.toString() + " channel=" + channel;
    }
}
