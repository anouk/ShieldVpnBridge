# Shield VPN Bridge

Android TV app for the NVIDIA Shield TV Pro 2019. Acts as a WireGuard client that
splits traffic per-app: chosen packages are routed through the WG tunnel, everything
else uses the device's normal default gateway.

Companion to [ShieldVolumeOverlay](../ShieldVolumeOverlay) — same Shield, same build
conventions, separate APK.

## What it does

1. Holds a WireGuard tunnel config (standard `wg-quick` `.conf` text, pasted in once).
2. Lets you pick which installed apps should use the tunnel.
3. Starts a `VpnService`-based WireGuard client that captures only the chosen apps'
   traffic and forwards it through the tunnel to whatever your WG server peers it to.
4. Optionally re-arms on boot.

This is just a thin wrapper around the official `wireguard-android` tunnel library —
the crypto / packet handling / wireguard-go binary are all from upstream. We only
own the UI, the config storage, and the lifecycle.

## Devices

- **Shield**: `192.168.16.230` (same as ShieldVolumeOverlay)
- **WG server**: configured separately, peer details pasted into the app

## Build & install

Same flow as ShieldVolumeOverlay:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
& 'C:\Users\Miah\.gradle\wrapper\dists\gradle-8.7-bin\bhs2wmbdwecv87pi65oeuq5iu\gradle-8.7\bin\gradle.bat' `
  :app:assembleDebug --console=plain --no-daemon

$adb = 'C:\Users\Miah\AppData\Local\Android\Sdk\platform-tools\adb.exe'
& $adb connect 192.168.16.230:5555
& $adb install -r .\app\build\outputs\apk\debug\app-debug.apk
& $adb shell am force-stop com.basecamp.shieldvpn
& $adb shell am start -n com.basecamp.shieldvpn/.MainActivity
```

## First-run setup

1. Launch the app on the Shield.
2. Tap **Edit tunnel config**, paste the full `.conf` text (Interface + Peer
   blocks). Save.
3. Tap **Choose apps**, tick the apps whose traffic should go through the tunnel.
4. Tap **Enable tunnel**. Accept Android's "Connection request" dialog the first
   time. Status panel shows handshake and RX/TX.
5. Toggle **Auto-start on boot** on if you want it sticky across reboots.

## Pasting `.conf` over `adb` (TV remote is painful)

```powershell
$adb shell "cat > /sdcard/wg.conf" < my-shield.conf
```

Then in the app, **Edit tunnel config** → **Load from /sdcard/wg.conf**.

## Architecture

```
ConfigEditActivity     AppPickerActivity        MainActivity
       |                       |                      |
       v                       v                      v
            +---- TunnelConfigRepo (DataStore) ----+
                                |
                                v
                       TunnelManager (singleton)
                                |
                                v
              com.wireguard.android.backend.GoBackend
                                |
                                v
            GoBackend$VpnService  --->  tun  --->  wireguard-go
                                                       |
                                                       v
                                                  UDP to peer endpoint
```

## Permissions

- `BIND_VPN_SERVICE` on the `GoBackend$VpnService` declaration — granted by the
  system after the user accepts the standard Android VPN consent dialog.
- `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE` — for sticky tunnel.
- `INTERNET`, `ACCESS_NETWORK_STATE` — outbound UDP to the WG server.
- `RECEIVE_BOOT_COMPLETED`, `QUERY_ALL_PACKAGES` — boot re-arm; list installed apps
  in the picker.

## Never do

- Hardcode private keys into the repo. The `.conf` lives in app-private DataStore.
- Strip `QUERY_ALL_PACKAGES` without replacing it with a per-package query path,
  or the app picker shows nothing on API 30+.
