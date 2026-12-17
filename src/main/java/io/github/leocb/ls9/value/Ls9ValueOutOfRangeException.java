package io.github.leocb.ls9.value;

import io.github.leocb.ls9.Ls9Exception;
import io.github.leocb.ls9.sysex.ParameterAddress;

/**
 * A value the high-level API refused to send.
 *
 * <p>The console's published ranges are not uniform: a fader is 0..1023, a
 * pan is -63..63, an attenuator is -960..240 and an effect parameter is an
 * index into a table. The exception carries both the address and the semantic
 * key so a caller can react without parsing the message.
 */
public class Ls9ValueOutOfRangeException extends Ls9Exception {

    private static final long serialVersionUID = 1L;

    private final ParameterAddress address;
    private final String target;
    private final String key;
    private final long value;
    private final long min;
    private final long max;
    private final String unit;
    private final boolean physical;
    private final double physicalValue;
    private final double physicalMin;
    private final double physicalMax;

    public Ls9ValueOutOfRangeException(ParameterAddress address, String target, String key,
                                       long value, long min, long max, String unit) {
        super(message(target, address, value, min, max, unit));
        this.address = address;
        this.target = target;
        this.key = key;
        this.value = value;
        this.min = min;
        this.max = max;
        this.unit = unit == null ? "" : unit;
        this.physical = false;
        this.physicalValue = value;
        this.physicalMin = min;
        this.physicalMax = max;
    }

    /** A physical value (dB, seconds, Hz, ...) that could not be converted inside the raw range. */
    public Ls9ValueOutOfRangeException(ParameterAddress address, String target, String key,
                                       double value, double min, double max, String unit) {
        super(messagePhysical(target, address, value, min, max, unit));
        this.address = address;
        this.target = target;
        this.key = key;
        this.value = Math.round(value);
        this.min = Math.round(min);
        this.max = Math.round(max);
        this.unit = unit == null ? "" : unit;
        this.physical = true;
        this.physicalValue = value;
        this.physicalMin = min;
        this.physicalMax = max;
    }

    public Ls9ValueOutOfRangeException(String target, String key, long value,
                                       long min, long max, String unit) {
        this(null, target, key, value, min, max, unit);
    }

    private static String message(String target, ParameterAddress address,
                                  long value, long min, long max, String unit) {
        StringBuilder text = new StringBuilder("LS9 value out of range");
        if (target != null && !target.isEmpty()) {
            text.append(" for ").append(target);
        }
        if (address != null) {
            text.append(" at ").append(address.hex());
        }
        text.append(": ").append(value).append(" is not in ").append(min).append("..").append(max);
        if (unit != null && !unit.isEmpty()) {
            text.append(' ').append(unit);
        }
        return text.toString();
    }

    private static String messagePhysical(String target, ParameterAddress address,
                                          double value, double min, double max, String unit) {
        StringBuilder text = new StringBuilder("LS9 value out of range");
        if (target != null && !target.isEmpty()) {
            text.append(" for ").append(target);
        }
        if (address != null) {
            text.append(" at ").append(address.hex());
        }
        text.append(": ").append(format(value)).append(" is not in ")
                .append(format(min)).append("..").append(format(max));
        if (unit != null && !unit.isEmpty()) {
            text.append(' ').append(unit);
        }
        return text.toString();
    }

    private static String format(double value) {
        if (value == Double.NEGATIVE_INFINITY) {
            return "-∞";
        }
        if (value == Double.POSITIVE_INFINITY) {
            return "+∞";
        }
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return Long.toString((long) Math.rint(value));
        }
        return String.format(java.util.Locale.ROOT, "%.3f", value);
    }

    public ParameterAddress address() {
        return address;
    }

    /** Human-readable parameter name, for example {@code INPUT 1 fader} or {@code effect 5 revTime}. */
    public String target() {
        return target;
    }

    /** Registry key, for example {@code kInputFader.kFader} or an effect key. */
    public String key() {
        return key;
    }

    public long value() {
        return value;
    }

    public long min() {
        return min;
    }

    public long max() {
        return max;
    }

    public String unit() {
        return unit;
    }

    public boolean isPhysical() {
        return physical;
    }

    public double physicalValue() {
        return physicalValue;
    }

    public double physicalMin() {
        return physicalMin;
    }

    public double physicalMax() {
        return physicalMax;
    }
}
