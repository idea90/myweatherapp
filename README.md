# Phone MCP

An Android app that runs an [MCP](https://modelcontextprotocol.io) server on your phone, so Claude can see and control it.
You turn on the **Server** switch, copy the URL, and add it in Claude as a custom connector.

Version 0.9.0. The core (screen, input, apps, tunnels) is tested on a rooted Pixel 9 (crDroid) with Claude's custom
connectors. Newer parts (notifications, per-app access with on-phone approvals, background screen, fast screen reading,
orange border) passed a first test on the phone; approval prompts and floating windows (0.6.0) are not yet tested (see [Tested on the phone](#tested-on-the-phone)).
0.7.0 (Shizuku, takeover detection, notification buttons and replies, clipboard, files, shell, logcat, settings, macros,
the saved activity log, your own domain, sign-in) passed a first test through Shizuku. 0.8.0 (fewer screenshots, the
status label, Claude's cursor, the animated border) builds and passes its unit tests but hasn't run on a phone yet. 0.8.5 (dark Material 3 Expressive look, sub-agents and the agents window) passed a first test on the phone with root: the cursor, agent screens, opening apps and taps there worked. 0.8.6 fixed opening apps on agent screens (tested: Chrome opens a fresh window and loads pages). 0.8.7's panes were smooth on the phone and Clock read fine beside a second agent. 0.8.8 fixes what was left (Chrome stuck on its logo on an agent screen, and the server stalling while an app is stuck) and hasn't run on a phone yet. 0.8.9 is a sweep of sub-agent bugs (agents left open when a chat ends, reopening an app behind another, two agents reading at once, the agents window after rotation or a service restart) and hasn't run on a phone yet. 0.9.0 lets chat apps on the same phone connect directly. It was tested on a virtual phone (Android 12, test-only root) with a stand-in chat app: connecting, the questions for apps and risky buttons, screen video, and pausing on touch. It hasn't run on a real phone, with Shizuku, or with a real AI yet.

## What works

| Area | Status |
|---|---|
| MCP server | Streamable HTTP on `127.0.0.1` only, JSON responses (no SSE). Serves the current spec (2026-07-28, stateless) and the older handshake versions (2025-03-26 → 2025-11-25) on the same endpoint. |
| Connection | Built-in Cloudflare **quick tunnel** (random `https://….trycloudflare.com` URL, no account). **Your own domain**: a Cloudflare named tunnel with a fixed `https://phone.example.com` URL (see [Your own domain](#your-own-domain-cloudflare-named-tunnel)). **Tailscale Funnel** (fixed `https://<name>.<tailnet>.ts.net` URL, free Tailscale account, root only). **Local only** mode for testing with `adb forward`. |
| Auth | Default: a 256-bit random secret in the URL path (`/mcp/<secret>`). Every other path returns an empty 404. Regenerate button. The secret is never logged, and it's removed from any shell or log output before that leaves the phone. Optional: **sign in** (OAuth) instead, approved on the phone (see [Sign in](#sign-in-oauth)). |
| Backend | **Root** (Magisk / KernelSU / APatch) through one long-lived `su` shell, or **Shizuku** for phones without root (see [Shizuku](#shizuku-no-root)). Automatic picks root when it's granted, else Shizuku. |
| Tools | `get_device_state`, `screenshot`, `get_ui_tree`, `tap`, `tap_element`, `long_press`, `swipe`, `type_text` (Unicode incl. Lao, via clipboard paste), `press_key`, `list_apps`, `open_app`, `close_app`, `wait_for_screen_change`, `wait_for_text`, `background_screen`, `list_notifications`, `open_notification`, `dismiss_notification`, `notification_action`, `get_clipboard`, `set_clipboard`, `list_files`, `read_file`, `share_file`, `get_settings`, `change_setting`, `read_logcat`, `run_shell`, `macro`, `run_macro`, `agent`. Screen tools take `display: "main" \| "background"`, or `agent: "<name>"` for a sub-agent's own screen. `screenshot`, `wait_for_screen_change` and `screenshot_after` take a `region` to return only part of the screen (say a chess board); taps keep full-screen coordinates. |
| Fast screen reading | A read-only accessibility service (each read that asks an app for its views gives up after a couple of seconds, so a stuck app can't stall the server), switched on through root while the server runs and off on Stop. The UI tree takes milliseconds instead of 1–3 s, works during animations, and can wait for text. Falls back to `uiautomator` if it can't start. It only taps, scrolls or enters text while a floating window is open (see below). |
| Background screen | `background_screen` starts a second 720×1600 screen through Android's "simulate secondary display" feature (root). Claude works there while you use the phone; you see it as a floating window you can drag and pinch. The settings it changes (including "Force desktop mode on external displays", turned off while it runs) are restored on stop. |
| Notifications | List, open and dismiss, through a notification listener granted through root or Shizuku while the server runs (switch in the app). `notification_action` presses a notification's buttons (Mark as read, Archive…) and replies to messages through the Reply box, like typing in the notification. Asking before a button press or reply is **on by default**. Notifications from blocked apps are left out; Ask apps show without content. Android 15+ already hides one-time codes from listeners like this one. |
| Takeover detection | If you touch the main screen while Claude is using it (an action there in the last 15 s), Phone MCP pauses and tells Claude you took over; tap Resume to hand control back. It reads the touchscreen with `getevent`, where only real fingers show up (Claude's taps are injected above the kernel), so Claude's own taps never trigger it. Touches on your floating chat bubble and on the approval prompt don't count, nor do touches in the 2 s after Resume. Switch in the app, on by default. |
| Clipboard | `get_clipboard` reads what you copied by opening an invisible Phone MCP window for a moment (Android only lets the app in front read the clipboard). Text an app marks as sensitive, such as a copied password, is never read. **Ask** by default. `set_clipboard` puts text on it. |
| Files | `list_files`, `read_file` (text in 64 KB pieces; pictures come back as an image) and `share_file` (opens the share sheet with the file) in shared storage only: `/sdcard` and SD cards. Paths are resolved (symlinks, `..`) before the check, and `Android/data`, `Android/obb` and `Android/media` are refused, as is everything outside shared storage. **Ask** by default, once until Phone MCP stops. |
| Settings | `get_settings` and `change_setting`: Wi-Fi, Bluetooth, brightness, adaptive brightness, volume (media, ring, notification, alarm, call) and Do Not Disturb. Wi-Fi can't be turned off while Phone MCP's own connection uses it. Changing is **Ask** by default. |
| Shell and logcat | `run_shell` runs a command as root or the shell user and returns output and exit code. **Off** by default; on Ask, every command is shown on the phone before it runs. `read_logcat` reads recent log lines, filtered by app, level or text (**Ask** by default). Both remove the connector secret and tunnel token from their output. |
| Macros | `macro` records Claude's taps, swipes, typing, keys, app opens and waits; `run_macro` replays them in one call, each step through the same checks as by hand (block list, app access, approvals, pause, lock). Positions are saved in screen pixels; a macro refuses to run if the screen size changed (rotation). Replays stop at the first failing step or after 35 s, and continue with `from_step`. The app lists macros and can delete them. |
| Activity log | Every call is saved on the phone for 7 days (newest 500), with a 200 px picture of the screen after each action. Arguments (typed text) are never saved. Switch for the pictures and a Clear button in the app. |
| Keep screen on | While Claude is working (a tool call in the last 2 minutes, not paused, phone unlocked), a screen wake lock stops the screen timing out. It never turns the screen on, and the power button still turns it off. Switch in the app, on by default. |
| Floating windows | Chat with Claude from the Claude app opened as a bubble (long-press its icon, Bubble) while Claude works full screen under it. Phone MCP finds floating apps (app bubbles, picture-in-picture, freeform windows) in Android's task list and treats them as yours: they are left out of the foreground app (so app access rules apply to the app underneath), the UI tree and `wait_for_screen_change`; taps on them are refused; keys are refused while one has the keyboard. While one is open, taps, typing and quick swipes go through accessibility actions (click, set text, scroll), because a real touch outside an open bubble closes it and typed keys would go into your chat. Big targets (a game board, a whole page) still get a real touch, since an accessibility click lands in the element's middle. Screenshots show the window's area as a plain grey box. 0.6.0 replaces Phone MCP's own chat bubble with this. |
| App access and approvals | Per app: Allow, Ask or Block, plus a default for apps not in the list. **Ask** shows a prompt on the phone the first time Claude uses the app after each Start (Deny / Allow once / Allow for this session). Optional prompts before typing, closing apps, opening notifications and pressing notification buttons. Off / Ask / Allow for the extra powers (clipboard, files, settings, system log, shell). While a prompt is on screen, Claude's taps, swipes and keys on the main screen are refused, and the prompt is part of this app, which is always blocked, so Claude can't answer its own request. Prompts aren't shown over the lock screen. |
| Safety | Fixed block list (this app, root managers, password managers, authenticators, Settings) checked on the server before every screen tool. Refuses to act while the phone is locked. Refuses to type into password fields, and hides their content in the UI tree. Pause/Stop in the notification. Auto-pause after 15 min idle (configurable): the tunnel and URL stay up, tool calls are refused until you tap Resume. |
| Saving usage | Screenshots are what uses up Claude's limits: every image stays in the conversation. So actions return a short text account of what changed (new text on screen, app switches) instead of needing a screenshot to check; `wait_for_screen_change` says where the screen changed in text and sends an image only when asked; with a `grid` over a board it names the changed cells (chess squares like e2 and e4, each marked as now holding a piece or now empty), so a chess game can be followed without images. `get_ui_tree` takes `query` and `tappable_only`, and the default screenshot scale is 0.4. |
| Claude app beside it | With "Open Claude beside its work" on (default), starting the server opens the Claude app as a floating window when the phone supports freeform windows (developer option "Enable freeform windows"). Android lets only the launcher make an app bubble, so otherwise the tunnel log reminds you to long-press Claude's icon and pick Bubble. Opening or closing your bubble while Claude works no longer fails its calls: the app in front is read again once the window settles, touches on a collapsed bubble or the status bar don't count as a takeover, and screen waits leave out the bubble wherever it opens. Claude doesn't see the bubble at all: screenshots show its area as a plain grey box (Android can't capture the screen without one window, so it's a mask), and no result mentions it. |
| Sub-agents | Up to 4 Claude sessions can work on the phone at once, each on its own hidden 540×1200 screen (the same size in dp as 720×1600, with 44% fewer pixels to draw). A session calls `agent {action:"start", name}` and passes `agent:"<name>"` with every call, so its taps and screen reads only touch its screen. `open_app` on an agent's screen starts a fresh copy of the app in its own task (once: if the app already has a task there, it does nothing), so it never takes your own Chrome tab or the app's last page from the main screen. Android's accessibility only reports the windows of the screen touched last, so before reading an agent's screen that comes back empty, Phone MCP gives it focus with a touch that's cancelled at once (it presses nothing). Phone MCP creates each screen itself (a virtual display drawn into its own image buffer, which is where screenshots come from); apps start there with `am start --display` through root or Shizuku. The **agents window** on the main screen shows each agent's screen live (each frame stays in graphics memory and the pane draws it from there, with no copies; the **Agent pane smoothness** slider sets 5 to 60 pictures a second, 30 by default, and applies at once; a hidden or folded pane isn't redrawn at all) with its own coloured cursor and status. Panes are split by bars; tap an agent's name to give it more room. **Hide** a pane and the agent keeps working as a chip at the top showing what it's doing (outlined when it needs your OK); tap the chip to bring it back. **Bigger** adds a box to message all agents or one: the message reaches the agent with its next tool result. **Fold** shrinks the window to its bar. Approval requests from an agent can be answered in its pane. Drag the bar to move the window. Claude's taps on the main screen are refused inside the window, and screenshots show it as a grey box. |
| Status label and cursor | A small dark label in the status bar says what Claude is doing ("Claude is tapping \"Like\"", "Claude is typing", "Claude is thinking…" between steps), on any screen it uses. On the main screen Claude's cursor, a teardrop in the wallpaper colour with a "Claude" tag, moves to each tap, squeezes into a circle and ripples; on drags and long presses it becomes a rounded square holding a hand and follows the drag. While Claude thinks, the label shows a small shape that turns and changes form. Both are drawn in the same no-touch overlay, never show what Claude types, and are kept out of screenshots and change detection (the cursor is removed before a capture; the label sits in the status bar, which change detection skips). Switches in the app. |
| Glowing border | While Claude uses the main screen, a thick glowing frame runs around the screen's edges (following its rounded corners), in your wallpaper's colours (Material You): a bright band travels around it while Claude acts. Between calls, while Claude is thinking, it shifts to the tertiary colours and breathes slowly. Its animations run on their own clock, so they still move when the phone's animation scale is turned down or off in developer options. It brightens briefly on each action and fades out 15 s after Claude's last call, or at once on Pause/Stop. Drawn through the accessibility service (a trusted overlay, so it never blocks your touches); if that isn't running, through an ordinary overlay at 80% opacity, the most Android allows before it blocks touches. Switch in the app. It shows up in Claude's screenshots, and Claude is told to ignore it. |
| UI | Dark Material 3 Expressive: colours from your wallpaper, bold type, big rounded cards and buttons that squeeze when pressed. A hero card with the server's state and switch, the connector URL (secret hidden until you tap Show) with Copy / QR code / Pause, connection choice, what Claude may do, session settings, activity list, tunnel log. The phone's own font; no Google services. The chat bubble, approval prompt and App access screen match. |

## Not built yet

- Tailscale Funnel with Shizuku (its helper needs root; use Cloudflare with Shizuku)
- Recording a macro from your own taps (macros are recorded from Claude's actions)
- Signing in with an outside account (Google, GitHub): sign-in uses the phone's own approval prompt instead
- Touching inside an agent's pane (you watch and answer approvals; the agent does the tapping), and approval prompts for agents still also open the full-screen prompt.
- Touching and typing inside the background screen's floating window. That window is drawn by Android's "simulate secondary display" feature, which doesn't pass touches on; you can drag it and pinch it bigger, up to the full screen. Making it touchable means drawing the second screen in Phone MCP's own window instead.
- Reading text from pictures on the phone (OCR). Google's on-device text recognition would add Google libraries that report usage, so it's left out for now.

## Apps on the same phone

An AI chat app on this phone, such as Hoppi, can use Phone MCP directly: no tunnel, and no address to copy. New in 0.9.0.

What the user sees: the app opens "Let Hoppi control this phone?" in Phone MCP, they tap **Allow** once, and Phone MCP starts without
a tunnel. Connected apps are listed in Phone MCP with a **Disconnect** button.

How an app connects (its manifest needs `<queries><package android:name="dev.phonemcp"/></queries>`, and plain HTTP allowed for `127.0.0.1`):

1. `startActivityForResult` with action `dev.phonemcp.action.CONNECT_APP` and package `dev.phonemcp`. `RESULT_OK` means allowed and starting.
   The same screen turns Phone MCP on again later. Phone MCP remembers the app's package and signing certificate.
2. Bind the service `dev.phonemcp.action.LOCAL_LINK` (package `dev.phonemcp`) and send its `Messenger` a message with `what = 1` and a `replyTo`.
   The answer's data has `version` (1), `state` (`not_connected`, `stopped`, `starting`, `paused` or `running`), sometimes `message`,
   and, while the server runs, `url` and `token`.
3. Talk MCP to `url` with `Authorization: Bearer <token>`. Each question replaces the token before it, and stopping the server ends it,
   so ask at the start of a task and don't save it. A 401 means: ask again.
4. For an AI that can watch video, add `?view=video` to the address. `screenshot`, `screenshot_after` and `include_screenshot` then return
   a short MP4 (H.264, no sound, about 3 pictures a second) as an embedded resource, instead of a JPEG.

What is different from Claude's connector:

- Every app asks first, once until Phone MCP stops, even one set to Allow. The home screen doesn't ask.
- A tap on something labelled send, post, pay, buy, delete and the like asks every time, and so does Enter outside search and address fields.
  This goes by the label, in about 15 languages. It is a safety net, **not a guarantee**: buttons without a label, other languages and
  swipe-to-pay sliders get through.
- Connected apps are off limits to every AI, so it can't answer its own questions there. Touching the phone while one is in front isn't a takeover.
- `run_shell`, `read_logcat`, macros and agent screens aren't offered.

## Install

1. Download `PhoneMCP-<version>.apk` and install it (`adb install PhoneMCP-0.3.0.apk`, or open the file on the phone).
   Updates install over the old version and keep your settings, as long as they're signed with the same key (see
   [Signing key](#signing-key)).
2. Open **Phone MCP** and allow notifications.
3. Tap **Start MCP**. Your root manager asks to grant root: allow it. Without root, set up Shizuku first (see [Shizuku](#shizuku-no-root)).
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

## Shizuku (no root)

[Shizuku](https://shizuku.rikka.app) runs a small server with the shell user's rights (the same as `adb shell`), which is
enough for everything Phone MCP does except the Tailscale Funnel helper.

1. Install Shizuku and start it. On Android 11+ it can start itself with Wireless debugging, without a computer;
   it has to be started again after each reboot.
2. In Phone MCP, under **Access**, leave **Automatic** (root if granted, else Shizuku) or pick **Shizuku**.
3. Tap **Start MCP**. Shizuku asks whether to allow Phone MCP: allow it.

Phone MCP runs its commands in a helper process that Shizuku starts (`ShellService`). It stops when the server stops.
If Shizuku was started with root, the helper has root too, and **Access** in Diagnostics says "Shizuku (root)".

## Your own domain (Cloudflare named tunnel)

A fixed `https://phone.example.com` URL instead of a new quick-tunnel URL on every start. It needs a free Cloudflare
account and a domain whose DNS is on Cloudflare; Phone MCP can't set these up for you.

1. In the Cloudflare dashboard: **Zero Trust → Networks → Tunnels → Create a tunnel**, type **Cloudflared**, any name.
2. On the install page, copy the command with the token (any operating system's; only the token is used).
3. **Public hostname**: pick a subdomain of your domain (say `phone`), service type **HTTP**, URL `127.0.0.1:8765`
   (or the port you set in the app).
4. In Phone MCP choose **Your own domain (Cloudflare)**, enter the hostname, and paste the command or token into
   **Tunnel token**. The token is checked, saved in the app's private storage, never shown again and never logged
   (it's passed to cloudflared in its environment, not on the command line, and cut out of the tunnel log).
5. Tap **Start MCP**, then add `https://phone.example.com/mcp/<secret>` (or `/mcp` with sign-in) in Claude once.

## Sign in (OAuth)

With **Sign in instead of a secret URL** on, the connector URL is just `https://<host>/mcp`, and Claude signs in:

1. Add the URL in Claude as a custom connector, OAuth fields empty, and press Connect.
2. Your browser shows "Approve on your phone" with a 6-digit code, and the phone asks "Let a connector sign in?" with
   the same code. Allow it only if the codes match and you just pressed Connect.
3. The browser goes back to Claude, which is signed in. It stays signed in (tokens refresh) until you tap
   **Sign out all connectors**.

Phone MCP is its own OAuth server: protected resource and authorization server metadata, dynamic client registration,
authorization code with PKCE (S256 only) and refresh tokens. Access tokens last 24 hours and refresh tokens 90 days,
rotating on each use; only SHA-256 hashes of them are stored. At most two sign-ins wait at once and ten an hour, so
someone who finds the URL can't flood you with prompts. A fixed URL works best: a quick-tunnel URL changes on every
start, and Claude then has to sign in again at the new address.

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

Still to test: approval prompts (needs an app set to Ask), floating windows (0.6.0), the border fading out, Lao text input, the block list, auto-pause and Resume, and everything new in 0.7.0.

## Testing without Claude (local only mode)

Switch the connection to **Local only**, start, then from a computer:

```bash
adb forward tcp:8080 tcp:<port shown in the app>
# then point the MCP Inspector or any MCP client at http://127.0.0.1:8080/mcp/<secret>
```

## Build

Needs JDK 17+, the Android SDK (platform 37.2), and Go for the tunnel binary. GitHub Actions
(`.github/workflows/build.yml`) runs the unit tests and a debug build on every push, without the tunnel binaries.

```bash
tools/build-cloudflared.sh          # builds app/src/main/jniLibs/arm64-v8a/libcloudflared.so (~26 MB)
tools/build-tsfunnel.sh             # builds app/src/main/jniLibs/arm64-v8a/libtsfunnel.so (~21 MB)
./gradlew testDebugUnitTest assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

Release builds are shrunk with R8 (unused Compose and Material code and resources removed; nothing renamed, see
`app/proguard-rules.pro`). The two Go helpers are most of what's left: cloudflared and the Tailscale Funnel helper.
The CI's APK job makes two APKs: the full one, and a smaller `-no-tailscale` one for people who only use Cloudflare
(choosing Tailscale Funnel there says the helper is missing). Without the release key, CI signs with its own throwaway
debug key (`-test-key` in the name).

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
- **`get_ui_tree` falls back to `uiautomator dump`** when the accessibility service can't start. Then it takes 1–3 s and fails while the screen animates. Games and canvas UIs show little either way.
- **Takeover detection maps touches to the screen from the touchscreen's own range.** On a phone whose touchscreen reports in a different orientation than the panel, a touch on the floating chat bubble may be taken for a takeover (Claude pauses; tap Resume).
- **`get_clipboard` briefly opens an invisible window**, so the app underneath loses focus for a moment (a keyboard may close).
- **With root, `run_shell` can do anything**, including reading other apps' data, which the block list can't stop. It's off by default, and on Ask every command is shown first.
- **Macros replay positions.** If an app's layout moved, a tap lands somewhere else; record `wait_for_text` steps so a replay stops when a screen isn't what it expects.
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
  device/Shell.kt       runs commands through the backend: root (RootShell.kt) or Shizuku (ShizukuShell.kt + ShellService.kt)
  device/RootShell.kt   persistent su shell
  device/PhoneDevice.kt screenshots, UI tree, input, apps, device state
  device/Frames.kt      change detection for wait_for_screen_change (unit tested)
  device/PhoneTools.kt  the MCP tools, their descriptions, and the per-call checks (block list, app access, approvals)
  device/MoreTools.kt   notification buttons, clipboard, files, shell, logcat and settings tools
  device/MacroTools.kt  macro and run_macro
  device/Extras.kt      path checks, listings, setting parsing (unit tested)
  takeover/             touchscreen watcher that pauses Claude when you touch the screen (parsing unit tested)
  clip/                 clipboard read through an invisible window
  macro/                macro steps, recorder and storage (unit tested)
  activity/             saved activity log with thumbnails (unit tested)
  link/                 apps on this phone: the Allow screen, the service they ask for the address, their passes, risky buttons (unit tested)
  device/AppTools.kt    what is different for those apps
  device/ScreenClip.kt  pictures to MP4
  oauth/                built-in OAuth server for sign-in (unit tested) and its browser pages
  a11y/                 accessibility service: fast UI tree and screenshots on any display, wait for text, and clicks / text / scrolls while a floating window is open
  display/              background screen (simulated secondary display through root)
  notify/               notification listener: list, open, dismiss
  policy/               per-app Allow/Ask/Block, approval queue, approval prompt, App access screen
  border/               the orange "Claude is in control" frame (overlay window)
  ui/                   theme and shared Compose parts (list rows, switches, buttons)
  tunnel/QuickTunnel.kt runs cloudflared (quick tunnel or your named tunnel), parses the URL, restarts with backoff (10 min on a Cloudflare 429)
  tunnel/FunnelTunnel.kt runs the Tailscale Funnel helper as root, shows the login link and the fixed URL
  McpService.kt         foreground service: server + tunnel + idle timer + notification
  MainActivity.kt       Compose UI
tools/                  build scripts, cloudflared DNS patch, tsfunnel (Go helper for Tailscale Funnel)
```

## Credits

Icons: Material Symbols Rounded (Apache 2.0), converted to vector drawables.
