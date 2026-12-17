package io.github.leocb.ls9.examples;

import java.util.ArrayList;
import java.util.List;
import io.github.leocb.ls9.Ls9Console;
import io.github.leocb.ls9.Ls9Parameter;
import io.github.leocb.ls9.sysex.Ls9Parameters;
import io.github.leocb.ls9.transport.MidiTransport;
import io.github.leocb.ls9.value.EffectParameterSpec;
import io.github.leocb.ls9.value.Ls9EffectParameter;
import io.github.leocb.ls9.value.Ls9EffectParameterRegistry;
import io.github.leocb.ls9.value.Ls9ValueOutOfRangeException;

/**
 * Offline demonstration of the value/scale API.
 *
 * <pre>
 *   javac --release 17 -d out $(find src/main/java examples -name '*.java')
 *   java -cp out io.github.leocb.ls9.examples.ValueSpecs
 * </pre>
 */
public final class ValueSpecs {

    public static void main(String[] args) throws Exception {
        Ls9EffectParameterRegistry effects = Ls9EffectParameterRegistry.get();
        System.out.println("effect specs: " + effects.size() + " rows, "
                + effects.effectTypes().size() + " types, "
                + effects.tableNames().size() + " tables");

        EffectParameterSpec time = effects.get(58, "revTime");
        System.out.println(time);
        System.out.println("raw 47 = " + time.display(47)
                + " (physical " + time.toPhysical(47) + " s)");
        System.out.println("raw 69 = " + time.display(69)
                + ", 1.72 s -> raw " + time.toRaw(1.72));

        // A recording transport stands in for the console so the demo needs no
        // hardware. The same calls work against Ls9Console.connect(host).
        Recorder wire = new Recorder();
        try (Ls9Console console = Ls9Console.builder().transport(wire).open()) {
            Ls9EffectParameter revTime = console.effect(0).parameterForType(58, "revTime");
            revTime.setPhysical(1.72);
            System.out.println("sent 1.72 s as " + wire.sent.size() + " message(s)");

            Ls9Parameter peq = console.parameter(Ls9Parameters.kInputEQ.kEQ1G, 0);
            peq.setPhysical(18.0);
            System.out.println("PEQ +18.0 dB -> display " + peq.display(180));

            try {
                revTime.setPhysical(30.0);
            } catch (Ls9ValueOutOfRangeException e) {
                System.out.println("rejected: " + e.getMessage());
                System.out.println("no new message: " + wire.sent.size() + " total");
            }
        }

        try {
            effects.get(58, "revTime").toRaw(30.0);
        } catch (IllegalArgumentException e) {
            System.out.println("conversion rejected: " + e.getMessage());
        }
    }

    private static final class Recorder implements MidiTransport {
        final List<byte[]> sent = new ArrayList<>();

        @Override
        public void open() {
        }

        @Override
        public void setReceiver(java.util.function.Consumer<byte[]> receiver) {
        }

        @Override
        public void sendSysex(byte[] message) {
            sent.add(message.clone());
        }

        @Override
        public void sendShortMidi(byte[] message) {
        }

        @Override
        public void close() {
        }
    }
}
