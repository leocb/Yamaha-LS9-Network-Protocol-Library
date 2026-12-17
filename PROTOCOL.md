# LS9 protocol notes

This document records how the library was derived. It separates **observed**
facts (bytes, offsets, strings, official documents) from the small number of
value conventions that are documented explicitly in §3. Every app action is
mapped to a published or documented internal address in
`../ls9-remote-android/docs/PROTOCOL-VALIDATION.md`.

## Artifacts analysed

| Artifact | SHA-256 / identity | How |
|---|---|---|
| `Install LS9 Editor V2.2.1.pkg` | `935e319b8310b7e037014d8ae3ec00581edbe22a3fc904f09aa031c95d82312f` | REA `open_binary` / `inspect_artifact`, then `xar` + `gunzip` + `cpio` |
| `LS9 Editor` main Mach-O | `74ba4a90eee9ff9857e0ff2e720e0c0f2a45d0c75460a43b085154c99dde0b9f` (x86_64) | REA `inspect_macho` (12,655 exports), symbol/class inventory |
| `nm200_mac.dmg` | Apple HFS disk image | `hdiutil` |
| `Yamaha Network-MIDI Driver V2.0.0.pkg` | extracted from the DMG | `xar` + `gunzip` + `cpio` |
| `YamahaNetworkMIDI.plugin` | `2e24642baff50b9d459dbd7c9527c3fa788a8ee1b950d03542ed2c48c4c73744` (universal, arm64 slice at 0x2C000) | REA `inspect_macho`, `llvm-objdump`, `otool -Iv` |
| `ParamChangeList_LS9.xls` | official Yamaha download (`ls9_midiptcl101.zip`) | parsed with `xlrd`, converted to resources |
| `com.yamaha.stagemix-ls9-32_6.0.7_und3fined.ipa` | StageMix 6.0.7 (arm64) | decrypted payload analysed with REA/Ghidra; bulk handlers, module table, scene/mixer/out-port templates |
| `YamahaCA_AMX_ExampleV1.0_Programming.zip` | Yamaha AMX example programs | `Yamaha LS9 Comms.axs` text source used to confirm parameter, scene and meter framing |
| `YamahaCA_Crestron_ExampleV1.0_Programming.zip` | Yamaha Crestron example programs | inspected for additional bulk/scene examples (none found) |
| `LS9P1_35.PGM` | `418a36b4e4915b7ce976dfea5ee629f37741ac8919466d1a4b50adecc2339e1c` (LS9 firmware 1.350, main image at `0x0C000000`) | rizin/Ghidra static analysis; console-side transport, protocol, eMIDI and bulk maps (§1.11) |

The driver's own build string is:

```
@(#)PROGRAM:YamahaNetworkMIDI  PROJECT:EtherMIDIDriver-2.0.0f4
```

Its C++ RTTI names (visible in `__cstring`/typeinfo) describe the protocol
stack: `YEMDriver`, `YEMDevice`, `YEMRemDev`, `YEMRemDevMgr`, `YEMService`,
`YEMSocket`, `YEMConfig`, `MIDIParser`. The UI strings include
`com.yamaha.ethermidi.%p`, `com.yamaha.NetworkMIDIDriver`, `DeviceInfoList`,
`IPAddr4`, `PortNo`, `RxNo`, `RxDev`, `ModeBitmap`, `MACAddress`, `ListenPort`
and `ConnectTimeout`.

REA's `inspect_macho` was used for the load commands, imports and exports.
Deep disassembly/decompilation providers were not available in this environment,
so the arm64 slice was thinned with `lipo` and read with `llvm-objdump`; the
function boundaries and constants below are from that listing.

## 1. EtherMIDI transport

### 1.1 TCP port and timeouts

The driver's `YEMConfig` constructor writes:

```
mov w8, #0x300c        ; 12300
strh w8, [x0, #0x28]   ; ListenPort
mov w8, #0x1388        ; 5000
str  w8, [x0, #0x2c]   ; ConnectTimeout (ms)
```

at file offsets `0x10514` and `0x1051c` (and the same defaults at `0x10544`,
`0x10dfc`). Yamaha's DME-N/Network driver documentation also states that
DME/M7CL/LS9 traffic uses TCP **12300**.

The driver also creates a listening TCP socket on the configured
`ListenPort` (`CFSocketCreate` with `PF_INET`, `SOCK_STREAM`, `IPPROTO_TCP`,
`SO_REUSEADDR`, bind to `0.0.0.0:ListenPort`). The client path connects to the
device with `CFStreamCreatePairWithSocketToCFHost`.

### 1.2 Device information structure

The prefpane binary contains an Objective-C type encoding:

```
[256{YEMDevInfo="addr"I"port"S"rxdev"C"modebitmap"I"authdata"[6C]"devname"[33c]}]
```

So each configured device is:

| offset | type | meaning |
|---|---|---|
| 0 | `uint32` | IPv4 address |
| 4 | `uint16` | TCP port (12300) |
| 6 | `uint8` | `rxdev` / device number (1 for LS9) |
| 8 | `uint32` | mode bitmap |
| 12 | 6 bytes | `authdata` (the console MAC) |
| 18 | 33 bytes | display name, e.g. `UNIT1` |

The `YEMDevice` constructor copies this structure (see `0x5004`) and stores the
MIDI port index separately at object offset `0x30`. `YEMDevice::connect`
(`0x0b4bc`) copies it to `0x30` and uses:

* `[x20+6]` = `rxdev`
* `[x20+8]` = `modebitmap`
* `[x20+0xc]` = the six auth bytes

### 1.3 Packet framing

All integers are big-endian on the wire. The first 32-bit word is the total
packet length. The 16-byte header is:

| offset | size | meaning |
|---|---|---|
| 0 | 4 | total length, including header |
| 4 | 1 | command |
| 5 | 1 | zero |
| 6 | 1 | MIDI port index (`Port1` = 0) |
| 7 | 1 | device number (`rxdev`, 1 for LS9) |
| 8 | 4 | command-specific |
| 12 | 4 | command-specific |

Maximum packet length is **5000** (`mov w8, #0x1388` at `0x0af84`).

Commands observed in the driver:

| command | direction | meaning |
|---|---|---|
| `0x11` | both | 1-byte short MIDI message |
| `0x12` | both | 2-byte short MIDI message |
| `0x13` | both | 3-byte short MIDI message |
| `0x16` | both | System Exclusive |
| `0x20` | client → console | open / connect request |
| `0x21` | console → client | open acknowledgement |
| `0x23` | client → console | MAC challenge response |
| `0x24` | console → client | challenge accepted |
| `0x30` | both | close session |
| `0x40` | both | reset |

### 1.4 Short MIDI packets

`YEMDevice::buildShortMidi` at `0x06230`:

```
header[0..3] = 16
header[4]    = 0x10 + len       (len = 1..3)
header[6]    = port
header[7]    = rxdev
header[8..10]= MIDI bytes
header[12..15] = 0xFFFFFFFF
```

The receive path (`0x0af10..0x0af38`) reads `header[4]`, subtracts `0x10` to get
the length (1..3) and delivers `header[8..]` directly to the MIDI callback.

### 1.5 System Exclusive packets

Outgoing builder at `0x06340`:

```
header[0..3]  = 20 + n
header[4]     = 0x16
header[6]     = port
header[7]     = rxdev
header[8..11] = n
header[12..15]= 0xFFFFFFFF
header[16..19]= n
payload[0..]  = F0 ... F7          (n bytes)
```

The receive state machine (`0x0ad10`) reads the 16-byte header, computes
`remaining = total_length - 16`, reads that many bytes into a buffer, then
checks `buffer[4] == 0xF0` and `buffer[3 + n] == 0xF7`, where `n` is
`header[8..11]`. In other words, the four bytes at `buffer[0..3]` are the
duplicated SysEx length and the SysEx starts at `buffer[4]`. This matches the
20-byte outgoing "header".

The maximum SysEx length is therefore `5000 - 20 = 4980` bytes.

### 1.6 Open handshake

`YEMDevice::connect` at `0x0b4bc`:

```
header[0..3]  = 16
header[4]     = 0x20
header[6]     = port index (0 for Port1)
header[7]     = rxdev (StageMix opens with 0)
header[8..9]  = 01 00
header[12..15]= modeBitmap | 0x20000000
```

Then it sends 16 bytes and reads a 16-byte reply. It requires `reply[4] ==
0x21`. The LS9 acknowledges a mode bitmap with bit 0 set and replies `0x22`
when the bitmap is 0. StageMix's `AuthorizationRequestPacket` initialises the
word to `0x20000003` (bit 29 plus mode bits 0 and 1). The library keeps the
mode portion as `3` and `EtherMidiPacket.openRequest` ORs `0x20000000`, so the
wire value is also `0x20000003`; documenting only "3" would understate the
frame. StageMix's
`PortStateMachine` reads `reply[6]` and `reply[7]` and uses them as the
session port/rx for the auth request and every later packet. The library does
the same. It stores the big-endian 32-bit value from `reply[12..15]` as the
capability word. If bit 31 is set, it performs the MAC challenge:

```
seedWord = (reply[10] << 8) | reply[11]
crc      = YemAuth.checksum(seedWord, authdata)
header[0..3]  = 16
header[4]     = 0x23
header[6]     = session port (reply[6])
header[7]     = session rx   (reply[7])
header[8..9]  = crc, big-endian
header[12..15]= 0
```

and then requires the next reply to be `0x24` (or another `0x21` in the
driver's code). The driver passes a pointer to `reply[10]`; the CRC routine at
`0xa8dc` reads **two** seed bytes from that pointer.

### 1.7 MAC challenge CRC

`0xa8dc` (arm64 `YamahaNetworkMIDI.plugin`) is a standard MSB-first CRC-32
with polynomial `0x04C11DB7`. It initialises from the high seed byte:

```
crc = table[(~seedWord >>> 8) & 0xFF] ^ 0xFFFFFF00
```

then feeds the low seed byte and every following byte with the same update:

```
idx  = ((crc >>> 24) ^ byte) & 0xFF
last = table[idx]
crc  = last ^ (crc << 8)
```

The bytes fed after the low seed byte are:

```
authdata[0..5]                 (6 bytes, the MAC)
"COPYRIGHT (C) YAMAHA Corp."   (ASCII, 26 bytes)
```

and the 16-bit result is folded as:

```
low  = (last & 0xFF) << 8
high = table[(crc >>> 24) & 0xFF] & 0xFFFF
return (high ^ low) & 0xFFFF
```

This is implemented in `transport/YemAuth.java`.

The IPA's own routine (`FUN_1003e05f0`) initialises with `0xFFFFFFFF`,
feeds the high/low seed and the same six MAC bytes, then the 26 copyright
bytes plus a NUL terminator, and folds the result with `& 0xFFFF`. The
Network-MIDI driver's folded variant above reads one byte fewer and folds
with `last`/`table`; the two are algebraically identical, so both return the
same 16-bit value for every input (for example seed `0x4299` and MAC
`00:1A:2B:3C:4D:5E` give `0xF31B`). Do not "correct" `YemAuth` toward a
literal re-implementation of the IPA byte sequence: that would compute the
same checksum by a longer route.

### 1.8 Close and reset

`YEMDevice::disconnect` at `0x0b738` sends a 16-byte `0x30` packet with
`header[6]=port`, `header[7]=rxdev`, `header[8..11]=0`, `header[12..15]=
0xFFFFFFFF`, then sleeps 10 ms and closes the socket.

`0x0bcc0` builds a `0x40` reset packet with the same fields and
`header[12..15]=0xFFFFFFFF`.

### 1.9 Receive loop

The receive state machine (`0x0ae10`) runs a small state machine:

* state 0: read 16-byte header.
* command `0x16`: state 1; read `remaining = total_length - 16` bytes;
  deliver a SysEx if `buffer[4] == F0` and `buffer[3+n] == F7`.
* commands `0x11..0x13`: deliver 1..3 bytes from `header[8..]`.
* command `0x20`: reply with `0x21`, copying the request and masking the
  capability word with `0x03000020`.
* commands `0x30`/`0x40`: session close/reset, no application response.

### 1.10 Reverse reply connection

The console does not send parameter-change replies, bulk-dump packets or
meter frames on the outbound session socket. After the session is open, it
connects **back** to the client's TCP port **12300**. Parameter-change and
bulk replies use one EtherMIDI packet per connection: the client must close
that reverse connection after reading the packet, and the console opens a
fresh one for the next packet. LEVEL METER responses (SysEx category `0x21`)
reuse one connection for many frames; the client keeps reading that connection
until the console closes it or it has been idle for `meterIdleTimeoutMs`
(1500 ms by default), then closes it. Any non-meter packet on a meter
connection is handled and closes the connection immediately. The Network-MIDI
driver listens on 12300 for these connections, and so does the library
(`EtherMidiTransport.reverseListen`, enabled by default). Port 12300 therefore
has to be free before connecting; another LS9 client holding it will prevent
replies.

Firmware 1.35 makes the one-packet rule mandatory for non-meter replies: if
the client leaves a reply connection open after the packet, a multi-packet
bulk dump stalls after a few packets and the console can halt with
`enet_ComCmd.c` on its LCD. Closing each connection immediately makes a 17 KB
scene block complete in well under a second. Meter frames are the documented
exception and reuse their connection.

**Session liveness watchdog.** StageMix declares the session dead after 5 s
without any received frame (`ModelController::TickleWatchdog`). The library
implements the same idle watchdog in `EtherMidiTransport`
(`idleTimeoutMs`, default 5000, 0 disables). On expiry it marks the session
not live, closes the socket so the reader unblocks, and fires the close
callback once; the app's JS reconnect loop then rebuilds the session. The
watchdog sends no traffic of its own.

**Do not send `0x50` liveness polls.** The console does not answer them and
closes the EtherMIDI session instead (measured: parameter reads work, then one
`0x50` leaves the socket closed). Use a parameter read, e.g. element `0x0157`,
as a health check and keep the transport keepalive at 0 on hardware.

Text fields (input/mix/matrix names and effect titles) are stored as plain
ASCII bytes in the bulk image, even though the same addresses use 7-bit
packed groups on PARAMETER CHANGE. `Ls9BulkEntry.text` reads the raw bytes;
using `unpackName4` on the bulk value produces garbage.

### 1.11 Console-side implementation (firmware 1.350)

The console implementation was mapped statically from `LS9P1_35.PGM`. The
transport is a two-stage session: the wire commands observed from the driver
(§1.3) are a subset of what the console accepts.

**Command table** (decoder at image `0x0C09CE44`, `packet[4]` → format id):

| code | fmt | direction | role |
|---|---|---|---|
| `0x11` `0x12` `0x13` | 8 9 10 | both | 1/2/3-byte short MIDI |
| `0x16` | 11 | both | SysEx |
| `0x20` | 1 | client → console | open request |
| `0x21` | 2 | console → client | open acknowledgement |
| `0x22` | 3 | console → client | **open error** |
| `0x23` | 4 | client → console | attach / MAC challenge |
| `0x24` | 5 | console → client | attach accepted |
| `0x25` | 6 | console → client | **attach rejected** |
| `0x30` | 7 | both | close session |
| `0x40` | 12 | both | reset / NOP |
| `0x50`–`0x53` | 13–16 | both | **live/keepalive group** |

Codes `0x22`, `0x25` and `0x50`–`0x53` are not used by the Network-MIDI
driver but are implemented by the console; `0x22` is the reply when the mode
bitmap in `0x20` has bit 0 clear (§1.6).

**Live group.** The console's active-init state machine has two stages, visible
in its own log strings:

```
ePort:ACTIVE_INIT_OK(OPEN)     ePort:ACTIVE_INIT_FAIL(OPEN)
ePort:ACTIVE_INIT_OK(LIVE)     ePort:ACTIVE_INIT_FAIL(LIVE)
```

`0x50` is a liveness poll, `0x51` (`PROT_RTNLIVE`) its success reply and
`0x52` (`PROT_ERRLIVE`) its failure reply; `0x53` is an accepted fourth code
with no distinct name. Live frames carry no MIDI payload, are answered from
per-port state and are not queued to the MIDI path. They exist to confirm that
a port can carry traffic after `OPEN`, to keep an idle session alive, and to
revalidate after timeouts or an IP-conflict network restart. The console also
runs live polls on connections it initiates (the reverse path, §1.10), so a
client that ignores `0x50` can have its port marked not-live. The library
always answers `0x50` with `0x51` and optionally polls when idle
(`keepaliveIntervalMs`).

**Ports and sizing.** The console port descriptor carries two ports,
**12300** (`0x300C`) and **12301** (`0x300D`), plus a receive bound of **5688**
(`0x1638`); 12300 remains the session port the driver and this library use.
Frame maximum is 5000 bytes and maximum SysEx is 4980, matching §1.3.

**Batch/flow control.** The console segments logical transfers across frames
using an internal `NEXT`/`FIN` scheme, with two receive priority classes
(`GROUP` for console/zone traffic, `PC` for controller traffic) and separate
size accounting for device-group and MIDI data. The LS9 parameter and bulk
protocols already split large blocks into multiple SysEx packets (each far
below 4980 bytes), so a client does not need to drive EtherMIDI-level
segmentation in practice.

**Other console services.** Zone/cascade, virtual COM, DHCP/auto-IP and
duplicate-IP recovery are console-side services; they do not change the session
protocol above. See `docs/FIRMWARE-PARITY.md` for the feature-by-feature
comparison with this library.

## 2. LS9 System Exclusive protocol

The LS9 MIDI implementation is published in the LS9 Owner's Manual, appendix
"MIDI Data Format" (pages 260–267 of the PDF) and in the separate
`ParamChangeList_LS9.xls`. The library uses the standard current-data parameter
format:

```
F0 43 1n 3E 12
   01                       data category: current scene/setup
   ee ee                    element number
   ii ii                    index number
   cc cc                    channel number
   dd dd dd dd dd           value (five 7-bit bytes, big-endian)
F7
```

`n` is the device number (0 = MIDI channel 1). A PARAMETER REQUEST is identical
but uses sub-status `3n` and has no value bytes.

The element, index and channel fields are the two bytes as printed in
`ParamChangeList_LS9.xls`. `ParameterAddress.of(...)` takes that **printed-pair**
form: `0x015E` for the input-channel cue (`01 5E`, element 222) and `0x0208`
for the out-port attenuator (`02 08`, element 264). A printed pair keeps bit 7
clear; its wire bytes are the base-128 encoding of the numeric field, so for
any field below `0x4000` the two forms describe the same bytes. A caller with a
plain numeric field uses `ParameterAddress.ofNumeric(...)`: numeric 512 is
printed `0x0400` and sent as `04 00`, while passing plain `512` to
`ParameterAddress.of` would send `02 00` and be read by the console as 256.
`ParameterAddress` rejects a raw field whose bit 7 is set instead of silently
mis-encoding it. The one exception is StageMix's all-channels sentinel
`0x3FFF`, which is serialised as base-128 `7F 7F`;
`ParameterAddress.ALL_CHANNELS` carries that value, `ofNumeric` maps it through
unchanged and `decodeAddressPart` also maps `7F 7F` to it. A printed pair such
as `3F 7F` is not a broadcast.

The scene title and flag follow the same convention as LS9 Editor's scene
descriptor: element `02 4B` (`0x024B`) for the four title words and `02 4D`
(`0x024D`) for the header flag. The earlier `03 13` value came from treating
StageMix's internal key id as a dense element number; it never appears in
StageMix's descriptor table.

An inbound channel field of `7F 7F` is an all-channels broadcast. `Ls9Console`
fans it out to every channel the published parameter definition declares
(`max_ch`), so listeners and the last-value cache always see per-address
events. If the element has no published definition the broadcast address is
delivered unchanged rather than dropped.

Example (from Yamaha's documentation and user reports): INPUT 56 fader to 0 dB:

```
F0 43 10 3E 12 01 00 33 00 00 00 37 00 00 00 06 37 F7
```

`00 33` = `kInputFader`, index `00 00` = `kFader`, channel `00 37` = 55
(INPUT 56), value `00 00 00 06 37` = 823.

Function calls use data category `00`:

```
F0 43 1n 3E 12 00
   "LibRcl__"               function name, 8 ASCII bytes
   "SCENE___"               module name, 8 ASCII bytes
   00 0C                    number (scene 12)
   04 00                    channel (512 for the scene library)
F7
```

The 512 channel value is confirmed by Yamaha's own AMX LS9 module, which sends
`LibRcl__SCENE___` followed by `04 00`.

Scene/library functions from the manual:

| function | meaning |
|---|---|
| `LibStr__` | store |
| `LibRcl__` | recall |
| `LibUnStr` | unknown-factor store |
| `LibUnRcl` | unknown-factor recall |
| `LibStrUd` | store undo (scene only) |
| `LibRclUd` | recall undo (scene only) |
| `LibAtrbt` | library attribute/title |
| `LibCpy__` / `LibPst__` / `LibClr__` / `LibCut__` / `LibIns__` / `LibEdtUd` | library edit |
| `LibExist` | exist-library range |
| `LibRdMax` | highest memory number of a module (no probing) |
| `ColUnStr` | collection store |
| `ModFxTrg` | module/effect trigger |
| `ChlPirCp` (function) / `PAIRONCP` / `PAIRONRS` / `PAIROFF_` (modules) | channel pair operations |

For `LibAtrbt`, the payload is:

```
number (14-bit)
element (printed hi/lo pair, as above)
index (printed hi/lo pair)
channel (printed hi/lo pair)
value (five 7-bit bytes)
```

`LibRdMax` takes `module + requested number (14-bit)` and answers with the
module's highest entry as one 14-bit field; it does not echo the requested
number. The older note "function table entry 14 is `LibRdMax`" is wrong for
this image: row 14 of the table at `0x0C4DF99C` is `ChlPirCp`. The request
dispatcher at `0x0C16271C` accepts ids `0x0C`/`0x1E`/`0x20` for
`LibAtrbt`/`LibExist`/`LibRdMax`, and the `LibRdMax` row is `0x20` with handler
`0x0C1643BA`. The wire function name is what matters.

A `LibAtrbt` request uses sub-status `3n` and carries only number, element,
index and channel. `LibExist` requests use sub-status `3n` with module and
requested number; the reply payload is:

```
status (0 = invalid, 1 = valid)
requested number (14-bit)
top number (14-bit)
end number (14-bit)
```

### 2.1 Bulk dump

Request format, confirmed by a real LS9 example (scene 45):

```
F0 43 20 3E 12 "SCENE___" 00 2D F7
```

Data packet:

```
F0 43 0n 3E  cc cc  12  "SCENE___"  dd dd  ll ii  <encoded data>  ee  F7
```

* `cc cc` = byte count, placed **before** the model ID.
* The count covers the model byte, module name, number, packet bytes and
  encoded data (`13 + encoded length`).
* `ll` = zero-based index of the last packet in the block.
* `ii` = zero-based index of this packet. A single-packet block uses `00 00`.
* `ee` = `(-sum(bytes from the model byte through the last data byte)) & 0x7F`.

The packet bytes are at offsets 17 and 18 and encoded data starts at offset 19.
StageMix's `BulkDatStore::Configure` table (0x10048dc08) sets exactly these
offsets for LS9 desk types 2..4, along with count offset 4, block-number offset
15 and checksum start 6. `HandleBulkDumpPacket` (0x1003c8590) rejects packets
that are not sequential, appends each chunk to `m_TempBulkData`, and only pads
and 7-bit-decodes after `ii == ll`. `BulkDumpAssembler` implements the same
reassembly (and tolerates out-of-order packets).
* Encoded data converts seven 8-bit words to eight 7-bit words:

```
b[0] = 0;
for i in 0..6:
    if d[i] & 0x80: b[0] |= 1 << (6 - i)
    b[i+1] = d[i] & 0x7F
```

The inverse shifts `b[0]` left each iteration and tests bit 7. A final partial
group of k raw bytes is encoded as 1+k bytes.

The StageMix binary pads the encoded buffer to a multiple of eight bytes before
decoding and asserts that the result is a multiple of seven bytes
(`BulkDatStore.cpp` lines 217 and 250). Real console blocks therefore use
complete eight-byte groups; `BulkDumpCodec` also accepts a final partial group
so short synthetic blocks round-trip losslessly.

`BulkDumpCodec` implements this and round-trips all lengths 0..100 in the test
suite. Scene number 512 is current data; 768 is current data with recall safe.

#### Bulk module table

StageMix `GetBulkDataTypeFromSysex` (0x1003c80ac) indexes a table of ten module
names by desk type. The LS9 rows (desk types 2..4, table at 0x100649668) are:

```
SCENE___   MIXERSET   INCHNNL_   OUTCHNNL   OUTCHNNL
OUTCHNNL   GEQ_____   GEQ_____   EFFECT__   OUT_PORT
```

`OUTCHNNL` is repeated because the three output-channel library classes share
the same payload layout. LS9 Editor also uses `INEQ____`, `OUTEQ___` and
`DYNA____` for its own library windows; those names are kept in
`BulkDumpCodec` but are not part of the StageMix bulk type table.
`BulkDumpParser.typeOf` exposes the table classification.

#### LS9 scene image header

`SceneBulkHandlerBase::DecodeCurSceneData<TLS9_CurSceneBulkDump*>`
(0x1003a3b24) reads the decoded image directly. The scene header occupies:

| Offset | Size | Meaning | Parameter address |
|---|---|---|---|
| `0x00` | 16 | scene title, four four-character words | element `0x024B`, indices 0..3 |
| `0x10` | 2 | version | element `0x024C`, index 0 |
| `0x12` | 1 | header flag | element `0x024D`, index 0 |
| `0x38` | 32 | comment, eight four-character words | element `0x0001`, indices 0..7 |
| `0x58` | 6 | year, month, day, hour, minute, second | element `0x0002`, channels 0..5 |

The title/version/flag elements are the ones LS9 Editor's scene descriptor
publishes (`TITLE_ELEMENT = 331`, `VERSION_ELEMENT = 332`,
`FLAG_ELEMENT = 333` in dense form, encoded as `0x024B`/`0x024C`/`0x024D`),
and StageMix's incoming element table indexes `0x24B` and `0x24D`. The earlier
`0x0193`/`0x0195` labels were StageMix's internal key ids, not console
addresses; §1.13 records the measurement that was taken at those wrong
elements.

The byte at `0x12` is `0` in every stored scene image and in the current-data
image on firmware 1.35, so it is not a live current-scene number. The
`0x024D` parameter request measurement recorded in the previous version of
this document was taken at the wrong address (`0x0195`), so the "constant 1"
result says nothing about the real flag element and must not be treated as
evidence either way. **Acceptance of `0x024B`/`0x024D` writes and reads on
hardware is still unverified.** Until it is measured, treat the bulk header as
authoritative for title/comment/timestamp. There is no published live
current-scene number: `0x0157/0` is
`kSetupDIOCascadeIO/kDIOCascadeInOn`, an on/off bit (measured: reads 1 after
recalling scene 2 and scene 123). Track the number of a recall the client
started itself.

The title is the 16-character scene name; the comment is the longer text shown
in LS9 Editor. Both are four-character words, matching the `kComment1..8`
parameter layout. LS9 Editor's embedded `_SceneDefault` image has the same
layout: `"Initial Data    "` at 0x00, `"Initial Setting Data"` at 0x38 and a
six-byte timestamp (`06 08 00 00 00 00`, i.e. 2006-09-01) at 0x58.

Month and day are zero-based, matching `ParamChangeList_LS9.xls`
(`ch0-5: 2000-2255, 0-11, 0-30, 0-23, 0-59, 0-59`). `BulkScene` exposes
these fields and `Ls9SceneInfo.fromBulk` converts them to the existing scene
metadata record.

#### Bulk image layouts

Every scene, library and current-data block carries the raw memory image of
one entry. The layout is not published, but LS9 Editor reconstructs it from
four private descriptor tables in its x86-64 binary:

| Symbol | Address | Contents |
|---|---|---|
| `_gElementDesc` | `0x1003ed380` | element descriptors; payload entries are `(group << 16) | parameter index` |
| `_gParamDesc` | `0x1003f7c90` | 20-byte parameter records: min, max, default, kind at `+0x0C`, flags at `+0x11` |
| `_gLibraryDesc` | `0x1003f4a70` | 11 library records, each with 1..5 variants |
| `_gCollectionDesc` | `0x1003df820` | 39 current-data area records |
| version table | `0x100797080` | collection index → version → layout pointer |

The walk is `CCollectionBase::calcDataSize` (0x1000ad2d0) and
`CCollectionBase::getIndParamOffset` (0x1000b0aa0). A collection entry is
12 bytes:

| Offset | Field |
|---|---|
| `+0` | number of channels / repetitions |
| `+2` | element descriptor index |
| `+4` | last index |
| `+6` | first index |
| `+8` | flags |

For each index in `first..last`, the parameter kind comes from
`_gParamDesc[element.payload[index] & 0xFFFF]`: kind `0` is bit-packed (LSB
first), `1`/`0x81` are u8/s8, `2`/`0x82` are big-endian u16/s16, and
`4`/`0x84` are big-endian u32/s32. Each kind advances the offset by its width
times the repetition count, with 2/4-byte alignment.

`tools/generate_bulk_layouts.py` runs that walk against the LS9 Editor binary
and writes `src/main/resources/io/github/leocb/ls9/ls9-bulk-layouts.csv`.
`Ls9BulkLayout` loads the resource and `Ls9BulkEntry` performs the decode.

Element numbers are converted from LS9 Editor's dense element indexes to the
published wire numbers with:

```
wire = ((dense >> 7) << 8) | (dense & 0x7F)
```

This is the inverse of the editor's element encoding and matches Yamaha's
parameter list: dense 128 = `kEffect` = `0x0100`, dense 163 = `kAD824` =
`0x0123`, dense 256 = `kSetupPGMChangeTable` = `0x0200`. The resource therefore
keys values by the same `ParameterAddress` element numbers as
`ParamChangeList_LS9.xls`.

Library numbers follow `_gLibraryDesc` and `CLibraryBase`:

| Number | Area | Modules | Variants |
|---|---|---|---|
| 0 | scene | `SCENE___` | 1 |
| 1 | input patch | editor file only | 1 |
| 2 | output patch | editor file only | 1 |
| 3 | input channel | `INCHNNL_` | 1 |
| 4 | output channel | `OUTCHNNL` | 3 (mix / matrix / stereo) |
| 5 | input EQ | `INEQ____` | 1 |
| 6 | output EQ | `OUTEQ___` | 3 (mix / matrix / stereo) |
| 7 | dynamics | `DYNA____` | 5 |
| 8 | GEQ/PEQ | `GEQ_____` | 2 |
| 9 | effect | `EFFECT__` | 1 |
| 10 | head amp | editor file only | 1 |

The output-channel and dynamics modules are one module name with several
layouts; the variant byte selects the layout. Collection numbers 0..38 map to
the current-data areas: 0 Setup, 1 UserDefine, 2 MIDI Remote, 3 Fader Mode,
4 Program Change, 5 Control Change, 6 TC Event, 7 Input EQ, 8 Mix EQ, ...,
16 GEQ, ..., 22 Mixer Setting (408 bytes), 23 Out Port (428 bytes),
24 Monitor, 25 MIDI Setting, 28 Library Number, ..., matching
`findLibInfo`/`findLibInfoForCurrentData` (0x100088cc0/0x100088d80).

A library entry has this header (there is no comment or timestamp; those live
in the editor's separate library metadata):

| Offset | Size | Meaning | Read by |
|---|---|---|---|
| `0x00` | 16 | title, four four-character words | `getTitleCore` |
| `0x10` | 2 | version, big-endian | `getVersionFromBuffer` (0x1000b1330) |
| `0x12` | 1 | flag | collection entry for element 333 |
| `0x13` | 1 | variant, 0..4 | `getVariantFromBuffer` (0x1000b1320) |
| `0x14` | 4 | reserved value | collection entry for element 334 |
| `0x18` | 4 | reserved value | collection entry for element 334 |
| `0x1C` | ... | layout fields | `calcDataSize` walk |
| end-4 | 4 | checksum, little-endian | `getCheckSum` (0x1000cfd40) |

The checksum is `mem_CalcCheckSumLong` (0x1000d73a0): sum every 32-bit word
except the last, byte-swapping each one, then complement and byte-swap.
`Ls9BulkEntry.checksumValid()` implements this and is exercised by the
self-test for scene, library and setup images.

The scene layout generated from the descriptors reproduces the offsets used by
StageMix's `DecodeCurSceneData<TLS9_CurSceneBulkDump*>`: link bytes at 0x146,
link values at 0x16c, link switches at 0x204, mute master at 0x268, mix bus
types at 0x269, input switches at 0x334, input phase at 0x33d, GEQ bands at
0x3535 and effect parameters at 0x3918. This cross-check is why the descriptor
model, not StageMix's internal element numbering, is authoritative for
`ParameterAddress` values. For example StageMix writes the scene effect to its
internal element `0x88`, while the published address is `0x100`; StageMix's
three output-port attenuator ranges (`0x134`, `0x135`, `0x137`) are really
channels 0..65 of the single published element `0x208`.

`BulkModel` still selects LS9-16 or LS9-32 channel counts for callers that use
the model; the descriptor walk itself is model-independent because the layout
is the console image layout.

### 2.1.1 Firmware verification of the bulk packet coding

The console side (`midi_blk.cpp`, image `0x0C15…`) was compared instruction by
instruction with `BulkDumpCodec`:

| Element | Firmware | Library | Result |
|---|---|---|---|
| Start / manufacturer | `F0 43` | `0xF0`, `0x43` | match |
| Sub-command | `0x00|device` (data), `0x20|device` (request), device nibble checked | `SUB_DATA`, `SUB_REQUEST`, `device & 0x0F` | match |
| Group | `0x3E` | `GROUP_ID` | match |
| Model byte | at offset 6, compared with a runtime model (`0x12` for LS9) | `MODEL_ID` at offset 6 | match |
| Byte count | 14-bit at offsets 4–5, `(b4 << 7) | b5` | same | match |
| Length relation | `count + 8 == total` | `sysex.length == 8 + byteCount` | match |
| Module name | 8 bytes at offsets 7–14 | same | match |
| Checksum | sum of bytes `[6, 6+count)`, store `(-sum) & 0x7F` at `6+count` | same | **byte-exact** |
| 8→7 packing | flag byte, mask starts `0x40` and shifts right per byte, data `& 0x7F`, groups of 7 | `1 << (6-i)` | **byte-exact** |
| 7→8 unpacking | flag shifted left before each byte, test bit 7, groups of 8 → 7, partial group `n-1` | `((flags << (i+1)) & 0x80)` | **byte-exact** |
| Partial group | remaining < 7 / < 8 handled separately, flags still start at `0x40` | same | match |
| Request frame | `F0 43 2n 3E 12 "MODULE" nn nn F7` (no count) | `request()` | match |

The four remaining data-header bytes (offsets 15–18) are now verified on the
build side and on the parser hand-off, not inferred:

* `fcn.0c158980` builds a data packet by calling the header builder
  (`0x0C15801A`, which ends after the 8-byte module at offset 14), then
  encodes the block number with `fcn.0c158002` (two bytes: `n >> 7` and
  `n & 0x7F`, returning a pointer past them), then writes
  `mov.w 0x0C(ctx)` as **one byte** (last-packet) and `mov.w 0x0E(ctx)` as the
  next **one byte** (packet index). That fixes number at 15–16, last at 17,
  index at 18, data at 19.
* `fcn.0c1590fe` (data parser) starts at the model byte (offset 6), skips it,
  copies the 8-byte module from offset 7, then hands the block handler a
  pointer to **offset 15** with length `count - 9` — exactly the four tail
  header bytes plus the encoded payload.
* `fcn.0c159232` (request parser) checks the model at offset 4, copies the
  module from offset 5, and reads the block number as `(b13 << 7) | b14`,
  matching `request()` byte for byte.

The receive state machine also enforces sequencing: it increments a counter and
compares it with the "last" value (`0x0C159446`–`0x0C159452`), rejecting
out-of-order packets, which is the same contract `parsePacket` /
`BulkDumpAssembler` implement.

Conclusion: the LS9 bulk packet coding in this library is equivalent to the
console implementation for framing, header positions, checksum, packing and
sequencing.

#### Restore has no acknowledgement — verify by read-back

The console **never acknowledges a received bulk block**. The `0x0n` receive
path validates the length, 14-bit count, checksum and module name, abandons an
out-of-order block and posts an internal event; it sends no reply at all.
Sending a block is therefore not evidence that it landed.

`Ls9Console.sendBulkDumpVerified` sends one block, re-requests the same
module/number and compares the logical image (length and bytes, hence the
checksum). `Ls9Sync.upload` does this for every block in setup → scenes →
libraries → current-data-last order with a short inter-block pause, and stops
on the first timeout or mismatch with a typed `Ls9BlockException` that names
the module and number. `Ls9Session.backupImport` uses the same verified path;
it never reports "Restore complete" before every block has verified. A setup
module that legitimately does not answer is a failed/unverified block, not a
silent success.

Current data last remains a client ordering convention, not a firmware rule:
the console applies packets to their module store in arrival order, but the app
keeps it last so the live mix reflects the restored scene.

### 2.2 Level meters

Request (sub-status `3n`, data category `21`):

```
F0 43 3n 3E 12 21  UL LU LL  countH countL  F7
```

Response:

```
F0 43 1n 3E 12 21  UL LU LL  data...  F7
```

`UL` selects the group, `LU` selects the measurement point, `LL` is the
first channel. The console validates the request against its own group table
(firmware 1.350, `0x0C4DFF34`) and **silently drops** anything invalid; there
is no error reply. `MeterCodec` therefore rejects an unknown group, a point
outside `npt`, a first channel outside `nch` and a zero count before sending,
and clamps a count larger than the remaining channels.

| UL | group | channels `nch` | points `npt` | valid `LU` |
|---:|---|---:|---:|---|
| `0x00` | input | 72 | 9 | 0..8, `0x7F` |
| `0x01` | mix | 16 | 6 | 0..5, `0x7F` |
| `0x02` | matrix | 8 | 6 | 0..5, `0x7F` |
| `0x03` | stereo | 3 | 6 | 0..5, `0x7F` |
| `0x04` | monitor | 3 | 1 | 0 only |
| `0x05` | cue | 2 | 1 | 0 only |
| `0x06` | oscillator | 2 | 1 | 0 only |
| `0x07` | talkback | 1 | 1 | 0 only |
| `0x08` | HA in | 72 | 1 | 0 only |
| `0x09` | MS / ST in | 72 | 1 | 0 only |
| `0x0A` | unproven | 2 | 16 | 0..15 |
| `0x0B` | unproven | 2 | 16 | 0..15 |
| `0x0C` | unproven | 1 | 16 | 0..15 |
| `0x0D` | unproven | 2 | 1 | 0 only |
| `0x0E` | rack | 8 | 4 | 0..3, `0x7F` |
| `0x0F` | effect gain reduction | 4 | 16 | 0..15, `0x7F` |
| `0x10` | summary tail of `0x7E` | 1 | 5 | 0..4 |
| `0x7E` | all categories (streaming on network) | – | – | 0 |
| `0x7F` | stop **every** subscription | – | – | – |

Semantics measured against an LS9-32 and checked against firmware 1.350:

* Each group streams ten frames a second (100 ms apart), regardless of the
  requested channel count. A subscription stops after **ten seconds** without
  a re-submission; at 10 frames/s that looks like a 100-frame cap, but it is an
  idle timeout, not a frame counter (`now - last_request >= 10000 ms` at
  `0x0C166F5E`). Re-sending the same request only refreshes its timestamp.
  StageMix does this with `ModelController::MeterRqTimer` (a repeating 8 s
  timer); renew the request within ten seconds.
* **`UL = 0x7F` stops all meter transmission for the session**, not one group.
  There is no per-group stop.
* **`UL = 0x7E` selects every group below `0x10`, every point and every
  channel, followed by five summary meters** (1145 value bytes on an LS9).
  Each frame carries the whole snapshot. On the network path this is a normal
  streaming subscription, renewed every 8 s by StageMix's `MeterRqTimer`; the
  firmware's `if (param_3 == 0 && UL == 0x7E) active = 0` one-shot gate in
  `FUN_0C166E3C` applies only to port selector 0, while Ethernet sends use
  port selector 4 (`FUN_0C11209E(4)` -> handle 5 -> `enet` transmit path).
  `MeterCodec.allCategories()` / `Ls9Console.requestAllMeters()` expose it;
  `MeterCodec.parseAllCategories` expands each frame into per-group,
  per-point frames. StageMix's LS9 main-page meters and this Android app use
  this single subscription for every meter screen.
* Meter frames arrive on a reused reverse connection, so one TCP connection
  can carry many frames. The console still shares one output cadence across
  the active groups.
* Rack and effect meters are included in `0x7E` with all points:
  `0x0E` = 8 slots x 4 points, `0x0F` = 4 slots x 16 points. For an explicit
  per-group subscription, `LU = 0x7F` returns every point in a single frame.
  The old per-point `0x0E` requests and the count-12 `0x0F` request were legal
  but wasteful; the latter only ever saw point 0. The LS9 ignores the `0x13`,
  `0x16`, `0x17`, `0x18` and `0x1D` categories present in the shared StageMix
  build because they are absent from the firmware table.
* StageMix displays channel meter values raw: `UISMChannel::setMeterPosL/R`
  passes the received byte to `UIDualImageMeter2::setVal_L/R`, which redraws
  immediately with no local attack, hold or fall; the console's frame already
  contains the meter ballistics. The peak LED is `raw == 0x7F` switched
  immediately (`UILED::setLedState:`), and there is no peak-hold line (the
  `VUPeakView`/`VUPeakHoldView` classes belong to the RTA meter).
* Point numbers form one index space per group and are validated only against
  `npt`; the firmware contains no point-name table. A point number from one
  group must not be copied onto another group. The app keeps its input and
  output point maps in one place (`METER_POINTS` in `app.js`).

### 2.3 MIDI channel messages and MMC

Program Change uses `Cn pp`; Control Change uses `Bn cc vv`; NRPN uses
CC 99/98 for the number and 6/38 for the value. MMC is
`F0 7F dd 06 cmd F7` with stop `01`, play `02`, deferred play `03`, record
strobe `06`, pause `09`. `Ls9MidiControl` implements these.

## 3. Parameter map and value conventions

### 3.1 Signed parameter values

PARAMETER CHANGE values are 7-bit groups decoded as unsigned, but parameters
whose published minimum is negative (EQ gain `-180..180`, attenuator
`-96..0`, pan `-63..63`, ...) carry 35-bit two's complement. `Ls9Console`
checks the registry minimum and subtracts `2^35` when bit 34 is set, so
`lastValue`, `get` and listener events expose the signed number.

`ParamChangeList_LS9.xls` contains 1,033 parameter-change rows. The build
script `tools/generate_resources.py` converts them to
`src/main/resources/io/github/leocb/ls9/ls9-parameters.csv`. It also extracts:

* `fader-table.csv` — the 1,024-entry fader curve from `PRM TABLE #03`
* `value-tables.csv` — 5,625 value/display pairs from all PRM TABLEs
* `meter-table.csv` — the 128-step meter-to-dB table

`tools/generate_java_parameters.py` turns the parameter CSV into
`Ls9Parameters.java`, with one nested class per element and one `ParameterSpec`
per row. `Ls9ValueTableRegistry` exposes the display tables, and
`Ls9Parameter` binds a spec to a console and channel.

Channel tables used by the high-level API:

| table | range | meaning |
|---|---|---|
| `#01` | 0..63 / 64..71 | INPUT 1..64 / ST IN 1L..4R |
| `#02` | 0..15 | MIX 1..16 |
| `#03` | 0..7 | MATRIX 1..8 |
| `#04` | 0..2 | STEREO L, STEREO R, MONO(C) |
| `#07` | 0..7 | DCA 1..8 |

Useful elements:

| element | index | meaning |
|---|---|---|
| `0x0031` | 0 | input ON |
| `0x0032` | 1 | input pan |
| `0x0033` | 0 | input fader |
| `0x0034` | 1 | input attenuator |
| `0x003F` | 0..7 | input mute group |
| `0x0041` | 0 | input to STEREO |
| `0x0042` | 0 | input to MONO |
| `0x0043` | 3 + 3*(mix-1) + field | input to MIX (on / pre-post / level) |
| `0x0044` | (mix-1)/2 | input to MIX pan (pair) |
| `0x0114` | 0/1 | input name, 4 chars each |
| `0x004C` / `0x004D` / `0x004E` / `0x004F` | 0/0/0/1 | MIX on / balance / fader / attenuator |
| `0x005D` / `0x005E` / `0x005F` | 0/0/0 | MATRIX on / balance / fader |
| `0x006B` / `0x006C` / `0x006D` / `0x006E` | 0/0/0/1 | STEREO on / balance / fader / attenuator |
| `0x011B` / `0x011C` / `0x011D` | 0/1 | MIX / MATRIX / STEREO names |
| `0x0021` | 0 | mute master (DCA 1..8) |
| `0x0001` | 0..7 | scene comment, 4 chars each |
| `0x024B` | 0..3 | scene title words (scene bulk header) |
| `0x024C` | 0 | scene header version |
| `0x024D` | 0 | scene header flag |
| `0x0124` | 0, channel 0..48 | setup preference bits (channel is the bit number) |
| `0x0163` | 0 | key-in cue, channel = input channel |
| `0x0164` | 0 | effect cue, channel = effect processor |
| `0x0116` / `0x0117` / `0x0119` | 0 / 0..15 / 0 | OMNI / SLOT / 2TR output patch (see §3.6) |

### 3.1 Fader curve

`PRM TABLE #03` maps raw 0..1023 to dB. It is monotonic, with raw 0 =
`-Infinity`, raw 823 = `0.00 dB`, raw 1023 = `+10.00 dB`. The library uses the
exact table, not a formula.

### 3.2 Pan/balance encoding

The spreadsheet lists pan/balance as `-63..63` with display `L63..C..R63`.
The value table (`PRM TABLE #02`) is keyed by those same signed values
(`value-tables.csv` table 2: keys `-63`..`63`), so the wire value is the signed
number encoded exactly like every other negative parameter: 35-bit two's
complement. Centre is `0`, not 64. The high-level `setPan`, `setPanRaw`,
`setBalance`, `setBalanceRaw` and send-pan helpers use the signed value; apps
that prefer a 1..127 UI convert to `raw - 64` at the UI boundary.

### 3.3 Attenuator encoding (inferred)

Attenuator is listed as `-960..240` (0.1 dB units, -96.0..+24.0 dB). The
library transmits `dB*10 + 960` (0..1200), which is the natural 11-bit
non-negative encoding. Again, raw access is available if calibration is
needed.

### 3.4 HA gain (observed mapping)

The spreadsheet lists `kHAGain` min 0, max 72 and the comment
`10 - -62dB, 1dB step`. So raw 10 = 0 dB, raw 72 = -62 dB, raw 0 = +10 dB.
The library maps `raw = 10 - dB`.

### 3.5 Name packing (inferred)

Names are transmitted as two parameters, each holding four 7-bit characters
(`0 - '~~~~'`). The library packs character 0 into bits 27..21, character 1
into 20..14, etc. (MSB-first). If names appear scrambled on hardware, swap the
packing in `Ls9Sysex.packName4`.

### 3.6 Output patch addressing

`kPatchOutOmniOutSrc` (`0x0116`) has one index (0) and 16 channels, one per
OMNI output. `kPatchOutSlotOutSrc` (`0x0117`) has 16 indexes (the output within
a slot) and two channels: channel 0 = SLOT1, channel 1 = SLOT2.
`kPatchOutD2trSrc` (`0x0119`) has one index (0) and two channels (2TR L/R).
The app and the outport screen use this addressing, not a flat 0..49 index.

### 3.7 Effect and non-effect value scales

The published parameter list gives raw min/max, not the meaning of the value.
The library carries the audited mapping in three generated resources:

| resource | content |
|---|---|
| `effect-parameters.csv` | 691 rows = 54 effect types x their StageMix plist parameters; `raw_min`/`raw_max`, step/offset, unit, decimals, table name, enum labels, source and confidence |
| `effect-tables.csv` | 27 lookup tables referenced by those rows, including the 70-value REV-X time table (`raw 69 = 10.30 s`) |
| `parameter-values.csv` | 366 non-effect rows: fader curve, pan/balance, attenuator, HA gain, PEQ/GEQ gain and EQ Q grids, dynamics, sends, out-port/monitor/cue delay, oscillator, monitor, scene fade |

The effect address is always element `0x0100`, index = `pIndex`, channel = rack
(processor number minus 5). `raw_min`/`raw_max` are the *app's corrected*
ranges, cross-checked against the Owner's Manual; `ls9-parameters.csv` remains
authoritative for non-effect base ranges. High-level
`Ls9Parameter`/`Ls9EffectParameter` writes validate by default and throw
`Ls9ValueOutOfRangeException`; `setRawUnchecked` is the explicit bypass, and the
low-level `Ls9Console.set` is unchanged.

Evidence and caveats are in `docs/VALUE-SPECS.md`. In particular, 13 effect
rows (`COMP260/260S/276/276S` ratio, `FREEZE` recording delay and six
`OPEN DECK` levels) have no dumpable IPA binding and no manual section: they are
kept as the app had them with `confidence=unknown`, pending a live
`min/maxParamValue`/`internalToString` trace. No physical LS9 was available for
that trace. `node tools/check_effect_specs.js` compares the committed table with
the app's effective `FX_EFFECT_SPEC` (or its committed fixture) and fails on
drift.

## 4. Resolved behaviour and explicit scope

The transport is fully mapped in §1.11. The items below were the remaining
questions; each now has a deterministic behaviour in the library, and the
remaining limits are explicit scope choices rather than open protocol issues.

1. **Port index.** The driver indexes ports from 0, while its UI calls the
   first port "Port1". `Ls9Console.Builder` defaults to `portIndex = 0`; the
   Android session retries once with `portIndex(1)` when the first open fails
   for a non-protocol reason. Every firmware observed in the IPA/firmware
   analysis accepts port 0, so this is handled rather than left to the user.
2. **`rxdev`.** The manual's "Device Port No. ... should be set to 1 for LS9"
   is the Network-MIDI driver's port number, not the EtherMIDI `header[7]`
   field. StageMix opens an LS9 session with `port=0, rx=0` and adopts
   `reply[6..7]`; the library does the same.
3. **MAC authentication.** The challenge is implemented and typed. A firmware
   that sets capability bit 31 requires the MAC saved in the app; a wrong MAC
   produces `EtherMidiException.isAttachRejected()` and the app shows
   "Authentication failed. Check the console MAC address."
4. **Connection direction.** The library connects outbound to 12300 and listens
   on 12300 for the console's reverse reply connections (one packet each for
   parameter and bulk replies, reused for meter frames). General
   server mode (accepting control from another client) is intentionally out of
   scope.
5. **Bulk-block packing.** Every current-data, scene and library block is
   transferred losslessly, checksummed and 7-bit decoded. `Ls9BulkDecoder`
   expands the complete image through LS9 Editor's descriptor tables, and
   `BulkScene` exposes the scene header (title `0x024B`, comment `0x0001`,
   timestamp `0x0002`, flag byte `0x024D`). There is no remaining
   field-level editing gap for the published parameter surface.
6. **`.yse` files.** Yamaha's proprietary project file format is not
   implemented by design; `Ls9SnapshotIO` provides a portable lossless snapshot
   of the same console data instead.

## 5. Validation performed

* Packet encoders and decoders are unit-tested against the exact byte
  sequences above.
* Bulk-dump encode/parse is round-tripped for every data length 0..100, and a
  real LS9 scene-45 request vector is checked byte-for-byte.
* Multi-packet bulk blocks are split and reassembled, including out-of-order
  packet acceptance, matching StageMix's `HandleBulkDumpPacket` behavior.
* The descriptor walk is validated against the StageMix scene decoder at the
  offsets listed above, and against LS9 Editor's `_SceneDefault` image. The
  generated resource covers 11 library areas (20 variants) and 39 current-data
  areas; every library variant size and every module-to-area mapping is
  checked by the self-test.
* Library, scene and setup payloads are decoded by `Ls9BulkEntry`; synthetic
  images verify bit order, byte/word endianness, published element encoding,
  variant selection, title/version/flag fields and the trailing checksum.
* The StageMix bulk type table and scene-header offsets are checked against the
  decompiled `GetBulkDataTypeFromSysex` and
  `DecodeCurSceneData<TLS9_CurSceneBulkDump*>` routines. The same header offsets
  are verified against the first 0x5E bytes of LS9 Editor's `_SceneDefault`
  image (title `"Initial Data"`, comment `"Initial Setting Data"`, timestamp
  `2006-09-01 00:00:00`).
* Meter request/response and the generated parameter/value-table registries are
  checked.
* A fake LS9 TCP server performs both the unauthenticated and authenticated
  handshakes, receives a fader change, answers a parameter request, serves a
  bulk dump and verifies the exchange (`./test.sh`, 1001 checks).
* The CRC is implemented from the driver's instruction sequence and checked
  against the same routine in the test server; this is self-consistent rather
  than independently validated on hardware.

The next step is a capture from a real LS9. A useful first capture is the
16-byte `0x20` request and the console's `0x21` reply; that resolves the port
index, the mode bitmap and whether the auth challenge is used.

## 6. Official StageMix IPA analysis

The decrypted iPad IPA (`com.yamaha.stagemix-ls9-32_6.0.7_und3fined.ipa`,
arm64 Mach-O, SHA-256
`fae33a6774e32a5443754e57bbd7d36be22158adeaef784e1b63d300695afbd4`)
was inspected statically. Relevant findings for this library:

* The app maps LS9 element/index pairs exactly as in `ParamChangeList_LS9.xls`.
  Scene and library calls use the same `04 00` channel observed in Yamaha's
  AMX example.
* `M7CL_EBEffectsDescription.plist` contains 54 effect definitions with
  `pIndex` values 11..42. These are the absolute indices of
  `kEffectParam1..32` inside element `0x0100`, i.e. `paramIndex = pIndex - 11`.
  For REV-X Hall: Reverb Time 11, Initial Delay 12, High Ratio 13,
  Low Ratio 14, Diffusion 15, Room Size 16, Decay 17, Low Frequency 18,
  HPF 19, LPF 20.
* Effect type (`kEffectType`, index `0x000A`) uses the same numeric indices as
  the plist's effect `index` field (for example 58 = REV-X Hall).
* The binary includes shared StageMix code for DCA, Surround, Recorder,
  Transport and Solo A/B used by other Yamaha consoles. The LS9 parameter
  list has no DCA fader, surround, recorder or transport parameters, and the
  LS9 StageMix manual does not document those screens, so they are out of
  scope for this library.

## 1.13 Parameter-level gaps (firmware 1.35, measured)

These elements are listed in `ParamChangeList_LS9.xls` and answer on the wire,
but not with the documented value. The library works around all of them; a
client should not read them directly.

| element | index | documented | measured |
|---|---|---|---|
| `0x0114` input name | 0 | first 4 chars | always `1` (`\0\0\0\1`) |
| `0x0114` input name | 1 | next 4 chars | **no reply** (times out) |
| `0x0193` scene title | 0..3 | title words | `0` for all four — **measured at the wrong element**, see below |
| `0x0195` scene flag | 0 | header flag | constant `1` — **measured at the wrong element**, see below |

**The scene rows above were measured at `01 13` (`0x0193`) and `01 95`
(`0x0195`), not at the elements StageMix and LS9 Editor actually use.** Those
are `02 4B` (`0x024B`) for the title words and `02 4D` (`0x024D`) for the
header flag (element `02 4C`/`0x024C` is the version). Neither
`ParamChangeList_LS9.xls` nor StageMix produces an `03 13` element, so the old
"no live title" conclusion is not supported by the measurement it cites. The
corrected addresses are now in `Ls9Elements.SCENE_TITLE`/`SCENE_NUMBER` and in
the bulk header mapping. **Whether firmware 1.35 accepts a `LibAtrbt` title
write at `0x024B`, and what `0x024D` answers, still needs one hardware
measurement; no result has been invented here.**

The authoritative source for names, titles and comments is the bulk image
(`0x0114`, `0x011E`..`0x0122` for module names, `0x024B` for the title,
`0x0001` for the comment). `Ls9Console.currentData()` adds a 1.5 s cache
so a batch of name lookups costs one 17 KB transfer, and
`Ls9InputChannel.name()`, `Ls9OutputChannel.name()`,
`Ls9SceneControl.currentTitle()` and `Ls9Library.getSceneTitle()` go through it,
falling back to the parameter words only when the image has nothing.

**There is no live current-scene number in the published parameter list.**
Element `0x0157` index 0 is `kSetupDIOCascadeIO/kDIOCascadeInOn`, a 0/1 bit
(measured as 1 after recalling scenes 2 and 123), and byte `0x12` of the scene
image is 0 in both stored and current images. A client must track the number of
a recall it starts itself; a console-side recall is visible only through the
changed image, not through a number.

Setup bulk blocks (`MIXERSET`, `OUT_PORT`, `MONITOR_`, `MIDI_SET`, `LIB_NUM_`,
`PREF_CUR`, `UDEF_CUR`, `PRGMCHG_`, `CTRLCHG_`, `UKEY_CUR`, `CFAD_CUR`) must be
requested with data number **512**, not 0. `INCHNNL_` and `OUTCHNNL` are LS9
Editor block names: the console neither lists them in `LibExist` nor answers
their bulk requests.

For liveness use `Ls9Console.isAlive()` (a parameter read). The EtherMIDI
`0x50` poll is not answered by this firmware and closes the session.
