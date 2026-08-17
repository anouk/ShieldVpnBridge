const fs = require("fs");
const {
  Document, Packer, Paragraph, TextRun, Table, TableRow, TableCell,
  Header, Footer, AlignmentType, LevelFormat, TableOfContents, HeadingLevel,
  BorderStyle, WidthType, ShadingType, PageNumber, PageBreak, ExternalHyperlink,
} = require("docx");

const ACCENT = "2E5C8A";
const LIGHT = "EAF1F8";
const GREYBG = "F2F2F2";
const CW = 9360; // content width, US Letter, 1" margins

// ---- helpers ---------------------------------------------------------------
const H1 = (t) => new Paragraph({ heading: HeadingLevel.HEADING_1, children: [new TextRun(t)] });
const H2 = (t) => new Paragraph({ heading: HeadingLevel.HEADING_2, children: [new TextRun(t)] });
const P = (runs, opts = {}) =>
  new Paragraph({ spacing: { after: 120 }, children: Array.isArray(runs) ? runs : [new TextRun(runs)], ...opts });
const T = (t, o = {}) => new TextRun({ text: t, ...o });
const code = (t) => new TextRun({ text: t, font: "Consolas", size: 18 });
const bullet = (runs) =>
  new Paragraph({ numbering: { reference: "b", level: 0 }, spacing: { after: 60 },
    children: Array.isArray(runs) ? runs : [new TextRun(runs)] });
const numbered = (runs, ref = "n") =>
  new Paragraph({ numbering: { reference: ref, level: 0 }, spacing: { after: 60 },
    children: Array.isArray(runs) ? runs : [new TextRun(runs)] });

function codeBlock(lines) {
  return lines.map((ln, i) =>
    new Paragraph({
      shading: { fill: GREYBG, type: ShadingType.CLEAR },
      spacing: { before: i === 0 ? 40 : 0, after: i === lines.length - 1 ? 120 : 0 },
      indent: { left: 120, right: 120 },
      children: [new TextRun({ text: ln || " ", font: "Consolas", size: 18 })],
    }));
}

const border = { style: BorderStyle.SINGLE, size: 1, color: "CCCCCC" };
const borders = { top: border, bottom: border, left: border, right: border,
  insideHorizontal: border, insideVertical: border };

function table(headers, rows, widths) {
  const mk = (text, isHeader, w) =>
    new TableCell({
      borders, width: { size: w, type: WidthType.DXA },
      shading: { fill: isHeader ? ACCENT : "FFFFFF", type: ShadingType.CLEAR },
      margins: { top: 60, bottom: 60, left: 120, right: 120 },
      children: [new Paragraph({ children: text.map((r, i) =>
        typeof r === "string"
          ? new TextRun({ text: r, bold: isHeader, color: isHeader ? "FFFFFF" : "000000", size: isHeader ? 20 : 20 })
          : r) })],
    });
  return new Table({
    width: { size: CW, type: WidthType.DXA },
    columnWidths: widths,
    rows: [
      new TableRow({ tableHeader: true, children: headers.map((h, i) => mk([h], true, widths[i])) }),
      ...rows.map((cells) => new TableRow({
        children: cells.map((c, i) => mk(Array.isArray(c) ? c : [c], false, widths[i])),
      })),
    ],
  });
}

// ---- document --------------------------------------------------------------
const doc = new Document({
  creator: "Shield VPN Bridge project",
  title: "Shield VPN Bridge — Technical Overview",
  styles: {
    default: { document: { run: { font: "Arial", size: 21 } } },
    paragraphStyles: [
      { id: "Title", name: "Title", basedOn: "Normal", next: "Normal",
        run: { size: 48, bold: true, color: ACCENT, font: "Arial" },
        paragraph: { spacing: { after: 80 } } },
      { id: "Heading1", name: "Heading 1", basedOn: "Normal", next: "Normal", quickFormat: true,
        run: { size: 30, bold: true, color: ACCENT, font: "Arial" },
        paragraph: { spacing: { before: 280, after: 140 }, outlineLevel: 0,
          border: { bottom: { style: BorderStyle.SINGLE, size: 6, color: ACCENT, space: 2 } } } },
      { id: "Heading2", name: "Heading 2", basedOn: "Normal", next: "Normal", quickFormat: true,
        run: { size: 24, bold: true, color: "1F3F5C", font: "Arial" },
        paragraph: { spacing: { before: 180, after: 100 }, outlineLevel: 1 } },
    ],
  },
  numbering: {
    config: [
      { reference: "b", levels: [{ level: 0, format: LevelFormat.BULLET, text: "•",
        alignment: AlignmentType.LEFT, style: { paragraph: { indent: { left: 540, hanging: 280 } } } }] },
      { reference: "n", levels: [{ level: 0, format: LevelFormat.DECIMAL, text: "%1.",
        alignment: AlignmentType.LEFT, style: { paragraph: { indent: { left: 540, hanging: 280 } } } }] },
      { reference: "n2", levels: [{ level: 0, format: LevelFormat.DECIMAL, text: "%1.",
        alignment: AlignmentType.LEFT, style: { paragraph: { indent: { left: 540, hanging: 280 } } } }] },
    ],
  },
  sections: [{
    properties: {
      page: { size: { width: 12240, height: 15840 },
        margin: { top: 1440, right: 1440, bottom: 1440, left: 1440 } },
    },
    headers: { default: new Header({ children: [ new Paragraph({
      alignment: AlignmentType.RIGHT,
      border: { bottom: { style: BorderStyle.SINGLE, size: 4, color: "CCCCCC", space: 4 } },
      children: [new TextRun({ text: "Shield VPN Bridge — Technical Overview", color: "888888", size: 16 })],
    }) ] }) },
    footers: { default: new Footer({ children: [ new Paragraph({
      alignment: AlignmentType.CENTER,
      children: [ new TextRun({ text: "Confidential — internal use   |   Page ", color: "888888", size: 16 }),
        new TextRun({ children: [PageNumber.CURRENT], color: "888888", size: 16 }),
        new TextRun({ text: " of ", color: "888888", size: 16 }),
        new TextRun({ children: [PageNumber.TOTAL_PAGES], color: "888888", size: 16 }) ],
    }) ] }) },
    children: [
      // ---- title block ----
      new Paragraph({ style: "Title", spacing: { before: 360 }, children: [new TextRun("Shield VPN Bridge")] }),
      new Paragraph({ spacing: { after: 200 }, children: [
        new TextRun({ text: "Per-app WireGuard routing, a per-app kill switch, and device-wide DNS filtering on an Android TV (NVIDIA Shield)", size: 24, color: "555555" }) ] }),
      table(
        ["Field", "Value"],
        [
          ["Document", "Technical overview & operations guide"],
          ["Prepared", "18 June 2026"],
          ["Platform", "NVIDIA Shield TV Pro (2019), Android 11 / API 30, arm64-v8a"],
          ["App package", [code("com.basecamp.shieldvpn")]],
          ["Status", "Built, deployed, and verified on-device"],
        ],
        [2600, 6760]
      ),
      new Paragraph({ spacing: { before: 240 }, children: [new TextRun({ text: "Contents", bold: true, size: 24, color: ACCENT })] }),
      new TableOfContents("Contents", { hyperlink: true, headingStyleRange: "1-2" }),
      new Paragraph({ children: [new PageBreak()] }),

      // ---- 1. Summary ----
      H1("1. Executive summary"),
      P([
        T("This project is a sideloaded Android TV application that gives a single NVIDIA Shield three networking capabilities that stock Android TV does not offer out of the box: "),
      ]),
      bullet([T("Selective per-app VPN routing — ", { bold: true }), T("a chosen app's traffic is tunnelled through WireGuard to an alternate gateway, while every other app continues to use the normal internet connection.")]),
      bullet([T("A per-app kill switch — ", { bold: true }), T("the chosen app is prevented from reaching the internet whenever the tunnel is not connected, without affecting any other app.")]),
      bullet([T("Device-wide DNS filtering — ", { bold: true }), T("all non-tunnelled apps resolve DNS through a filtering resolver that blocks a curated list of telemetry/tracking domains.")]),
      P([T("The app is built on the official WireGuard for Android library, which bundles a userspace WireGuard implementation ("),
        code("wireguard-go"), T("), so "), T("no root is required", { bold: true }), T(". The DNS filtering uses Android's built-in Private DNS feature pointed at a hosted filtering resolver — also no root and no second VPN.")]),

      // ---- 2. Environment ----
      H1("2. Environment & key facts"),
      table(
        ["Item", "Detail"],
        [
          ["Device", "NVIDIA Shield TV Pro (2019), Android 11 (API 30), arm64-v8a, not rooted"],
          ["adb endpoint", [code("192.168.150.49:5555"), T(" (network debugging, persists across reboot)")]],
          ["VPN app", [code("com.basecamp.shieldvpn"), T(" (“Shield VPN Bridge”)")]],
          ["Tunnelled app", [code("com.google.android.youtube.tvunplugged")]],
          ["WireGuard library", [code("com.wireguard.android:tunnel:1.0.20260102")]],
          ["DNS resolver", [T("ControlD (DNS-over-TLS): "), code("izgnf9ypqd.dns.controld.com")]],
          ["Blocklist", "HaGeZi “native.xiaomi” tracking domains (346 entries)"],
        ],
        [2400, 6960]
      ),

      // ---- 3. Architecture ----
      H1("3. Architecture overview"),
      P("The app is intentionally thin. The single source of truth for the tunnel is the raw WireGuard configuration text held in app-private storage (DataStore). The user-facing screens edit that text or the included-apps list; a process-wide manager drives the WireGuard backend, which owns the Android VpnService."),
      codeBlock([
        "MainActivity     ConfigEditActivity      AppPickerActivity",
        "     |                  |                      |",
        "     +------- TunnelConfigRepo (DataStore: .conf text) -------+",
        "                           |",
        "                    TunnelManager  (process-wide singleton)",
        "                           |",
        "                    GoBackend  (wireguard-android library)",
        "                           |",
        "             GoBackend$VpnService  (tun device, wireguard-go)",
      ]),
      P([T("Crucial constraint: "), T("Android allows only one active VPN at a time.", { bold: true }),
        T(" Every capability below had to be designed around that single VPN slot — which is why the kill switch reuses the existing WireGuard service rather than adding a second one, and why DNS filtering is done outside the app entirely.")]),

      // ---- 4. Per-app routing ----
      H1("4. Per-app VPN routing"),
      P([T("WireGuard's "), code("[Interface]"), T(" block carries an "), code("IncludedApplications"),
        T(" line listing the packages whose traffic enters the tunnel. The library translates that into "),
        code("VpnService.addAllowedApplication()"), T(" calls, so only those apps are captured; all other apps bypass the VPN and use the device's normal gateway. The in-app “Choose apps” screen simply rewrites that one line.")]),
      P([T("Verified on-device: with the tunnel up, the VPN network object reports it applies to "),
        code("Uid: 10088"), T(" only — the UID of the tunnelled app — confirming a true split tunnel.")]),

      // ---- 5. Kill switch ----
      H1("5. Per-app kill switch"),
      P("Goal: the selected app must not reach the internet unless the tunnel is up and connected, while every other app keeps working at all times."),
      H2("How it works"),
      P([T("A WireGuard tunnel that is "), T("up but not handshaking", { italics: true }),
        T(" already blackholes the apps it captures: their packets enter the tunnel device, the userspace engine cannot deliver them, and they are dropped — they never fall back to the clear gateway. The kill switch exploits this instead of adding a separate blocking service.")]),
      P([T("The manager has three modes:")]),
      table(
        ["Mode", "Behaviour"],
        [
          [[code("NORMAL")], "Real config is up; the selected app is tunnelled."],
          [[code("BLACKHOLE")], [T("The same VpnService is up with a synthetic config: identical "), code("[Interface]"), T(" and app filter, but a single dummy peer at "), code("192.0.2.1:51820"), T(" (an unroutable RFC-5737 test-net address) that can never complete a handshake. The selected app is captured and its traffic dropped; all other apps are unaffected.")]],
          [[code("OFF")], "Nothing is up; the selected app uses the normal gateway (kill switch disabled)."],
        ],
        [1900, 7460]
      ),
      P([T("Because "), code("BLACKHOLE"), T(" reuses the existing WireGuard "), code("GoBackend"),
        T(" service, it does "), T("not", { bold: true }), T(" add a second VpnService and respects Android's one-VPN limit. The kill switch is an opt-in toggle (default off); enabling it changes “Disable” so that it swaps to the blackhole rather than tearing the tunnel down.")]),

      // ---- 6. Durability ----
      H1("6. Durability after reboot or process death"),
      P("Two mechanisms keep the protection in place when the app is not actively running:"),
      numbered([T("Launch / boot re-arm — ", { bold: true }), T("a boot receiver re-establishes the desired state after a reboot (the real tunnel if auto-start is on, otherwise the blackhole), and opening the app re-arms the blackhole if it was lost.")]),
      numbered([T("Always-on VPN callback — ", { bold: true }), T("a custom Application registers WireGuard's always-on callback so that when Android restarts the VPN service (for example after the OS kills the process), the tunnel state is re-established automatically.")]),
      P([T("Android's always-on VPN is enabled at the system level for the app: ")]),
      codeBlock(["adb shell settings put secure always_on_vpn_app com.basecamp.shieldvpn"]),
      P([T("Verified by a full device reboot: the VPN interface ("), code("tun0"),
        T(") came back up automatically within ~30 seconds of boot, with no user interaction.")]),

      // ---- 7. DNS ----
      H1("7. Device-wide DNS filtering (non-VPN apps)"),
      P([T("Filtering DNS for the apps that are "), T("not", { italics: true }),
        T(" in the tunnel cannot be done inside this app — the single VPN slot is already used for routing, and intercepting DNS for the other apps would require rebuilding the app as a full packet-routing DNS filter. Instead this is done with Android's built-in "),
        T("Private DNS", { bold: true }), T(" (DNS-over-TLS), which applies to all apps and coexists with the VPN.")]),
      H2("Resolver & blocklist"),
      bullet([T("Resolver: "), T("ControlD", { bold: true }), T(" (free, hosted DoT). A device endpoint is bound to a “Privacy Profile.”")]),
      bullet([T("Blocklist: the 346 domains from the HaGeZi "), code("native.xiaomi-onlydomains"),
        T(" list were added to the profile as custom block rules via the ControlD API (bulk "),
        code("hostnames[]"), T(" POST, "), code("do=0"), T(").")]),
      H2("Device setting"),
      codeBlock([
        "adb shell settings put global private_dns_mode hostname",
        "adb shell settings put global private_dns_specifier izgnf9ypqd.dns.controld.com",
      ]),
      H2("Result (verified)"),
      table(
        ["Traffic", "DNS path", "Xiaomi list filtered?"],
        [
          ["Tunnelled app (YouTube TV)", [T("WireGuard tunnel → "), code("8.8.8.8 / 1.1.1.1")], "No (by design)"],
          ["All other apps", "ControlD DoT (Private DNS)", "Yes"],
        ],
        [3200, 3760, 2400]
      ),
      P([T("On-device test: list domains such as "), code("mistat.india.xiaomi.com.edgesuite.net"),
        T(" resolve to "), code("127.0.0.1"), T(" (sinkholed), while "), code("google.com"),
        T(" and "), code("cloudflare.com"), T(" resolve to real addresses.")]),

      // ---- 8. Build & deploy ----
      H1("8. Build & deployment"),
      P("The project builds from the command line with no Android Studio required:"),
      table(
        ["Component", "Version / path"],
        [
          ["JDK", "OpenJDK 21 (Android Studio JBR or standalone)"],
          ["Gradle", "8.7"],
          ["Android Gradle Plugin", "8.5.2"],
          ["compileSdk / targetSdk", "34"],
          ["minSdk", "29"],
        ],
        [3400, 5960]
      ),
      P("Build and install:"),
      codeBlock([
        "gradle :app:assembleDebug --console=plain --no-daemon",
        "adb -s 192.168.150.49:5555 install -r \\",
        "    app/build/outputs/apk/debug/app-debug.apk",
      ]),

      // ---- 9. Operations ----
      H1("9. Operations & maintenance"),
      H2("Common commands"),
      table(
        ["Task", "Command"],
        [
          ["Connect adb", [code("adb connect 192.168.150.49:5555")]],
          ["Disable Private DNS", [code("adb shell settings put global private_dns_mode off")]],
          ["Disable always-on VPN", [code("adb shell settings delete secure always_on_vpn_app")]],
          ["Check VPN interface", [code("adb shell ip addr show tun0")]],
        ],
        [3000, 6360]
      ),
      H2("Updating the blocklist"),
      P([T("The 346 ControlD rules are a static snapshot. ControlD also offers a built-in, auto-updating “Native Tracking → Xiaomi” filter that covers the same ground; switching to it (and deleting the custom rules) would remove the need to refresh the list manually.")]),
      H2("Security note"),
      bullet([T("The WireGuard private key lives only in app-private DataStore on the device — it is never committed to the repository or bundled in the APK.")]),
      bullet([T("The ControlD API token used to load the blocklist should be rotated periodically from the ControlD dashboard.")]),

      // ---- 10. Limitations ----
      H1("10. Known limitations & residual gaps"),
      bullet([T("Kill-switch swap window: ", { bold: true }), T("there is a sub-second window during the enable↔disable config swap. For a zero-gap guarantee, Android always-on VPN can be put into “lockdown” mode, at the cost of blocking all apps (not just the selected one) whenever the VPN is fully down.")]),
      bullet([T("DNS filtering is resolver-side: ", { bold: true }), T("if the ControlD profile or device endpoint is deleted, Private DNS will fail closed (apps lose DNS) until the setting is changed.")]),
      bullet([T("Network dependence: ", { bold: true }), T("the device's adb address (192.168.150.49) is DHCP-assigned and may change if it moves networks.")]),

      new Paragraph({ spacing: { before: 240 }, border: { top: { style: BorderStyle.SINGLE, size: 4, color: "CCCCCC", space: 6 } },
        children: [new TextRun({ text: "Prepared for internal IT review. Built on the official WireGuard for Android library and Android's native VpnService / Private DNS APIs; no device root or custom firmware is used.", italics: true, color: "777777", size: 18 })] }),
    ].flat(),
  }],
});

Packer.toBuffer(doc).then((buf) => {
  fs.writeFileSync(process.argv[2], buf);
  console.log("wrote " + process.argv[2] + " (" + buf.length + " bytes)");
});
