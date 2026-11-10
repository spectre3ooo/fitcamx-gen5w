package fitcamx.app;

import java.util.regex.Pattern;

/**
 * Per-brand behaviour for Novatek-based dashcams that share the
 * {@code http://<ip>/?custom=1&cmd=N} CGI protocol but differ in Wi-Fi naming,
 * SD card layout and a handful of command semantics.
 *
 * On the camera's own Wi-Fi the profile is selected from the SSID the head unit
 * joined ({@link #fromSsid(String)}); in LAN mode (camera on the car's hotspot LAN)
 * it comes from the cmd=3012 firmware string ({@link #fromFirmware(String)}).
 */
public enum CameraProfile {

    /**
     * FITCAMX OEM-look cameras (Novatek NT96670 / NT96672 / NT96675).
     * This is the original, vehicle-tested behaviour of the app.
     */
    FITCAMX(
            "FITCAMX",
            Pattern.compile("(?i)^(CAR_CAM_|FITCAMX_|CARDV_|CarDV_).*"),
            "CARDV/MOVIE",
            /* stopRecordingForLiveView */ true,
            /* supportsEmergencyLock */ true,
            /* supportsResolutionToggle */ true,
            /* supportsResolutionPicker */ false),

    /**
     * VIOFO A129 family (A129 Plus Duo is Novatek NT96670, 1440p front / 1080p rear).
     *
     * Differences from FITCAMX, from VIOFO app decompilation, viofosync and an
     * A129Plus_V2.0.20241016 capture:
     *  - SSID "VIOFO-A129-xxxx" / "VIOFO_A129_PLUS_xxxx", default password 12345678;
     *    cmd=3012 answers "A129Plus_V2.0.20241016 Rear: V1".
     *  - SD layout DCIM/Movie, DCIM/Movie/Parking, DCIM/Movie/RO (locked),
     *    names like 2026_0901_100000_0001F.MP4 / ...R.MP4 / ...PF.MP4 (parking).
     *  - cmd=2011 is MOVIE_GSENSOR_SENS on VIOFO: the FITCAMX "lock" sequence
     *    (2011&par=3) would silently change G-sensor sensitivity, so it is not used.
     *  - cmd=2002 (MOVIE_REC_SIZE) indices are model-specific, so instead of the
     *    FITCAMX 4K/1080p toggle the app lists them from cmd=3030 and lets the user pick
     *    (0 = 2560x1600P30, 1 = 2560x1440P60, 2 = 2560x1440P30, 6 = 1920x1080P60, ...).
     *  - Live view is first attempted without stopping loop recording; the
     *    stop/restart dance is only used if the firmware answers cmd=2015 with -13.
     */
    VIOFO_A129(
            "VIOFO A129",
            Pattern.compile("(?i)^VIOFO[-_ ].*"),
            "DCIM/Movie",
            /* stopRecordingForLiveView */ false,
            /* supportsEmergencyLock */ false,
            /* supportsResolutionToggle */ false,
            /* supportsResolutionPicker */ true);

    public final String displayName;
    private final Pattern ssidPattern;
    /** Directory (relative to the camera's HTTP root) used when a listing gives only a bare filename. */
    public final String defaultMovieDir;
    /** Stop loop recording before starting the live-view encoder (required on NT96675). */
    public final boolean stopRecordingForLiveView;
    /** Whether {@link CameraClient#emergencyLock} has a known-safe command sequence. */
    public final boolean supportsEmergencyLock;
    /** Whether the cmd=2002 4K/1080p index mapping used by the FITCAMX UI toggle applies. */
    public final boolean supportsResolutionToggle;
    /** Whether the resolution button lists the cmd=3030 options and sets one with cmd=2002. */
    public final boolean supportsResolutionPicker;

    CameraProfile(String displayName, Pattern ssidPattern, String defaultMovieDir,
                  boolean stopRecordingForLiveView, boolean supportsEmergencyLock,
                  boolean supportsResolutionToggle, boolean supportsResolutionPicker) {
        this.displayName = displayName;
        this.ssidPattern = ssidPattern;
        this.defaultMovieDir = defaultMovieDir;
        this.stopRecordingForLiveView = stopRecordingForLiveView;
        this.supportsEmergencyLock = supportsEmergencyLock;
        this.supportsResolutionToggle = supportsResolutionToggle;
        this.supportsResolutionPicker = supportsResolutionPicker;
    }

    public boolean matchesSsid(String ssid) {
        return ssid != null && ssidPattern.matcher(ssid).matches();
    }

    /** Returns true if any known profile claims this SSID. */
    public static boolean isKnownSsid(String ssid) {
        for (CameraProfile p : values()) {
            if (p.matchesSsid(ssid)) return true;
        }
        return false;
    }

    /** Selects the profile for an SSID; unknown SSIDs keep the original FITCAMX behaviour. */
    public static CameraProfile fromSsid(String ssid) {
        for (CameraProfile p : values()) {
            if (p.matchesSsid(ssid)) return p;
        }
        return FITCAMX;
    }

    private static final Pattern VIOFO_A129_FIRMWARE = Pattern.compile("(?i)A129");

    /**
     * Selects the profile from a cmd=3012 firmware string (LAN mode has no SSID):
     * strings containing "A129" ("A129Plus_V2.0.20241016 Rear: V1", "A129_...") select
     * VIOFO_A129; anything else, including null, keeps the original FITCAMX behaviour.
     */
    public static CameraProfile fromFirmware(String firmware) {
        if (firmware != null && VIOFO_A129_FIRMWARE.matcher(firmware).find()) {
            return VIOFO_A129;
        }
        return FITCAMX;
    }
}
