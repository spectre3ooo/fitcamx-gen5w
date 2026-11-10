package viofostation;

import android.net.DhcpInfo;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.os.IBinder;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Head-unit CLI (run as root via app_process) that:
 *  1. records the Wi-Fi state (CarPlay hotspot mode etc.),
 *  2. turns the hotspot off and joins the VIOFO dashcam's own Wi-Fi as a client,
 *  3. sends the station-mode commands (3032 SSID:PASS, optional 3033, 3018),
 *  4. restores the head unit's original Wi-Fi state (always, via finally + shutdown hook),
 *  5. scans the USB-tether LAN (mobile hotspot) for the camera answering cmd=3016.
 *
 * Talks to the Gen5W IWifiManager binder directly (Hyundai adds getWifiApMode and
 * setWifiApEnabledForConnectivity). KitKat / API 19.
 */
public class Main {
    static final String CAM_IP = "192.168.1.254";
    static final int WIFI_STATE_ENABLED = 3;
    static final int AP_DISABLED = 11, AP_ENABLED = 13;

    static Object wifi;               // IWifiManager proxy
    static final SimpleDateFormat TS = new SimpleDateFormat("HH:mm:ss", Locale.US);

    // Saved state
    static boolean savedApOn;
    static int savedApMode = -1;
    static WifiConfiguration savedApConfig;
    static int savedWifiState = -1;
    static final List<Integer> savedEnabledNetIds = new ArrayList<Integer>();
    static boolean savedNetsRecorded = false;
    static int tempNetId = -1;
    static String addedRule = null;
    static volatile boolean restored = false;

    static void log(String s) {
        System.out.println(TS.format(new Date()) + " " + s);
        System.out.flush();
    }

    // ---------------------------------------------------------------- binder plumbing

    static Object wifiService() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder b = (IBinder) sm.getMethod("getService", String.class).invoke(null, "wifi");
        if (b == null) throw new IllegalStateException("wifi service not found");
        Class<?> stub = Class.forName("android.net.wifi.IWifiManager$Stub");
        return stub.getMethod("asInterface", IBinder.class).invoke(null, b);
    }

    static Object call(String name, Object... args) throws Exception {
        for (Method m : wifi.getClass().getMethods()) {
            if (m.getName().equals(name) && m.getParameterTypes().length == args.length) {
                return m.invoke(wifi, args);
            }
        }
        throw new NoSuchMethodException("IWifiManager." + name + "/" + args.length);
    }

    static int apState() throws Exception { return (Integer) call("getWifiApEnabledState"); }
    static int apMode() { try { return (Integer) call("getWifiApMode"); } catch (Exception e) { return -1; } }
    static int wifiState() throws Exception { return (Integer) call("getWifiEnabledState"); }
    static WifiInfo connInfo() throws Exception { return (WifiInfo) call("getConnectionInfo"); }
    static DhcpInfo dhcp() throws Exception { return (DhcpInfo) call("getDhcpInfo"); }

    @SuppressWarnings("unchecked")
    static List<WifiConfiguration> configured() throws Exception {
        List<WifiConfiguration> l = (List<WifiConfiguration>) call("getConfiguredNetworks");
        return l != null ? l : new ArrayList<WifiConfiguration>();
    }

    @SuppressWarnings("unchecked")
    static List<ScanResult> scanResults() throws Exception {
        List<ScanResult> l = (List<ScanResult>) call("getScanResults", "com.android.shell");
        return l != null ? l : new ArrayList<ScanResult>();
    }

    static void setAp(WifiConfiguration cfg, boolean on, int mode) throws Exception {
        if (mode == 2) {
            try { call("setWifiApEnabledForConnectivity", cfg, on); return; }
            catch (Exception e) { log("setWifiApEnabledForConnectivity failed (" + e + "), falling back"); }
        }
        call("setWifiApEnabled", cfg, on);
    }

    static boolean waitFor(String what, int seconds, Check c) throws Exception {
        for (int i = 0; i < seconds * 2; i++) {
            if (c.ok()) return true;
            Thread.sleep(500);
        }
        log("timeout waiting for " + what);
        return false;
    }
    interface Check { boolean ok() throws Exception; }

    static String ip(int i) {
        return (i & 0xff) + "." + ((i >> 8) & 0xff) + "." + ((i >> 16) & 0xff) + "." + ((i >> 24) & 0xff);
    }

    static String unquote(String s) {
        if (s != null && s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) return s.substring(1, s.length() - 1);
        return s;
    }

    // ---------------------------------------------------------------- HTTP / shell

    /**
     * Minimal HTTP/1.0 GET over a raw socket. HttpURLConnection (okhttp) can't be used under
     * app_process on this firmware: it loads conscrypt, whose libjavacrypto isn't on the path.
     */
    static String http(String url, int timeoutMs) throws Exception {
        URL u = new URL(url);
        String path = u.getFile().isEmpty() ? "/" : u.getFile();
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(InetAddress.getByName(u.getHost()), u.getPort() > 0 ? u.getPort() : 80), timeoutMs);
            s.setSoTimeout(timeoutMs + 3000);
            OutputStream out = s.getOutputStream();
            out.write(("GET " + path + " HTTP/1.0\r\nHost: " + u.getHost() + "\r\nConnection: close\r\n\r\n").getBytes("ISO-8859-1"));
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0 && buf.size() < 64000) buf.write(b, 0, n);
            String resp = buf.toString("UTF-8");
            int hdrEnd = resp.indexOf("\r\n\r\n");
            String status = resp.length() > 0 ? resp.substring(0, Math.max(0, resp.indexOf("\r\n"))) : "";
            String code = status.split(" ").length > 1 ? status.split(" ")[1] : "?";
            String body = hdrEnd >= 0 ? resp.substring(hdrEnd + 4) : resp;
            return "HTTP " + code + " " + body.trim();
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    static String cmd(String camIp, String cmd, String key, String val) {
        String url = "http://" + camIp + "/?custom=1&cmd=" + cmd + (val != null ? "&" + key + "=" + val : "");
        try {
            String r = http(url, 4000);
            log("  " + url.replaceAll("str=[^&]*:[^&]*", "str=<ssid>:<redacted>") + " -> " + r.replace('\n', ' '));
            return r;
        } catch (Exception e) {
            log("  " + url.replaceAll("str=[^&]*:[^&]*", "str=<ssid>:<redacted>") + " -> ERROR " + e);
            return null;
        }
    }

    static String sh(String command) {
        try {
            Process p = Runtime.getRuntime().exec(new String[] {"/system/bin/sh", "-c", command + " 2>&1"});
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            p.waitFor();
            return sb.toString().trim();
        } catch (Exception e) {
            return "ERROR " + e;
        }
    }

    /** Percent-encode everything except unreserved characters (the camera splits str= on ':'). */
    static String enc(String s) {
        StringBuilder sb = new StringBuilder();
        for (byte b : s.getBytes(java.nio.charset.Charset.forName("UTF-8"))) {
            int c = b & 0xff;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~') {
                sb.append((char) c);
            } else {
                sb.append(String.format("%%%02X", c));
            }
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- state save / restore

    static void saveState() throws Exception {
        savedApOn = apState() == AP_ENABLED || apState() == 12;
        savedApMode = apMode();
        try { savedApConfig = (WifiConfiguration) call("getWifiApConfiguration"); } catch (Exception ignored) {}
        savedWifiState = wifiState();
        log("saved state: apOn=" + savedApOn + " apMode=" + savedApMode
                + " apSsid=" + (savedApConfig != null ? savedApConfig.SSID : "null")
                + " wifiState=" + savedWifiState);
    }

    static void recordNetworks() throws Exception {
        savedEnabledNetIds.clear();
        for (WifiConfiguration c : configured()) {
            if (c.status != WifiConfiguration.Status.DISABLED) savedEnabledNetIds.add(c.networkId);
        }
        savedNetsRecorded = true;
        log("saved " + configured().size() + " configured networks, enabled ids " + savedEnabledNetIds);
    }

    static synchronized void restore() {
        if (restored) return;
        restored = true;
        log("restoring head unit Wi-Fi state...");
        if (addedRule != null) {
            log("  remove rule: " + sh("ip rule del " + addedRule));
            addedRule = null;
        }
        try {
            if (tempNetId >= 0) {
                try { call("disableNetwork", tempNetId); } catch (Exception ignored) {}
                try { call("disconnect"); } catch (Exception ignored) {}
                log("  removeNetwork(" + tempNetId + ") = " + call("removeNetwork", tempNetId));
            }
            if (savedNetsRecorded) {
                for (int id : savedEnabledNetIds) {
                    try { call("enableNetwork", id, false); } catch (Exception ignored) {}
                }
                try { log("  saveConfiguration = " + call("saveConfiguration")); } catch (Exception ignored) {}
            }
            if (savedApOn) {
                if (wifiState() != 1) {
                    call("setWifiEnabled", false);
                    waitFor("Wi-Fi client off", 15, new Check() { public boolean ok() throws Exception { return wifiState() == 1; } });
                }
                log("  re-enabling hotspot (mode " + savedApMode + ")");
                setAp(savedApConfig, true, savedApMode);
                boolean up = waitFor("hotspot on", 30, new Check() { public boolean ok() throws Exception { return apState() == AP_ENABLED; } });
                log("  hotspot " + (up ? "ENABLED" : "state " + apState()));
            } else if (savedWifiState == WIFI_STATE_ENABLED) {
                call("setWifiEnabled", true);
                try { call("reconnect"); } catch (Exception ignored) {}
                log("  Wi-Fi client left enabled (was a client before)");
            } else {
                call("setWifiEnabled", false);
                log("  Wi-Fi left disabled (was disabled before)");
            }
        } catch (Exception e) {
            log("  restore error: " + e);
        }
        log("restore done");
    }

    // ---------------------------------------------------------------- tether LAN scan

    static String tetherInfo(String key) {
        String s = sh("cat /data/nemesis/apps/local.usb-tether/run/status");
        for (String line : s.split("\n")) {
            if (line.startsWith(key + "=")) return line.substring(key.length() + 1).trim();
        }
        return null;
    }

    static String scanLan(final String exclude) throws Exception {
        // local.usb-tether rewrites run/status when routes change; retry briefly instead of skipping.
        String addr = tetherInfo("address");
        for (int i = 0; i < 10 && addr == null; i++) { Thread.sleep(500); addr = tetherInfo("address"); }
        if (addr == null) { log("no USB tether status; cannot scan the hotspot LAN"); return null; }
        final String prefix = addr.substring(0, addr.lastIndexOf('.') + 1);
        final AtomicReference<String> found = new AtomicReference<String>();
        ExecutorService ex = Executors.newFixedThreadPool(32);
        for (int h = 2; h < 255; h++) {
            final String host = prefix + h;
            if (host.equals(addr) || host.equals(exclude)) continue;
            ex.execute(new Runnable() { public void run() {
                if (found.get() != null) return;
                Socket s = new Socket();
                try {
                    s.connect(new InetSocketAddress(InetAddress.getByName(host), 80), 700);
                    s.close();
                    String r = http("http://" + host + "/?custom=1&cmd=3016", 2000);
                    if (r.contains("<Function>") || r.contains("<Cmd>3016")) {
                        found.compareAndSet(null, host);
                    }
                } catch (Exception ignored) {
                } finally {
                    try { s.close(); } catch (Exception ignored) {}
                }
            }});
        }
        ex.shutdown();
        ex.awaitTermination(60, TimeUnit.SECONDS);
        return found.get();
    }

    // ---------------------------------------------------------------- commands

    static void usage() {
        System.out.println(
            "usage: viofo-station status\n" +
            "       viofo-station find [--watch SECONDS]\n" +
            "       viofo-station setup --target-ssid SSID --target-pass PASS\n" +
            "                    [--cam-ssid REGEX] [--cam-pass 12345678] [--try-3033 PAR]\n" +
            "                    [--watch SECONDS] [--dry-run] [--no-3018] [--query CMD,CMD,...]\n" +
            "  setup: joins the camera's Wi-Fi (hotspot/CarPlay drops meanwhile), sends 3032 SSID:PASS\n" +
            "         (+ optional 3033&par=PAR) and 3018, restores the head unit's Wi-Fi, then watches\n" +
            "         the USB-tether LAN for the camera. --dry-run joins and queries but sends no writes.");
    }

    public static void main(String[] args) {
        int rc = 1;
        try {
            rc = run(args);
        } catch (Throwable t) {
            log("FATAL " + t);
            t.printStackTrace(System.out);
        } finally {
            if (!restored && (tempNetId >= 0 || savedApOn || addedRule != null)) restore();
        }
        System.exit(rc);
    }

    static int run(String[] a) throws Exception {
        if (a.length == 0) { usage(); return 2; }
        String mode = a[0];
        String targetSsid = null, targetPass = null, camRegex = "(?i)^VIOFO.*", camPass = "12345678", par3033 = null;
        String queryCmds = null;
        int watch = 180;
        boolean dry = false, skip3018 = false;
        for (int i = 1; i < a.length; i++) {
            String k = a[i];
            if (k.equals("--dry-run")) { dry = true; continue; }
            if (k.equals("--no-3018")) { skip3018 = true; continue; }
            if (i + 1 >= a.length) { usage(); return 2; }
            String v = a[++i];
            if (k.equals("--target-ssid")) targetSsid = v;
            else if (k.equals("--target-pass")) targetPass = v;
            else if (k.equals("--cam-ssid")) camRegex = v;
            else if (k.equals("--cam-pass")) camPass = v;
            else if (k.equals("--try-3033")) par3033 = v;
            else if (k.equals("--query")) { queryCmds = v; dry = true; }
            else if (k.equals("--watch")) watch = Integer.parseInt(v);
            else { usage(); return 2; }
        }

        wifi = wifiService();

        if (mode.equals("status")) {
            log("apState=" + apState() + " apMode=" + apMode() + " wifiState=" + wifiState());
            WifiConfiguration ap = null;
            try { ap = (WifiConfiguration) call("getWifiApConfiguration"); } catch (Exception ignored) {}
            log("apConfig ssid=" + (ap != null ? ap.SSID : "null"));
            log("conn=" + connInfo());
            log("tether iface=" + tetherInfo("iface") + " addr=" + tetherInfo("address"));
            return 0;
        }

        if (mode.equals("find")) {
            long end = System.currentTimeMillis() + Math.max(1, watch) * 1000L;
            do {
                String cam = scanLan(null);
                if (cam != null) {
                    log("FOUND camera on hotspot LAN: " + cam);
                    cmd(cam, "3012", null, null);
                    return 0;
                }
                log("no camera on the hotspot LAN yet");
            } while (System.currentTimeMillis() < end && sleepTrue(5000));
            return 1;
        }

        if (!mode.equals("setup")) { usage(); return 2; }
        if (!dry && (targetSsid == null || targetPass == null)) {
            log("setup needs --target-ssid and --target-pass (or --dry-run)");
            return 2;
        }
        if (targetSsid != null && targetSsid.indexOf(':') >= 0) {
            log("SSID contains ':' which the camera uses as the SSID:PASS separator; aborting");
            return 2;
        }

        Runtime.getRuntime().addShutdownHook(new Thread() { public void run() { restore(); } });
        saveState();

        // 1. hotspot off
        if (savedApOn) {
            log("turning hotspot off (wireless CarPlay will drop until restore)");
            setAp(null, false, savedApMode);
            if (!waitFor("hotspot off", 20, new Check() { public boolean ok() throws Exception { return apState() == AP_DISABLED; } })) return 1;
        }
        // 2. Wi-Fi client on
        if (wifiState() != WIFI_STATE_ENABLED) {
            log("enabling Wi-Fi client");
            call("setWifiEnabled", true);
            if (!waitFor("Wi-Fi client on", 25, new Check() { public boolean ok() throws Exception { return wifiState() == WIFI_STATE_ENABLED; } })) return 1;
        }
        Thread.sleep(1500);
        recordNetworks();

        // 3. scan for the camera
        final Pattern camPat = Pattern.compile(camRegex);
        String camSsid = null;
        for (int i = 0; i < 12 && camSsid == null; i++) {
            try { call("startScan", (Object) null); } catch (Exception e) { log("startScan: " + e); }
            Thread.sleep(3000);
            List<String> seen = new ArrayList<String>();
            for (ScanResult r : scanResults()) {
                seen.add(r.SSID + "(" + r.level + "dBm," + r.frequency + "MHz" + (r.capabilities != null ? "," + r.capabilities : "") + ")");
                if (r.SSID != null && camPat.matcher(r.SSID).matches()) {
                    if (camSsid != null && !camSsid.equals(r.SSID)) {
                        log("more than one camera SSID matches (" + camSsid + ", " + r.SSID + "); use --cam-ssid");
                        return 1;
                    }
                    camSsid = r.SSID;
                }
            }
            log("scan " + (i + 1) + ": " + seen);
        }
        if (camSsid == null) { log("no camera SSID matching " + camRegex + " (is the camera's Wi-Fi on?)"); return 1; }
        log("camera SSID: " + camSsid);

        // 4. join it
        WifiConfiguration c = new WifiConfiguration();
        c.SSID = "\"" + camSsid + "\"";
        c.preSharedKey = "\"" + camPass + "\"";
        c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
        tempNetId = (Integer) call("addOrUpdateNetwork", c);
        if (tempNetId < 0) { log("addOrUpdateNetwork failed"); return 1; }
        log("added temp network id " + tempNetId + "; enableNetwork = " + call("enableNetwork", tempNetId, true));
        try { call("reconnect"); } catch (Exception ignored) {}
        final String want = camSsid;
        boolean joined = waitFor("camera association + DHCP", 45, new Check() { public boolean ok() throws Exception {
            WifiInfo w = connInfo();
            DhcpInfo d = dhcp();
            return w != null && want.equals(unquote(w.getSSID())) && d != null && d.ipAddress != 0;
        }});
        if (!joined) { log("conn=" + connInfo()); return 1; }
        DhcpInfo d = dhcp();
        String myIp = ip(d.ipAddress);
        String camIp = d.gateway != 0 ? ip(d.gateway) : CAM_IP;
        log("joined " + camSsid + ": head unit " + myIp + ", camera " + camIp);

        // Make sure traffic to the camera subnet uses wlan0 (local.usb-tether's pref 5300 table 70 only
        // mirrors main periodically).
        String subnet = myIp.substring(0, myIp.lastIndexOf('.')) + ".0/24";
        addedRule = "to " + subnet + " lookup main pref 5190";
        log("add rule: " + sh("ip rule add " + addedRule) + " (" + addedRule + ")");

        // 5. talk to the camera
        String hb = null;
        for (int i = 0; i < 10 && hb == null; i++) {
            hb = cmd(camIp, "3016", null, null);
            if (hb == null) Thread.sleep(1500);
        }
        if (hb == null) { log("camera did not answer cmd=3016"); return 1; }
        cmd(camIp, "3012", null, null);   // firmware version
        cmd(camIp, "3029", null, null);   // its own AP SSID/password

        if (dry) {
            if (queryCmds != null) {
                for (String q : queryCmds.split(",")) {
                    if (q.trim().matches("\\d+")) cmd(camIp, q.trim(), null, null);
                }
            }
            log("dry run: no settings written");
        } else {
            cmd(camIp, "2001", "par", "0");                       // stop recording (menu writes need it)
            Thread.sleep(800);
            String r3032 = cmd(camIp, "3032", "str", enc(targetSsid) + ":" + enc(targetPass));
            if (r3032 == null || !r3032.contains("<Status>0</Status>")) {
                log("WARNING: 3032 did not return Status 0");
            }
            if (par3033 != null) {
                cmd(camIp, "3033", "par", par3033);
                // 3033 only changes the live (RAM) setting; confirm it took before any Wi-Fi restart.
                String st = cmd(camIp, "3014", null, null);
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("<Cmd>3033</Cmd>\\s*<Status>(\\d+)</Status>").matcher(st != null ? st : "");
                log("network mode (3033) now reads " + (m.find() ? m.group(1) : "?"));
            }
            cmd(camIp, "2001", "par", "1");                       // resume recording
            Thread.sleep(500);
            if (!skip3018) cmd(camIp, "3018", null, null);       // restart Wi-Fi (may drop us)
            else log("skipping 3018 (Wi-Fi restart)");
        }

        // 6. restore the head unit and look for the camera on the hotspot LAN
        Thread.sleep(2000);
        restore();
        if (dry) return 0;

        log(skip3018 ? "NOW turn the camera's Wi-Fi OFF with its button, wait ~3 s, then turn it back ON"
                     : "now enable station mode on the camera if needed (A329: hold MIC + Wi-Fi; A129: long-press MIC)");
        log("watching the hotspot LAN for up to " + watch + " s...");
        long end = System.currentTimeMillis() + watch * 1000L;
        while (System.currentTimeMillis() < end) {
            String cam = scanLan(null);
            if (cam != null) {
                log("FOUND camera on hotspot LAN: " + cam);
                cmd(cam, "3012", null, null);
                return 0;
            }
            log("not on the hotspot LAN yet");
            Thread.sleep(5000);
        }
        log("camera did not appear on the hotspot LAN within " + watch + " s");
        return 1;
    }

    static boolean sleepTrue(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
        return true;
    }
}
