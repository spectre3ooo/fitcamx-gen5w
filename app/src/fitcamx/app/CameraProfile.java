package fitcamx.app;

import java.util.regex.Pattern;

/**
 * Per-brand behaviour for Novatek-based dashcams that share the
 * {@code http://<ip>/?custom=1&cmd=N} CGI protocol but differ in Wi-Fi naming,
 * SD card layout and a handful of command semantics.
 *
 * The profile is selected from the SSID the head unit joined (see
 * {@link #fromSsid(String)}), so no extra probing round-trips are needed.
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
            /* supportsResolutionToggle */ true),

    /**
     * VIOFO A129 family (A129 Plus Duo is Novatek NT96670, 1440p front / 1080p rear).
     *
     * Differences from FITCAMX, from VIOFO app decompilation and viofosync:
     *  - SSID "VIOFO-A129-xxxx" / "VIOFO_A129_PLUS_xxxx", default password 12345678.
     *  - SD layout DCIM/Movie, DCIM/Movie/Parking, DCIM/Movie/RO (locked),
     *    names like 2026_0901_100000_0001F.MP4 / ...R.MP4 / ...PF.MP4 (parking).
     *  - cmd=2011 is MOVIE_GSENSOR_SENS on VIOFO: the FITCAMX "lock" sequence
     *    (2011&par=3) would silently change G-sensor sensitivity, so it is not used.
     *  - cmd=2002 (MOVIE_REC_SIZE) option indices are model-specific and not yet
     *    captured from an A129 Plus Duo, so the 4K/1080p toggle is disabled.
     *  - Live view is first attempted without stopping loop recording; the
     *    stop/restart dance is only used if the firmware answers cmd=2015 with -13.
     *
     * UNVERIFIED on real hardware: confirm with a cmd=3014 / 3030 / 3015 / 2019
     * capture from the camera before relying on these assumptions.
     */
    VIOFO_A129(
            "VIOFO A129",
            Pattern.compile("(?i)^VIOFO[-_ ].*"),
            "DCIM/Movie",
            /* stopRecordingForLiveView */ false,
            /* supportsEmergencyLock */ false,
            /* supportsResolutionToggle */ false);

    public final String displayName;
    private final Pattern ssidPattern;
    /** Directory (relative to the camera's HTTP root) used when a listing gives only a bare filename. */
    public final String defaultMovieDir;
    /** Stop loop recording before starting the live-view encoder (required on NT96675). */
    public final boolean stopRecordingForLiveView;
    /** Whether {@link CameraClient#emergencyLock} has a known-safe command sequence. */
    public final boolean supportsEmergencyLock;
    /** Whether the cmd=2002 4K/1080p index mapping used by the UI toggle is known. */
    public final boolean supportsResolutionToggle;

    CameraProfile(String displayName, Pattern ssidPattern, String defaultMovieDir,
                  boolean stopRecordingForLiveView, boolean supportsEmergencyLock,
                  boolean supportsResolutionToggle) {
        this.displayName = displayName;
        this.ssidPattern = ssidPattern;
        this.defaultMovieDir = defaultMovieDir;
        this.stopRecordingForLiveView = stopRecordingForLiveView;
        this.supportsEmergencyLock = supportsEmergencyLock;
        this.supportsResolutionToggle = supportsResolutionToggle;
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
}
