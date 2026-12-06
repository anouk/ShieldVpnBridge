# CLAUDE.md — Shield VPN Bridge

Memory file for future Claude sessions working in this repo. Sibling to
`../ShieldVolumeOverlay/CLAUDE.md`. The two apps share a Shield but are otherwise
independent.

## What this repo is

Android TV WireGuard client for the NVIDIA Shield TV Pro 2019. Captures traffic
from a user-selected list of apps and routes it through a WireGuard tunnel to a
peer running on the user's alternate gateway. All other apps continue to use the
device's normal default gateway.

This app does NOT implement WireGuard itself — it depends on
`com.wireguard.android:tunnel`, which bundles `wireguard-go` (userspace, no root
needed on the Shield).

## Devices

- **Shield**: `192.168.16.230` (adb on :5555)
- **WG server**: configured outside this repo; user pastes the peer block in via
  ConfigEditActivity.

## Build & install (CLI — same flow as ShieldVolumeOverlay)

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :app:assembleDebug --console=plain --no-daemon
& 'C:\Users\Miah\AppData\Local\Android\Sdk\platform-tools\adb.exe' install -r `
  .\app\build\outputs\apk\debug\app-debug.apk
```

The Gradle wrapper (8.7) is checked in; the old direct path to the gradle dist
still works but isn't needed.

## Releasing

Public repo: `github.com/anouk/ShieldVpnBridge`. To cut a release:

1. Bump `versionCode`/`versionName` in `app/build.gradle.kts`.
2. Commit, push `master`.
3. Build the debug APK (sideload-signed is fine for this project), then:
   `gh release create vX.Y.Z ShieldVpnBridge-vX.Y.Z-debug.apk --title ... --notes ...`

Never attach anything containing a real key. Screenshots live in `docs/`
(repo history once held TV captures of copyrighted movie frames — don't
re-add that kind of thing; app UI screenshots only).

## Architecture

```
MainActivity      ConfigEditActivity     AppPickerActivity
     |                    |                       |
     v                    v                       v
        +---- TunnelConfigRepo (DataStore) ----+
                            |
                            v
                  TunnelManager (singleton)
                            |
                  GoBackend (wireguard-android)
                            |
              GoBackend$VpnService (tun fd, wireguard-go)
```

Single source of truth for tunnel config is the `.conf` text in DataStore. The
`IncludedApplications` line in the `[Interface]` block IS the app filter —
AppPickerActivity rewrites that line.

## Files

| File | Purpose |
| --- | --- |
| `MainActivity.kt` | Toggle, status panel (handshake age, RX/TX), "Edit config" and "Choose apps" buttons, auto-start switch. |
| `ConfigEditActivity.kt` | Multi-line EditText for raw `.conf` text. Validates via `Config.parse()` on save. "Browse for .conf…" opens a built-in file browser (Android TV has no SAF picker; needs the MANAGE_EXTERNAL_STORAGE "All files access" grant on API 30+). "Receive over network…" runs ConfigReceiverServer while a dialog shows its URL. |
| `ConfigReceiverServer.kt` | On-demand (never always-on) HTTP server, port 8099 or fallback, for sending the `.conf` from a browser on the LAN. Random URL token, upload-only, 64 KiB cap, validates before accepting, stopped on dialog dismiss / 10 min. Covered by JVM unit tests (`app/src/test`). |
| `AppPickerActivity.kt` | RecyclerView of installed packages with checkboxes. Writes selection back to the conf as `IncludedApplications`. |
| `TunnelConfigRepo.kt` | DataStore-backed. Holds raw conf text + auto-start flag. |
| `TunnelManager.kt` | Process-wide singleton wrapping `GoBackend`. Exposes `state` and `statistics` flows. |
| `BootReceiver.kt` | Re-arms the tunnel on `BOOT_COMPLETED` if auto-start is on. |
| `Settings.kt` | DataStore keys/defaults (mirrors ShieldVolumeOverlay's pattern). |

## Key dependency

```kotlin
implementation("com.wireguard.android:tunnel:1.0.20260102")
```

The artifact bundles `libwg-go.so` for armeabi-v7a, arm64-v8a, x86, x86_64. The
Shield 2019 is arm64-v8a, so no abiFilters tuning needed.

## VpnService wiring (the part that surprises)

GoBackend has an inner class `GoBackend$VpnService` that extends
`android.net.VpnService`. You declare it (not your own subclass) in the manifest
with `BIND_VPN_SERVICE` and the `android.net.VpnService` intent filter. The
backend starts/stops it for you via `setState()`.

The first time `setState(UP)` is called, Android requires the user to consent.
`VpnService.prepare(context)` returns an `Intent` if consent is needed; the app
must launch it via `startActivityForResult`. On success, the OS remembers the
approval and subsequent `setState(UP)` calls (including from BootReceiver) work
without UI.

## Quirks

- **`QUERY_ALL_PACKAGES`**: required on API 30+ for `PackageManager.getInstalledApplications`
  to return anything beyond the caller's own package. Without it the app picker is
  empty. This permission is sensitive on Play Store; not an issue for a sideloaded
  Shield app.
- **DataStore vs file**: chose DataStore (string blob for `.conf`) for consistency
  with ShieldVolumeOverlay. The conf has secrets (private key) but DataStore is
  app-private storage, same protection as a file in `filesDir`.
- **`IncludedApplications` not `IncludeApplications`**: easy typo, the library
  rejects unknown keys.

## Never do

- Bundle a `.conf` with real keys into the APK or repo. Keys go in DataStore, set
  at runtime via ConfigEditActivity.
- Try to also route on the kernel level (iproute2, etc.) — Shield isn't rooted.
  The only viable per-app routing path is `VpnService.addAllowedApplication`,
  which is exactly what the WG library uses internally.
- Add a second VpnService — Android allows only one active VPN at a time, and
  GoBackend's is already declared. (The kill switch does NOT add one — it reuses
  GoBackend with a dead config. See "Kill switch" below.)

## Kill switch (per-app, no second VpnService)

Goal: the selected apps must not reach the internet unless the tunnel is up AND
connected. Everything else keeps using the normal gateway at all times.

Key realisation: a WireGuard tunnel that is *up but not handshaking* already
blackholes the apps it captures — their packets enter the `tun`, wireguard-go
can't deliver them, and they're dropped (they never fall back to the clear
gateway). So we don't need a separate blocking service; we just keep *some*
config up whenever the apps should be blocked.

`TunnelManager.Mode`:
- `NORMAL` — real config up; selected apps tunnelled.
- `BLACKHOLE` — same GoBackend/VpnService, but a synthetic config built by
  `buildBlackholeConfig()`: same `[Interface]` (address, key, **same
  IncludedApplications**) + one dummy peer with `AllowedIPs = 0.0.0.0/0, ::/0`
  and `Endpoint = 192.0.2.1:51820` (RFC-5737 TEST-NET, unroutable → never
  handshakes). Captures exactly the selected apps and drops their traffic.
- `OFF` — nothing up; apps use the normal gateway (kill switch disabled).

Wiring: `Settings.killSwitch` (default **on**; turning it off shows a
confirmation dialog — MainActivity's `confirmKillSwitchOff()`). The switch
listener must NOT gate on `isPressed`: D-pad clicks from the TV remote arrive
with `isPressed == false`, so that gate silently ate remote toggles. It compares
against the persisted value instead. With the kill switch on, "Disable" swaps to the
blackhole instead of tearing down; boot (`enforceStartupState`) brings the
blackhole up when auto-start is off so apps stay blocked until manually
connected. The dummy peer key is a throwaway `KeyPair().publicKey` — we never
intend to connect.

Residual gaps (acceptable for this use case; close with native always-on +
lockdown via adb if needed): a sub-second window during the enable↔disable
config swap, and the case where the app *process* is killed while OFF before the
next boot re-arm.
