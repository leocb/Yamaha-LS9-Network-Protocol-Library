# ls9-java

A dependency-free Java 17 library for controlling a **Yamaha LS9-16 / LS9-32**
digital mixing console over Ethernet.

It speaks the console's native Yamaha System Exclusive protocol and can carry it
over two transports:

1. **Direct Ethernet** (default): a clean-room implementation of Yamaha's
   `EtherMIDI` framing on TCP **12300**, reverse-engineered with REA from
   `nm200_mac.dmg` (Network-MIDI Driver 2.0.0, `EtherMIDIDriver-2.0.0f4`).
2. **OS MIDI**: `javax.sound.midi` through Yamaha's installed Network-MIDI
   Driver (`UNIT1 Port1`), for machines that already have the driver.

The library now covers the complete live Studio Manager surface: every
published parameter, all library/scene functions, bulk-dump synchronization,
level meters, MIDI/MMC and snapshot files. It listens on TCP 12300 for the
console's reverse reply connections, so the same process can read parameter
changes, bulk data and meters. Server mode and hardware validation are
intentionally out of scope.

```java
try (Ls9Console ls9 = Ls9Console.connect("192.168.0.128")) {
    ls9.input(1).setFaderDb(0.0);     // INPUT 1 to 0 dB
    ls9.input(1).setOn(true);
    ls9.input(1).setPan(0.0);         // center

    ls9.input(1).setMixSendDb(1, -6.0); // INPUT 1 -> MIX 1 at -6 dB
    ls9.input(1).setMixSendOn(1, true);

    System.out.println(ls9.input(1).faderDb());
    ls9.scene().recall(12);
}
```

## Quick start

Requires JDK 17 or newer. No third-party runtime dependencies.

```bash
./build.sh
./test.sh          # 1001 protocol/parameter/meter checks, including a fake LS9 over TCP

# compile and run the example
javac --release 17 -cp out -d out \
    examples/io/github/leocb/ls9/examples/Example.java
java -cp out io.github.leocb.ls9.examples.Example 192.168.0.128
```

## Install

### JitPack

Tagged releases are built by JitPack.

Gradle:

```kotlin
repositories {
    maven { url = uri("https://jitpack.io") }
}

dependencies {
    implementation("com.github.leocb:Yamaha-LS9-Network-Protocol-Library:v0.2.0")
}
```

Maven:

```xml
<repositories>
  <repository>
    <id>jitpack.io</id>
    <url>https://jitpack.io</url>
  </repository>
</repositories>

<dependency>
  <groupId>com.github.leocb</groupId>
  <artifactId>Yamaha-LS9-Network-Protocol-Library</artifactId>
  <version>v0.8.0</version>
</dependency>
```

### Maven Central

Central release coordinates:

```xml
<dependency>
  <groupId>io.github.leocb</groupId>
  <artifactId>ls9-java</artifactId>
  <version>0.8.0</version>
</dependency>
```

Version `0.6.0` was the last published Maven Central release; `0.8.0` is the
version in this tree until the release workflow publishes it. Future releases
are automated by
[`.github/workflows/publish.yml`](.github/workflows/publish.yml) when a `v*`
tag is pushed. The workflow needs these repository secrets:

* `MAVEN_CENTRAL_USERNAME`
* `MAVEN_CENTRAL_TOKEN`
* `MAVEN_GPG_PRIVATE_KEY`
* `MAVEN_GPG_PASSPHRASE`

Both Maven Central and JitPack are available for `0.2.0`.

## Console setup

On the LS9, open **SETUP → MISC SETUP**:

* Set a static IP address. The factory default for an LS9 is
  `192.168.0.128/24`.
* Open **MIDI SETUP** and turn on **PARAMETER CHANGE Rx** and **Tx**.
* Set **Rx CH / Tx CH** to the channel you pass as `deviceNumber`
  (MIDI channel 1 = `0`). The library defaults to `0`.
* If you want the console to push fader moves to your program, leave
  `PARAMETER CHANGE Tx` on.

The library does not change any console settings for you.

## Two transports

### Direct Ethernet (default)

```java
Ls9Console ls9 = Ls9Console.builder()
        .host("192.168.0.128")
        .tcpPort(12300)      // Yamaha EtherMIDI
        .portIndex(0)        // "Port1" is 0
        .deviceId(0)         // StageMix opens with 0; the reply session fields are adopted
        .deviceNumber(0)     // SysEx device number: MIDI ch 1
        .authMac("00:1A:2B:3C:4D:5E") // only if the console challenges
        .reverseListen(true) // listen on 12300 for the console's reply connections
        .keepaliveIntervalMs(0) // >0 polls with 0x50/0x51 when idle
        .idleTimeoutMs(5000)    // 0 disables; closes a silent session (no 0x50 sent)
        .open();
```

The transport binds TCP **12300** for the console's reverse reply
connections. Keep that port free; another LS9 client holding it will prevent
the console from delivering replies.

The console's liveness ("live") frames are always answered, so its own
`OPEN` → `LIVE` check succeeds on connections it initiates. Optionally enable
idle keepalive with `keepaliveIntervalMs`; `onLiveLost` reports a failed poll.
The idle watchdog (`idleTimeoutMs`, default 5000) closes a link that has been
silent for that long — the same 5 s rule StageMix uses — so a silently dead
Wi-Fi link can reconnect; it sends no traffic and never uses `0x50`.
The low-level transport also exposes `probeLive()`, `reset()` and typed
`EtherMidiException`s for open/attach refusals.

If the console asks for MAC authentication and you did not supply a MAC, the
handshake fails with a clear message. You can copy the MAC from the console's
network page or from the Network-MIDI Driver preferences.

If the open handshake is not acknowledged, try `.portIndex(1)`. The mode bitmap
defaults to 3, which StageMix uses (see `PROTOCOL.md`).

### Installed Yamaha Network-MIDI Driver

```java
JavaMidiTransport.listPorts().forEach(System.out::println);

try (Ls9Console ls9 = Ls9Console.builder()
        .transport(new JavaMidiTransport("UNIT1 Port1"))
        .open()) {
    ls9.input(1).setFaderDb(-3);
}
```

This path is useful to validate your console/MIDI settings and to compare
traffic with the direct implementation.

## High-level API

| Object | Methods |
|---|---|
| `Ls9Console` | `set`, `setSigned`, `get`, `sendSysex`, `sendShortMidi`, `addListener`, `input`, `stereoInput`, `mix`, `matrix`, `stereo`, `mono`, `effect`, `scene`, `setMuteMaster`, `currentData` (cached bulk image), `isAlive` |
| `Ls9InputChannel` | `faderRaw/setFaderRaw`, `faderDb/setFaderDb`, `on/setOn`, `panRaw/setPanRaw`, `pan/setPan`, `mixSendRaw/setMixSendRaw`, `mixSendDb/setMixSendDb`, `mixSendOn/setMixSendOn`, `mixSendPre/setMixSendPre`, `mixSendPanRaw/setMixSendPanRaw`, `setMixSendPan`, `toStereo`, `toMono`, `phantom`, `haGainDb`, `attenuatorDb`, `name/setName` |
| `Ls9OutputChannel` | `faderRaw/setFaderRaw`, `faderDb/setFaderDb`, `on/setOn`, `balanceRaw/setBalanceRaw`, `balance/setBalance`, `attenuatorDb`, `name/setName` |
| `Ls9SceneControl` | `recall`, `store`, `store(scene, title)`, `setTitle`, `storeUndo`, `recallUndo`, `currentTitle`, `edit(scene, Ls9Edit)` |
| `Ls9Parameter` | Any generated parameter: `get/set`, `getRaw/setRaw` (validated), `setRawUnchecked`, `getPhysical/setPhysical`, `display`, `setDisplay`, `validateRaw`, `minRaw/maxRaw`, `valueSpec`, `min`, `max`, `defaultValue` |
| `Ls9Effect` | `type`, `typeName`, `parameter(key)`, `parameter(pIndex)`, `parameterForType`, `parameters`, `spec` |
| `Ls9EffectParameter` | `getRaw/setRaw`, `setRawUnchecked`, `getPhysical/setPhysical`, `display`, `setDisplay`, `validateRaw`, `minRaw/maxRaw`, `unit`, `spec` |
| `Ls9EffectParameterRegistry` | `get(effectType, key/pIndex)`, `find`, `forEffect`, `table`, `effectTypes`, `effectName`, `all` |
| `Ls9ParameterValueRegistry` | `get(element, index[, variant])`, `find`, `variants`, `all` |
| `Ls9Library` | `store`, `recall`, `unknownStore`, `unknownRecall`, undo, copy/paste/clear/cut/insert/editUndo, attributes, titles, `exists`, `max`, `edit`, `collectionStore`, `moduleTrigger`, `channelPair` |
| `BulkDumpTransfer` | `currentData`, `scene`, `library`, `setup`, `downloadScenes`, `downloadLibrary`, `downloadSetup`, upload methods |
| `BulkDumpAssembler` | Reassembles multi-packet bulk dumps |
| `BulkScene` | Scene title/comment/date and header parameters from a bulk block |
| `Ls9BulkDecoder` | Full scene/current, setup-area and library parameter decode |
| `Ls9BulkEntry` | Decoded header, values and checksum for any scene/library/setup image |
| `Ls9BulkLayout` | Descriptor-derived layouts for 11 libraries and 39 setup areas |
| `Ls9Sync` | `snapshot`, `fullSnapshot`, `upload` (verified per block), `scenes`, `library`, `sceneInfo`, `sceneMax`, `libraryMax` |
| `Ls9MidiControl` | `programChange`, `controlChange`, `nrpn`, MMC stop/play/record/pause, reset, active sensing |
| `Ls9SnapshotIO` | `save`/`load` of a portable snapshot file |

### Raw parameter access

Every entry in Yamaha's official `ParamChangeList_LS9.xls` is available through
`ParameterAddress`:

```java
import io.github.leocb.ls9.sysex.ParameterAddress;

// kInputFader (0x0033), index kFader (0x0000), INPUT 5 (channel 4)
ParameterAddress a = ParameterAddress.of(0x0033, 0x0000, 4);
ls9.set(a, 823);          // 0 dB on the LS9 fader curve
long raw = ls9.get(a);
ls9.remember(a, 700);     // seed the last-value cache from a bulk image
```

`lastValue(a)` returns the value from the latest change, request or
`remember`, which lets an application combine a cached bulk image with live
change messages without asking the console for every field.

`of(...)` takes printed-pair fields (`0x015E` = wire `01 5E`). For a plain
numeric element, index or channel use `ofNumeric(...)`; numeric 512 becomes
printed `0x0400` and wire `04 00`. `ParameterAddress` rejects a raw field that
is not a printed pair instead of silently mis-encoding it.

`Ls9ParameterRegistry` loads all 1,033 published entries:

```java
Ls9ParameterRegistry.get()
    .find("kInputFader", "kFader")
    .ifPresent(d -> System.out.println(d.template()));
```

### Every parameter, typed and generated

`Ls9Parameters` contains a generated `ParameterSpec` for every row in the
official list, grouped by element. Each is bound to a console and channel as an
`Ls9Parameter` with automatic display-table conversion:

```java
// Generated lookup
Ls9Parameter fader = ls9.parameter(Ls9Parameters.kInputFader.kFader, 4);
fader.set(823);
System.out.println(fader.getDisplay());       // "0.00 dB"

// Any EQ/dynamics/patch/setup parameter works the same way
Ls9Parameter eq = ls9.parameter("kInputEQ", "kGain", 4);
System.out.println(eq.getDisplay());
eq.setDisplay("-3.0dB");
```

All 5,625 value/display pairs from the PRM TABLE sheets are included in
`Ls9ValueTableRegistry`, so enum and dB-style parameters can be read and written
by display name as well as raw number.

### Fader values

The LS9 fader is a 0..1023 parameter with a non-linear dB curve. The library
ships the official curve (`PRM TABLE #03`) and converts both ways:

```java
ls9.input(1).setFaderRaw(823);    // 0.00 dB
ls9.input(1).setFaderDb(-6.0);    // nearest raw step
double db = ls9.input(1).faderDb();
```

`raw 0` is `-Infinity`. Values are quantized to the console's 1024-step curve.

### Effect parameters and physical values

Effect parameters are not in Yamaha's main parameter list: each program has
its own `pIndex` and scale. The library ships the audited mapping for all 54
effect types (691 rows, 27 lookup tables) and validates high-level writes:

```java
Ls9Effect fx = ls9.effect(0);                    // effect processor 5 (rack 0..3)

Ls9EffectParameter time = fx.parameter("revTime");
time.setPhysical(1.72);                          // raw 47, display "1.72 s"
time.setRawUnchecked(69);                        // explicit escape hatch

EffectParameterSpec spec = Ls9EffectParameterRegistry.get().get(58, "revTime");
System.out.println(spec.minRaw() + ".." + spec.maxRaw());  // 0..69
```

A value outside the published range throws `Ls9ValueOutOfRangeException`
before anything is transmitted:

```java
try {
    fx.parameterForType(58, "revTime").setPhysical(30.0);
} catch (Ls9ValueOutOfRangeException e) {
    System.out.println(e.getMessage());  // names 0x0100/0x000B/0x0000 and 0..69 s
}
```

Non-effect parameters get the same treatment through `Ls9Parameter`:
`setPhysical`, `getPhysical`, `display`, `validateRaw`, `minRaw/maxRaw`. The
registry knows the fader curve, pan, attenuator, HA gain, PEQ/GEQ gain,
dynamics fields, sends, out-port delays, oscillator, monitor and scene fade.
Controls that share an element/index expose named variants
(`valueSpec("compander")`, `valueSpec("width")`).

See [`docs/VALUE-SPECS.md`](docs/VALUE-SPECS.md) for the API, the source and
confidence fields, and the 13 rows that have no authoritative hardware trace.
`node tools/check_effect_specs.js` proves the app and the committed table still
agree. The Android app's `tools/generate_value_specs.js` consumes these same
CSVs (including `parameter-values.csv` and `value-tables.csv`) to generate its
`value-specs.js`; its parity test fails when the generated app bundle drifts
from the library resources.

### Events

```java
ls9.addListener(new Ls9Listener() {
    @Override public void onParameterChange(Ls9ParameterEvent e) {
        System.out.println(e.address().hex() + " = " + e.value());
    }
    @Override public void onFunctionCall(Ls9SysexMessage m) {
        System.out.println(m.function() + " " + m.module() + " #" + m.number());
    }
});
```

## Scene memory

```java
ls9.scene().recall(12);
ls9.scene().store(13);
ls9.scene().store(14, "Choir alternate");
ls9.scene().recallUndo();
```

Scene titles are limited to 16 characters by the LS9. `store(scene, title)`
sends `LibStr__` and then four `LibAtrbt` title elements. Scene library calls
use channel 512 (`04 00`), matching Yamaha’s own AMX example.

## Synchronization and backup

```java
Ls9Snapshot snapshot = ls9.sync().snapshot();   // current + setup + scenes
Ls9SnapshotIO.save(snapshot, new File("show.ls9snap"));

Ls9Snapshot restored = Ls9SnapshotIO.load(new File("show.ls9snap"));
ls9.sync().upload(restored);
```

The console never acknowledges a received bulk block, so `upload` reads every
block back and compares it before continuing. A mismatch or timeout stops the
restore with an `Ls9BlockException` naming the module and number; current data
is still sent last. For a full backup including all library types:

```java
Ls9Snapshot full = ls9.sync().fullSnapshot();
```

Raw blocks are also available:

```java
BulkDump current = ls9.bulk().currentData();
BulkDump scene7  = ls9.bulk().scene(7);
BulkDump eqLib   = ls9.bulk().library(BulkDumpCodec.INPUT_EQ, 42);
byte[] payload   = current.data();          // decoded 8-bit block

BulkScene scene = ls9.bulk().sceneView(7);
System.out.println(scene.title() + " " + scene.dateTime());
Ls9SceneInfo info = Ls9SceneInfo.fromBulk(scene7);

Ls9BulkData decoded = ls9.bulk().currentDataDecoded();
long input1Fader = decoded.getOrDefault(0x0033, 0x0000, 0, -1);
```

## Library management

```java
ls9.library().recall(Ls9Sysex.MODULE_INPUT_EQ, 42, 0); // into INPUT 1
ls9.library().store(Ls9Sysex.MODULE_INPUT_EQ, 43, 0);
ls9.library().copy(Ls9Sysex.MODULE_INPUT_EQ, 42);
ls9.library().paste(Ls9Sysex.MODULE_INPUT_EQ, 44);
ls9.library().setSceneTitle(12, "Choir alternate");
Ls9LibraryRange range = ls9.library().exists(Ls9Sysex.MODULE_SCENE, 10);
```

## Level meters

```java
ls9.addListener(new Ls9Listener() {
    @Override public void onMeter(MeterFrame f) {
        if (f.group() == MeterGroup.INPUT) {
            double db = MeterScale.get().toDb(f.valueAt(0));
            System.out.println("INPUT 1: " + db + " dB");
        }
    }
});
ls9.subscribeMeters(MeterGroup.INPUT, MeterGroup.POINT_PRE_FADER, 0, 8);
// ...
ls9.stopMeters();   // UL=0x7F: stops every subscription, not one group
```

A subscription stops after ten seconds without a re-submission, so renew it
inside that window (StageMix's `MeterRqTimer` re-sends every 8 s). `0x7E` is
the all-categories selector; on the network path it streams like any other
subscription (the firmware's one-shot gate is only for port selector 0).
`requestAllMeters()` sends it; the codec also expands every `0x7E` frame into
normal per-group frames with the firmware group table. `MeterCodec` rejects
invalid group/point/channel requests locally because the console drops them
without a reply.

## MIDI and MMC

```java
ls9.midi().programChange(12);
ls9.midi().controlChange(7, 100);
ls9.midi().nrpn(0x0C32, 0x7F00);   // example: a stereo ON parameter
ls9.midi().mmcPlay();
ls9.midi().mmcStop();
```

## Coverage

All console-side Studio Manager operations are covered:

| Studio function | Library support |
|---|---|
| Every current-data parameter (channel strip, HA, EQ, dynamics, insert, sends, patch, rack, GEQ, effect, monitor, cue, MIDI setup, preferences, user keys, custom fader layer, …) | 1,033 generated `ParameterSpec`s + 5,625 display-table entries |
| Parameter readback | PARAMETER REQUEST |
| Parameter change notifications | listener (`onParameterChange`) |
| Scene store/recall/undo, titles, dates, protect, edit | `Ls9SceneControl`, `Ls9Library`, `Ls9Sync` |
| Library store/recall/undo, copy/paste/clear/cut/insert, titles, exist ranges | `Ls9Library` |
| Full synchronization / backup | `BulkDumpTransfer`, `Ls9Sync`, `Ls9SnapshotIO` |
| Bulk dump / request for every module | `BulkDumpCodec`, `BulkDumpParser` |
| Scene title/comment/date from a bulk block | `BulkScene`, `Ls9SceneInfo.fromBulk` |
| Full scene/current, setup-area and library parameters from a bulk block | `Ls9BulkDecoder`, `Ls9BulkData`, `Ls9BulkEntry` |
| Level meters | `subscribeMeters`, `MeterFrame`, `MeterScale` |
| Program Change, Control Change, NRPN, MMC, reset, active sensing | `Ls9MidiControl` |
| Collection store, module/effect trigger, channel pair | `Ls9Library` |
| Snapshot save/load | `Ls9SnapshotIO` (portable format) |

Two deliberate boundaries:

* **Bulk blocks are transferred losslessly and decoded from the editor's descriptor model.**
  `BulkDump` gives you the complete raw block, `BulkScene` reads the scene
  header, and `Ls9BulkDecoder` expands scene/current data, every setup area
  (`MIXERSET`, `OUT_PORT`, `MONITOR_`, MIDI, user levels/preferences) and every
  library module (`INCHNNL_`, `OUTCHNNL`, `INEQ____`, `OUTEQ___`, `DYNA____`,
  `GEQ_____`, `EFFECT__`) into published `ParameterAddress` values.
  `Ls9BulkLayout` carries the descriptor-derived layouts and
  `Ls9BulkEntry` exposes the title, version, variant, values and checksum.
  `Ls9SnapshotIO` stores and restores the block. To edit a stored scene or
  library, use the console workflow `scene().edit(n, ...)` /
  `library().edit(module, n, channel, ...)` (recall → live edits → store).
* **Yamaha’s proprietary `.yse` file format is not read or written.**
  `Ls9SnapshotIO` is a documented, portable replacement for backup/restore.

Automatic MAC discovery is also not implemented; supply the console MAC if the
handshake challenges.

## Bring-up checklist

Because no LS9 was attached during development, the direct transport was
validated against a byte-accurate fake console and against the disassembly of
Yamaha's driver. On a real console, check these in order:

1. TCP connect to port 12300 succeeds.
2. Handshake completes (no `auth` error). If it fails, capture the first 16
   bytes from the console and compare with `PROTOCOL.md`.
3. `ls9.input(1).setFaderDb(-6)` moves INPUT 1.
4. `ls9.input(1).faderRaw()` returns the value (requires PARAMETER CHANGE Rx/Tx).
5. `ls9.scene().recall(n)` recalls a scene.

If step 3 works but step 4 times out, the console is not sending parameter
changes: enable **PARAMETER CHANGE Tx** in MIDI SETUP.

If faders move but pans are one step off, see the pan encoding note in
`PROTOCOL.md`; `setPanRaw` takes the signed -63..63 value used by the table.

## Protocol documentation

See [`PROTOCOL.md`](PROTOCOL.md) for:

* the REA evidence and hashes,
* the exact EtherMIDI header layout and command values,
* the MAC challenge CRC,
* the LS9 SysEx format and function calls,
* the assumptions that still need hardware confirmation.

See [`docs/FIRMWARE-PARITY.md`](docs/FIRMWARE-PARITY.md) for the comparison
between the console firmware and this library, including the live/keepalive
group and the remaining implementation gaps.

## Releasing

Use the release script:

```bash
./scripts/release.sh 0.1.1
```

It verifies a clean tree and unique tag, updates `pom.xml`, builds, commits,
creates `v0.1.1`, and pushes both the branch and tag.

A tag push triggers:

* **CI** — `./test.sh` and `mvn package`
* **Maven Central** — signed deployment with sources/javadoc
* **JitPack** — build triggered and verified by the workflow
* **GitHub Release** — JAR/sources/javadoc attached to the tag

Tag and `pom.xml` versions must match; the publish workflow rejects a mismatch.
Manual Central deployment is also possible with a configured
`~/.m2/settings.xml` (`central` server id) and GPG key:

```bash
mvn -Pcentral deploy
```

## License

MIT. See [`LICENSE`](LICENSE).

## Legal / interoperability note

This is an independent interoperability implementation. It was produced by
inspecting shipped software and published Yamaha protocol documents. No Yamaha
code, firmware or confidential material is included. "Yamaha" and "LS9" are
trademarks of Yamaha Corporation and we're not afiliated with them in any way.
This is experimental software. Use at your own risk, especially on a live show.

## Hardware compatibility (firmware 1.35)

Measured on an LS9-32 running 1.35; see `PROTOCOL.md` §1.13 for the raw values.

* **Names and titles come from the bulk image.** The name parameters
  (`0x0114`, `0x011B`..) answer a placeholder or not at all. `name()`,
  `currentTitle()` and `getSceneTitle()` read `Ls9Console.currentData()`
  (1.5 s cache) and only fall back to the parameter words when the image is
  empty. Scene title words use wire element `0x024B` and the header flag
  `0x024D` (the old `0x0193`/`0x0195` labels were StageMix key ids). The
  historical "title reads zero" measurement was taken at the wrong element, so
  console acceptance of a title write at `0x024B` is still unverified.
* **There is no live current scene number.** `0x0157` is
  `kSetupDIOCascadeIO/kDIOCascadeInOn` (a 0/1 bit; measured as 1 after recalls)
  and byte `0x12` of the image stays 0. Track the number of a recall the client
  starts itself.
* **Never use the `0x50` liveness poll.** The console closes the session instead
  of answering; use `Ls9Console.isAlive()`, which reads a parameter.
* **Setup blocks need data number 512**, and `INCHNNL_`/`OUTCHNNL` are not real
  console modules — the console neither lists nor answers them.

