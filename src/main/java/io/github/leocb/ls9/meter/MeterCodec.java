package io.github.leocb.ls9.meter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Encoder/decoder for the LS9 LEVEL METER messages (data category 0x21). */
public final class MeterCodec {

    public static final int CATEGORY = 0x21;

    private MeterCodec() {
    }

    /**
     * Builds a meter subscription request. Invalid groups, points, channels
     * and zero counts are rejected here because the console drops them without
     * a reply, which would leave the UI with frozen meters. A count larger than
     * the remaining channels is clamped exactly like the console does.
     * {@code UL = 0x7E} takes LU=LL=count=0 and selects every group/point.
     */
    public static byte[] request(int device, int ul, int lu, int ll, int count) {
        if (ul < 0 || ul > 0x7F || lu < 0 || lu > 0x7F || ll < 0 || ll > 0x7F) {
            throw new IllegalArgumentException("meter address must be 7-bit");
        }
        if (count < 0 || count > 0x3FFF) {
            throw new IllegalArgumentException("meter count must be 0..16383");
        }
        MeterGroup group = MeterGroup.byUl(ul);
        if (group == null) {
            throw new IllegalArgumentException("meter group 0x" + Integer.toHexString(ul)
                    + " is not in the firmware group table; the console would drop it");
        }
        if (group == MeterGroup.STOP) {
            throw new IllegalArgumentException("meter group 0x7F stops every subscription; use stop(device)");
        }
        if (group == MeterGroup.ALL_CATEGORIES) {
            // The console special-cases 0x7E to "no narrowing": every point and
            // every channel. A non-zero selector has no meaning and is ignored.
            if (lu != 0 || ll != 0 || count != 0) {
                throw new IllegalArgumentException("all-categories meter request takes LU=LL=count=0");
            }
            return message(device, ul, lu, ll, count);
        }
        if (lu != MeterGroup.POINT_ALL && lu >= group.points()) {
            throw new IllegalArgumentException("meter point " + lu + " out of range for group 0x"
                    + Integer.toHexString(ul) + " (" + group.points() + " points)");
        }
        if (count == 0) {
            throw new IllegalArgumentException("meter channel count must not be zero; the console drops it");
        }
        if (ll != MeterGroup.POINT_ALL && ll >= group.channels()) {
            throw new IllegalArgumentException("meter first channel " + ll + " out of range for group 0x"
                    + Integer.toHexString(ul) + " (" + group.channels() + " channels)");
        }
        int first = ll == MeterGroup.POINT_ALL ? 0 : ll;
        int remaining = group.channels() - first;
        if (remaining <= 0) {
            throw new IllegalArgumentException("meter channel range is empty for group 0x"
                    + Integer.toHexString(ul));
        }
        int clamped = Math.min(count, remaining);
        return message(device, ul, lu, ll, clamped);
    }

    private static byte[] message(int device, int ul, int lu, int ll, int count) {
        return new byte[]{
                (byte) 0xF0, (byte) 0x43, (byte) (0x30 | (device & 0x0F)), (byte) 0x3E,
                (byte) 0x12, (byte) CATEGORY,
                (byte) ul, (byte) lu, (byte) ll,
                (byte) ((count >>> 7) & 0x7F), (byte) (count & 0x7F),
                (byte) 0xF7
        };
    }

    public static byte[] request(int device, MeterGroup group, int lu, int start, int count) {
        return request(device, group.ul(), lu, start, count);
    }

    /**
     * Subscription for every group, every point and every channel below
     * group {@code 0x10}, plus the five summary meters. On the network path
     * (port selector 4) the console streams it like any other subscription;
     * like every meter subscription it expires 10 s after the last request,
     * so renew it within that window (StageMix re-sends every 8 s).
     */
    public static byte[] allCategories(int device) {
        return request(device, MeterGroup.ALL_CATEGORIES.ul(), 0, 0, 0);
    }

    /** Stops all meter transmission (the stop is global, not per group). */
    public static byte[] stop(int device) {
        return new byte[]{
                (byte) 0xF0, (byte) 0x43, (byte) (0x30 | (device & 0x0F)), (byte) 0x3E,
                (byte) 0x12, (byte) CATEGORY,
                0x7F, 0, 0, 0, 0,
                (byte) 0xF7
        };
    }

    /** Parses a meter response; returns {@code null} if it is not one. */
    public static MeterFrame parse(byte[] sysex) {
        if (sysex == null || sysex.length < 11
                || (sysex[0] & 0xFF) != 0xF0
                || (sysex[1] & 0xFF) != 0x43
                || (sysex[3] & 0xFF) != 0x3E
                || (sysex[4] & 0xFF) != 0x12
                || (sysex[5] & 0xFF) != CATEGORY
                || (sysex[sysex.length - 1] & 0xFF) != 0xF7) {
            return null;
        }
        int ul = sysex[6] & 0x7F;
        int lu = sysex[7] & 0x7F;
        int ll = sysex[8] & 0x7F;
        byte[] values = Arrays.copyOfRange(sysex, 9, sysex.length - 1);
        return new MeterFrame(ul, lu, ll, values, sysex);
    }

    /** Number of value bytes in one {@code 0x7E} all-categories frame. */
    public static int allCategoriesValueCount() {
        int total = 0;
        for (MeterGroup group : MeterGroup.values()) {
            if (group.ul() < MeterGroup.SUMMARY.ul()) {
                total += group.channels() * group.points();
            }
        }
        return total + MeterGroup.SUMMARY.points();
    }

    /**
     * Expands a {@code 0x7E} frame into ordinary per-group, per-point frames
     * using the firmware group table. Each returned frame has
     * {@code lu = point}, {@code ll = 0} and one byte per channel, exactly the
     * shape the console sends for a normal subscription.
     */
    public static List<MeterFrame> parseAllCategories(MeterFrame frame) {
        if (frame.ul() != MeterGroup.ALL_CATEGORIES.ul()) {
            throw new IllegalArgumentException("not an all-categories meter frame: UL=0x"
                    + Integer.toHexString(frame.ul()));
        }
        byte[] values = frame.values();
        int expected = allCategoriesValueCount();
        if (values.length != expected) {
            throw new IllegalArgumentException("all-categories frame has " + values.length
                    + " values, expected " + expected);
        }
        List<MeterFrame> out = new ArrayList<>(expected);
        int offset = 0;
        for (MeterGroup group : MeterGroup.values()) {
            if (group.ul() >= MeterGroup.SUMMARY.ul()) {
                break;
            }
            for (int point = 0; point < group.points(); point++) {
                byte[] pointValues = Arrays.copyOfRange(values, offset,
                        offset + group.channels());
                out.add(new MeterFrame(group.ul(), point, 0, pointValues, new byte[0]));
                offset += group.channels();
            }
        }
        // The firmware appends five summary meters after the group walk.
        for (int point = 0; point < MeterGroup.SUMMARY.points(); point++) {
            out.add(new MeterFrame(MeterGroup.SUMMARY.ul(), point, 0,
                    new byte[]{values[offset + point]}, new byte[0]));
        }
        return out;
    }

    /**
     * Expands a request with {@code LU = 0x7F} (all points) into one frame per
     * point. A normal single-point frame is returned unchanged.
     */
    public static List<MeterFrame> splitPoints(MeterFrame frame) {
        if (frame.ul() == MeterGroup.ALL_CATEGORIES.ul()) {
            return parseAllCategories(frame);
        }
        if (frame.lu() != MeterGroup.POINT_ALL) {
            return java.util.Collections.singletonList(frame);
        }
        MeterGroup group = frame.group();
        if (group == null || group.points() == 0 || group.channels() == 0) {
            throw new IllegalArgumentException("cannot split all-points meter frame for UL=0x"
                    + Integer.toHexString(frame.ul()));
        }
        byte[] values = frame.values();
        int expected = group.points() * group.channels();
        if (values.length != expected) {
            throw new IllegalArgumentException("all-points frame for group 0x"
                    + Integer.toHexString(frame.ul()) + " has " + values.length
                    + " values, expected " + expected);
        }
        List<MeterFrame> out = new ArrayList<>(group.points());
        for (int point = 0; point < group.points(); point++) {
            int offset = point * group.channels();
            out.add(new MeterFrame(group.ul(), point, frame.ll(),
                    Arrays.copyOfRange(values, offset, offset + group.channels()),
                    frame.raw()));
        }
        return out;
    }

    /** Expands an all-categories or all-points frame; other frames pass through. */
    public static List<MeterFrame> expand(MeterFrame frame) {
        if (frame.ul() == MeterGroup.ALL_CATEGORIES.ul()
                || frame.lu() == MeterGroup.POINT_ALL) {
            return splitPoints(frame);
        }
        return java.util.Collections.singletonList(frame);
    }
}
