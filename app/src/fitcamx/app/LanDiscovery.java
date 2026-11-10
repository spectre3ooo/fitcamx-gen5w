package fitcamx.app;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Finds a Novatek dashcam that is a Wi-Fi client on a network the head unit is already
 * on (e.g. the USB-tethered hotspot's LAN), without any Wi-Fi changes.
 *
 * 1. The last known camera IP is tried first.
 * 2. Every up IPv4 interface except loopback, the head unit's own Wi-Fi radio (wlan*,
 *    p2p*, ap*, swlan*: the wireless projection hotspot), tailscale* / tun* and rmnet* is
 *    listed, and the hosts of its /24 (or smaller subnet) are probed in parallel:
 *    TCP connect to :80, then {@code GET /?custom=1&cmd=3016} (heartbeat).
 * 3. The first host answering like a Novatek camera is asked for cmd=3012 (firmware),
 *    which selects the {@link CameraProfile}.
 *
 * Only cmd=3016 and cmd=3012 are sent, both read-only. Plain Java (no Android APIs) so
 * it can be exercised on a desktop JVM; callbacks arrive on the discovery thread.
 */
public final class LanDiscovery {

    /** A camera found on the LAN. */
    public static final class Found {
        public final String ip;
        public final int port;
        public final String firmware;      // cmd=3012 string, or null if it didn't answer
        public final CameraProfile profile;
        public final String via;           // "last known IP" or "eth2 192.168.200.134/24"
        public final long elapsedMs;

        Found(String ip, int port, String firmware, CameraProfile profile, String via, long elapsedMs) {
            this.ip = ip;
            this.port = port;
            this.firmware = firmware;
            this.profile = profile;
            this.via = via;
            this.elapsedMs = elapsedMs;
        }
    }

    public interface Listener {
        void onProgress(String message);
        /** {@code found} is null when nothing answered; {@code summary} says what was searched. */
        void onFinished(Found found, String summary);
    }

    /** An IPv4 address on a scannable interface. */
    public static final class LocalAddress {
        public final String iface;
        public final String address;
        public final int prefixLength;

        public LocalAddress(String iface, String address, int prefixLength) {
            this.iface = iface;
            this.address = address;
            this.prefixLength = prefixLength;
        }

        @Override
        public String toString() {
            return iface + " " + address + "/" + prefixLength;
        }
    }

    public static final int HTTP_PORT = 80;
    public static final long TOTAL_BUDGET_MS = 10000;
    static final int LAST_KNOWN_CONNECT_MS = 800;
    static final int SCAN_CONNECT_MS = 600;
    static final int HTTP_TIMEOUT_MS = 1500;
    static final int THREADS = 48;

    private final int port;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private volatile ExecutorService pool;
    private volatile int lastCandidateCount = -1;

    public LanDiscovery() {
        this(HTTP_PORT);
    }

    /** Port override for tests (a fake camera on localhost). */
    public LanDiscovery(int port) {
        this.port = port;
    }

    public void cancel() {
        cancelled.set(true);
        ExecutorService p = pool;
        if (p != null) p.shutdownNow();
    }

    /** Scannable local addresses seen by the last discover() (0 = no network up yet, -1 = not run). */
    public int getLastCandidateCount() {
        return lastCandidateCount;
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    // ------------------------------------------------------------------ pure helpers

    /** Interfaces that must not be scanned: loopback, the Wi-Fi radio (projection hotspot), VPN, cellular. */
    public static boolean isCandidateInterface(String name) {
        if (name == null || name.isEmpty()) return false;
        String n = name.toLowerCase(Locale.US);
        String[] excluded = { "lo", "wlan", "swlan", "p2p", "ap", "softap", "tailscale", "tun", "rmnet", "dummy", "sit", "ip6tnl" };
        for (String e : excluded) {
            if (n.equals(e) || n.startsWith(e)) return false;
        }
        return true;
    }

    public static String ipToString(byte[] a) {
        return (a[0] & 0xff) + "." + (a[1] & 0xff) + "." + (a[2] & 0xff) + "." + (a[3] & 0xff);
    }

    /** Parses dotted IPv4 without DNS; null if malformed. */
    public static byte[] parseIpv4(String s) {
        if (s == null) return null;
        String[] parts = s.trim().split("\\.");
        if (parts.length != 4) return null;
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            try {
                int v = Integer.parseInt(parts[i]);
                if (v < 0 || v > 255) return null;
                out[i] = (byte) v;
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return out;
    }

    private static int toInt(byte[] a) {
        return ((a[0] & 0xff) << 24) | ((a[1] & 0xff) << 16) | ((a[2] & 0xff) << 8) | (a[3] & 0xff);
    }

    private static String intToIp(int v) {
        return ((v >>> 24) & 0xff) + "." + ((v >>> 16) & 0xff) + "." + ((v >>> 8) & 0xff) + "." + (v & 0xff);
    }

    /**
     * Host addresses to probe around a local address: its /24, or its own subnet when that
     * is smaller (prefix 25..30). Prefixes outside 0..32 (KitKat sometimes reports junk)
     * count as /24. Excludes the network, broadcast and the local address itself.
     */
    public static List<String> hostsToScan(String localAddress, int prefixLength) {
        List<String> out = new ArrayList<String>();
        byte[] a = parseIpv4(localAddress);
        if (a == null) return out;
        int prefix = (prefixLength < 0 || prefixLength > 32) ? 24 : Math.max(prefixLength, 24);
        if (prefix >= 31) return out;
        int self = toInt(a);
        int mask = prefix == 0 ? 0 : (int) (0xffffffffL << (32 - prefix));
        int network = self & mask;
        int size = 1 << (32 - prefix);
        for (int i = 1; i < size - 1; i++) {
            int h = network + i;
            if (h != self) out.add(intToIp(h));
        }
        return out;
    }

    /** True if {@code ip} is inside the /24-or-smaller scan range of {@code local}. */
    public static boolean inScanRange(String ip, LocalAddress local) {
        return ip != null && hostsToScan(local.address, local.prefixLength).contains(ip.trim());
    }

    /** Up, non-loopback IPv4 addresses on candidate interfaces (see {@link #isCandidateInterface}). */
    public static List<LocalAddress> listLocalAddresses(List<LocalAddress> excludedOut) {
        List<LocalAddress> out = new ArrayList<LocalAddress>();
        try {
            Enumeration<NetworkInterface> e = NetworkInterface.getNetworkInterfaces();
            if (e == null) return out;
            for (NetworkInterface ni : Collections.list(e)) {
                try {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                } catch (Exception ignored) {
                    continue;
                }
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress addr = ia.getAddress();
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()) continue;
                    LocalAddress la = new LocalAddress(ni.getName(), addr.getHostAddress(), ia.getNetworkPrefixLength());
                    if (isCandidateInterface(ni.getName())) {
                        out.add(la);
                    } else if (excludedOut != null) {
                        excludedOut.add(la);
                    }
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    /**
     * Minimal HTTP/1.0 GET over a raw socket (no connection pooling, hard timeouts).
     * Returns the body of a 200 answer; throws otherwise.
     */
    public static String httpGet(String host, int port, String path, int connectTimeoutMs, int readTimeoutMs) throws Exception {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(InetAddress.getByAddress(parseIpv4OrThrow(host)), port), connectTimeoutMs);
            s.setSoTimeout(readTimeoutMs);
            OutputStream out = s.getOutputStream();
            out.write(("GET " + path + " HTTP/1.0\r\nHost: " + host + "\r\nConnection: close\r\n\r\n").getBytes("ISO-8859-1"));
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0 && buf.size() < 65536) buf.write(b, 0, n);
            String resp = buf.toString("UTF-8");
            int eol = resp.indexOf("\r\n");
            String status = eol >= 0 ? resp.substring(0, eol) : resp;
            String[] sp = status.split(" ");
            if (sp.length < 2 || !sp[1].equals("200")) throw new Exception("HTTP status: " + status);
            int hdrEnd = resp.indexOf("\r\n\r\n");
            return hdrEnd >= 0 ? resp.substring(hdrEnd + 4) : "";
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static byte[] parseIpv4OrThrow(String host) throws Exception {
        byte[] a = parseIpv4(host);
        if (a == null) throw new Exception("not an IPv4 address: " + host);
        return a;
    }

    /** True if {@code host} answers cmd=3016 like a Novatek camera. */
    public boolean isCamera(String host, int connectTimeoutMs) {
        try {
            String body = httpGet(host, port, "/?custom=1&cmd=3016", connectTimeoutMs, HTTP_TIMEOUT_MS);
            return NovatekCgi.isHeartbeatResponse(body);
        } catch (Exception e) {
            return false;
        }
    }

    /** cmd=3012 firmware string (two tries), or null. */
    public String queryFirmware(String host) {
        for (int i = 0; i < 2; i++) {
            try {
                String fw = NovatekCgi.parseFirmwareString(httpGet(host, port, "/?custom=1&cmd=3012", 1500, 2500));
                if (fw != null) return fw;
            } catch (Exception ignored) {}
        }
        return null;
    }

    // ------------------------------------------------------------------ discovery

    /** Runs discovery on a new background thread. */
    public void start(final String lastKnownIp, final Listener listener) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                Found f = null;
                String summary;
                StringBuilder sb = new StringBuilder();
                try {
                    f = discover(lastKnownIp, listener, sb);
                } catch (Throwable t) {
                    sb.append("error: ").append(t);
                }
                summary = sb.toString();
                if (!cancelled.get()) listener.onFinished(f, summary);
            }
        }, "fitcamx-lan-discovery");
        t.setDaemon(true);
        t.start();
    }

    /** Synchronous discovery; {@code log} receives a one-line summary of what was searched. */
    public Found discover(String lastKnownIp, Listener listener, StringBuilder log) {
        final long t0 = System.currentTimeMillis();
        final long deadline = t0 + TOTAL_BUDGET_MS;
        List<LocalAddress> excluded = new ArrayList<LocalAddress>();
        List<LocalAddress> locals = listLocalAddresses(excluded);
        lastCandidateCount = locals.size();
        log.append("interfaces ").append(locals).append(" (skipped ").append(excluded).append("); ");

        // 1. last known IP, unless it now sits on the head unit's own Wi-Fi subnet
        if (lastKnownIp != null && parseIpv4(lastKnownIp) != null) {
            boolean onExcluded = false;
            for (LocalAddress ex : excluded) {
                if (inScanRange(lastKnownIp, ex)) onExcluded = true;
            }
            if (onExcluded) {
                log.append("last known ").append(lastKnownIp).append(" is on an excluded interface; ");
            } else {
                progress(listener, "Checking last known camera address " + lastKnownIp + "...");
                if (isCamera(lastKnownIp, LAST_KNOWN_CONNECT_MS)) {
                    log.append("last known ").append(lastKnownIp).append(" answered; ");
                    return identify(lastKnownIp, "last known IP", t0);
                }
                log.append("last known ").append(lastKnownIp).append(" silent; ");
            }
        }
        if (cancelled.get()) return null;

        // 2. scan the /24 of every candidate interface
        Set<String> hosts = new LinkedHashSet<String>();
        final List<String> viaFor = new ArrayList<String>();
        for (LocalAddress la : locals) {
            for (String h : hostsToScan(la.address, la.prefixLength)) {
                if (hosts.add(h)) viaFor.add(la.toString());
            }
        }
        if (hosts.isEmpty()) {
            log.append("nothing to scan");
            return null;
        }
        progress(listener, "Searching " + hosts.size() + " addresses on " + describe(locals) + " for the camera...");

        final List<String> hostList = new ArrayList<String>(hosts);
        final AtomicReference<String> hit = new AtomicReference<String>();
        final AtomicReference<String> hitVia = new AtomicReference<String>();
        final AtomicInteger probed = new AtomicInteger();
        ExecutorService p = Executors.newFixedThreadPool(THREADS, new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "fitcamx-lan-probe");
                t.setDaemon(true);
                return t;
            }
        });
        pool = p;
        if (cancelled.get()) { p.shutdownNow(); return null; }
        for (int i = 0; i < hostList.size(); i++) {
            final String host = hostList.get(i);
            final String via = viaFor.get(i);
            p.execute(new Runnable() {
                @Override
                public void run() {
                    if (hit.get() != null || cancelled.get() || System.currentTimeMillis() > deadline) return;
                    if (tcpOpen(host, port, SCAN_CONNECT_MS) && hit.get() == null && isCamera(host, SCAN_CONNECT_MS)) {
                        if (hit.compareAndSet(null, host)) hitVia.set(via);
                    }
                    probed.incrementAndGet();
                }
            });
        }
        p.shutdown();
        try {
            while (!p.awaitTermination(100, TimeUnit.MILLISECONDS)) {
                if (hit.get() != null || cancelled.get() || System.currentTimeMillis() > deadline) {
                    p.shutdownNow();
                    break;
                }
            }
        } catch (InterruptedException e) {
            p.shutdownNow();
        }
        pool = null;
        String found = hit.get();
        log.append("probed ").append(probed.get()).append("/").append(hostList.size())
           .append(" in ").append(System.currentTimeMillis() - t0).append(" ms");
        if (found == null || cancelled.get()) return null;
        log.append("; camera at ").append(found);
        return identify(found, hitVia.get(), t0);
    }

    private Found identify(String ip, String via, long t0) {
        String fw = queryFirmware(ip);
        return new Found(ip, port, fw, CameraProfile.fromFirmware(fw), via, System.currentTimeMillis() - t0);
    }

    static boolean tcpOpen(String host, int port, int timeoutMs) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(InetAddress.getByAddress(parseIpv4OrThrow(host)), port), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static String describe(List<LocalAddress> locals) {
        if (locals.isEmpty()) return "no interfaces";
        StringBuilder sb = new StringBuilder();
        for (LocalAddress la : locals) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(la.iface);
        }
        return sb.toString();
    }

    private void progress(Listener l, String msg) {
        if (l != null && !cancelled.get()) l.onProgress(msg);
    }
}
