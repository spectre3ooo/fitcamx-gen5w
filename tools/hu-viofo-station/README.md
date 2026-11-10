# hu-viofo-station

Head-unit CLI used to move a VIOFO A129 Plus from its own Wi-Fi access point onto the
car's hotspot LAN (a USB-tethered mobile hotspot here), and to find it there afterwards.
It runs as root on the Gen5W via `app_process` and talks to the `IWifiManager` binder
directly (Hyundai adds `getWifiApMode` / `setWifiApEnabledForConnectivity`).

This is a one-off setup tool. The app itself never sends the write commands below.

## Commands

```sh
viofo-station status                      # hotspot / Wi-Fi state, USB tether address
viofo-station find [--watch SECONDS]      # scan the tether /24 for a camera answering cmd=3016
viofo-station setup --target-ssid SSID --target-pass PASS [--no-3018] [--try-3033 PAR] [--dry-run]
```

`setup` saves the head unit's Wi-Fi state, turns the CarPlay hotspot off, joins the
camera's AP, sends `3032&str=SSID:PASS` (and optionally `3033`) followed by `3018`
(Wi-Fi restart), then always restores the hotspot (`finally` plus a shutdown hook) and
watches the LAN for the camera. `--dry-run` / `--query 3012,3014,...` only read.

`3018` restarts the camera's Wi-Fi (on the A129 Plus it reboots the camera) and `3033`
switches its network mode; use them only here, deliberately.

`scanLan()` reads the tether address from
`/data/nemesis/apps/local.usb-tether/run/status`, so it needs root. The app's LAN mode
(`LanDiscovery.java`) enumerates interfaces with `NetworkInterface` instead.

`http()` is a raw-socket HTTP/1.0 GET: under `app_process` on this firmware,
`HttpURLConnection` loads conscrypt, whose `libjavacrypto` is not on the library path.

## Build and run

```sh
SDK=~/android-sdk
mkdir -p /tmp/vs/classes
javac --release 8 -cp $SDK/platforms/android-19/android.jar -d /tmp/vs/classes \
    src/viofostation/Main.java
$SDK/build-tools/34.0.0/d8 --min-api 19 --lib $SDK/platforms/android-19/android.jar \
    --output /tmp/vs /tmp/vs/classes/viofostation/*.class
(cd /tmp/vs && zip -q viofo-station.jar classes.dex)
adb push /tmp/vs/viofo-station.jar viofo-station /data/local/tmp/
adb shell su -c 'sh /data/local/tmp/viofo-station find'
```
