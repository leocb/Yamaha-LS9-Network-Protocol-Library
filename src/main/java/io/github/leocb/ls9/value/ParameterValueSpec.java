package io.github.leocb.ls9.value;

import io.github.leocb.ls9.sysex.ParameterAddress;

/**
 * Value/scale metadata for one non-effect parameter row.
 *
 * <p>{@code variant} disambiguates controls that share an element/index on
 * purpose: dynamics KNEE and COMPANDER WIDTH are both {@code 0x000F}, and
 * COMPANDER H/S OUT GAIN is the negative block of the same gain table as a
 * compressor's positive gain. The default variant is the empty string.
 */
public final class ParameterValueSpec {

    private final int elementHex;
    private final int indexHex;
    private final String indexName;
    private final String key;
    private final String variant;
    private final ValueScale scale;
    private final String source;
    private final String confidence;
    private final String notes;

    ParameterValueSpec(int elementHex, int indexHex, String indexName, String key,
                        String variant, ValueScale scale, String source,
                        String confidence, String notes) {
        this.elementHex = elementHex;
        this.indexHex = indexHex;
        this.indexName = indexName;
        this.key = key;
        this.variant = variant == null ? "" : variant;
        this.scale = scale;
        this.source = source == null ? "" : source;
        this.confidence = confidence == null ? "" : confidence;
        this.notes = notes == null ? "" : notes;
    }

    public int elementHex() {
        return elementHex;
    }

    public int indexHex() {
        return indexHex;
    }

    public String indexName() {
        return indexName;
    }

    public String key() {
        return key;
    }

    public String variant() {
        return variant;
    }

    public ValueScale scale() {
        return scale;
    }

    public String source() {
        return source;
    }

    public String confidence() {
        return confidence;
    }

    public String notes() {
        return notes;
    }

    public long minRaw() {
        return scale.minRaw();
    }

    public long maxRaw() {
        return scale.maxRaw();
    }

    public ParameterAddress address(int channel) {
        return ParameterAddress.of(elementHex, indexHex, channel);
    }

    public String label(int channel) {
        return key + " channel " + channel;
    }

    @Override
    public String toString() {
        return key + (variant.isEmpty() ? "" : "[" + variant + "]")
                + " " + scale;
    }
}
