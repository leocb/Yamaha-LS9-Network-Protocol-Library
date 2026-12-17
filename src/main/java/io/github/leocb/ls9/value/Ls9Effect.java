package io.github.leocb.ls9.value;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import io.github.leocb.ls9.Ls9Console;
import io.github.leocb.ls9.sysex.ParameterAddress;

/**
 * One effect processor (rack 5..8 = channel 0..3), bound to a console.
 *
 * <pre>{@code
 * Ls9Effect fx = ls9.effect(0);            // effect processor 5
 * Ls9EffectParameter time = fx.parameter("revTime");
 * time.setPhysical(1.72);                  // sends raw 47
 * }</pre>
 *
 * <p>The processor type is read from {@code 0x0100/10} on demand. Passing an
 * explicit type to {@link #parameterForType(int, String)} avoids that read when
 * the caller already knows it.
 */
public final class Ls9Effect {

    /** Published element of every effect parameter. */
    public static final int ELEMENT = EffectParameterSpec.EFFECT_ELEMENT;
    /** {@code kEffectType} (0-based index 10). */
    public static final int IDX_EFFECT_TYPE = 10;
    /** First effect processor number (rack 5). */
    public static final int FIRST_PROCESSOR = 5;

    private final Ls9Console console;
    private final int rack;

    public Ls9Effect(Ls9Console console, int rack) {
        if (console == null) {
            throw new NullPointerException("console");
        }
        if (rack < 0 || rack > 3) {
            throw new IllegalArgumentException("effect rack must be 0..3 (processors 5..8): " + rack);
        }
        this.console = console;
        this.rack = rack;
    }

    public Ls9Console console() {
        return console;
    }

    /** 0..3, matching effect processors 5..8. */
    public int rack() {
        return rack;
    }

    /** 5..8, the number printed on the console. */
    public int processor() {
        return FIRST_PROCESSOR + rack;
    }

    public ParameterAddress typeAddress() {
        return ParameterAddress.of(ELEMENT, IDX_EFFECT_TYPE, rack);
    }

    /** The console's effect type index, or -1 when the rack is not an effect. */
    public int type() throws IOException {
        return (int) console.get(typeAddress());
    }

    public String typeName() throws IOException {
        int type = type();
        return Ls9EffectParameterRegistry.get().effectName(type);
    }

    /**
     * Resolves a parameter key against the rack's current type.
     *
     * @throws IllegalArgumentException when the key is ambiguous (DUAL PITCH
     *         has two {@code pitch} rows, MULTI FILTER three {@code frequency}
     *         rows); use {@link #parameter(int)} or
     *         {@link #parameter(String, String)} then
     */
    public Ls9EffectParameter parameter(String key) throws IOException {
        int type = type();
        List<EffectParameterSpec> matches =
                Ls9EffectParameterRegistry.get().findAll(type, key);
        if (matches.isEmpty()) {
            throw new IllegalArgumentException("unknown effect parameter " + type + "." + key);
        }
        if (matches.size() > 1) {
            StringBuilder pIndexes = new StringBuilder();
            for (EffectParameterSpec match : matches) {
                if (pIndexes.length() > 0) {
                    pIndexes.append(", ");
                }
                pIndexes.append(match.pIndex()).append(" (").append(match.face()).append(')');
            }
            throw new IllegalArgumentException("ambiguous effect parameter " + type + "." + key
                    + "; use pIndex or a face: " + pIndexes);
        }
        return new Ls9EffectParameter(this, matches.get(0));
    }

    /** Resolves a repeated key by its app face. */
    public Ls9EffectParameter parameter(String key, String face) throws IOException {
        int type = type();
        return new Ls9EffectParameter(this,
                Ls9EffectParameterRegistry.get().find(type, key, face)
                        .orElseThrow(() -> new IllegalArgumentException(
                                "unknown effect parameter " + type + "." + key + " face " + face)));
    }

    /** Resolves a pIndex against the rack's current type. */
    public Ls9EffectParameter parameter(int pIndex) throws IOException {
        return parameterForType(type(), pIndex);
    }

    public Ls9EffectParameter parameterForType(int effectType, String key) {
        return new Ls9EffectParameter(this,
                Ls9EffectParameterRegistry.get().get(effectType, key));
    }

    public Ls9EffectParameter parameterForType(int effectType, int pIndex) {
        return new Ls9EffectParameter(this,
                Ls9EffectParameterRegistry.get().get(effectType, pIndex));
    }

    public Optional<EffectParameterSpec> spec(String key) throws IOException {
        return Ls9EffectParameterRegistry.get().find(type(), key);
    }

    /** Every audited parameter of the rack's current effect type. */
    public List<Ls9EffectParameter> parameters() throws IOException {
        List<EffectParameterSpec> specs = Ls9EffectParameterRegistry.get().forEffect(type());
        List<Ls9EffectParameter> out = new ArrayList<>(specs.size());
        for (EffectParameterSpec spec : specs) {
            out.add(new Ls9EffectParameter(this, spec));
        }
        return Collections.unmodifiableList(out);
    }

    @Override
    public String toString() {
        return "Ls9Effect[processor=" + processor() + ", channel=" + rack + "]";
    }
}
