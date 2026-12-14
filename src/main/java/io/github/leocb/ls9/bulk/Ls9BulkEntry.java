package io.github.leocb.ls9.bulk;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import io.github.leocb.ls9.internal.Text;
import io.github.leocb.ls9.sysex.Ls9ParameterRegistry;
import io.github.leocb.ls9.sysex.ParameterAddress;
import io.github.leocb.ls9.sysex.ParameterDefinition;

/**
 * Decoded bulk image: one scene, one library entry, or one current-data area.
 *
 * <p>The payload is the memory image of one entry. Library and setup entries
 * share the scene header but have no comment or timestamp:
 * <pre>
 *   0x00  16-byte title (ASCII)
 *   0x10  version, big-endian 16-bit   (getVersionFromBuffer, 0x1000b1330)
 *   0x12  one-byte flag
 *   0x13  variant, 0..4                (getVariantFromBuffer, 0x1000b1320)
 *   0x14  32-bit reserved value
 *   0x18  32-bit reserved value
 *   0x1C  layout fields, see {@link Ls9BulkLayout}
 *   end-4 trailing checksum, little-endian 32-bit
 * </pre>
 *
 * <p>The trailing checksum is produced by
 * {@code CCollectionBase::setCheckSumToBuffer} (0x1000b2030) using
 * {@code mem_CalcCheckSumLong} (0x1000d73a0): sum every 32-bit word except the
 * last, byte-swapping each word, then complement and byte-swap.
 *
 * <p>Parameter values use the published wire addresses from
 * {@link Ls9BulkLayout}; the header title words are exposed at element
 * {@code 0x024B} indices 0..3 and the header flag at element {@code 0x024D}.
 * Those are the wire elements LS9 Editor's scene descriptor and StageMix's
 * incoming element table use; the older {@code 0x0193}/{@code 0x0195} values
 * were internal key ids, not console addresses. Names, value tables and
 * display ranges come from {@link Ls9ParameterRegistry}.
 */
public final class Ls9BulkEntry {

    public static final int TITLE_OFFSET = 0x00;
    public static final int TITLE_BYTES = 16;
    public static final int TITLE_WORDS = 4;
    public static final int VERSION_OFFSET = 0x10;
    public static final int FLAG_OFFSET = 0x12;
    public static final int VARIANT_OFFSET = 0x13;
    public static final int RESERVED0_OFFSET = 0x14;
    public static final int RESERVED1_OFFSET = 0x18;
    public static final int PAYLOAD_OFFSET = 0x1C;
    /** Published wire element of the 16-byte header title. */
    public static final int TITLE_ELEMENT = 0x024B;
    /** Published wire element of the one-byte header flag. */
    public static final int FLAG_ELEMENT = 0x024D;

    /** One decoded parameter value. */
    public record Value(ParameterAddress address, long value, Ls9BulkLayout.Field field,
                        ParameterDefinition definition) {
        public String name() {
            if (definition != null) {
                return definition.element() + "." + definition.indexName();
            }
            return String.format("0x%04X[%d]", address.element(), address.index());
        }
    }

    private final BulkDump dump;
    private final byte[] data;
    private final Ls9BulkLayout.AreaKind areaKind;
    private final int area;
    private final Ls9BulkLayout.Layout layout;
    private final int declaredVariant;
    private volatile Map<ParameterAddress, Long> parameters;
    private volatile List<Value> values;

    Ls9BulkEntry(BulkDump dump, Ls9BulkLayout.AreaKind areaKind,
                            int area, Ls9BulkLayout.Layout layout) {
        this.dump = dump;
        this.data = dump.dataUnsafe();
        this.areaKind = areaKind;
        this.area = area;
        this.layout = layout;
        this.declaredVariant = u8(VARIANT_OFFSET);
    }

    private Map<ParameterAddress, Long> buildParameters() {
        Map<ParameterAddress, Long> map = new LinkedHashMap<>(layout.parameters().size() * 2);
        for (Ls9BulkLayout.Field field : layout.parameters()) {
            Long value = read(field);
            if (value == null) {
                continue;
            }
            map.put(ParameterAddress.of(field.element(), field.index(), field.channel()), value);
        }
        for (int i = 0; i < TITLE_WORDS; i++) {
            if (data.length < TITLE_OFFSET + i * 4 + 4) {
                break;
            }
            map.put(ParameterAddress.of(TITLE_ELEMENT, i, 0), titleWord(i));
        }
        if (isScene()) {
            map.put(ParameterAddress.of(FLAG_ELEMENT, 0, 0), (long) u8(FLAG_OFFSET));
        }
        return Collections.unmodifiableMap(map);
    }

    private List<Value> buildValues() {
        List<Value> list = new ArrayList<>(layout.parameters().size());
        Ls9ParameterRegistry registry = Ls9ParameterRegistry.get();
        for (Ls9BulkLayout.Field field : layout.parameters()) {
            Long value = read(field);
            if (value == null) {
                continue;
            }
            ParameterAddress address = ParameterAddress.of(
                    field.element(), field.index(), field.channel());
            ParameterDefinition definition = registry.find(field.element(), field.index())
                    .orElse(null);
            list.add(new Value(address, value, field, definition));
        }
        for (int i = 0; i < TITLE_WORDS; i++) {
            if (data.length < TITLE_OFFSET + i * 4 + 4) {
                break;
            }
            ParameterAddress address = ParameterAddress.of(TITLE_ELEMENT, i, 0);
            long word = titleWord(i);
            ParameterDefinition definition = registry.find(TITLE_ELEMENT, i).orElse(null);
            list.add(new Value(address, word, null, definition));
        }
        if (isScene()) {
            ParameterAddress address = ParameterAddress.of(FLAG_ELEMENT, 0, 0);
            long value = u8(FLAG_OFFSET);
            ParameterDefinition definition = registry.find(FLAG_ELEMENT, 0).orElse(null);
            list.add(new Value(address, value, null, definition));
        }
        return Collections.unmodifiableList(list);
    }

    private long titleWord(int index) {
        int offset = TITLE_OFFSET + index * 4;
        return ((data[offset] & 0xFFL) << 24)
                | ((data[offset + 1] & 0xFFL) << 16)
                | ((data[offset + 2] & 0xFFL) << 8)
                | (data[offset + 3] & 0xFFL);
    }

    private boolean isScene() {
        return areaKind == Ls9BulkLayout.AreaKind.LIBRARY && area == 0;
    }

    /**
     * Wraps a library block. The library number comes from the module name;
     * the layout variant comes from byte 0x13 of the payload.
     */
    public static Ls9BulkEntry from(BulkDump dump) {
        if (dump == null) {
            throw new IllegalArgumentException("dump must not be null");
        }
        Ls9BulkLayout.Selection selection = Ls9BulkLayout.get()
                .select(dump.module(), dump.dataUnsafe())
                .orElseThrow(() -> new IllegalArgumentException(
                        "no layout for block: " + Text.trimTrailing(dump.module())));
        return new Ls9BulkEntry(dump, selection.areaKind(), selection.area(),
                selection.layout());
    }

    /** Wraps a block as an explicit library number (0..10). */
    public static Ls9BulkEntry from(BulkDump dump, int library) {
        if (dump == null) {
            throw new IllegalArgumentException("dump must not be null");
        }
        Ls9BulkLayout layouts = Ls9BulkLayout.get();
        int variant = dump.length() > VARIANT_OFFSET ? dump.dataUnsafe()[VARIANT_OFFSET] & 0xFF : 0;
        Ls9BulkLayout.Layout layout = layouts.find(
                Ls9BulkLayout.AreaKind.LIBRARY, library, variant).orElseThrow(
                () -> new IllegalArgumentException("no library layout for " + library
                        + " variant " + variant));
        return new Ls9BulkEntry(dump, Ls9BulkLayout.AreaKind.LIBRARY, library, layout);
    }

    /** Whether this module name carries a library entry. */
    public static boolean isLibraryModule(String module) {
        return Ls9BulkLayout.libraryForModule(module).isPresent();
    }

    /**
     * Whether this block is a library entry. The scene lives in the editor's
     * library array as number 0 but is exposed as a scene, not as a library.
     */
    public boolean isLibrary() {
        return areaKind == Ls9BulkLayout.AreaKind.LIBRARY && area != 0;
    }

    public BulkDump dump() {
        return dump;
    }

    /** LS9 Editor library number, or the collection number for setup areas. */
    public int area() {
        return area;
    }

    public Ls9BulkLayout.AreaKind areaKind() {
        return areaKind;
    }

    /** Library number, or -1 for a current-data collection. */
    public int library() {
        return isLibrary() ? area : -1;
    }

    public Optional<Ls9BulkLayout.Library> libraryKind() {
        return isLibrary() ? Ls9BulkLayout.Library.of(area) : Optional.empty();
    }

    /** Lay out selected by the entry's variant byte. */
    public Ls9BulkLayout.Layout layout() {
        return layout;
    }

    /** Variant byte stored at 0x13. */
    public int declaredVariant() {
        return declaredVariant;
    }

    /** Big-endian 16-bit version at 0x10. */
    public int version() {
        return be16(VERSION_OFFSET);
    }

    /** One-byte flag at 0x12. */
    public int flag() {
        return u8(FLAG_OFFSET);
    }

    /** First reserved 32-bit value at 0x14. */
    public long reserved0() {
        return be32(RESERVED0_OFFSET);
    }

    /** Second reserved 32-bit value at 0x18. */
    public long reserved1() {
        return be32(RESERVED1_OFFSET);
    }

    /** Size in bytes of the library image for the selected variant. */
    public int dataSize() {
        return layout.dataSize();
    }

    /** Whether the block carries at least the complete image. */
    public boolean isComplete() {
        return data.length >= layout.dataSize();
    }

    /** 16-character ASCII title at 0x00. */
    public String title() {
        int length = Math.min(TITLE_BYTES, data.length - TITLE_OFFSET);
        if (length <= 0) {
            return "";
        }
        byte[] text = new byte[length];
        for (int i = 0; i < length; i++) {
            text[i] = (byte) (data[TITLE_OFFSET + i] & 0x7F);
        }
        int end = text.length;
        while (end > 0) {
            int c = text[end - 1] & 0xFF;
            if (c == 0 || c == 0x7F || Character.isWhitespace((char) c)) {
                end--;
            } else {
                break;
            }
        }
        return Text.trimTrailing(new String(text, 0, end, StandardCharsets.US_ASCII));
    }

    /** Trailing 32-bit checksum, read native little-endian like {@code getCheckSum}. */
    public long checksum() {
        int size = Math.min(layout.dataSize(), data.length);
        if (size < 4) {
            return 0xFFFFFFFFL;
        }
        int offset = size - 4;
        return (data[offset] & 0xFFL)
                | ((data[offset + 1] & 0xFFL) << 8)
                | ((data[offset + 2] & 0xFFL) << 16)
                | ((data[offset + 3] & 0xFFL) << 24);
    }

    /** Recomputes the checksum over the selected layout size. */
    public boolean checksumValid() {
        int size = layout.dataSize();
        if (data.length < size) {
            return false;
        }
        long stored = (data[size - 4] & 0xFFL)
                | ((data[size - 3] & 0xFFL) << 8)
                | ((data[size - 2] & 0xFFL) << 16)
                | ((data[size - 1] & 0xFFL) << 24);
        return stored == calcCheckSumLong(data, size);
    }

    /** Every decoded parameter, including title words. Built on first use. */
    public Map<ParameterAddress, Long> parameters() {
        Map<ParameterAddress, Long> map = parameters;
        if (map == null) {
            synchronized (this) {
                map = parameters;
                if (map == null) {
                    parameters = map = buildParameters();
                }
            }
        }
        return map;
    }

    /** Every decoded value with field metadata and the published definition. */
    public List<Value> values() {
        List<Value> list = values;
        if (list == null) {
            synchronized (this) {
                list = values;
                if (list == null) {
                    values = list = buildValues();
                }
            }
        }
        return list;
    }

    /**
     * Iterates every decoded parameter without materialising the address/Long
     * map. Used by the client for seeding and change detection.
     */
    public void forEachParameter(ParameterConsumer consumer) {
        for (Ls9BulkLayout.Field field : layout.parameters()) {
            Long value = read(field);
            if (value != null) {
                consumer.accept(field.element(), field.index(), field.channel(), value);
            }
        }
        for (int i = 0; i < TITLE_WORDS; i++) {
            if (data.length < TITLE_OFFSET + i * 4 + 4) {
                break;
            }
            consumer.accept(TITLE_ELEMENT, i, 0, titleWord(i));
        }
        if (isScene()) {
            consumer.accept(FLAG_ELEMENT, 0, 0, u8(FLAG_OFFSET));
        }
    }

    /** Primitive callback for {@link #forEachParameter(ParameterConsumer)}. */
    @FunctionalInterface
    public interface ParameterConsumer {
        void accept(int element, int index, int channel, long value);
    }

    /**
     * Reads a text field (channel/bus/effect name) as raw ASCII from the
     * decoded image. The console stores these names as plain bytes in the
     * bulk image, while the same address is a packed value on PARAMETER
     * CHANGE; using {@link io.github.leocb.ls9.sysex.Ls9Sysex#unpackName4}
     * here would produce garbage.
     */
    public String text(int element, int index, int channel) {
        Ls9BulkLayout.Field field = layout.fieldAt(element, index, channel);
        if (field == null) {
            return null;
        }
        int size = field.kind().bytes();
        int offset = field.offset();
        if (size <= 0 || offset < 0 || offset + size > data.length) {
            return null;
        }
        String text = new String(data, offset, size, StandardCharsets.US_ASCII);
        // Text fields are NUL terminated; anything after the first NUL is
        // padding (the console writes 0x75) or stale bytes from a previous
        // value, never part of the name.
        int end = 0;
        while (end < text.length() && text.charAt(end) != 0) {
            end++;
        }
        while (end > 0 && text.charAt(end - 1) == ' ') {
            end--;
        }
        return text.substring(0, end);
    }

    public Long get(int element, int index, int channel) {
        if (element == TITLE_ELEMENT && channel == 0 && index >= 0 && index < TITLE_WORDS) {
            if (data.length < TITLE_OFFSET + index * 4 + 4) {
                return null;
            }
            return titleWord(index);
        }
        if (isScene() && element == FLAG_ELEMENT && index == 0 && channel == 0) {
            return (long) u8(FLAG_OFFSET);
        }
        Ls9BulkLayout.Field field = layout.fieldAt(element, index, channel);
        return field == null ? null : read(field);
    }

    public long getOrDefault(int element, int index, int channel, long fallback) {
        Long value = get(element, index, channel);
        return value == null ? fallback : value;
    }

    /** All values for one element, ordered as laid out in the image. */
    public List<Value> valuesForElement(int element) {
        List<Value> out = new ArrayList<>();
        for (Value value : values()) {
            if (value.address().element() == element) {
                out.add(value);
            }
        }
        return out;
    }

    /**
     * Checksum algorithm from {@code mem_CalcCheckSumLong} (0x1000d73a0).
     * Sums every 32-bit word before the last, byte-swapping each one, then
     * returns the complemented, byte-swapped result.
     */
    static long calcCheckSumLong(byte[] data, int size) {
        int words = (size & ~3);
        if (words <= 4) {
            return 0xFFFFFFFFL;
        }
        int sum = 0;
        for (int offset = 0; offset < words - 4; offset += 4) {
            int word = (data[offset] & 0xFF)
                    | ((data[offset + 1] & 0xFF) << 8)
                    | ((data[offset + 2] & 0xFF) << 16)
                    | ((data[offset + 3] & 0xFF) << 24);
            sum += Integer.reverseBytes(word);
        }
        int result = ~sum;
        return Integer.toUnsignedLong(Integer.reverseBytes(result));
    }

    private Long read(Ls9BulkLayout.Field field) {
        return read(data, field);
    }

    static Long read(byte[] data, Ls9BulkLayout.Field field) {
        int offset = field.offset();
        Ls9BulkLayout.Kind kind = field.kind();
        if (kind == Ls9BulkLayout.Kind.BIT) {
            if (offset < 0 || offset >= data.length) {
                return null;
            }
            return (long) ((data[offset] >> field.bit()) & 1);
        }
        int size = kind.bytes();
        if (offset < 0 || offset + size > data.length) {
            return null;
        }
        long value;
        switch (kind) {
            case U8 -> value = data[offset] & 0xFFL;
            case S8 -> value = data[offset];
            case U16, S16 -> {
                value = ((data[offset] & 0xFFL) << 8) | (data[offset + 1] & 0xFFL);
                if (kind.signed() && (value & 0x8000L) != 0) {
                    value |= 0xFFFFFFFFFFFF0000L;
                }
            }
            case S16BE -> {
                value = ((data[offset] & 0xFFL) << 8) | (data[offset + 1] & 0xFFL);
                if ((value & 0x8000L) != 0) {
                    value |= 0xFFFFFFFFFFFF0000L;
                }
            }
            case U32, S32, S32BE -> {
                value = ((data[offset] & 0xFFL) << 24)
                        | ((data[offset + 1] & 0xFFL) << 16)
                        | ((data[offset + 2] & 0xFFL) << 8)
                        | (data[offset + 3] & 0xFFL);
                if (kind.signed()) {
                    value = (int) value;
                }
            }
            default -> {
                return null;
            }
        }
        return value;
    }

    private int u8(int offset) {
        return offset < data.length ? data[offset] & 0xFF : 0;
    }

    private int be16(int offset) {
        if (offset + 1 >= data.length) {
            return 0;
        }
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    private long be32(int offset) {
        if (offset + 3 >= data.length) {
            return 0;
        }
        return ((data[offset] & 0xFFL) << 24)
                | ((data[offset + 1] & 0xFFL) << 16)
                | ((data[offset + 2] & 0xFFL) << 8)
                | (data[offset + 3] & 0xFFL);
    }

    @Override
    public String toString() {
        return "Ls9BulkEntry{" + libraryKind().map(Ls9BulkLayout.Library::label)
                .orElse(areaKind + " " + area) + " #" + dump.number()
                + ", variant " + declaredVariant + ", title=\"" + title() + "\""
                + ", " + parameters.size() + " parameters"
                + (isComplete() && checksumValid() ? ", checksum OK" : "") + "}";
    }
}
