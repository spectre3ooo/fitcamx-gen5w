package fitcamx.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java helpers for the Novatek {@code /?custom=1&cmd=N} CGI protocol: response
 * parsing and the list of commands this app must never send. No Android imports, so
 * the logic can be checked on a plain JVM (see tools/jvm-checks).
 */
public final class NovatekCgi {
    private NovatekCgi() {}

    /**
     * Commands that are destructive or cut the camera off the network, for every profile.
     * None of them is part of any app flow; {@link CameraClient#sendCgiCustom} refuses them.
     */
    private static final Set<String> FORBIDDEN_ALWAYS = Collections.unmodifiableSet(new HashSet<String>(java.util.Arrays.asList(
            "3003", // set Wi-Fi SSID
            "3004", // set Wi-Fi passphrase
            "3010", // format SD card
            "3011", // factory reset
            "3013", // firmware update
            "3018", // restart Wi-Fi (reboots the A129 Plus)
            "3032", // send station SSID:passphrase
            "3033", // switch Wi-Fi AP / station mode
            "4003", // delete one file
            "4004", // delete all files
            "9222"  // VIOFO video codec (H.264 / H.265) switch
    )));

    /** Commands whose FITCAMX meaning differs on VIOFO (2011 = G-sensor sensitivity there). */
    private static final Set<String> FORBIDDEN_VIOFO = Collections.unmodifiableSet(new HashSet<String>(java.util.Arrays.asList(
            "2011"
    )));

    public static boolean isForbidden(String cmd, CameraProfile profile) {
        if (cmd == null) return true;
        String c = cmd.trim();
        if (FORBIDDEN_ALWAYS.contains(c)) return true;
        return profile == CameraProfile.VIOFO_A129 && FORBIDDEN_VIOFO.contains(c);
    }

    /** True if an HTTP body looks like a Novatek answer to cmd=3016 (heartbeat). */
    public static boolean isHeartbeatResponse(String body) {
        if (body == null) return false;
        return body.contains("<Function>") || body.contains("<Cmd>3016</Cmd>");
    }

    /** Firmware string from a cmd=3012 answer, e.g. "A129Plus_V2.0.20241016 Rear: V1". */
    public static String parseFirmwareString(String xml) {
        if (xml == null) return null;
        Matcher m = Pattern.compile("(?is)<String>\\s*(.*?)\\s*</String>").matcher(xml);
        if (m.find()) {
            String s = m.group(1).trim();
            return s.isEmpty() ? null : s;
        }
        return null;
    }

    /** Value of one setting in a cmd=3014 answer ({@code <Cmd>N</Cmd><Status>V</Status>}), or -1. */
    public static int parseSettingValue(String xml, String cmd) {
        if (xml == null || cmd == null) return -1;
        Matcher m = Pattern.compile("(?i)<Cmd>\\s*" + Pattern.quote(cmd) + "\\s*</Cmd>\\s*<Status>\\s*(-?\\d+)\\s*</Status>").matcher(xml);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (NumberFormatException ignored) {}
        }
        return -1;
    }

    /** One entry of the cmd=3030 movie size list. */
    public static final class MovieSize {
        public final int index;
        public final String name;

        public MovieSize(int index, String name) {
            this.index = index;
            this.name = name;
        }

        @Override
        public String toString() {
            return index + "=" + name;
        }
    }

    /**
     * Parses a cmd=3030 answer: {@code <Item><Name>2560x1440P 60fps</Name><Index>1</Index>...</Item>},
     * in either tag order. Entries without a numeric index or a name are skipped; duplicate
     * indices keep the first. Order follows the camera's list.
     */
    public static List<MovieSize> parseMovieSizes(String xml) {
        List<MovieSize> out = new ArrayList<MovieSize>();
        if (xml == null) return out;
        Matcher item = Pattern.compile("(?is)<Item>(.*?)</Item>").matcher(xml);
        Pattern pName = Pattern.compile("(?is)<Name>\\s*(.*?)\\s*</Name>");
        Pattern pIndex = Pattern.compile("(?is)<Index>\\s*(\\d+)\\s*</Index>");
        Set<Integer> seen = new HashSet<Integer>();
        while (item.find()) {
            String body = item.group(1);
            Matcher mn = pName.matcher(body);
            Matcher mi = pIndex.matcher(body);
            if (!mn.find() || !mi.find()) continue;
            String name = mn.group(1).trim();
            int idx;
            try {
                idx = Integer.parseInt(mi.group(1));
            } catch (NumberFormatException e) {
                continue;
            }
            if (name.isEmpty() || !seen.add(idx)) continue;
            out.add(new MovieSize(idx, name));
        }
        return out;
    }

    /**
     * SSID and passphrase from a cmd=3029 answer
     * ({@code <LIST><SSID>..</SSID><PASSPHRASE>..</PASSPHRASE></LIST>}), or null.
     * The passphrase must never be logged.
     */
    public static String[] parseSsidPassphrase(String xml) {
        if (xml == null) return null;
        Matcher ms = Pattern.compile("(?is)<SSID>(.*?)</SSID>").matcher(xml);
        Matcher mp = Pattern.compile("(?is)<PASSPHRASE>(.*?)</PASSPHRASE>").matcher(xml);
        if (!ms.find() || !mp.find()) return null;
        String ssid = ms.group(1).trim();
        String pass = mp.group(1);
        if (ssid.isEmpty() || pass.isEmpty()) return null;
        return new String[] { ssid, pass };
    }

    /**
     * Whether a cmd=3029 SSID is the camera's own AP name. In station mode the A129 Plus
     * answers with the station SSID plus a suffix (e.g. "AwayTeam5816158"), whose
     * passphrase is the hotspot's, not the camera's: only "VIOFO..." names are kept.
     */
    public static boolean isCameraApSsid(String ssid) {
        return ssid != null && ssid.regionMatches(true, 0, "VIOFO", 0, 5);
    }

    /** WPA2-PSK passphrase length rule (8..63 characters). */
    public static boolean isValidWpaPassphrase(String pass) {
        return pass != null && pass.length() >= 8 && pass.length() <= 63;
    }

    /** Name for an index in a parsed 3030 list, or null. */
    public static String movieSizeName(List<MovieSize> sizes, int index) {
        if (sizes == null) return null;
        for (MovieSize s : sizes) {
            if (s.index == index) return s.name;
        }
        return null;
    }
}
