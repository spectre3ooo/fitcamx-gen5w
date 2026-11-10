import fitcamx.app.CameraProfile;
import fitcamx.app.LanDiscovery;
import fitcamx.app.NovatekCgi;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Plain-JVM checks, run by tools/jvm-checks/run.sh. Exits 1 on the first failure. */
public class Checks {
    static int passed = 0;

    static void check(boolean ok, String what) {
        if (!ok) {
            System.out.println("FAIL: " + what);
            System.exit(1);
        }
        passed++;
    }

    static void eq(Object want, Object got, String what) {
        check(want == null ? got == null : want.equals(got), what + " (want " + want + ", got " + got + ")");
    }

    public static void main(String[] args) throws Exception {
        profiles();
        parsing();
        safety();
        subnets();
        fakeCamera();
        System.out.println("OK: " + passed + " JVM checks passed");
    }

    static void profiles() {
        eq(CameraProfile.VIOFO_A129, CameraProfile.fromFirmware("A129Plus_V2.0.20241016 Rear: V1"), "fw A129Plus");
        eq(CameraProfile.VIOFO_A129, CameraProfile.fromFirmware("A129_V1.9_20200101"), "fw A129");
        eq(CameraProfile.VIOFO_A129, CameraProfile.fromFirmware("a129plus_v2"), "fw lower case");
        eq(CameraProfile.FITCAMX, CameraProfile.fromFirmware("NT96675_FITCAMX_V1.2"), "fw other");
        eq(CameraProfile.FITCAMX, CameraProfile.fromFirmware(""), "fw empty");
        eq(CameraProfile.FITCAMX, CameraProfile.fromFirmware(null), "fw null");
        eq(CameraProfile.VIOFO_A129, CameraProfile.fromSsid("VIOFO_A129_PLUS_1234"), "ssid VIOFO");
        eq(CameraProfile.FITCAMX, CameraProfile.fromSsid("CAR_CAM_1234"), "ssid FITCAMX");
        check(CameraProfile.VIOFO_A129.supportsResolutionPicker && !CameraProfile.VIOFO_A129.supportsResolutionToggle, "VIOFO uses the picker");
        check(!CameraProfile.FITCAMX.supportsResolutionPicker && CameraProfile.FITCAMX.supportsResolutionToggle, "FITCAMX keeps the toggle");
        check(!CameraProfile.VIOFO_A129.supportsEmergencyLock, "VIOFO lock disabled");
    }

    static final String X3012 = "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n<Function>\n<Cmd>3012</Cmd>\n<Status>0</Status>\n<String>A129Plus_V2.0.20241016 Rear: V1</String>\n</Function>\n";
    static final String X3014 = "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n<Function>\n<Cmd>2002</Cmd>\n<Status>1</Status>\n<Cmd>2007</Cmd>\n<Status>0</Status>\n<Cmd>2001</Cmd>\n<Status>1</Status>\n<Cmd>3033</Cmd>\n<Status>1</Status>\n</Function>\n";
    // Indices 0, 1, 2, 6 and 7 match the A129 Plus capture; the other names are synthetic.
    static final String[] SIZES = {
        "2560x1600P 30fps", "2560x1440P 60fps", "2560x1440P 30fps", "2304x1296P 60fps", "2304x1296P 30fps",
        "1920x1080P 60fps HDR", "1920x1080P 60fps", "1920x1080P 30fps", "1920x1080P 30fps HDR", "1280x720P 60fps", "1280x720P 30fps" };

    static String x3030() {
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n<LIST>\n");
        for (int i = 0; i < SIZES.length; i++) {
            if (i == 3) {   // tag order swapped on one entry
                sb.append("<Item>\n<Index>").append(i).append("</Index>\n<Name>").append(SIZES[i]).append("</Name>\n<Type>1</Type>\n</Item>\n");
            } else {
                sb.append("<Item>\n<Name>").append(SIZES[i]).append("</Name>\n<Index>").append(i).append("</Index>\n<Type>1</Type>\n</Item>\n");
            }
        }
        sb.append("<Item><Name>broken</Name></Item>\n<Item><Name>dup</Name><Index>1</Index></Item>\n</LIST>\n");
        return sb.toString();
    }

    static void parsing() {
        eq("A129Plus_V2.0.20241016 Rear: V1", NovatekCgi.parseFirmwareString(X3012), "3012 string");
        eq(null, NovatekCgi.parseFirmwareString("<Function><Status>0</Status></Function>"), "3012 without String");
        eq(1, NovatekCgi.parseSettingValue(X3014, "2002"), "3014 2002");
        eq(0, NovatekCgi.parseSettingValue(X3014, "2007"), "3014 2007");
        eq(-1, NovatekCgi.parseSettingValue(X3014, "9999"), "3014 missing");
        eq(-1, NovatekCgi.parseSettingValue(null, "2002"), "3014 null");

        List<NovatekCgi.MovieSize> sizes = NovatekCgi.parseMovieSizes(x3030());
        eq(11, sizes.size(), "3030 count (broken and duplicate entries skipped)");
        for (int i = 0; i < SIZES.length; i++) {
            eq(i, sizes.get(i).index, "3030 index " + i);
            eq(SIZES[i], sizes.get(i).name, "3030 name " + i);
        }
        eq("2560x1440P 60fps", NovatekCgi.movieSizeName(sizes, 1), "current name");
        eq("1920x1080P 60fps", NovatekCgi.movieSizeName(sizes, 6), "index 6");
        eq(null, NovatekCgi.movieSizeName(sizes, 42), "unknown index");
        eq(0, NovatekCgi.parseMovieSizes("<Function><Status>-256</Status></Function>").size(), "3030 unsupported");
        eq(0, NovatekCgi.parseMovieSizes(null).size(), "3030 null");

        check(NovatekCgi.isHeartbeatResponse("<?xml?>\n<Function>\n<Cmd>3016</Cmd>\n<Status>0</Status>\n</Function>"), "3016 ok");
        check(!NovatekCgi.isHeartbeatResponse("<html><body>ROUTER</body></html>"), "router page is not a camera");
        check(!NovatekCgi.isHeartbeatResponse(null), "null heartbeat");
    }

    static void safety() {
        String[] never = { "3003", "3004", "3010", "3011", "3013", "3018", "3032", "3033", "4003", "4004" };
        for (CameraProfile p : CameraProfile.values()) {
            for (String c : never) check(NovatekCgi.isForbidden(c, p), c + " forbidden for " + p);
            for (String c : new String[] { "2001", "2002", "2007", "2015", "2017", "2019", "3001", "3005", "3006", "3012", "3014", "3015", "3016", "3028", "3030" }) {
                check(!NovatekCgi.isForbidden(c, p), c + " allowed for " + p);
            }
        }
        check(NovatekCgi.isForbidden("2011", CameraProfile.VIOFO_A129), "2011 forbidden for VIOFO");
        check(!NovatekCgi.isForbidden("2011", CameraProfile.FITCAMX), "2011 still allowed for FITCAMX lock");
        check(NovatekCgi.isForbidden(" 3018 ", CameraProfile.FITCAMX), "whitespace-padded 3018");
        check(NovatekCgi.isForbidden(null, CameraProfile.FITCAMX), "null cmd");
    }

    static void subnets() {
        for (String n : new String[] { "eth0", "eth2", "usb0", "rndis0", "bnep0" }) check(LanDiscovery.isCandidateInterface(n), n + " scanned");
        for (String n : new String[] { "wlan0", "wlan1", "p2p0", "ap0", "lo", "tailscale0", "tun0", "rmnet0", "rmnet_data0", "dummy0", "sit0", "", null }) {
            check(!LanDiscovery.isCandidateInterface(n), n + " skipped");
        }

        List<String> h = LanDiscovery.hostsToScan("192.168.200.134", 24);
        eq(253, h.size(), "/24 host count");
        eq("192.168.200.1", h.get(0), "/24 first");
        eq("192.168.200.254", h.get(h.size() - 1), "/24 last");
        check(h.contains("192.168.200.43") && !h.contains("192.168.200.134"), "/24 includes camera, excludes self");
        check(!h.contains("192.168.200.0") && !h.contains("192.168.200.255"), "/24 excludes network/broadcast");
        eq(253, LanDiscovery.hostsToScan("10.1.2.3", 16).size(), "/16 is clamped to the /24");
        check(LanDiscovery.hostsToScan("10.1.2.3", 16).contains("10.1.2.200"), "/16 clamp keeps own /24");
        List<String> h28 = LanDiscovery.hostsToScan("192.168.200.134", 28);
        eq(13, h28.size(), "/28 host count");
        eq("192.168.200.129", h28.get(0), "/28 first");
        eq("192.168.200.142", h28.get(12), "/28 last");
        eq(0, LanDiscovery.hostsToScan("192.168.200.134", 31).size(), "/31 nothing");
        eq(0, LanDiscovery.hostsToScan("192.168.200.134", 32).size(), "/32 nothing");
        eq(253, LanDiscovery.hostsToScan("192.168.200.134", 128).size(), "junk prefix as /24");
        eq(253, LanDiscovery.hostsToScan("192.168.200.134", -1).size(), "unknown prefix as /24");
        eq(0, LanDiscovery.hostsToScan("not.an.ip", 24).size(), "bad address");
        eq(null, LanDiscovery.parseIpv4("192.168.1.256"), "octet > 255");
        eq(null, LanDiscovery.parseIpv4("192.168.1"), "3 octets");
        eq("192.168.1.254", LanDiscovery.ipToString(LanDiscovery.parseIpv4("192.168.1.254")), "ip round trip");
        check(LanDiscovery.inScanRange("192.168.200.43", new LanDiscovery.LocalAddress("eth2", "192.168.200.134", 24)), "in range");
        check(!LanDiscovery.inScanRange("192.168.201.43", new LanDiscovery.LocalAddress("eth2", "192.168.200.134", 24)), "out of range");

        // Real interfaces of this machine: whatever is listed must pass the filter
        List<LanDiscovery.LocalAddress> skipped = new ArrayList<LanDiscovery.LocalAddress>();
        for (LanDiscovery.LocalAddress la : LanDiscovery.listLocalAddresses(skipped)) {
            check(LanDiscovery.isCandidateInterface(la.iface), "listed " + la);
        }
        for (LanDiscovery.LocalAddress la : skipped) check(!LanDiscovery.isCandidateInterface(la.iface), "skipped " + la);
    }

    /** A fake camera on 127.0.0.1 that records every request path. */
    static final class FakeServer implements Runnable {
        final ServerSocket ss;
        final boolean camera;
        final List<String> paths = Collections.synchronizedList(new ArrayList<String>());

        FakeServer(boolean camera) throws Exception {
            this.camera = camera;
            ss = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
            Thread t = new Thread(this);
            t.setDaemon(true);
            t.start();
        }

        public void run() {
            while (true) {
                try (Socket s = ss.accept()) {
                    BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), "ISO-8859-1"));
                    String line = r.readLine();
                    String path = line != null && line.split(" ").length > 1 ? line.split(" ")[1] : "";
                    paths.add(path);
                    while ((line = r.readLine()) != null && !line.isEmpty()) {}
                    String body;
                    if (!camera) body = "<html><body>ROUTER</body></html>";
                    else if (path.contains("cmd=3016")) body = "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n<Function>\n<Cmd>3016</Cmd>\n<Status>0</Status>\n</Function>\n";
                    else if (path.contains("cmd=3012")) body = X3012;
                    else body = "<Function><Status>-256</Status></Function>";
                    OutputStream o = s.getOutputStream();
                    o.write(("HTTP/1.1 200 OK\r\nContent-Type: text/xml\r\nContent-Length: " + body.length() + "\r\n\r\n" + body).getBytes("ISO-8859-1"));
                    o.flush();
                } catch (Exception e) {
                    if (ss.isClosed()) return;
                }
            }
        }
    }

    static void fakeCamera() throws Exception {
        FakeServer cam = new FakeServer(true);
        LanDiscovery d = new LanDiscovery(cam.ss.getLocalPort());
        check(d.isCamera("127.0.0.1", 500), "fake camera answers 3016");
        eq("A129Plus_V2.0.20241016 Rear: V1", d.queryFirmware("127.0.0.1"), "fake camera firmware");

        // Last known IP path: loopback is never scanned, so this exercises step 1 only
        StringBuilder log = new StringBuilder();
        LanDiscovery.Found f = d.discover("127.0.0.1", null, log);
        check(f != null, "discover via last known IP: " + log);
        eq("127.0.0.1", f.ip, "found ip");
        eq(CameraProfile.VIOFO_A129, f.profile, "profile from firmware");
        eq("last known IP", f.via, "found via");
        check(f.elapsedMs < LanDiscovery.TOTAL_BUDGET_MS, "within budget");
        for (String p : cam.paths) {
            check(p.equals("/?custom=1&cmd=3016") || p.equals("/?custom=1&cmd=3012"), "discovery sent only 3016/3012: " + p);
        }

        FakeServer router = new FakeServer(false);
        LanDiscovery r = new LanDiscovery(router.ss.getLocalPort());
        check(!r.isCamera("127.0.0.1", 500), "router web page is not a camera");

        // Closed port: fails fast
        ServerSocket tmp = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        int closed = tmp.getLocalPort();
        tmp.close();
        long t0 = System.currentTimeMillis();
        check(!new LanDiscovery(closed).isCamera("127.0.0.1", 500), "closed port is not a camera");
        check(System.currentTimeMillis() - t0 < 2000, "closed port fails fast");
        cam.ss.close();
        router.ss.close();
    }
}
