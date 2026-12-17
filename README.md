# Phone MCP

An Android app that runs an [MCP](https://modelcontextprotocol.io) server on your phone, so Claude can see and control it.
You tap **Start MCP**, copy the URL, and add it in Claude as a custom connector.

Version 0.3.0. It works day to day on a rooted Pixel 9 (crDroid) with Claude's custom connectors. It is still 0.x
because the planned on-phone approvals and per-app allowlist aren't built yet (see below).

## What works

| Area | Status |
|---|---|
| MCP server | Streamable HTTP on `127.0.0.1` only, JSON responses (no SSE). Serves the current spec (2026-07-28, stateless) and the older handshake versions (2025-03-26 → 2025-11-25) on the same endpoint. |
| Connection | Built-in Cloudflare **quick tunnel** (random `https://….trycloudflare.com` URL, no account). **Tailscale Funnel** (fixed `https://<name>.<tailnet>.ts.net` URL, free Tailscale account). **Local only** mode for testing with `adb forward`. |
| Auth | 256-bit random secret in the URL path (`/mcp/<secret>`). Every other path returns an empty 404. Regenerate button. The secret is never logged. |
| Backend | Root only (Magisk / KernelSU / APatch), through one long-lived `su` shell. |
| Tools | `get_device_state`, `screenshot`, `get_ui_tree`, `tap`, `tap_element`, `long_press`, `swipe`, `type_text` (Unicode incl. Lao, via clipboard paste), `press_key`, `list_apps`, `open_app`, `close_app`, `wait_for_screen_change` |
| Safety | Fixed block list (this app, root managers, password managers, authenticators, Settings) checked on the server before every screen tool. Refuses to act while the phone is locked. Refuses to type into password fields, and hides their content in the UI tree. Pause/Stop in the notification. Auto-pause after 15 min idle (configurable): the tunnel and URL stay up, tool calls are refused until you tap Resume. |
| UI | One Material 3 screen with dynamic colour: Start/Stop, status, URL with Copy and QR, Pause, settings, activity log, tunnel log. |

## Not built yet

- Virtual display, floating preview, floating chat bubble, `wait_for_user` / `say`, takeover detection
- Shizuku backend (root only for now)
- Cloudflare named tunnel with your own domain
- Editable per-app allowlist, on-phone approvals, persistent activity log with thumbnails
- Notifications, macros, shell/logcat/settings tools
- OAuth

## Install

1. Download `PhoneMCP-<version>.apk` and install it (`adb install PhoneMCP-0.3.0.apk`, or open the file on the phone).
   Updates install over the old version and keep your settings, as long as they're signed with the same key (see
   [Signing key](#signing-key)).
2. Open **Phone MCP** and allow notifications.
3. Tap **Start MCP**. Your root manager asks to grant root: allow it.
4. Wait for status **Running** and a `https://….trycloudflare.com/mcp/…` URL (usually 5–15 s).
5. Tap **Copy URL**.

## Connect Claude

1. In Claude (claude.ai on the web or desktop): **Settings → Connectors → Add custom connector**.
2. Paste the URL, leave the OAuth fields empty, and save.
3. In a chat, enable the connector and try: *"Take a screenshot of my phone and tell me what's on it."*

Claude reaches the connector from Anthropic's servers, so the phone needs internet. A connector added on the web also shows up in the Claude mobile app.

**The quick-tunnel URL changes every time you press Start** (and if cloudflared itself has to restart). When it
changes, edit the connector in Claude and paste the new URL. To keep the same URL, use **Pause** instead of Stop: the
idle timer also only pauses, so the tunnel stays up and calls are refused until you tap Resume. Use Tailscale Funnel
for a URL that survives restarts.

## Tailscale Funnel (fixed URL)

Plain Tailscale can't be used: Claude connects from Anthropic's servers, which aren't in your tailnet. Funnel publishes
one port of one device on the public internet, so Claude can reach it. The app runs its own small Tailscale node
(`tools/tsfunnel`, built on Tailscale's open-source `tsnet` library), so it doesn't need the official Tailscale app or
Android's VPN slot. **Turn the official Tailscale app off while using Funnel:** with both on, larger replies
(screenshots, the TLS handshake) were dropped in testing and calls failed with Bad Gateway. TLS ends on the phone, so Tailscale relays encrypted traffic it can't read. Log upload
to Tailscale is turned off.

One-time setup:

1. Create a free account at tailscale.com (GitHub, Microsoft, Apple and other sign-ins work; Google isn't needed).
2. In Phone MCP choose **Tailscale Funnel**, optionally change the device name, and tap **Start MCP**.
3. Tap **Open login page** and log in. The phone appears in your tailnet as `phone-mcp`.
4. If Funnel isn't on for your tailnet yet, the app shows **Enable Funnel**: tap it and confirm on Tailscale's page
   (it turns on HTTPS certificates and Funnel, like `tailscale funnel` does). The app continues by itself.
5. When the status says Running, copy the URL and add it in Claude once.

The first time, the public DNS name can take a few minutes to start working. Later starts reuse the login and the URL.
**Log out of Tailscale** in the app forgets the login; remove the device in the admin console too if you want it gone.
The helper runs as root (an ordinary app process may not be allowed to read the network interface list Tailscale
needs), exits when the app closes its input, and is also killed by name on Stop.

## Tested on the phone

Through Claude's connector on a Pixel 9 (December 2026):

| Check | Cloudflare | Tailscale Funnel |
|---|---|---|
| Device state, UI tree, list apps | ✅ | ✅ |
| Screenshots at 0.1, 0.25 and 0.5 scale | ✅ | ✅ (only with the official Tailscale app off) |
| Open Clock, read it as text, tap the Stopwatch tab, verify with a screenshot | ✅ | ⚠️ about 1 call in 3 failed with Bad Gateway |

Still to test: Lao text input, long waits (`wait_for_screen_change` in a game), the block list, auto-pause and Resume.

## Testing without Claude (local only mode)

Switch the connection to **Local only**, start, then from a computer:

```bash
adb forward tcp:8080 tcp:<port shown in the app>
# then point the MCP Inspector or any MCP client at http://127.0.0.1:8080/mcp/<secret>
```

## Build

Needs JDK 17+, the Android SDK (platform 37.2), and Go for the tunnel binary.

```bash
tools/build-cloudflared.sh          # builds app/src/main/jniLibs/arm64-v8a/libcloudflared.so (~26 MB)
tools/build-tsfunnel.sh             # builds app/src/main/jniLibs/arm64-v8a/libtsfunnel.so (~21 MB)
./gradlew testDebugUnitTest assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

### Signing key

Android only installs an update over the app if both are signed with the same key. The key is **not in this repository**
(it is public). Keep `keystore/phonemcp-release.jks` and `keystore/keystore.properties` somewhere safe and private, and
put both in a `keystore/` folder at the repo root before building a release. Without them, `assembleRelease` makes an
unsigned APK, and a build signed with any other key can only be installed after uninstalling the app, which loses the
secret, the Tailscale login and the root grant.

The key is the one the early `-demo` builds were signed with, so 0.3.0 installs over them.

### Why cloudflared is built from source

The official `linux-arm64` binary can't resolve DNS on Android: Go reads `/etc/resolv.conf`, which Android doesn't have,
and falls back to `127.0.0.1:53`. `tools/cloudflared/zz_android_dns.go` adds a resolver that uses the servers the app
passes in `CLOUDFLARED_DNS` (the phone's current DNS, then 1.1.1.1 / 8.8.8.8 / 9.9.9.9). The app also points it at
Android's CA certificates with `SSL_CERT_DIR`. The binary ships inside the APK as `libcloudflared.so`, so Android installs it
as an executable file.

## Known limits and risks

- **Block list only checks the foreground app.** Taps on the status bar or quick settings aren't attributed to an app. The check also races with app switches: it runs right before each action, not during it.
- **Claude can't use Phone MCP's own screen** (it blocks itself). But it could pull down the notification shade and press the notification's Pause/Resume button, because SystemUI isn't blocked. The full design needs Pause/Resume and approvals that ignore injected input.
- **`get_ui_tree` uses `uiautomator dump`.** It takes 1–3 s, fails while the screen animates, and shows little for games and canvas UIs. A later milestone replaces it with an AccessibilityService.
- **Screenshots of FLAG_SECURE apps come back black.** The tool says so.
- **Long tasks.** Each screenshot costs Claude context. A full chess game may not fit in one Claude turn: a reason to read the move list as text where the app exposes it.
- **Tailscale Funnel was less reliable than Cloudflare in testing.** Even with the Tailscale app off, about 1 in 3
  calls failed with Bad Gateway before reaching the phone (on one Wi-Fi network). Cloudflare passed every call on the same
  network. Not yet diagnosed; it may depend on the network.
- **Anyone with the URL controls the phone.** Don't share it. Stop the server when you're not using it.

## Layout

```
app/src/main/java/dev/phonemcp/
  mcp/McpHandler.kt     JSON-RPC + MCP protocol (both eras), no Android code, unit tested
  mcp/HttpServer.kt     Ktor CIO on 127.0.0.1, secret path check
  mcp/Security.kt       secret generation and matching, app block list
  device/RootShell.kt   persistent su shell
  device/PhoneDevice.kt screenshots, UI tree, input, apps, device state
  device/PhoneTools.kt  the MCP tools and their descriptions
  tunnel/QuickTunnel.kt runs cloudflared, parses the URL, restarts with backoff (10 min on a Cloudflare 429)
  tunnel/FunnelTunnel.kt runs the Tailscale Funnel helper as root, shows the login link and the fixed URL
  McpService.kt         foreground service: server + tunnel + idle timer + notification
  MainActivity.kt       Compose UI
tools/                  build scripts, cloudflared DNS patch, tsfunnel (Go helper for Tailscale Funnel)
```
