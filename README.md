# Phone MCP

An Android app that runs an [MCP](https://modelcontextprotocol.io) server on your phone, so Claude can see and control it.
You turn on the **Server** switch, copy the URL, and add it in Claude as a custom connector.

Version 0.6.1. The core (screen, input, apps, tunnels) is tested on a rooted Pixel 9 (crDroid) with Claude's custom
connectors. Newer parts (notifications, per-app access with on-phone approvals, background screen, fast screen reading,
orange border) passed a first test on the phone; approval prompts and floating windows (0.6.0) are not yet tested (see [Tested on the phone](#tested-on-the-phone)).

## What works

| Area | Status |
|---|---|
| MCP server | Streamable HTTP on `127.0.0.1` only, JSON responses (no SSE). Serves the current spec (2026-07-28, stateless) and the older handshake versions (2025-03-26 → 2025-11-25) on the same endpoint. |
| Connection | Built-in Cloudflare **quick tunnel** (random `https://….trycloudflare.com` URL, no account). **Tailscale Funnel** (fixed `https://<name>.<tailnet>.ts.net` URL, free Tailscale account). **Local only** mode for testing with `adb forward`. |
| Auth | 256-bit random secret in the URL path (`/mcp/<secret>`). Every other path returns an empty 404. Regenerate button. The secret is never logged. |
| Backend | Root only (Magisk / KernelSU / APatch), through one long-lived `su` shell. |
| Tools | `get_device_state`, `screenshot`, `get_ui_tree`, `tap`, `tap_element`, `long_press`, `swipe`, `type_text` (Unicode incl. Lao, via clipboard paste), `press_key`, `list_apps`, `open_app`, `close_app`, `wait_for_screen_change`, `wait_for_text`, `background_screen`, `list_notifications`, `open_notification`, `dismiss_notification`. Screen tools take `display: "main" \| "background"`. `screenshot`, `wait_for_screen_change` and `screenshot_after` take a `region` to return only part of the screen (say a chess board); taps keep full-screen coordinates. |
| Fast screen reading | A read-only accessibility service, switched on through root while the server runs and off on Stop. The UI tree takes milliseconds instead of 1–3 s, works during animations, and can wait for text. Falls back to `uiautomator` if it can't start. It only taps, scrolls or enters text while a floating window is open (see below). |
| Background screen | `background_screen` starts a second 720×1600 screen through Android's "simulate secondary display" feature (root). Claude works there while you use the phone; you see it as a floating window you can drag and pinch. The settings it changes (including "Force desktop mode on external displays", turned off while it runs) are restored on stop. |
| Notifications | List, open and dismiss, through a notification listener granted through root while the server runs (switch in the app). Notifications from blocked apps are left out; Ask apps show without content. Android 15+ already hides one-time codes from listeners like this one. |
| Keep screen on | While Claude is working (a tool call in the last 2 minutes, not paused, phone unlocked), a screen wake lock stops the screen timing out. It never turns the screen on, and the power button still turns it off. Switch in the app, on by default. |
| Floating windows | Chat with Claude from the Claude app opened as a bubble (long-press its icon, Bubble) while Claude works full screen under it. Phone MCP finds floating apps (app bubbles, picture-in-picture, freeform windows) in Android's task list and treats them as yours: they are left out of the foreground app (so app access rules apply to the app underneath), the UI tree and `wait_for_screen_change`; taps on them are refused; keys are refused while one has the keyboard. While one is open, taps, typing and quick swipes go through accessibility actions (click, set text, scroll), because a real touch outside an open bubble closes it and typed keys would go into your chat. Big targets (a game board, a whole page) still get a real touch, since an accessibility click lands in the element's middle. Screenshots still show the window; the result says where it is. 0.6.0 replaces Phone MCP's own chat bubble with this. |
| App access and approvals | Per app: Allow, Ask or Block, plus a default for apps not in the list. **Ask** shows a prompt on the phone the first time Claude uses the app after each Start (Deny / Allow once / Allow for this session). Optional prompts before typing, closing apps and opening notifications. While a prompt is on screen, Claude's taps, swipes and keys on the main screen are refused, and the prompt is part of this app, which is always blocked, so Claude can't answer its own request. Prompts aren't shown over the lock screen. |
| Safety | Fixed block list (this app, root managers, password managers, authenticators, Settings) checked on the server before every screen tool. Refuses to act while the phone is locked. Refuses to type into password fields, and hides their content in the UI tree. Pause/Stop in the notification. Auto-pause after 15 min idle (configurable): the tunnel and URL stay up, tool calls are refused until you tap Resume. |
| Orange border | While Claude uses the main screen, a solid orange line runs around the screen's edges (following its rounded corners). It brightens briefly on each action and fades out 15 s after Claude's last call, or at once on Pause/Stop. Drawn through the accessibility service (a trusted overlay, so it never blocks your touches); if that isn't running, through an ordinary overlay at 80% opacity, the most Android allows before it blocks touches. Switch in the app. It shows up in Claude's screenshots, and Claude is told to ignore it. |
| UI | A plain, light settings-style screen: one Server switch with a status line, the connector URL (secret hidden until you tap Show) with Copy / QR code / Pause, connection choice, what Claude may do, session settings, activity list, tunnel log. Orange is used only for "Claude is using the phone". The phone's own font; no Google services. The chat bubble, approval prompt and App access screen match. |

## Not built yet

- Takeover detection (pause when you touch the screen Claude is using)
- Replying to notifications, pressing their action buttons
- Shizuku backend (root only for now)
- Cloudflare named tunnel with your own domain
- Persistent activity log with thumbnails
- Macros, shell/logcat/settings tools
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

Version 0.5.1, Cloudflare, same phone:

| Check | Result |
|---|---|
| Orange border: shows around the whole screen above the status bar, follows the rounded corners, stays on top of other apps | ✅ |
| Fast screen reading (accessibility service): UI tree, chat bubble left out of it | ✅ |
| List notifications (one from a blocked app left out) | ✅ |
| Open Clock, tap the Alarms tab | ✅ |
| Background screen: start, open an app there, floating window on the main screen, stop | ✅ in 0.5.3. Before that, the developer option "Force desktop mode on external displays" made apps open as small windows; 0.5.3 turns it off while the background screen runs (restored on stop), and Chrome then opened full screen. An app that was already used as a window there may keep its title bar. A taskbar still shows at the bottom of the background screen. |
| Chat bubble (removed in 0.6.0): `wait_for_user` showed the question, the user's reply came back | ✅ |
| Chess on chess.com against a bot, on the background screen, by tapping squares | ✅ won by checkmate. Moving pieces, castling and promotion all worked. `wait_for_screen_change` never noticed the bot's reply in 0.5.3: it averaged the change over the whole screen, and one piece moving stayed under its threshold. 0.5.4 counts changed pixels instead, compares against the screen just after Claude's move, and can watch only a region. |
| 0.5.4: two taps, then `wait_for_screen_change` with the board as `region`, for three chess moves | ✅ caught all three bot replies and returned only the board (one 360×360 image per move instead of up to two full-screen images). `screenshot_after` with a region also returned just the board, but 0.7 s after the tap is too early for the bot's reply. |

Still to test: approval prompts (needs an app set to Ask), floating windows (0.6.0), the border fading out, Lao text input, the block list, auto-pause and Resume.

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
- **Claude can't use Phone MCP's own screen** (it blocks itself), and can't touch the main screen while an approval prompt shows. But it could pull down the notification shade and press the notification's Pause/Resume button, because SystemUI isn't blocked.
- **Approvals rely on the server refusing input, not on telling fake taps from real ones.** `input tap` reuses the real touchscreen's device id, and root can write to the touchscreen directly, so the prompt itself can't reliably tell Claude's taps from yours. It only drops input from virtual devices, as an extra layer.
- **Background screen.** While it's on, the developer setting "Force activities to be resizable" is on too (restored on stop). Some apps refuse to run on a second screen or look odd at 720×1600. It is captured through the accessibility service, so it doesn't work if that service can't start.
- **`get_ui_tree` uses `uiautomator dump`.** It takes 1–3 s, fails while the screen animates, and shows little for games and canvas UIs. A later milestone replaces it with an AccessibilityService.
- **Screenshots of FLAG_SECURE apps come back black.** The tool says so.
- **Long tasks.** Each screenshot costs Claude context: a chess game with a full screenshot per move took about 40 images. Use `region` to send just the board, and read text with `get_ui_tree` where the app exposes it.
- **`wait_for_screen_change` can still miss a very fast reply.** It compares against the screen 0.4 s after Claude's last action; a change that lands before that is part of the picture it compares against.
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
  device/Frames.kt      change detection for wait_for_screen_change (unit tested)
  device/PhoneTools.kt  the MCP tools, their descriptions, and the per-call checks (block list, app access, approvals)
  a11y/                 accessibility service: fast UI tree and screenshots on any display, wait for text, and clicks / text / scrolls while a floating window is open
  display/              background screen (simulated secondary display through root)
  notify/               notification listener: list, open, dismiss
  policy/               per-app Allow/Ask/Block, approval queue, approval prompt, App access screen
  border/               the orange "Claude is in control" frame (overlay window)
  ui/                   theme and shared Compose parts (list rows, switches, buttons)
  tunnel/QuickTunnel.kt runs cloudflared, parses the URL, restarts with backoff (10 min on a Cloudflare 429)
  tunnel/FunnelTunnel.kt runs the Tailscale Funnel helper as root, shows the login link and the fixed URL
  McpService.kt         foreground service: server + tunnel + idle timer + notification
  MainActivity.kt       Compose UI
tools/                  build scripts, cloudflared DNS patch, tsfunnel (Go helper for Tailscale Funnel)
```

## Credits

Icons: Material Symbols Rounded (Apache 2.0), converted to vector drawables.
