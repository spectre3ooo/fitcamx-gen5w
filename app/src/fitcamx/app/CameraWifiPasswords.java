package fitcamx.app;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Camera AP passphrase per SSID, in app-private SharedPreferences, falling back to the
 * factory default "12345678". Values are never logged or exported.
 */
public final class CameraWifiPasswords {
    public static final String DEFAULT_PASSWORD = "12345678";
    private static final String PREFS = "fitcamx_camera_wifi";
    private static final String KEY_PREFIX = "psk:";
    private static final String KEY_LAST_SSID = "last_camera_ssid";

    private final SharedPreferences prefs;

    public CameraWifiPasswords(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Stored passphrase for this SSID, or the factory default. */
    public String get(String ssid) {
        if (ssid == null) return DEFAULT_PASSWORD;
        String v = prefs.getString(KEY_PREFIX + ssid, null);
        return v != null ? v : DEFAULT_PASSWORD;
    }

    public boolean has(String ssid) {
        return ssid != null && prefs.contains(KEY_PREFIX + ssid);
    }

    public void set(String ssid, String passphrase) {
        if (ssid == null || ssid.isEmpty() || passphrase == null) return;
        prefs.edit().putString(KEY_PREFIX + ssid, passphrase).putString(KEY_LAST_SSID, ssid).commit();
    }

    /** Last camera SSID a passphrase was stored or used for, or null. */
    public String lastSsid() {
        return prefs.getString(KEY_LAST_SSID, null);
    }

    public void setLastSsid(String ssid) {
        if (ssid != null && !ssid.isEmpty()) prefs.edit().putString(KEY_LAST_SSID, ssid).commit();
    }
}
