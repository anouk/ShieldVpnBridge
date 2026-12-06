# Shield VPN Bridge

Per-app WireGuard client for Android TV, built for the NVIDIA Shield TV Pro
(2019). Pick the apps you want tunnelled; their traffic goes through a
WireGuard tunnel to your own server, while every other app keeps using the
device's normal gateway. No root required.

A built-in **kill switch** (on by default) guarantees the selected apps can
never fall back to the clear internet: when the tunnel is down or not yet
handshaking, their traffic is blackholed instead of leaking.

![Main screen](docs/main-screen.png)

## Features

- **Per-app split tunnelling** — a checkbox list of installed apps; only the
  ticked ones are routed into the tunnel (`VpnService` allowed-apps, the same
  mechanism the official WireGuard app uses).
- **Kill switch** — with the switch on, "disabling" the tunnel swaps in a
  synthetic config whose only peer is an unroutable TEST-NET endpoint. The
  selected apps stay captured and their packets are dropped until you
  reconnect. Turning the kill switch off requires an explicit confirmation.
- **Standard `wg-quick` config** — paste the same `.conf` you'd use anywhere
  else. Validated with the official parser on save.
- **TV-friendly config loading** — typing a private key with a remote is
  miserable, so the editor can also load the `.conf` from a file (USB stick or
  `/sdcard`, via a built-in file browser), receive it over the LAN from a
  browser on another device, or you can push it over `adb`.
- **Auto-start on boot** — optionally re-arms the tunnel (or the blackhole,
  when the kill switch is on) after a reboot.
- **Live status** — tunnel state, last-handshake age, and RX/TX counters.

This app does not reimplement WireGuard. It is a thin UI over the official
[`wireguard-android`](https://git.zx2c4.com/wireguard-android/) tunnel
library, which bundles userspace `wireguard-go` — the crypto and packet
handling are all upstream code.

## Requirements

- Android TV device on API 29+ (built for the Shield TV Pro 2019, Android 11).
- A WireGuard server you control (any standard peer works).
- Sideloading access (`adb` or a file-manager install). The app is not on the
  Play Store and uses permissions (`QUERY_ALL_PACKAGES`,
  `MANAGE_EXTERNAL_STORAGE`) that are fine for a sideloaded TV utility but
  would need justification there.

## Install

Grab the APK from [Releases](../../releases) and install it:

```powershell
adb connect <shield-ip>:5555
adb install -r ShieldVpnBridge-v0.1.1-debug.apk
```

## First-run setup

1. Launch **Shield VPN Bridge** on the TV.
2. **Edit tunnel config** → paste or load your full `.conf` (Interface + Peer
   blocks) → **Save**.
3. **Choose apps** → tick the apps whose traffic should use the tunnel.
4. **Enable tunnel** → accept Android's one-time VPN consent dialog. The
   status panel shows the handshake and RX/TX once traffic flows.
5. Optional: toggle **Auto-start on boot**.

![Config editor](docs/config-editor.png)

### Getting the `.conf` onto the device

Four options, in rough order of convenience:

- **Over the network**: **Edit tunnel config** → **Receive over network…**.
  The TV shows a one-time URL (e.g. `http://<tv-ip>:8099/x7k2mq`); open it in
  a browser on your PC or phone, paste or drag-drop the `.conf`, hit **Send
  to TV**. The received config lands in the editor for review — you still
  press **Save**. The server only exists while that dialog is open (10-minute
  cap), accepts uploads only (it never serves your current config), validates
  with the WireGuard parser before accepting, and hides behind a random
  one-time URL token. Note the transfer is plain HTTP on your LAN —
  same trust model as pushing the file over `adb`.
- **USB stick**: copy `wg.conf` to a stick, then **Edit tunnel config** →
  **Browse for .conf…**. On API 30+ the browser needs the "All files access"
  grant the first time; the app walks you through it (or run
  `adb shell appops set com.basecamp.shieldvpn MANAGE_EXTERNAL_STORAGE allow`).
- **adb push**:

  ```powershell
  adb shell "cat > /sdcard/wg.conf" < my-shield.conf
  ```

  then **Browse for .conf…** and pick `/sdcard/wg.conf`.
- **Type it** with the on-screen keyboard. Possible. Not recommended.

## Kill switch — how it works

A WireGuard tunnel that is *up but not handshaking* already blackholes the
apps it captures: their packets enter the `tun` device, `wireguard-go` has
nowhere to deliver them, and they are dropped — they never fall back to the
normal gateway. The kill switch exploits exactly that, so no second
`VpnService` or firewall is needed:

| Mode | What's up | Selected apps |
| --- | --- | --- |
| `NORMAL` | Your real config | Tunnelled to your server |
| `BLACKHOLE` | Synthetic config: same interface + apps, one dummy peer at an unroutable RFC 5737 endpoint | Captured and dropped (offline) |
| `OFF` | Nothing | Use the normal gateway (kill switch disabled) |

With the kill switch on, **Disable tunnel** swaps to `BLACKHOLE` instead of
tearing down, and boot re-arm brings the blackhole up even when auto-start is
off — the selected apps stay offline until you explicitly connect.

Known residual gaps (acceptable for a living-room device): a sub-second
window while the enable/disable config swap replaces the `tun`, and the case
where Android kills the app process while the switch is `OFF` before the next
boot re-arm. Both can be closed with Android's native always-on VPN +
lockdown if you need a hard guarantee.

## Building from source

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Needs JDK 17 and the Android SDK (compileSdk 34). The Gradle wrapper is
checked in. On Windows use `gradlew.bat`.

## Architecture

```
ConfigEditActivity     AppPickerActivity        MainActivity
       |                       |                      |
       v                       v                      v
            +---- TunnelConfigRepo (DataStore) ----+
                                |
                                v
                       TunnelManager (singleton, NORMAL / BLACKHOLE / OFF)
                                |
                                v
              com.wireguard.android.backend.GoBackend
                                |
                                v
            GoBackend$VpnService  --->  tun  --->  wireguard-go
                                                       |
                                                       v
                                              UDP to your WG server
```

The single source of truth is the raw `.conf` text in app-private DataStore.
The `IncludedApplications` line in its `[Interface]` block *is* the app
filter — the app picker just rewrites that line.

## Permissions

| Permission | Why |
| --- | --- |
| `BIND_VPN_SERVICE` (on GoBackend's service) | Standard VPN plumbing; granted via Android's VPN consent dialog |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Outbound UDP to the WireGuard server |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `POST_NOTIFICATIONS` | Keep the tunnel service alive |
| `RECEIVE_BOOT_COMPLETED` | Re-arm tunnel / kill switch on boot |
| `QUERY_ALL_PACKAGES` | List installed apps in the picker (required on API 30+) |
| `MANAGE_EXTERNAL_STORAGE` | The TV file browser for loading `.conf` files (Android TV has no SAF picker) |

## Security notes

- Your `.conf` (including the private key) is stored only in app-private
  DataStore — same protection as the official WireGuard app's storage. It is
  never bundled into the APK or this repo.
- The config editor shows the raw conf on screen while editing; mind who's in
  the room.
- Released APKs are debug-signed: fine for sideloading onto your own device,
  but anyone can sign with a debug key, so verify downloads come from this
  repo's Releases page.

## License

[MIT](LICENSE)
