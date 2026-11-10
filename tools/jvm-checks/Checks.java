import fitcamx.app.AvcSps;
import fitcamx.app.CameraProfile;
import fitcamx.app.LanDiscovery;
import fitcamx.app.Mp4Probe;
import fitcamx.app.NovatekCgi;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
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
        sps();
        mp4();
        ap3029();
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
        String[] never = { "3003", "3004", "3010", "3011", "3013", "3018", "3032", "3033", "4003", "4004", "9222" };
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

    static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) b[i] = (byte) v[i];
        return b;
    }

    static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int o = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, out, o, p.length); o += p.length; }
        return out;
    }

    static void sps() {
        // csd-0 as KitKat's MediaExtractor gives it: 4-byte start code, SPS High@5.1 (0x64 0x00 0x33)
        byte[] sps4 = bytes(0, 0, 0, 1, 0x67, 0x64, 0x00, 0x33, 0xac, 0x34, 0xc8, 0x07, 0x80, 0x22, 0x7e, 0x5c);
        byte[] a = sps4.clone();
        eq(51, AvcSps.firstLevel(ByteBuffer.wrap(a), 0, a.length), "level read");
        eq(1, AvcSps.capLevel(a, 0, a.length, AvcSps.VPU_MAX_LEVEL), "4-byte start code patched");
        eq(40, a[7] & 0xff, "level byte now 40");
        eq(0x64, a[5] & 0xff, "profile untouched");
        eq(0x00, a[6] & 0xff, "constraints untouched");
        for (int i = 0; i < a.length; i++) if (i != 7) eq(sps4[i], a[i], "byte " + i + " untouched");
        eq(0, AvcSps.capLevel(a, 0, a.length, AvcSps.VPU_MAX_LEVEL), "idempotent");

        // 3-byte start code
        byte[] b = bytes(0, 0, 1, 0x67, 0x64, 0x00, 0x33, 0xac);
        eq(1, AvcSps.capLevel(b, 0, b.length, 40), "3-byte start code patched");
        eq(40, b[6] & 0xff, "3-byte level");

        // in-band access unit: AUD, SPS, PPS, IDR slice; ref nal_ref_idc bits set (0x27 = type 7)
        byte[] aud = bytes(0, 0, 0, 1, 0x09, 0xf0);
        byte[] sps = bytes(0, 0, 0, 1, 0x27, 0x64, 0x00, 0x33, 0xac);
        byte[] pps = bytes(0, 0, 0, 1, 0x68, 0xee, 0x3c, 0x80);
        byte[] idr = bytes(0, 0, 1, 0x65, 0x88, 0x84, 0x00, 0x33, 0x01, 0x02);   // 0x33 in slice data must stay
        byte[] au = concat(aud, sps, pps, idr);
        eq(1, AvcSps.capLevel(au, 0, au.length, 40), "one SPS among several NALs");
        eq(40, au[aud.length + 7] & 0xff, "in-band SPS level");
        eq(0x33, au[aud.length + sps.length + pps.length + 7] & 0xff, "slice byte untouched");

        // two SPS in one buffer, offset/length window, lower level left alone
        byte[] two = concat(sps4, sps4.clone());
        eq(2, AvcSps.capLevel(two, 0, two.length, 40), "two SPS");
        byte[] win = concat(sps4, sps4.clone());
        eq(1, AvcSps.capLevel(win, sps4.length, sps4.length, 40), "offset window patches only the second");
        eq(51, win[7] & 0xff, "first outside window untouched");
        byte[] low = bytes(0, 0, 0, 1, 0x67, 0x4d, 0x40, 0x1f, 0x9a);
        eq(0, AvcSps.capLevel(low, 0, low.length, 40), "level 3.1 left alone");
        eq(0x1f, low[7] & 0xff, "level 3.1 kept");

        // truncated SPS (level byte missing), PPS-only, empty and null
        byte[] trunc = bytes(0, 0, 0, 1, 0x67, 0x64, 0x00);
        eq(0, AvcSps.capLevel(trunc, 0, trunc.length, 40), "truncated SPS");
        eq(0, AvcSps.capLevel(pps.clone(), 0, pps.length, 40), "no SPS");
        eq(0, AvcSps.capLevel(new byte[0], 0, 0, 40), "empty");
        eq(0, AvcSps.capLevel((byte[]) null, 0, 10, 40), "null");

        // direct buffer (MediaCodec input buffers are direct), position untouched
        ByteBuffer d = ByteBuffer.allocateDirect(64);
        d.put(concat(aud, sps, pps, idr));   // sps[] itself is still level 51
        int pos = d.position();
        eq(1, AvcSps.capLevel(d, 0, au.length, 40), "direct buffer");
        eq(pos, d.position(), "position untouched");
        eq(40, d.get(aud.length + 7) & 0xff, "direct buffer level");

        check(AvcSps.fitsVpu("video/avc", 1920, 1080), "1080p avc fits");
        check(AvcSps.fitsVpu("video/avc", 1920, 1088), "1088 fits");
        check(AvcSps.fitsVpu("video/avc", 1280, 720), "720p fits");
        check(!AvcSps.fitsVpu("video/avc", 2560, 1440), "1440p does not");
        check(!AvcSps.fitsVpu("video/hevc", 1920, 1080), "hevc does not");
        check(!AvcSps.fitsVpu("video/notsupported", 1920, 1080), "notsupported does not");
        check(!AvcSps.fitsVpu("video/avc", 0, 0), "unknown size does not");
    }

    // ---------------------------------------------------------------- MP4 probe

    static byte[] box(String type, byte[]... children) {
        byte[] body = concat(children);
        byte[] b = new byte[8 + body.length];
        int n = b.length;
        b[0] = (byte) (n >>> 24); b[1] = (byte) (n >>> 16); b[2] = (byte) (n >>> 8); b[3] = (byte) n;
        for (int i = 0; i < 4; i++) b[4 + i] = (byte) type.charAt(i);
        System.arraycopy(body, 0, b, 8, body.length);
        return b;
    }

    /** stsd with one visual sample entry of the given fourcc and size (plus an mp4a track first if audioFirst). */
    static byte[] moov(String fourcc, int w, int h, boolean audioFirst) {
        byte[] entry = new byte[86];
        int n = entry.length;
        entry[0] = (byte) (n >>> 24); entry[1] = (byte) (n >>> 16); entry[2] = (byte) (n >>> 8); entry[3] = (byte) n;
        for (int i = 0; i < 4; i++) entry[4 + i] = (byte) fourcc.charAt(i);
        entry[32] = (byte) (w >>> 8); entry[33] = (byte) w; entry[34] = (byte) (h >>> 8); entry[35] = (byte) h;
        byte[] stsd = box("stsd", new byte[] { 0, 0, 0, 0, 0, 0, 0, 1 }, entry);
        byte[] video = box("trak", box("mdia", box("minf", box("stbl", stsd))));
        byte[] audioEntry = new byte[36];
        audioEntry[3] = 36; audioEntry[4] = 'm'; audioEntry[5] = 'p'; audioEntry[6] = '4'; audioEntry[7] = 'a';
        audioEntry[32] = 0x12; audioEntry[34] = 0x34;   // must not be taken as a size
        byte[] audio = box("trak", box("mdia", box("minf", box("stbl", box("stsd", new byte[] { 0, 0, 0, 0, 0, 0, 0, 1 }, audioEntry, new byte[16])))));
        return box("moov", box("mvhd", new byte[100]), audioFirst ? audio : new byte[0], video, audioFirst ? new byte[0] : audio);
    }

    static byte[] file(int mdatBytes, byte[]... tail) {
        return concat(box("ftyp", "isom".getBytes(), new byte[4], "isomavc1".getBytes()), box("mdat", new byte[mdatBytes]), concat(tail));
    }

    static Mp4Probe.RangeReader reader(final byte[] f) {
        return new Mp4Probe.RangeReader() {
            public byte[] read(long off, int len) {
                int o = (int) Math.min(off, f.length);
                return java.util.Arrays.copyOfRange(f, o, (int) Math.min(f.length, off + len));
            }
        };
    }

    static void mp4() throws Exception {
        Mp4Probe.Result r = Mp4Probe.probe(reader(file(300000, moov("avc1", 2560, 1440, false))));
        eq(Mp4Probe.VideoCodec.H264, r.codec, "moov at end: avc1");
        eq(2560, r.width, "width");
        eq(1440, r.height, "height");
        check(Mp4Probe.isFullRateH264(r), "1440p H.264 plays full rate");
        r = Mp4Probe.probe(reader(file(300000, moov("hvc1", 2560, 1440, true))));
        eq(Mp4Probe.VideoCodec.HEVC, r.codec, "hvc1 after an audio track");
        check(!Mp4Probe.isFullRateH264(r), "HEVC keeps the slideshow");
        eq(Mp4Probe.VideoCodec.HEVC, Mp4Probe.probe(reader(file(1000, moov("hev1", 1920, 1080, false)))).codec, "hev1");
        r = Mp4Probe.probe(reader(file(300000, box("free", new byte[40]), moov("avc1", 1920, 1080, false))));
        eq(Mp4Probe.VideoCodec.H264, r.codec, "free box between mdat and moov");
        r = Mp4Probe.probe(reader(concat(box("ftyp", new byte[16]), moov("avc1", 1280, 720, false), box("mdat", new byte[100000]))));
        eq(Mp4Probe.VideoCodec.H264, r.codec, "fast-start moov in the head");
        eq(1280, r.width, "fast-start width");
        check(!Mp4Probe.isFullRateH264(new Mp4Probe.Result(Mp4Probe.VideoCodec.H264, "avc1", 3840, 2160)), "4K H.264 keeps the slideshow");
        check(!Mp4Probe.isFullRateH264(null), "unknown keeps the slideshow");
        check(!Mp4Probe.isFullRateH264(Mp4Probe.UNKNOWN), "UNKNOWN keeps the slideshow");

        // 64-bit mdat size
        byte[] big = box("mdat", new byte[8 + 200000]);
        long n = big.length;
        big[0] = 0; big[1] = 0; big[2] = 0; big[3] = 1;
        for (int i = 0; i < 8; i++) big[8 + i] = (byte) (n >>> (56 - 8 * i));
        eq(Mp4Probe.VideoCodec.H264, Mp4Probe.probe(reader(concat(box("ftyp", new byte[16]), big, moov("avc1", 1920, 1080, false)))).codec, "64-bit mdat size");

        // malformed / open-ended / no moov / failing reader
        byte[] open = concat(box("ftyp", new byte[16]), new byte[] { 0, 0, 0, 0, 'm', 'd', 'a', 't' }, new byte[1000]);
        eq(Mp4Probe.VideoCodec.UNKNOWN, Mp4Probe.probe(reader(open)).codec, "size-0 mdat");
        eq(Mp4Probe.VideoCodec.UNKNOWN, Mp4Probe.probe(reader(file(1000))).codec, "no moov");
        eq(Mp4Probe.VideoCodec.UNKNOWN, Mp4Probe.probe(reader(new byte[] { 0, 0, 0, 3, 'f', 't', 'y', 'p' })).codec, "box size < 8");
        eq(Mp4Probe.VideoCodec.UNKNOWN, Mp4Probe.probe(new Mp4Probe.RangeReader() {
            public byte[] read(long o, int l) throws Exception { throw new Exception("network down"); }
        }).codec, "reader failure");

        // real camera moov boxes (first 1 KB of each)
        String dir = System.getProperty("fixtures");
        Object[][] real = {
            { "20261109234210_074729R.moov.head", Mp4Probe.VideoCodec.H264, 1920, 1080 },
            { "20261109235704_074732F.moov.head", Mp4Probe.VideoCodec.H264, 2560, 1440 },
            { "20261108160421_074377F.moov.head", Mp4Probe.VideoCodec.HEVC, 2560, 1440 },
        };
        for (Object[] x : real) {
            byte[] moov = Files.readAllBytes(new File(dir, (String) x[0]).toPath());
            Mp4Probe.Result rr = Mp4Probe.findVideoSampleEntry(moov);
            eq(x[1], rr.codec, x[0] + " codec");
            eq(x[2], rr.width, x[0] + " width");
            eq(x[3], rr.height, x[0] + " height");
            // and as the tail of a file whose mdat pushes moov past the first 64 KB
            eq(x[1], Mp4Probe.probe(reader(file(100000, moov))).codec, x[0] + " via probe");
        }

        // over HTTP with Range (206), a fake camera file server on localhost
        final byte[] f = file(150000, moov("avc1", 2560, 1440, false));
        final ServerSocket ss = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        final List<String> ranges = Collections.synchronizedList(new ArrayList<String>());
        Thread t = new Thread(new Runnable() {
            public void run() {
                while (!ss.isClosed()) {
                    try (Socket s = ss.accept()) {
                        BufferedReader rd = new BufferedReader(new InputStreamReader(s.getInputStream(), "ISO-8859-1"));
                        String line, range = null;
                        rd.readLine();
                        while ((line = rd.readLine()) != null && !line.isEmpty()) {
                            if (line.toLowerCase().startsWith("range: bytes=")) range = line.substring(13);
                        }
                        ranges.add(String.valueOf(range));
                        OutputStream o = s.getOutputStream();
                        String[] p = range.split("-");
                        int a = Integer.parseInt(p[0]);
                        int b = Math.min(f.length - 1, Integer.parseInt(p[1]));
                        o.write(("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes " + a + "-" + b + "/" + f.length
                                + "\r\nContent-Length: " + (b - a + 1) + "\r\n\r\n").getBytes("ISO-8859-1"));
                        o.write(f, a, b - a + 1);
                    } catch (Exception e) {
                        // closed
                    }
                }
            }
        });
        t.setDaemon(true);
        t.start();
        String url = "http://127.0.0.1:" + ss.getLocalPort() + "/DCIM/Movie/2026_1110_120000_0001F.MP4";
        r = Mp4Probe.probe(Mp4Probe.forSource(url));
        eq(Mp4Probe.VideoCodec.H264, r.codec, "HTTP Range probe");
        eq(2560, r.width, "HTTP Range probe width");
        eq(2, ranges.size(), "two Range requests");
        eq("0-65535", ranges.get(0), "head range");
        ss.close();

        // local file reader
        File tmp = File.createTempFile("probe", ".mp4");
        tmp.deleteOnExit();
        try (FileOutputStream fo = new FileOutputStream(tmp)) { fo.write(file(90000, moov("hvc1", 2560, 1440, true))); }
        eq(Mp4Probe.VideoCodec.HEVC, Mp4Probe.probe(Mp4Probe.forSource(tmp.getAbsolutePath())).codec, "local file probe");
    }

    static void ap3029() {
        String x = "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n<LIST>\n<SSID>VIOFO_A129_PLUS_1234</SSID>\n<PASSPHRASE>s3cret pass:1</PASSPHRASE>\n</LIST>\n";
        String[] c = NovatekCgi.parseSsidPassphrase(x);
        check(c != null, "3029 parsed");
        eq("VIOFO_A129_PLUS_1234", c[0], "3029 ssid");
        check("s3cret pass:1".equals(c[1]), "3029 passphrase kept verbatim");
        eq(null, NovatekCgi.parseSsidPassphrase("<LIST><SSID>x</SSID></LIST>"), "3029 without passphrase");
        eq(null, NovatekCgi.parseSsidPassphrase(null), "3029 null");
        check(NovatekCgi.isCameraApSsid("VIOFO_A129_PLUS_1234"), "camera AP ssid");
        check(NovatekCgi.isCameraApSsid("VIOFO-A129-5678"), "camera AP ssid with dash");
        check(!NovatekCgi.isCameraApSsid("AwayTeam5816158"), "station ssid is not stored");
        check(!NovatekCgi.isCameraApSsid("VIO"), "short");
        check(!NovatekCgi.isCameraApSsid(null), "null ssid");
        check(NovatekCgi.isValidWpaPassphrase("12345678"), "8 chars ok");
        check(!NovatekCgi.isValidWpaPassphrase("1234567"), "7 chars rejected");
        check(!NovatekCgi.isValidWpaPassphrase(new String(new char[64]).replace('\0', 'a')), "64 chars rejected");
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
