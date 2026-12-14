package io.github.leocb.ls9.sysex;

import java.util.Objects;

/**
 * Address of one LS9 parameter inside a PARAMETER CHANGE / REQUEST message.
 *
 * <p>Wire layout (after the {@code 12} model ID):
 * <pre>
 *   data category (1 byte)
 *   element number (2 x 7-bit, big-endian)
 *   index number   (2 x 7-bit, big-endian)
 *   channel number (2 x 7-bit, big-endian)
 * </pre>
 * For "current scene/setup" parameters the data category is {@code 0x01}.
 *
 * <p><b>Two address forms.</b> The published Yamaha parameter list prints each
 * field as a pair such as {@code 01 5E} (element 222) or {@code 02 08}
 * (element 264). {@link #of(int, int, int)} takes that <em>printed-pair</em>
 * form: the 16-bit value is {@code ((numeric >> 7) << 8) | (numeric & 0x7F)},
 * so its bit 7 is always clear. A caller that has a plain numeric
 * element/index/channel uses {@link #ofNumeric(int, int, int)}; a numeric
 * value at or above {@code 0x80} must never be passed to the printed-pair
 * factory, because {@code 0x0200} would then mean numeric 256, not 512. The
 * one exception is {@link #ALL_CHANNELS} ({@code 0x3FFF}), serialised as
 * {@code 7F 7F}.
 */
public record ParameterAddress(int dataCategory, int element, int index, int channel) {

    public static final int CURRENT_DATA = 0x01;

    /**
     * Channel field meaning "every channel of this element". The IPA's
     * {@code ParameterKey::m_allChannels} is this value and serialises it as
     * wire bytes {@code 7F 7F}; that is the only exception to the printed-pair
     * convention in {@link Ls9Sysex#encodeAddressPart(int)}.
     */
    public static final int ALL_CHANNELS = 0x3FFF;

    public ParameterAddress {
        requirePrinted(element, "element");
        requirePrinted(index, "index");
        requirePrinted(channel, "channel");
        if (dataCategory < 0 || dataCategory > 0x7F) {
            throw new IllegalArgumentException("dataCategory out of range: " + dataCategory);
        }
    }

    /** Builds an address from printed-pair fields (see the class documentation). */
    public static ParameterAddress of(int element, int index, int channel) {
        return new ParameterAddress(CURRENT_DATA, element, index, channel);
    }

    /**
     * Builds an address from plain numeric fields. Numeric 512 becomes wire
     * {@code 04 00}; the printed-pair value for the same field is
     * {@code 0x0400}.
     */
    public static ParameterAddress ofNumeric(int element, int index, int channel) {
        return new ParameterAddress(CURRENT_DATA,
                toAddressField(element), toAddressField(index), toAddressField(channel));
    }

    private static int toAddressField(int numeric) {
        return numeric == ALL_CHANNELS ? ALL_CHANNELS : toPrintedPair(numeric);
    }

    /** True when {@code value} is a printed pair for some 0..0x3FFF numeric field. */
    public static boolean isPrintedPair(int value) {
        return value == ALL_CHANNELS
                || (value >= 0 && value <= 0x3FFF && (value & 0x80) == 0);
    }

    /** Converts a numeric 0..0x3FFF field to the printed-pair value. */
    public static int toPrintedPair(int numeric) {
        require14(numeric, "numeric field");
        return ((numeric >> 7) << 8) | (numeric & 0x7F);
    }

    public ParameterAddress withChannel(int newChannel) {
        return new ParameterAddress(dataCategory, element, index, newChannel);
    }

    public ParameterAddress withIndex(int newIndex) {
        return new ParameterAddress(dataCategory, element, newIndex, channel);
    }

    private static void requirePrinted(int value, String name) {
        require14(value, name);
        if (!isPrintedPair(value)) {
            throw new IllegalArgumentException(name + " 0x" + Integer.toHexString(value)
                    + " is a numeric field, not a printed pair; use ParameterAddress.ofNumeric");
        }
    }

    private static void require14(int value, String name) {
        if (value < 0 || value > 0x3FFF) {
            throw new IllegalArgumentException(name + " out of 14-bit range: " + value);
        }
    }

    public String hex() {
        return String.format("%02X/%04X/%04X/%04X", dataCategory, element, index, channel);
    }

    @Override
    public String toString() {
        return "ParameterAddress[" + hex() + "]";
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ParameterAddress other
                && dataCategory == other.dataCategory
                && element == other.element
                && index == other.index
                && channel == other.channel;
    }

    @Override
    public int hashCode() {
        int h = dataCategory;
        h = 31 * h + element;
        h = 31 * h + index;
        return 31 * h + channel;
    }
}
