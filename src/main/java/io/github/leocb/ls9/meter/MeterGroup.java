package io.github.leocb.ls9.meter;

/**
 * Meter group table decoded from LS9 1.350 firmware at {@code 0x0C4DFF34}.
 *
 * <p>Every entry is {@code {id, point_array_ptr, nch, npt}}, i.e. a group has
 * {@link #channels()} channel bytes for each of {@link #points()} measurement
 * points. The console validates a request against this table and silently
 * drops an invalid one, so {@link MeterCodec#request} checks the bounds before
 * anything is sent.
 *
 * <p>Point numbers form one index space per group. The firmware has no
 * point-name table; do not copy one group's offsets onto another group. The
 * {@code POINT_*} constants are the input-channel names used by the published
 * sheet, and the app's output map is a measured/empirical choice.
 */
public enum MeterGroup {
    INPUT(0x00, 72, 9, 0x00),
    MIX(0x01, 16, 6, 0x00),
    MATRIX(0x02, 8, 6, 0x00),
    STEREO(0x03, 3, 6, 0x00),
    MONITOR(0x04, 3, 1, 0x00),
    CUE(0x05, 2, 1, 0x00),
    OSCILLATOR(0x06, 2, 1, 0x00),
    TALKBACK(0x07, 1, 1, 0x00),
    HA_IN(0x08, 72, 1, 0x00),
    MS_IN(0x09, 72, 1, 0x00),
    /** Firmware table row 0x0A: 2 channels, 16 points. Meaning unproven. */
    GROUP_0A(0x0A, 2, 16, 0x00),
    /** Firmware table row 0x0B: 2 channels, 16 points. Meaning unproven. */
    GROUP_0B(0x0B, 2, 16, 0x00),
    /** Firmware table row 0x0C: 1 channel, 16 points. Meaning unproven. */
    GROUP_0C(0x0C, 1, 16, 0x00),
    /** Firmware table row 0x0D: 2 channels, 1 point. Meaning unproven. */
    GROUP_0D(0x0D, 2, 1, 0x00),
    /** GEQ/FX rack meters: 8 slots x 4 points. */
    RACK(0x0E, 8, 4, 0x00),
    /** Effect gain reduction: 4 slots x 16 points. */
    EFFECT(0x0F, 4, 16, 0x00),
    /** Summary/peak-hold pseudo-group used as the tail of the 0x7E frame. */
    SUMMARY(0x10, 1, 5, 0x00),
    /**
     * All-categories selector. Each frame contains every group below
     * {@code 0x10}, every point and every channel, followed by five summary
     * meters. The network path (port selector 4) streams this subscription at
     * the normal per-group cadence; the 10 s idle timeout still applies.
     */
    ALL_CATEGORIES(0x7E, 0, 0, 0x00),
    /** Global stop sentinel: ends every meter subscription for the session. */
    STOP(0x7F, 0, 0, 0x00);

    private final int ul;
    private final int channels;
    private final int points;
    private final int defaultLu;

    MeterGroup(int ul, int channels, int points, int defaultLu) {
        this.ul = ul;
        this.channels = channels;
        this.points = points;
        this.defaultLu = defaultLu;
    }

    public int ul() {
        return ul;
    }

    public int defaultLu() {
        return defaultLu;
    }

    public int channels() {
        return channels;
    }

    public int points() {
        return points;
    }

    /** Looks up a group by its wire id; {@code null} if the console has no such row. */
    public static MeterGroup byUl(int ul) {
        for (MeterGroup group : values()) {
            if (group.ul == ul) {
                return group;
            }
        }
        return null;
    }

    // Common LU (measurement point) values for the input channel. The firmware
    // only proves the bounds (npt); the labels are the published "Meter ID
    // Assign" names.
    public static final int POINT_PRE_HPF = 0x00;
    public static final int POINT_PRE_ATT = 0x01;
    public static final int POINT_POST_EQ = 0x02;
    public static final int POINT_POST_DYN1 = 0x03;
    public static final int POINT_POST_DYN2 = 0x04;
    public static final int POINT_POST_ON = 0x05;
    public static final int POINT_PRE_FADER = 0x06;
    public static final int POINT_DYN1_GR = 0x07;
    public static final int POINT_DYN2_GR = 0x08;
    public static final int POINT_ALL = 0x7F;
}
