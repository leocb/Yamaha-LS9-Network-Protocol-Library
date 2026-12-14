package io.github.leocb.ls9.transport;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Direct Ethernet transport to a Yamaha LS9.
 *
 * <p>The LS9 speaks Yamaha's proprietary "EtherMIDI" protocol on TCP port
 * 12300. This class implements the connection handshake and packet framing
 * reverse-engineered from Yamaha's Network-MIDI Driver 2.0.0
 * ({@code EtherMIDIDriver-2.0.0f4}); the MIDI payload is the standard Yamaha
 * LS9 System Exclusive protocol.
 *
 * <p>Typical use:
 * <pre>{@code
 * EtherMidiTransport t = new EtherMidiTransport("192.168.0.128");
 * t.setAuthData("00:1A:2B:3C:4D:5E"); // only needed if the console challenges
 * t.open();
 * t.sendSysex(sysexBytes);
 * }</pre>
 */
public final class EtherMidiTransport implements MidiTransport {

    public static final int DEFAULT_TCP_PORT = 12300;
    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 5000;
    /** Idle time after the last meter frame before a meter connection is closed. */
    public static final int DEFAULT_METER_IDLE_TIMEOUT_MS = 1500;
    /**
     * Silence after the last received frame before the session is declared
     * dead. StageMix runs a 5 s watchdog; 0 disables it.
     */
    public static final int DEFAULT_IDLE_TIMEOUT_MS = 5000;

    private static final Logger LOG = Logger.getLogger(EtherMidiTransport.class.getName());

    private final String host;
    private final int tcpPort;

    private int portIndex = 0;      // header[6]: 0-based "Port1" == 0
    private int deviceId = 0;       // header[7]: StageMix opens with 0
    private int modeBitmap = 3;     // header[12..15]; StageMix uses bits 0+1
    private int sessionPort;        // port/rx adopted from the console's 0x21 reply
    private int sessionRx;
    private byte[] authData;        // six-byte MAC, only used if challenged
    private int connectTimeoutMs = DEFAULT_CONNECT_TIMEOUT_MS;
    private int meterIdleTimeoutMs = DEFAULT_METER_IDLE_TIMEOUT_MS;
    private int idleTimeoutMs = DEFAULT_IDLE_TIMEOUT_MS;
    private boolean autoReplyToOpen = true;
    private boolean reverseListen = true;
    private int listenPort = DEFAULT_TCP_PORT;
    private int keepaliveIntervalMs = 0;   // 0 = no periodic liveness polling
    private int liveTimeoutMs = 3000;
    private volatile Runnable onLiveLost;
    private volatile boolean live = true;
    private final Object liveLock = new Object();
    private boolean livePending;
    private boolean liveResult;
    private volatile long lastWriteNanos;
    private volatile long lastRxNanos = System.nanoTime();
    private volatile Thread keepaliveThread;
    private volatile Thread watchdogThread;
    /**
     * The idle watchdog can be suspended while the client deliberately stops
     * all traffic (an Android app in the background). Without this a console
     * that relies on its own live probes would trip the timeout as soon as the
     * client stops answering them. Suspending does not touch the socket.
     */
    private final Object idleLock = new Object();
    private boolean idleWatchdogSuspended;
    /** Ensures a dead session fires its close/disconnect callback only once. */
    private final java.util.concurrent.atomic.AtomicBoolean closeNotified =
            new java.util.concurrent.atomic.AtomicBoolean();
    /** Ensures an idle expiry tears the session down only once. */
    private final java.util.concurrent.atomic.AtomicBoolean idleExpired =
            new java.util.concurrent.atomic.AtomicBoolean();
    /** Ensures onLiveLost fires once per outage, not on every failed poll. */
    private final java.util.concurrent.atomic.AtomicBoolean liveLostNotified =
            new java.util.concurrent.atomic.AtomicBoolean();

    private volatile Socket socket;
    private volatile InputStream input;
    private volatile OutputStream output;
    private volatile Thread reader;
    private volatile boolean running;
    private volatile Consumer<byte[]> receiver;
    private volatile Runnable onClose;
    private volatile ServerSocket listener;
    private volatile Thread acceptThread;
    private final java.util.List<Socket> reverseSockets =
            java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    /**
     * The console opens a short-lived reverse connection for every reply
     * packet. Meter frames reuse a connection, but parameter reads, bulk
     * packets and live polls still arrive as separate connections; a
     * connection that cannot be serviced is simply dropped, which shows up as
     * a stalled meter or a parameter read that times out. Keep a warm core, a
     * queue so a burst waits instead of being rejected, and enough headroom
     * for bulk dumps running at the same time as meters.
     */
    private final ExecutorService reversePool = new ThreadPoolExecutor(
            8, 96, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(1024), r -> {
                Thread t = new Thread(r, "ls9-ethermidi-reverse");
                t.setDaemon(true);
                return t;
            });
    private final Object writeLock = new Object();

    public EtherMidiTransport(String host) {
        this(host, DEFAULT_TCP_PORT);
    }

    public EtherMidiTransport(String host, int tcpPort) {
        this.host = Objects.requireNonNull(host, "host");
        this.tcpPort = tcpPort;
    }

    public EtherMidiTransport portIndex(int portIndex) {
        this.portIndex = portIndex;
        return this;
    }

    public EtherMidiTransport deviceId(int deviceId) {
        this.deviceId = deviceId;
        return this;
    }

    public EtherMidiTransport modeBitmap(int modeBitmap) {
        this.modeBitmap = modeBitmap;
        return this;
    }

    public EtherMidiTransport authData(byte[] mac) {
        if (mac != null && mac.length != 6) {
            throw new IllegalArgumentException("authData/MAC must be 6 bytes");
        }
        this.authData = mac == null ? null : Arrays.copyOf(mac, mac.length);
        return this;
    }

    public EtherMidiTransport authMac(String mac) {
        return authData(YemAuth.parseMac(mac));
    }

    public EtherMidiTransport connectTimeoutMs(int connectTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
        return this;
    }

    public EtherMidiTransport autoReplyToOpen(boolean autoReplyToOpen) {
        this.autoReplyToOpen = autoReplyToOpen;
        return this;
    }

    /**
     * Listens on {@link #listenPort} for the console's reverse connection.
     * The console sends parameter-change replies and meter data on that
     * connection, not on the outbound socket.
     */
    public EtherMidiTransport reverseListen(boolean reverseListen) {
        this.reverseListen = reverseListen;
        return this;
    }

    public EtherMidiTransport listenPort(int listenPort) {
        if (listenPort < 0 || listenPort > 65535) {
            throw new IllegalArgumentException("listenPort must be 0..65535");
        }
        this.listenPort = listenPort;
        return this;
    }

    /**
     * Enables periodic liveness polling: when the session has been idle for the
     * interval, the transport sends a {@code 0x50} poll and expects a
     * {@code 0x51} reply within {@link #liveTimeoutMs(int)}. Zero disables it.
     * The transport always answers console-initiated polls, regardless of this
     * setting.
     */
    public EtherMidiTransport keepaliveIntervalMs(int keepaliveIntervalMs) {
        if (keepaliveIntervalMs < 0) {
            throw new IllegalArgumentException("keepaliveIntervalMs must be >= 0");
        }
        this.keepaliveIntervalMs = keepaliveIntervalMs;
        return this;
    }

    /** Timeout for a liveness poll before it is treated as failed. */
    public EtherMidiTransport liveTimeoutMs(int liveTimeoutMs) {
        if (liveTimeoutMs <= 0) {
            throw new IllegalArgumentException("liveTimeoutMs must be > 0");
        }
        this.liveTimeoutMs = liveTimeoutMs;
        return this;
    }

    /**
     * How long a reverse connection may stay silent after a meter frame before
     * it is closed. Meter frames stream on one connection; parameter replies
     * and bulk packets still use one packet per connection.
     */
    public EtherMidiTransport meterIdleTimeoutMs(int meterIdleTimeoutMs) {
        if (meterIdleTimeoutMs <= 0) {
            throw new IllegalArgumentException("meterIdleTimeoutMs must be > 0");
        }
        this.meterIdleTimeoutMs = meterIdleTimeoutMs;
        return this;
    }

    /**
     * Silence after the last received frame (on either socket) that marks the
     * session dead. The watchdog closes the socket so the reader unblocks and
     * the close callback fires; 0 disables it.
     */
    public EtherMidiTransport idleTimeoutMs(int idleTimeoutMs) {
        if (idleTimeoutMs < 0) {
            throw new IllegalArgumentException("idleTimeoutMs must be >= 0");
        }
        this.idleTimeoutMs = idleTimeoutMs;
        return this;
    }

    /** Heartbeat for the idle watchdog, exposed for tests/diagnostics. */
    public long lastReceivedNanos() {
        return lastRxNanos;
    }

    /** Callback invoked when a liveness check fails (timeout or {@code 0x52}). */
    public EtherMidiTransport onLiveLost(Runnable onLiveLost) {
        this.onLiveLost = onLiveLost;
        return this;
    }

    /** Last known liveness state; starts true and flips on a failed poll. */
    public boolean isLive() {
        return live;
    }

    public String host() {
        return host;
    }

    public int tcpPort() {
        return tcpPort;
    }

    public boolean isOpen() {
        return running;
    }

    @Override
    public void setReceiver(Consumer<byte[]> receiver) {
        this.receiver = receiver;
    }

    @Override
    public void setOnClose(Runnable callback) {
        this.onClose = callback;
    }

    @Override
    public void open() throws IOException {
        if (running) {
            throw new IllegalStateException("transport already open");
        }
        Socket s = new Socket();
        s.setTcpNoDelay(true);
        try {
            s.connect(new InetSocketAddress(host, tcpPort), connectTimeoutMs);
            s.setSoTimeout(connectTimeoutMs);
        } catch (IOException e) {
            closeQuietly(s);
            throw e;
        }

        ServerSocket ls = null;
        if (reverseListen) {
            ls = new ServerSocket();
            ls.setReuseAddress(true);
            // The console always dials back to port 12300 on the address it
            // saw as the client. Binding the local address of this socket
            // (rather than every interface) lets a virtual console share the
            // machine on another loopback address, and is what the console
            // targets anyway.
            InetAddress local = s.getLocalAddress();
            try {
                ls.bind(new InetSocketAddress(local, listenPort));
            } catch (IOException e) {
                closeQuietly(ls);
                closeQuietly(s);
                throw new IOException("cannot listen on TCP " + listenPort
                        + " for the console's reply connection; close any other LS9 client: "
                        + e.getMessage(), e);
            }
            this.listener = ls;
        }
        try {
            this.socket = s;
            this.input = new BufferedInputStream(s.getInputStream());
            this.output = new BufferedOutputStream(s.getOutputStream());
            this.sessionPort = portIndex;
            this.sessionRx = deviceId;
            handshake();
        } catch (IOException e) {
            closeQuietly(s);
            closeQuietly(ls);
            this.listener = null;
            throw e;
        }

        s.setSoTimeout(0);
        running = true;
        lastRxNanos = System.nanoTime();
        closeNotified.set(false);
        idleExpired.set(false);
        liveLostNotified.set(false);
        live = true;
        Thread t = new Thread(this::readLoop, "ls9-ethermidi-reader");
        t.setDaemon(true);
        this.reader = t;
        t.start();
        if (ls != null) {
            Thread at = new Thread(this::acceptLoop, "ls9-ethermidi-accept");
            at.setDaemon(true);
            this.acceptThread = at;
            at.start();
        }
        startKeepalive();
        startWatchdog();
    }

    private void acceptLoop() {
        ServerSocket ls = listener;
        while (running && ls != null && !ls.isClosed()) {
            try {
                Socket r = ls.accept();
                Socket outbound = socket;
                if (outbound != null && outbound.getInetAddress() != null
                        && !outbound.getInetAddress().equals(r.getInetAddress())) {
                    LOG.log(Level.FINE, "ignoring reverse connection from {0}", r.getInetAddress());
                    closeQuietly(r);
                    continue;
                }
                r.setTcpNoDelay(true);
                r.setSoTimeout(0);
                reverseSockets.add(r);
                try {
                    reversePool.execute(() -> reverseReadLoop(r));
                } catch (RejectedExecutionException e) {
                    reverseSockets.remove(r);
                    closeQuietly(r);
                    continue;
                }
                LOG.log(Level.FINE, "accepted console reply connection from {0}", r.getInetAddress());
            } catch (IOException e) {
                if (running) {
                    LOG.log(Level.FINE, "EtherMIDI accept loop ended: {0}", e.toString());
                }
                break;
            }
        }
    }

    private void reverseReadLoop(Socket r) {
        try {
            // Wait for the first packet with the request timeout: the console
            // can open the reverse connection well before it sends the reply,
            // especially while meter streams are active. After the first
            // packet, use a short idle timeout to drain any burst and close.
            // The console opens the connection immediately before sending, so
            // a long wait here only parks a pool thread while other replies
            // queue behind it.
            r.setSoTimeout(900);
            // A parameter reply or bulk packet uses one reverse connection.
            // Meter frames stream on one connection for as long as the
            // subscription lasts, so keep reading those until the console
            // closes, a non-meter frame arrives, or the stream idles.
            InputStream in = r.getInputStream();
            OutputStream out = r.getOutputStream();
            boolean meterConnection = false;
            while (running) {
                byte[] packet;
                try {
                    packet = readPacket(in);
                } catch (SocketTimeoutException e) {
                    break;
                }
                boolean meter = false;
                try {
                    EtherMidiPacket.Frame frame = EtherMidiPacket.decode(packet);
                    meter = isMeterPayload(frame.payload());
                    handleFrame(packet, frame, out);
                } catch (RuntimeException e) {
                    // A short or malformed packet (the console answers some
                    // out-of-range requests with a stub) must not kill the
                    // reader thread: losing it silently stops all parameter
                    // and meter traffic for the rest of the session.
                    LOG.log(Level.FINE, "discarding unreadable console reply: {0}", e.toString());
                }
                if (!meter) {
                    // One reply per reverse connection. The console opens a
                    // fresh connection for every parameter reply and every
                    // bulk-dump packet and continues only once the client
                    // releases the previous one. Leaving the socket open after
                    // a non-meter packet stalls multi-packet bulk transfers and
                    // can leave the console in an internal error state
                    // (firmware 1.35 reports enet_ComCmd.c), so close it as
                    // soon as the packet has been handled.
                    break;
                }
                if (!meterConnection) {
                    meterConnection = true;
                    r.setSoTimeout(meterIdleTimeoutMs);
                }
            }
        } catch (EOFException | SocketException e) {
            LOG.log(Level.FINE, "console reply connection closed: {0}", e.toString());
        } catch (IOException e) {
            if (running) {
                LOG.log(Level.FINE, "console reply connection ended: {0}", e.toString());
            }
        } finally {
            reverseSockets.remove(r);
            closeQuietly(r);
        }
    }

    /** LEVEL METER frames are SysEx category 0x21. */
    private static boolean isMeterPayload(byte[] payload) {
        return payload != null && payload.length > 5
                && (payload[0] & 0xFF) == 0xF0
                && (payload[1] & 0xFF) == 0x43
                && (payload[5] & 0xFF) == 0x21;
    }

    private void handshake() throws IOException {
        byte[] reply = exchangeOpen();
        int command = reply[4] & 0xFF;
        if (command == EtherMidiPacket.CMD_OPEN_ERROR && (modeBitmap & 1) == 0) {
            // The console requires mode bit 0; retry once with it set.
            modeBitmap |= 1;
            reply = exchangeOpen();
            command = reply[4] & 0xFF;
        }
        if (command == EtherMidiPacket.CMD_OPEN_ERROR) {
            throw new EtherMidiException(
                    "console refused the EtherMIDI open request; the mode bitmap must have bit 0 set",
                    command, reply);
        }
        if (command != EtherMidiPacket.CMD_OPEN_ACK) {
            throw new EtherMidiException(
                    "unexpected open reply (expected 0x21)", command, reply);
        }
        int capabilities = EtherMidiPacket.getInt(reply, 12);
        // StageMix uses the port and rx fields echoed in the open reply for the
        // rest of the session; the open request itself uses the configured
        // portIndex/deviceId (0/0).
        this.sessionPort = reply[6] & 0xFF;
        this.sessionRx = reply[7] & 0xFF;
        LOG.log(Level.FINE, "EtherMIDI open acknowledged, capabilities=0x{0}, port={1}, rx={2}",
                new Object[]{String.format("%08X", capabilities), sessionPort, sessionRx});

        if ((capabilities & 0x80000000) != 0) {
            if (authData == null) {
                throw new IOException(
                        "console requested MAC authentication but no authData/MAC was configured. "
                                + "Pass the console MAC address, e.g. authMac(\"00:1A:2B:3C:4D:5E\")");
            }
            int seedWord = ((reply[10] & 0xFF) << 8) | (reply[11] & 0xFF);
            int checksum = YemAuth.checksum(seedWord, authData);
            byte[] auth = EtherMidiPacket.authRequest(sessionPort, sessionRx, checksum);
            writeFully(auth);
            byte[] authReply = readPacket();
            int authCommand = authReply[4] & 0xFF;
            if (authCommand == EtherMidiPacket.CMD_ATTACH_ERROR) {
                throw new EtherMidiException(
                        "console rejected the MAC challenge; check the authData/MAC",
                        authCommand, authReply);
            }
            if (authCommand != EtherMidiPacket.CMD_AUTH_ACK
                    && authCommand != EtherMidiPacket.CMD_OPEN_ACK) {
                throw new EtherMidiException(
                        "unexpected authentication reply", authCommand, authReply);
            }
            LOG.log(Level.FINE, "EtherMIDI authentication accepted");
        }
    }

    private byte[] exchangeOpen() throws IOException {
        writeFully(EtherMidiPacket.openRequest(portIndex, deviceId, modeBitmap));
        byte[] reply = readPacket();
        if (reply.length < EtherMidiPacket.HEADER_SIZE) {
            throw new IOException("short open reply from console");
        }
        return reply;
    }

    @Override
    public void sendSysex(byte[] message) throws IOException {
        ensureOpen();
        writePacket(EtherMidiPacket.sysex(sessionPort, sessionRx, message));
    }

    @Override
    public void sendShortMidi(byte[] message) throws IOException {
        ensureOpen();
        writePacket(EtherMidiPacket.shortMidi(sessionPort, sessionRx, message));
    }

    @Override
    public void sendSysexBatch(List<byte[]> messages) throws IOException {
        if (messages == null || messages.isEmpty()) {
            return;
        }
        ensureOpen();
        synchronized (writeLock) {
            OutputStream out = output;
            if (out == null) {
                throw new IOException("transport is closed");
            }
            for (byte[] message : messages) {
                out.write(EtherMidiPacket.sysex(sessionPort, sessionRx, message));
            }
            out.flush();
            lastWriteNanos = System.nanoTime();
        }
    }

    /**
     * Sends a liveness poll ({@code 0x50}) and waits for the console's reply on
     * either socket. Returns true on {@code 0x51}, false on {@code 0x52} or
     * timeout. A failed poll updates {@link #isLive()} and invokes
     * {@link #onLiveLost(Runnable)}.
     *
     * <p><strong>Firmware 1.35 warning:</strong> the LS9 does not answer this
     * poll and drops the EtherMIDI session in response, so a probe on a live
     * connection is destructive. Prefer a harmless parameter read (for example
     * element {@code 0x0157}) as a health check, and leave
     * {@link #keepaliveIntervalMs(int)} at 0 on real hardware.
     */
    public boolean probeLive(long timeoutMs) throws IOException {
        ensureOpen();
        synchronized (liveLock) {
            livePending = true;
            liveResult = false;
        }
        writePacket(EtherMidiPacket.live(sessionPort, sessionRx));
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        boolean completed;
        synchronized (liveLock) {
            while (livePending) {
                long remaining = (deadline - System.nanoTime()) / 1_000_000L;
                if (remaining <= 0) {
                    break;
                }
                try {
                    liveLock.wait(Math.max(1, remaining));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            completed = !livePending;
        }
        if (!completed) {
            markLive(false);
            return false;
        }
        return live;
    }

    /** Liveness poll using {@link #liveTimeoutMs(int)}. */
    public boolean probeLive() throws IOException {
        return probeLive(liveTimeoutMs);
    }

    /** Sends an EtherMIDI reset ({@code 0x40}) to the console. */
    public void reset() throws IOException {
        ensureOpen();
        writePacket(EtherMidiPacket.reset(sessionPort, sessionRx));
    }

    private void startKeepalive() {
        if (keepaliveIntervalMs <= 0) {
            return;
        }
        Thread t = new Thread(this::keepaliveLoop, "ls9-ethermidi-live");
        t.setDaemon(true);
        keepaliveThread = t;
        t.start();
    }

    private void startWatchdog() {
        if (idleTimeoutMs <= 0) {
            return;
        }
        Thread t = new Thread(this::watchdogLoop, "ls9-ethermidi-watchdog");
        t.setDaemon(true);
        watchdogThread = t;
        t.start();
    }

    /**
     * Pauses the idle watchdog without touching the connection. Use it when
     * the client stops sending and answering traffic on purpose (a paused
     * WebView or app); resume with {@link #resumeIdleWatchdog()} before normal
     * work continues. Both calls are idempotent.
     */
    public void suspendIdleWatchdog() {
        synchronized (idleLock) {
            idleWatchdogSuspended = true;
        }
    }

    /**
     * Resumes the idle watchdog and grants a fresh grace window measured from
     * now, so the time spent suspended is never counted as silence.
     */
    public void resumeIdleWatchdog() {
        synchronized (idleLock) {
            idleWatchdogSuspended = false;
            lastRxNanos = System.nanoTime();
        }
    }

    /** True while the idle watchdog is suspended. */
    public boolean isIdleWatchdogSuspended() {
        synchronized (idleLock) {
            return idleWatchdogSuspended;
        }
    }

    /**
     * Declares the session dead when no frame has arrived on either socket for
     * {@link #idleTimeoutMs}. A silently dead link (Wi-Fi drop, NAT timeout, a
     * cable pull without RST) otherwise leaves the reader blocked forever, so
     * the JS reconnect loop would never start. Closing the socket unblocks the
     * reader; the close callback fires exactly once.
     */
    private void watchdogLoop() {
        long timeoutNanos = idleTimeoutMs * 1_000_000L;
        long checkMs = Math.max(50L, Math.min(1000L, idleTimeoutMs / 2L));
        while (running) {
            try {
                Thread.sleep(checkMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (!running) {
                return;
            }
            synchronized (idleLock) {
                if (idleWatchdogSuspended) {
                    continue;
                }
            }
            if (System.nanoTime() - lastRxNanos > timeoutNanos) {
                expireIdleSession();
                return;
            }
        }
    }

    private void expireIdleSession() {
        if (!idleExpired.compareAndSet(false, true)) {
            return;
        }
        LOG.log(Level.WARNING, "EtherMIDI session idle for more than {0} ms; closing",
                idleTimeoutMs);
        markLive(false);
        running = false;
        ServerSocket ls = listener;
        listener = null;
        closeQuietly(ls);
        closeReverseSockets();
        closeQuietly(socket);
        notifyClosedOnce();
    }

    /**
     * Runs the close callback once per open session. The reader's own finally
     * block and the idle watchdog can both reach this point.
     */
    private void notifyClosedOnce() {
        if (!closeNotified.compareAndSet(false, true)) {
            return;
        }
        Runnable cb = onClose;
        if (cb != null) {
            try {
                cb.run();
            } catch (RuntimeException ignored) {
                // never let a callback kill a transport thread
            }
        }
    }

    private void keepaliveLoop() {
        long intervalNanos = keepaliveIntervalMs * 1_000_000L;
        while (running) {
            try {
                Thread.sleep(keepaliveIntervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (!running) {
                return;
            }
            if (System.nanoTime() - lastWriteNanos < intervalNanos) {
                continue;
            }
            try {
                probeLive(liveTimeoutMs);
            } catch (IOException e) {
                if (running) {
                    LOG.log(Level.FINE, "EtherMIDI liveness poll failed", e);
                }
            }
        }
    }

    private void writePacket(byte[] packet) throws IOException {
        synchronized (writeLock) {
            OutputStream out = output;
            if (out == null) {
                throw new IOException("transport is closed");
            }
            out.write(packet);
            out.flush();
            lastWriteNanos = System.nanoTime();
        }
    }

    private void writeFully(byte[] packet) throws IOException {
        synchronized (writeLock) {
            OutputStream out = output;
            if (out == null) {
                throw new IOException("transport is closed");
            }
            out.write(packet);
            out.flush();
            lastWriteNanos = System.nanoTime();
        }
    }

    private void readLoop() {
        try {
            while (running) {
                byte[] packet;
                try {
                    packet = readPacket();
                } catch (SocketTimeoutException e) {
                    continue;
                }
                handlePacket(packet);
            }
        } catch (EOFException | SocketException e) {
            if (running) {
                LOG.log(Level.FINE, "EtherMIDI connection closed: {0}", e.toString());
            }
        } catch (IOException e) {
            if (running) {
                LOG.log(Level.WARNING, "EtherMIDI read failed", e);
            }
        } finally {
            running = false;
            live = false;
            ServerSocket ls = listener;
            listener = null;
            closeQuietly(ls);
            closeReverseSockets();
            notifyClosedOnce();
        }
    }

    private void handlePacket(byte[] packet) {
        handlePacket(packet, null);
    }

    private void handlePacket(byte[] packet, OutputStream replyOut) {
        EtherMidiPacket.Frame frame;
        try {
            frame = EtherMidiPacket.decode(packet);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "discarding malformed EtherMIDI packet: " + EtherMidiPacket.hex(packet), e);
            return;
        }
        handleFrame(packet, frame, replyOut);
    }

    private void handleFrame(byte[] packet, EtherMidiPacket.Frame frame, OutputStream replyOut) {
        switch (frame.command()) {
            case EtherMidiPacket.CMD_SYSEX, EtherMidiPacket.CMD_MIDI_1,
                    EtherMidiPacket.CMD_MIDI_2, EtherMidiPacket.CMD_MIDI_3 -> {
                Consumer<byte[]> r = receiver;
                if (r != null) {
                    r.accept(frame.payload());
                }
            }
            case EtherMidiPacket.CMD_OPEN -> {
                if (autoReplyToOpen) {
                    replyToOpen(packet, replyOut);
                }
            }
            case EtherMidiPacket.CMD_LIVE -> replyToLive(packet, replyOut);
            case EtherMidiPacket.CMD_LIVE_ACK, EtherMidiPacket.CMD_LIVE_ALT -> markLive(true);
            case EtherMidiPacket.CMD_LIVE_ERROR -> markLive(false);
            case EtherMidiPacket.CMD_CLOSE -> {
                LOG.log(Level.FINE, "console closed the EtherMIDI session");
                running = false;
                closeQuietly(socket);
                closeReverseSockets();
            }
            case EtherMidiPacket.CMD_RESET -> LOG.log(Level.FINE, "console requested an EtherMIDI reset");
            case EtherMidiPacket.CMD_OPEN_ERROR, EtherMidiPacket.CMD_ATTACH_ERROR ->
                    LOG.log(Level.FINE, "console sent EtherMIDI error 0x{0}",
                            String.format("%02X", frame.command()));
            default -> LOG.log(Level.FINE, "ignoring EtherMIDI command 0x{0}",
                    String.format("%02X", frame.command()));
        }
    }

    private void replyToLive(byte[] request, OutputStream replyOut) {
        try {
            byte[] reply = EtherMidiPacket.liveReply(request);
            if (replyOut != null) {
                synchronized (replyOut) {
                    replyOut.write(reply);
                    replyOut.flush();
                }
            } else {
                writePacket(reply);
            }
        } catch (IOException e) {
            LOG.log(Level.FINE, "could not answer EtherMIDI liveness poll", e);
        }
    }

    private void markLive(boolean ok) {
        synchronized (liveLock) {
            live = ok;
            livePending = false;
            liveResult = ok;
            liveLock.notifyAll();
        }
        if (!ok) {
            if (liveLostNotified.compareAndSet(false, true)) {
                Runnable cb = onLiveLost;
                if (cb != null) {
                    try {
                        cb.run();
                    } catch (RuntimeException ignored) {
                        // never let a callback kill a reader thread
                    }
                }
            }
        } else {
            liveLostNotified.set(false);
        }
    }

    private void replyToOpen(byte[] request, OutputStream replyOut) {
        try {
            byte[] reply = Arrays.copyOf(request, EtherMidiPacket.HEADER_SIZE);
            reply[4] = (byte) EtherMidiPacket.CMD_OPEN_ACK;
            reply[8] = 1;
            reply[9] = 0;
            EtherMidiPacket.putInt(reply, 12,
                    EtherMidiPacket.getInt(reply, 12) & 0x03000020);
            if (replyOut != null) {
                synchronized (replyOut) {
                    replyOut.write(reply);
                    replyOut.flush();
                }
            } else {
                writePacket(reply);
            }
        } catch (IOException e) {
            LOG.log(Level.FINE, "could not reply to console open request", e);
        }
    }

    private byte[] readPacket() throws IOException {
        return readPacket(input);
    }

    private byte[] readPacket(InputStream in) throws IOException {
        byte[] header = new byte[4];
        readFully(in, header, 0, 4);
        int length = EtherMidiPacket.getInt(header, 0);
        if (length < EtherMidiPacket.HEADER_SIZE || length > EtherMidiPacket.MAX_PACKET_SIZE) {
            throw new IOException("invalid EtherMIDI packet length " + length);
        }
        byte[] packet = new byte[length];
        System.arraycopy(header, 0, packet, 0, 4);
        readFully(in, packet, 4, length - 4);
        lastRxNanos = System.nanoTime();
        return packet;
    }

    private void readFully(byte[] buffer, int offset, int length) throws IOException {
        readFully(input, buffer, offset, length);
    }

    private void readFully(InputStream in, byte[] buffer, int offset, int length) throws IOException {
        if (in == null) {
            throw new IOException("transport is closed");
        }
        while (length > 0) {
            int n = in.read(buffer, offset, length);
            if (n < 0) {
                throw new EOFException("connection closed while reading EtherMIDI packet");
            }
            offset += n;
            length -= n;
        }
    }

    private void ensureOpen() throws IOException {
        if (!running || socket == null || socket.isClosed()) {
            throw new IOException("transport is not open");
        }
    }

    @Override
    public void close() throws IOException {
        boolean wasRunning = running;
        running = false;
        ServerSocket ls = listener;
        listener = null;
        if (ls != null) {
            try {
                ls.close();
            } catch (IOException ignored) {
            }
        }
        closeReverseSockets();
        reversePool.shutdownNow();
        Socket s = socket;
        if (s != null && !s.isClosed()) {
            if (wasRunning) {
                try {
                    writePacket(EtherMidiPacket.closeRequest(sessionPort, sessionRx));
                } catch (IOException ignored) {
                    // best effort
                }
            }
            closeQuietly(s);
        }
        Thread t = reader;
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        Thread at = acceptThread;
        if (at != null && at != Thread.currentThread()) {
            try {
                at.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        Thread kt = keepaliveThread;
        if (kt != null && kt != Thread.currentThread()) {
            kt.interrupt();
            try {
                kt.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        Thread wt = watchdogThread;
        if (wt != null && wt != Thread.currentThread()) {
            wt.interrupt();
            try {
                wt.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        input = null;
        output = null;
        socket = null;
    }

    private void closeReverseSockets() {
        synchronized (reverseSockets) {
            for (Socket r : reverseSockets) {
                closeQuietly(r);
            }
            reverseSockets.clear();
        }
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
                // ignore
            }
        }
    }

    private static void closeQuietly(ServerSocket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
                // ignore
            }
        }
    }
}
