# FITCAMX for Gen5W (Hyundai / Kia / Genesis)

[![Platform](https://img.shields.io/badge/Platform-Gen5W%20(Android%204.4.2%20KitKat%20API%2019)-blue.svg)]()
[![Architecture](https://img.shields.io/badge/Architecture-armeabi--v7a-orange.svg)]()
[![Engine](https://img.shields.io/badge/Video%20Engine-LibVLC%203.3.4-red.svg)]()
[![License](https://img.shields.io/badge/License-AGPL--3.0-green.svg)](LICENSE)
[![Latest Release](https://img.shields.io/badge/Release-v0.5.3-brightgreen.svg)](https://github.com/lemoyneiv/fitcamx-gen5w/releases)

A native, high-performance dashcam viewer and controller application specifically engineered for Hyundai, Kia, and Genesis **Gen5W** navigation head units (10.25" and 12.3" widescreen displays running Android 4.4.2 KitKat API 19).

Designed specifically for **FITCAMX** integrated dashcams (Novatek NT96670 / NT96672 / NT96675 series chipsets).

---

## Installation

### Prerequisites
- Head unit jailbroken/rooted with **[HMG-API](https://github.com/VysseCodes/HMG-API)** (v1.0.0+) or **NEMESIS Manager**.

### Method 1: HMG-API USB Installation (Recommended)
1. Download the latest release package: [**`fitcamx-gen5w-v0.5.3-hmgapi-usb.zip`**](https://github.com/lemoyneiv/fitcamx-gen5w/releases/download/v0.5.3/fitcamx-gen5w-v0.5.3-hmgapi-usb.zip) (also available in [`dist/`](dist/fitcamx-gen5w-v0.5.3-hmgapi-usb.zip) or on the [GitHub Releases page](https://github.com/lemoyneiv/fitcamx-gen5w/releases/tag/v0.5.3)).
2. Extract the archive onto the root of a FAT32-formatted USB flash drive.
   - The flash drive will contain `HMGAPI/updates/fitcamx-gen5w-v0.5.3.zip`.
3. Insert the flash drive into the vehicle's multimedia USB port.
4. Open the **HMG-API** app on the infotainment screen.
5. Go to **Updates**, select **FITCAMX Dashcam**, tap **Install**, then tap **Apply changes**.
6. Tap **Restart unit** (or reboot). The FITCAMX icon will appear in your application launcher.

### Method 2: NEMESIS Package Store
1. Download [**`fitcamx-gen5w-v0.5.3-nemesis-usb.zip`**](https://github.com/lemoyneiv/fitcamx-gen5w/releases/download/v0.5.3/fitcamx-gen5w-v0.5.3-nemesis-usb.zip) (or package [`dist/fitcamx-gen5w-v0.5.3-nemesis-package.zip`](dist/fitcamx-gen5w-v0.5.3-nemesis-package.zip)) and copy to your USB drive.
2. Launch NEMESIS Manager on the head unit and install the package.

> [!NOTE]
> **No Codec Patch Required:** Unlike generic Android media players, this application bundles its own compiled LibVLC native engine and does **not** require KramerTech's `media.codecs` patch or system modifications.

---

## Highlights & Features

- **Embedded LibVLC 3.3.4 Media Engine:**
  - Self-contained software & hardware decoding pipeline (`libvlc.so`, `libvlcjni.so`, `libc++_shared.so`).
  - **Zero external codec dependencies** — operates standalone without requiring KramerTech's `media.codecs` patch or system modifications.
  - Smooth RTSP streaming with sub-second latency for Front, Rear, and Dual camera feeds (`rtsp://192.168.1.254/xxx.mov`).
  - Uninterrupted recording: Live stream monitoring does not pause or interrupt ongoing dashcam recording.

- **Dual-Profile SD Card Playback Engine:**
  - **Front 4K / 1440p HEVC Clips:** Because the vehicle's Telechips TCC803x processor lacks hardware HEVC decoding silicon, Front clips are played via a specialized keyframe review engine. The player decodes full-resolution intra/keyframes in high quality while dilating presentation timing (`0.33x` slideshow pacing) and decoupling stream clocks (`:no-ts-trust-pcr`). This allows crystal-clear incident review without overloading the 1.0 GHz Cortex-A7 CPU cores or dropping frames.
  - **Rear 1080p H.264 Clips:** Plays at full 30 fps 1.0x speed with complete hardware/SIMD acceleration.
  - Audio is automatically muted during gallery playback to prevent interfering with vehicle radio/audio focus.

- **Optimized 24:9 / 8:3 Widescreen Interface:**
  - Ergonomic vertical control sidebar along the left display edge for direct driver reach.
  - Maximized video viewing area for both live streams and SD card clip playback.
  - Automatic aspect ratio protection (`android.max_aspect="4.0"`) and dynamic surface layout scaling ensure video feeds are always centered with true 16:9 geometry and zero letterbox distortion.

- **Complete Dashcam Remote Control:**
  - **Camera Switching:** Instantly switch between Front, Rear, and Dual live feeds.
  - **Resolution Setting:** Toggle between 4K UHD (`par=0`) and 2K QHD (`par=1`) recording modes with active badge confirmation.
  - **Microphone Control:** Toggle in-cabin audio recording with real-time status query verification (`cmd=2007`).
  - **Instant Snapshot:** Capture still photos while video recording is active (`cmd=2017` / `cmd=1001`).
  - **Emergency Lock:** Write-protect current video segments (`cmd=2001&par=2` / `cmd=2011&par=3`).
  - **Automatic Clock Sync:** Synchronizes dashcam internal RTC clock with the car's system clock (`cmd=3014`) upon connection.

- **SD Card Footage Review & Direct USB Export:**
  - Fast directory indexing: loads and filters thousands of clips from `CARDV/Movie` and `CARDV/EMR`.
  - Filter clips by front/rear camera, chronological timestamp, and file size.
  - Direct SD-to-USB transfer: export selected clips directly from the camera to an attached car USB drive (`/storage/usb0/DashcamFootage/`) with live progress and write speed indicators.

- **Intelligent Wi-Fi Handover & Clean State Restoration:**
  - Automatically transitions between the head unit's SoftAP and client (STA) mode to connect to the dashcam's Wi-Fi network.
  - Accurately restores prior Wi-Fi mode and SoftAP configuration upon exit so wireless phone projection reconnects cleanly.
  - Integrated **"Exit & Reboot"** option invokes the HMG-API root mod service (`svc/reboot.sh`) for a clean head unit restart when desired.

- **Safe & Non-Intrusive Logging:**
  - Automated continuous background disk dumps are disabled to protect flash memory wear.
  - Diagnostics are only written when a USB drive is attached and the user explicitly taps **"Export Log"**.

---

## Supported Vehicles & Hardware

### Head Unit Platforms & Compatibility

> [!IMPORTANT]
> **Tested & Verified Vehicle:** This software has been actively developed, benchmarked, and verified on a **2023 Hyundai Ioniq 5 AWD**.
>
> **Potentially Supported Vehicles (Untested):** Any Hyundai, Kia, or Genesis vehicle equipped with a **Gen5W** widescreen navigation system (10.25" or 12.3" display running Android 4.4.2 KitKat API 19). Because they share the identical underlying Telechips/Mobis hardware architecture and firmware stack, the following vehicles are theoretically compatible, but **have not yet been individually tested or verified**:
> - **Hyundai:** Ioniq 5 (Tested & Verified), Ioniq 6, Kona Electric (Gen5W), Tucson, Santa Fe, Sonata, Palisade
> - **Kia:** EV6, EV9, Niro EV, Sportage, K5, Carnival, Telluride
> - **Genesis:** GV60, G80, GV70, GV80 (Gen5W models)
> - **OS Platform:** Android 4.4.2 KitKat (API 19), Dalvik runtime, ARMv7 (`armeabi-v7a`)

### Dashcam Hardware
- **FITCAMX OEM-Look Dashcams** (Novatek NT96672 / NT96675 / NT96670 architectures).
- Default IP: `192.168.1.254`
- Default RTSP Port: `554`
- Default HTTP Control Port: `80` (or `3333` on select firmware revisions)

### VIOFO A129 Family (Experimental)
The app also supports **VIOFO A129** cameras (tested target: A129 Plus Duo, firmware `A129Plus_V2.0.20241016`, Novatek NT96670). The camera profile (`CameraProfile.java`) comes from the camera's Wi-Fi name (`VIOFO-…` / `VIOFO_…`) or, in LAN mode, from its `cmd=3012` firmware string (`A129…`):

| Behavior | FITCAMX | VIOFO A129 |
| :--- | :--- | :--- |
| SD card folder for bare filenames | `CARDV/MOVIE` | `DCIM/Movie` (plus `Parking`, `RO`) |
| Live view | Stops loop recording first | Keeps recording; stops only if `cmd=2015` returns `-13` |
| Emergency lock button | `cmd=2001&par=2`, `cmd=2011&par=3` | Disabled (`cmd=2011` is G-sensor sensitivity on VIOFO) |
| Resolution button | 4K / 1080p toggle | Picker listing the camera's own `cmd=3030` options; sets `cmd=2002` |

Parking clips (`DCIM/Movie/Parking`, `…PF.MP4` / `…PR.MP4`) get a **PARKING** badge in the gallery.

#### LAN mode (camera on the car's hotspot)
If the dashcam is a Wi-Fi *client* of a hotspot the head unit already uses (for example a USB-tethered mobile hotspot), the app connects to it over that network and **never touches the head unit's Wi-Fi**, so the wireless projection hotspot stays up:

1. On launch it tries the last camera IP it found, then probes the `/24` of every up IPv4 interface except loopback, the head unit's Wi-Fi radio (`wlan*`, `p2p*`, `ap*`), VPN (`tailscale*`, `tun*`) and cellular (`rmnet*`): TCP `:80`, then `GET /?custom=1&cmd=3016`, 48 hosts in parallel, about 10 s at most (`LanDiscovery.java`).
2. The first host that answers like a Novatek camera is asked for `cmd=3012`; the firmware string selects the profile.
3. If nothing answers (or no network is up yet: the USB tether appears about a minute after boot), it retries quietly every 5 s for 90 s after launch, showing what it is waiting for. After that, the app shows **Retry LAN search** and **Connect via camera Wi-Fi**. Only the second option runs the original Wi-Fi handover (hotspot off, join the camera's SSID, restore on exit). **Rescan** repeats the LAN search in LAN mode.

Exit does not restore or change Wi-Fi in LAN mode. **Exit & Reboot** needs HMG-API's root daemon and is hidden without it.

The app never sends Wi-Fi, firmware, reset, format or delete commands (`3003`, `3004`, `3010`, `3011`, `3013`, `3018`, `3032`, `3033`, `4003`, `4004`, `9222` codec switch; plus `2011` on VIOFO): `CameraClient` refuses them (`NovatekCgi.java`). After browsing the SD card (playback mode stops recording), returning to live view, leaving the app or exiting switches the camera back to movie mode and resumes recording.

On connect, if `cmd=3014` shows the VIOFO not recording (`2001` not `1`), the app switches it to movie mode and starts recording, unless the SD card gallery is open.

#### Hardware H.264 gallery playback
H.264 clips up to 1920x1088 (the VIOFO rear camera, or a 1080p front setting) play on the head unit's hardware decoder (`OMX.TCC.avcdec`) through `MediaExtractor` / `MediaCodec`, straight to the gallery surface (`HwAvcPlayer.java`). The camera writes H.264 level 5.1, which the Telechips VPU refuses, so every SPS (`csd-0` and in-band) is rewritten to level 4.0 (`AvcSps.java`). Anything else (1440p front, H.265, a codec configure/start failure, no first frame within 10 s) falls back to LibVLC automatically. Long-press **Play** toggles the hardware path.

Front clips that go to LibVLC are probed first with two small HTTP Range reads (the first 64 KB for the mdat size, then the start of the moov at the end of the file; `Mp4Probe.java`). H.264 up to 2560x1600 plays every frame at 1.0x with the loop filter skipped (about 34 fps at 1440p30 on the head unit; 8 s network cache when streamed from the camera, which delivers only about 1.3 MB/s over the hotspot). HEVC, larger or undetected clips keep the keyframe slideshow at 0.33x.

#### Camera Wi-Fi password
The camera Wi-Fi handover uses a password stored per camera SSID (default `12345678`). In LAN mode the app reads the VIOFO's AP password with `cmd=3029` (read-only) and stores it when the reported SSID starts with `VIOFO` (in station mode 3029 reports the hotspot's SSID instead). If the camera rejects the password, the app asks for it, saves it and retries; Cancel restores the head unit's Wi-Fi. Edit it any time under diagnostics, **More... > Camera Wi-Fi password**. Passwords are never logged or exported.

To move the camera onto the hotspot LAN, see [`tools/hu-viofo-station`](tools/hu-viofo-station/README.md). To capture CGI responses from a laptop on the camera's Wi-Fi, run `python3 tools/viofo_probe.py` (add `--file-list` for the SD card listing, which briefly pauses recording).

#### Linux build and standalone NEMESIS package
`tools/build_local.sh` builds on Linux with the Android SDK in `~/android-sdk` (build-tools `34.0.0`, `platforms;android-19`, plus `android-34`, which d8 uses only to resolve `libvlc.jar` types):

```bash
~/android-sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=$HOME/android-sdk "platforms;android-19"
tools/build_local.sh                  # output in /tmp/fitcamx-viofo-build (OUT_DIR=... to change)
tools/jvm-checks/run.sh               # the plain-JVM checks alone
```

It runs the JVM checks, compiles with `javac --release 8`, recompiles against API 19's `android.jar` as the boot class path so no newer API links, dexes with `d8 --min-api 19` (any warning fails the build), signs v1-only with a local keystore created on first use in `~/.config/fitcamx-viofo/`, and writes `local.fitcamx-viofo.zip`: a NEMESIS `type=application` package with one `kind=apk` app and no HMG-API dependency. Install it with `nemesis install local.fitcamx-viofo.zip` (`--update` when already installed) and open it from NEMESIS Manager. It uses Android package `fitcamx.app` with a different signing key from the HMG-API release, so uninstall that one first.

--- | :--- | :--- |
| SD card folder for bare filenames | `CARDV/MOVIE` | `DCIM/Movie` (plus `Parking`, `RO`) |
| Live view | Stops loop recording first | Keeps recording; stops only if `cmd=2015` returns `-13` |
| Emergency lock button | `cmd=2001&par=2`, `cmd=2011&par=3` | Disabled (`cmd=2011` is G-sensor sensitivity on VIOFO) |
| 4K / 1080p toggle | Enabled | Disabled until `cmd=2002` indices are captured |

Parking clips (`DCIM/Movie/Parking`, `…PF.MP4` / `…PR.MP4`) get a **PARKING** badge in the gallery.

To help verify the VIOFO profile, join the camera's Wi-Fi from a laptop and run `python3 tools/viofo_probe.py` (add `--file-list` to include the SD card listing, which briefly pauses recording). Share the saved `viofo_probe_*.txt` output in an issue.

---

> [!CAUTION]
> ### Important Legal Disclaimer & Assumption of Risk
> **USE AT YOUR OWN RISK:** This application is provided "AS IS", without warranty of any kind, express or implied. Installing third-party software, modifying system settings, or jailbreaking automotive infotainment hardware carries inherent risks including system instability, potential loss of functionality, or voiding vehicle warranties. The authors and contributors assume no liability for any damage, warranty loss, vehicle malfunction, or legal consequences resulting from the use or installation of this software.
>
> **NON-AFFILIATION NOTICE:**
> * This project is an independent community open-source project and is **NOT affiliated with, authorized by, sponsored by, or endorsed by Hyundai Motor Group** (Hyundai Motor Company, Kia Corporation, Genesis Motor LLC) or any of their subsidiaries. All vehicle names, trademarks, and emblems belong to their respective owners.
> * This project is **NOT affiliated with, authorized by, sponsored by, or endorsed by FITCAMX** or its manufacturer. The mark "FITCAMX" is used strictly for descriptive and nominative fair-use identification of hardware compatibility.
>
> **DRIVER SAFETY NOTICE:**
> Operating or viewing interactive video applications while driving is hazardous and strictly prohibited by traffic safety laws in most jurisdictions. This software is designed and intended solely for use when the vehicle is **safely parked**. Never operate or view video playback while operating the vehicle. Always keep your full attention on driving and the road.
>
> *For the complete legal notice, please read [`DISCLAIMER.md`](DISCLAIMER.md).*

---

## Building from Source

### Prerequisites
- **Operating System:** Linux, macOS, or Windows 10/11
- **JDK:** Java Development Kit 8 or 17 (`javac`, `keytool`)
- **Android SDK:**
  - Build Tools: `30.0.3` (providing `aapt`, `d8`, `zipalign`, `apksigner`)
  - Platforms: `android-19` (`android.jar`)
- **Python:** Python 3.8+
- **OpenSSL:** Standard CLI utility for signing HMG-API packages
- **Repository Checkout:** [HMG-API](https://github.com/VysseCodes/HMG-API) checked out in a sibling directory or under `third_party/HMG-API`

### Build Steps

1. Clone this repository:
   ```bash
   git clone https://github.com/lemoyneiv/fitcamx-gen5w.git
   cd fitcamx-gen5w
   ```

2. Run the build script:
   ```bash
   python tools/build_package.py
   ```

The script will:
1. Generate `R.java` with `aapt`.
2. Compile Java source files targeting Java 8 (`javac --release 8`).
3. Desugar and dex bytecode to Dalvik API 19 format using `d8`.
4. Bundle prebuilt `libvlc.so`, `libvlcjni.so`, and `libc++_shared.so` into the APK.
5. Zipalign and sign `Fitcamx.apk` with v1 JAR signatures (compatible with Android 4.4.2).
6. Package and sign HMG-API and NEMESIS USB packages in `dist/`.

---

## Project Structure

```
fitcamx/
├── app/
│   ├── AndroidManifest.xml         # Package definition, permissions, min/targetSdk 19
│   ├── libs/
│   │   └── libvlc.jar              # LibVLC 3.3.4 Android Java interface
│   ├── res/                        # Layouts, drawables, strings, colors
│   └── src/
│       ├── fitcamx/app/
│       │   ├── MainActivity.java        # Core UI controller & lifecycle coordinator
│       │   ├── CameraClient.java        # Novatek CGI protocol client & state sync
│       │   ├── VlcPlayerManager.java    # LibVLC lifecycle, surface views, RTSP streams
│       │   ├── WifiBridge.java          # Wi-Fi STA/SoftAP handover state machine
│       │   ├── UsbDownloader.java       # Direct SD-to-USB chunked download worker
│       │   ├── HmgapidClient.java       # Root daemon IPC client (LFD1 protocol)
│       │   ├── DebugLogger.java         # Diagnostics collector & on-demand USB exporter
│       │   └── ClipItem.java            # SD card movie clip metadata model
│       └── main/jniLibs/armeabi-v7a/
│           ├── libvlc.so                # Precompiled LibVLC native ARMv7 binary
│           ├── libvlcjni.so             # LibVLC JNI binding
│           └── libc++_shared.so         # LLVM C++ runtime
├── mod/
│   ├── mod.json                    # HMG-API manifest & launcher descriptor
│   ├── svc/
│   │   └── reboot.sh               # Root service script for head unit reboot
│   └── icons/                      # Head unit launcher icons
├── tools/
│   ├── build_package.py            # Automated build, dexing, alignment & signing pipeline
│   ├── setup_android_sdk.py        # Automated SDK setup helper
│   └── sign.py                     # Standalone package signing utility
├── dist/                           # Final signed release packages
├── AGENT_GUIDE.md                  # Comprehensive technical handbook for AI assistants & developers
├── DISCLAIMER.md                   # Detailed legal disclaimers, trademark & driver safety notices
├── LICENSE                         # AGPL-3.0 and third-party notices
└── README.md
```

---

## Technical Documentation for Developers & AI Agents

For an in-depth breakdown of system constraints, Novatek CGI query commands, LibVLC KitKat considerations, and HMG-API root IPC protocol, please refer to [`AGENT_GUIDE.md`](AGENT_GUIDE.md).

---

## License, Disclaimers & Credits

- **Disclaimers & Trademark Notices:** Use of this application is at the user's sole risk. See [`DISCLAIMER.md`](DISCLAIMER.md) for full liability, non-affiliation, and safety notices.
- **Application Code & Mod Packaging:** Licensed under the [GNU Affero General Public License v3.0 (AGPL-3.0)](LICENSE).
- **LibVLC for Android:** Licensed under the [GNU Lesser General Public License v2.1 or later (LGPL-2.1+)](https://www.videolan.org/legal.html). Copyright © VideoLAN and VLC authors.
- **HMG-API:** Platform integration specifications developed by [VysseCodes](https://github.com/VysseCodes/HMG-API) under AGPL-3.0.
- **AOSP Platform Framework:** Licensed under the Apache License, Version 2.0. Copyright © The Android Open Source Project.
