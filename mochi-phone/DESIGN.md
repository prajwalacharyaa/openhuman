# Mochi phone: design

## 2026-12-24: Mochi's page is the app (this replaces everything below where they differ)
December liked Hermes's `argon-mobile` (tall narrow headline, a line for each agent, cards answered on the first screen,
five places at the bottom) and wanted it with the colours and font of Mochi's web page, and with everything that page has.
- **One page, two shapes.** The main screen is Mochi's web page in its phone form (tiny-setup `web-ui-src`:
  `lib/native.js`, `AppShell.js`, `AppNow.js`, `AppSettings.js`, `styles/app.css`, on only when `window.MochiApp` is there).
  A change to the page reaches the phone at once; an app update is only needed for what the phone itself does.
- **What the phone does** (`Shell.kt`): calls (they go on with the screen off), fingerprint, vault, updates, the access list
  (`Access.kt`), back, files, the look. The page asks through one channel that Android opens only to this server's https
  address and only to the page itself. The token is typed on a native screen and never given to the page.
- **The phone's own screens** stay for what needs the phone or real drawing: the ringing and call screen, chat with photos
  and voice typing, books, Samir's charts, the Room, maps, Nadia's drafts, reminders, files, its own settings.
- **Look** (`ui/Theme.kt`): the page sends its colours when it opens (`Look.fromPage`), so a theme chosen there is worn
  here. Flat paper, thin lines, 4 dp corners, one red, Instrument Sans (SIL Open Font License 1.1), narrow for headings.
- **No server** (`Offline` in `MainActivity.kt`): try again, the vault behind the fingerprint, address and token.
- **Test:** `test/run.sh` on GitHub's emulator opens every screen after each push; pictures on the pre-release `phone-shots`.

## 2026-12-06: Liquid Glass colours again, Home stays in space
December asked for the canvas's "Liquid Glass" colours everywhere (they replace the deep-space navy/blue of v112-v130).
- **Colours** (`ui/Theme.kt` `DarkColors`): plum ground #1A0F1F, glows orange #FF8A3D / violet #8B5CFF / pink #FF4F8B,
  white frosted glass (white 18%→9%, a white edge), white ink, muted white 75%, accent orange; a filled button is white
  with #2A1420 text, the Talk button orange→pink (`AccentBrush`). Home's 3D figure, sky and Saturn use the same warm palette.
- **Type: Inter** (as on the canvas), `res/font/inter.ttf`: Google Fonts' Inter variable font cut to Latin and weights
  400-800 (86 KB). SIL Open Font License 1.1 (© The Inter Project Authors); other scripts fall back to the phone's font.
- **Icon:** the canvas call orb, an orange light in a glass ring on plum (`ic_launcher_fg.xml`); one-colour version
  `ic_stat_mochi.xml`.
- **Home:** the person button (not a letter) opens Settings. Saturn's popup holds the server numbers (RAM, storage,
  services, SSH logins, today's tokens) and **Switch home**, the way to the other home during a call. A node (Mochi, an
  agent, an ability) opens its **whole log** as a bottom sheet: no buttons, one row per step with a ▸ that opens the
  full text, the request and every line inside it. On a call the last three things said show as bubbles marked YOU /
  MOCHI (or the agent), and the scene sits higher to leave them room.
- **The other home** (`Today.kt`) starts with only the greeting and the date (a login from an unknown device still shows
  in red).

## 2026-12-03: Liquid Glass (this replaces "Soft Bento" below where they differ)
Chosen with December after two rounds of mockups (artboards kept in the Claude canvas "Mochi app redesign").
- **Look.** A wallpaper of three soft glows (orange, violet, pink) under translucent glass panels with a thin bright
  edge; ink text; dark and light follow the phone. The glows are smooth gradients (no live blur: cheap on battery).
  **Less glass** (Settings > Appearance) makes the panels solid and calms the wallpaper. Code: `ui/Theme.kt`
  (tokens), `ui/Glass.kt` (`wallpaper`, `Glass`, `FloatingNav`, `StateDot`, `Look`). Every screen gets it through the
  tokens, so `Tile`, `Pill`, `Field` and the old screens are glass too.
- **Today** (`Today.kt`) answers three questions in order: NEEDS YOU (approvals, each answerable on its card; at most 3,
  "+N more"), NOW (the request Mochi is on as a small flow, with a red "stuck" state after 150 s without a step), SINCE
  YOU LOOKED (notices). Then the latest chat. The bar is Today · Talk · Maps; Settings is the avatar.
- **Safety.** A swipe never approves; Approve is a button, and a LinkedIn post or an email asks once more. Notices
  on the lock screen say only "Mochi has something for you"; the words show after unlocking.
- **Command bar** (`Command.kt`): one box for live work, places, helpers, jobs and memories, and "Ask Mochi".
- **Maps** (`MapsHub.kt`, `Graph.kt`): Work flow (finished steps fold, a slider replays, stuck is red), Memory around a
  topic, Agents and their schedule, Server (what runs, what sleeps until opened), Projects. Pan, pinch or +/-; every
  map also has "Show as list". Only data the server really reported is drawn (`/stats` carries services and jobs from
  `mochi-status-write`).
- **Each state is a shape, a colour and words** (✓ done, ● working, ◌ waiting, ? needs you, ! stuck): colour is never
  the only signal. Orange means work in progress; gold means it needs December.
- **Not built yet:** "Why did Mochi say that?" (needs the engine to record what each answer used), real tool-step
  names in the flow (the engine drops Claude's tool steps), the pinned working notification, the home-screen widget in
  glass, the call screen's glass orb.

The look and the rules every screen follows. Chosen with December on 2026-11-08 (direction "Soft Bento", tuned
for fewer taps); principles from the vetted design skill `ceorkm/mobile-app-ui-design` (8-point grid, ≤4 text
sizes / 2 weights, 60/30/10 colour, thumb zone, every state designed). Code: `app/src/main/kotlin/app/mochi/phone/ui/`.

## Goal
Everything December needs is one tap away, and the most common things take none:
- Home answers decisions on their card (Approve / Not now), starts a chat from its "Ask Mochi anything" bar, and
  has Call Mochi as the big bottom button.
- Mode (Quick / Normal / Deep) sits right above the message box; Stop replaces Send while Mochi replies.
- Outside the app: long-press shortcuts (Call Mochi, New chat), a Quick Settings tile, and Share to Mochi.

## Colour (`Theme.kt`)
Follows the phone's light/dark setting.

| Role | Light | Dark |
|---|---|---|
| Ground | `#FFFFFF` | `#111214` |
| Ink (text, primary buttons, user bubbles) | `#111111` | `#F1F2F4` |
| Muted text | `#5F6368` | `#A6ABB3` |
| Field / quiet surfaces | `#F2F3F5` | `#1E2024` |
| Mochi's bubbles | `#F7F7F8` | `#1A1C20` |
| Accent (Call Mochi, Stop) | `#E8613C` coral | same |

Tiles are colour-coded with a soft background and a matching ink: amber = waiting for you, blue = chats,
green = notices/reminders and finished steps, violet = memory. Strong colour is kept for meaning only.

## Type and space
- System sans; sizes 13 / 15 / 17 / 24 only, weights regular and semibold (`Type`).
- Spacing from the 8 dp grid: 4, 8, 12, 16, 24, 32 (`Space`).
- Corners: 24 dp tiles and cards, 22 dp bubbles, full-round buttons and chips.
- Touch targets ≥ 44 dp; primary actions 48–64 dp, at the bottom (thumb zone).

## Mochi (the mascot)
The portfolio site's Mochi (`portfolio-site/client/src/pages/bento/mascot.jsx`): rice-cake body `#FFFAF1`, ink
`#2A2522`, marigold leaf `#FFC53D`, cheeks `#FFB4A2`. Same shapes in `Mascot.kt` (Compose) and the launcher icon.
It breathes and blinks; a tap makes it hop. Moods: Idle, Listening (rosier cheeks), Thinking (looks up, bobs),
Speaking (mouth moves). Chat header: thinks while working, talks while the reply streams. Call screen: listens,
thinks and talks with the call.

## States
Every list has loading, empty (Mochi + one line of guidance) and error text; failed sends keep the attachments
and say why. No emoji in the interface; icons are line icons (`Icons2`, 2 px stroke).

## Don'ts
No gradients or glows, no extra font families, no more than one accent, no labels bigger than their values,
nothing important hidden behind a menu when it can sit on Home.
