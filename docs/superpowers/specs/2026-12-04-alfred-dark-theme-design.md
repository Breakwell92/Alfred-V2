# Alfred dark theme (DEV-147): design

**Status:** approved in conversation with Dan, 2026-12-04
**Ticket:** DEV-147, "Implement the dark theme designs for the app and assistant overlay"
**Designs:** the "Alfred App Designs" canvas. The artboards are copied in `docs/superpowers/specs/designs/dev-147/` (`*.dc.html`, open in a browser or read as HTML). `Main.dc.html` is Home.
**Branch:** `dev-147-dark-theme`, cut from `m5-messaging` (it restyles M5's draft card and Texts setup row).

## Intent

Dan wants the app to come alive: today it's stock Material 3 with default colours and fonts, laid out as plain cards and buttons. The canvas gives it a look: near-black graphite, razor green used sparingly, Space Grotesk headings, a raised green mic in the nav. This work makes the app and the power-button overlay look like the canvas, **using only the features and data the app already has**.

## Goals

- A dark Compose theme from the canvas tokens, applied to every screen and the overlay.
- Navigation that matches the canvas: Home, Lists, mic, People, Memory.
- Each existing screen laid out the way the canvas shows it, with real data.
- The overlay restyled across all its states.
- All colours and fonts in one place, so DEV-140 (Batman styling) changes only tokens and assets.

## Non-goals (later tickets)

- DIY jobs (costs, materials, combined list) and the DIY job detail screen.
- Answer cards in the overlay (structured results with buttons like "Open calendar").
- The quick-action layout with Undo (no undo exists).
- A review queue for extracted facts (facts are saved straight away today; Memory's "NEW · REVIEW" section is not built).
- Gift-idea "Ask for more", "Top pick" and suggestion labels on Person, and "Remind me a week before" per person.
- The app icon ("Cloche" artboard).
- A light theme. The app is dark only.

## Anti-goals

- **No placeholder or fake data anywhere.** If the app has no data for a section, the section is hidden or shows an honest empty state.
- Green must not become decoration. If everything is green, nothing is.
- Don't drop existing functionality to match a mockup (adding list items, editing people and facts, settings all keep working).

## Constraints

- Jetpack Compose with Material 3 stays (DEV-105). Keep Material's behaviour and accessibility.
- Touch targets at least 44dp (Material's 48dp minimum is fine). Text contrast at least 4.5:1 against its background.
- Fonts bundled in the app (`res/font`), not downloaded: they work offline and on first launch. Space Grotesk (500, 600, 700) and Inter (400, 500, 600), both under the SIL Open Font License.
- No change to the Rust server.

## Approaches considered

1. **Material 3 underneath, the canvas on top (chosen).** Map the tokens onto M3's `ColorScheme`, `Typography` and `Shapes`, so built-in components (buttons, text fields, switches, dialogs, sheets) pick up the look. Add a small Alfred palette for tokens M3 has no slot for. Build a handful of shared components that every screen uses. Keeps M3 accessibility and behaviour; DEV-140 swaps tokens only.
2. **Our own components** (e.g. Compose Unstyled). Closest pixel match, but text fields, switches, sheets and dialogs would be rebuilt, with their accessibility. Much more work for little visible gain.
3. **Colours and fonts only.** Fast, but layouts stay as they are, so no tiles, raised mic or new overlay. Doesn't give Dan what he's after.

## Tokens

From the canvas design notes and DEV-147:

| Token | Value | Use |
|---|---|---|
| background | `#0A0B0A` | screen background |
| surface | `#121412` | cards, tiles |
| surface2 | `#1A1D1A` | raised elements inside cards, the Home tools button (`#151815` on the canvas: use surface2) |
| navBackground | `#0D0F0D` | bottom bar |
| hairline | `#1E221E` | card borders, dividers (`#1C201C` nav top border: use hairline) |
| outlineStrong | `#262A26` | secondary button borders |
| text | `#F2F5F2` | primary text |
| textMuted | `#8E968E` | secondary text |
| textFaint | `#6F786F` | past / done items (check it passes 4.5:1 on background; if not, lighten until it does) |
| navInactive | `#7E877E` | inactive nav items |
| accent | `#44D62C` | live state and primary actions only |
| onAccent | `#0A0B0A` | text and icons on accent |
| accentSoft | accent at 12% alpha | icon wells, soft fills |
| accentLine | accent at 36% alpha | highlighted borders, mic glow |
| error | builder's call: a red that passes 4.5:1 on background and reads clearly against green | errors, destructive actions |

Shapes: cards 20–22dp corners, buttons 14dp, icon wells 11dp, pills fully rounded.

Type: Space Grotesk for headings and numbers (screen title 28sp/600, card title 22sp/600, section header 17sp/600, tile numbers 24sp/600, times in timelines); Inter for everything else (body 15sp, secondary 13–14sp, labels 11sp/600 with 0.12em letter spacing for section labels like "NEXT UP").

**Where green is allowed:** the primary button on a screen or card, the raised mic, the active nav item, live indicators (listening, "Next up" dot, the overlay waveform), links, and a focused text field. Not: icons on plain rows, headings, borders by default.

### How it maps onto Material 3

`darkColorScheme(primary = accent, onPrimary = onAccent, background, surface, surfaceContainer* from surface/surface2, onSurface = text, onSurfaceVariant = textMuted, outline = outlineStrong, outlineVariant = hairline, error …)`. M3's `primaryContainer`, `secondary` and `tertiary` must not drift to green: set them to neutral surfaces so stock components don't paint green where the rule above doesn't allow it. The extra tokens (accentSoft, accentLine, hairline, textFaint, navInactive, navBackground) live in an `AlfredColors` object provided through a `CompositionLocal`, read via `AlfredTheme.colors`. The whole thing is `AlfredTheme { }`, replacing today's bare `MaterialTheme(content = content)` in `MainActivity.kt`, and wrapping the overlay too.

The status and navigation bars are dark with light icons (edge-to-edge on background).

## Shared components

Built once in a `ui/theme` (tokens, type, theme) and `ui/components` package, used by every screen:

- **AlfredCard:** surface, hairline border, 20dp corners, 16–18dp padding. A `highlighted` variant uses the accentLine border.
- **SectionHeader:** Space Grotesk 17sp title, optional trailing link in accent.
- **SectionLabel:** the small uppercase label ("NEXT UP", "COMING UP"), optional live dot.
- **GlanceTile:** icon in an accentSoft well, big number, muted caption; tappable.
- **AlfredListRow:** the row style used across Lists, People, Memory and Reminders (title, muted subtitle, optional trailing element, 44dp+ tall).
- **Buttons:** primary (accent fill, onAccent text) and secondary (transparent, outlineStrong border). Use M3 `Button` and `OutlinedButton` styled by the theme where possible.
- **Text fields:** M3 `OutlinedTextField` themed: surface fill, hairline border, accent border and cursor when focused.
- **AlfredNavBar:** the bottom bar with the raised mic (below).
- **Icons:** the canvas uses simple stroke icons. Use Material Symbols Outlined or Rounded (whichever reads closest to the canvas) via the Compose icons library; inline vector drawables only where no match exists.

## Navigation

Bottom bar, left to right: **Home, Lists, [mic], People, Memory**. Active item: accent icon and label; inactive: navInactive. Bar background navBackground with a hairline top border; height about 84dp including the gesture inset.

- **The mic** is a 58dp accent circle raised about 24dp above the bar, with a ring of background colour round it and a soft accentLine glow. Tapping it opens the assistant overlay: call `Activity.showAssist(null)`. If it returns false (Alfred isn't the default assistant), show a short message pointing to the setup step that makes Alfred the digital assistant.
- **Lists** is a new top-level destination (today lists live on Home).
- **Reminders** leaves the bar. It's reached from Home ("See all reminders") and from reminder notifications, which keep opening it as now (`ReminderNotifier.EXTRA_OPEN_TAB`).
- **Settings** becomes **Tools** (canvas `Tools.dc.html`), reached from the round button at the top right of Home.
- *(My call:)* The bottom bar is hidden on Reminders, Tools, list detail and person detail. Those screens show a back arrow and return to the screen they came from.
- When a notification opened Reminders, back goes to Home.

## Screens

Each screen follows its artboard. Notes on what changes from the artboard, and where the data comes from:

### Home (`Main.dc.html`)

- **Header:** today's date (muted, e.g. "Friday 4 December"), then "Good morning / afternoon / evening, {name}". *(My call:)* the name is a new "What should Alfred call you?" setting in Tools, stored with the other app settings. Memory has no reliable name fact (the fact extractor is told never to store names). Empty means a plain greeting ("Good afternoon"). Top right: the round Tools button.
- **Finish setting up card:** shown only while any setup step is incomplete. One card saying how many steps are left, tapping through to Tools. Replaces today's setup checklist on Home.
- **Next up:** the next calendar event from now until the end of tomorrow, through `CalendarGateway`. Shows title, time range, location, and "in 38 min" style countdown. Buttons:
  - Primary **Open** opens the event in the calendar app.
  - Secondary **Remind me at HH:MM** sets a reminder five minutes before the start.
  - If the event has a video link in its location or description, the primary button says **Join call** and opens the link instead.

  The card is hidden when there's no upcoming event or no calendar permission.
  - *(My call:)* `EventInstance` gains the event id and description. `CalendarGateway`, `AndroidCalendarGateway` and the test fake change to match, and the existing calendar tools keep working.
  - *(My call:)* **Remind me** calls the server's `add_reminder` MCP tool through the existing MCP client, with the event title as the reminder text. A reminder sync then follows, so the reminder gets scheduled on the phone.
  - The button is hidden when the server isn't configured. If the call fails, a short message says the reminder wasn't set.
- **Today:** a timeline of today's calendar events and today's reminders, merged and sorted by time. Alarms aren't included: the app can't read them back from the clock app. Past items are faint with a strikethrough; the next upcoming item has the accent dot. Trailing: duration for events, "Reminder" for reminders. Header link "See all reminders" opens Reminders. Empty state: "Nothing else today."
- **At a glance:** a 2×2 grid of tiles. Open to-dos (count across lists, taps to Lists), next birthday ("9 days" / "to Mum's birthday", taps to that person), facts stored (count, taps to Memory), reminders due today (count, taps to Reminders). A tile with nothing to show still shows (e.g. "0 open to-dos") except the birthday tile, which shows "No birthdays" if there are none.

### Lists (`Lists.dc.html`)

- Title "Lists", then a row of tabs, one per list from the existing lists data (no DIY tab). The last-opened tab is remembered.
- The selected list shows the canvas's progress line ("3 of 7 done", percentage bar) and its items as rows with a round check. Ticking works as today. Done items move below open ones, faint.
- Adding an item: a text field at the bottom of the list, styled per the theme ("Add an item"), as today.
- Delete item as today (swipe or row action, whichever exists).
- The existing list detail route can stay for deep links, but the main path is the tabbed screen.

### People (`People.dc.html`) and Person (`Person.dc.html`)

- People: "Coming up" section (next three birthdays, with initial avatar, name, date and "9 days" countdown in accent), then "Family & friends" (everyone, initial, name, relationship). The search box on the canvas filters people by name; keep it. "+ Add" stays (the add sheet, restyled).
- Person: header with initial avatar, name, relationship; Birthday card (date and countdown); Gift ideas (existing gift ideas, mark bought, add, delete); Things to remember (the person's memory facts); Edit (the existing edit form, restyled). Leave out canvas items that don't exist (non-goals).

### Memory (`Memory.dc.html`)

- Title and the canvas subtitle "What Alfred knows about you, and where it learned it."
- Filter chips replacing today's "Extracted only" switch: All, Said, Extracted (the canvas's chip row, with today's sources). Search stays.
- Stored facts as rows: the fact text, muted "Said · 3 Nov" / "Extracted · 3 Nov" line, pinned shown with a pin icon (not the 📌 emoji). Tap to edit (dialog restyled), Forget as today.
- No "NEW · REVIEW" section.

### Reminders

No artboard. Built from the shared components in the same style: title, upcoming reminders as rows (text, time, repeat), Cancel as today.

### Tools (`Tools.dc.html`)

Replaces Settings. Keeps every setting that exists today, in the canvas's grouped style:

- **Status rows** (top of the canvas):
  - **Model:** the chosen model.
  - **Alfred server:** *(my call)* runs the existing connection test once when Tools opens, showing "Checking…", then Online or Offline. It shows "Not set up" when there's no address.
  - **Speech:** Android built-in.
- **Your name:** the "What should Alfred call you?" field used by Home's greeting.
- **Setup:** the setup steps that are on Home today (permissions, default assistant, Texts, etc.), each with a done tick or an action button.
- **Connections:** Google (Gmail) shows connected or not if the app knows; otherwise leave it out. Only real connections, no "Connect" buttons for things that don't exist.
- **Settings groups:** Anthropic API key, model and effort; Alfred server address and token, Save and Test connection; Alfred's voice; default calendar; birthday heads-up days. All as today, restyled.

## Overlay

The overlay panel takes the canvas look: background colour, rounded top corners, the canvas spacing. A small header line shows the time and the state ("Listening", "Alfred is speaking"). States map from `OverlayState`:

- **Listening** (`Overlay.dc.html`): the live partial transcript, large, with the waveform below it in accent. The waveform is driven by `onRmsChanged` from `AndroidSpeechInput` (today a no-op: expose the level as a flow). Example phrases under "Try saying", shown only before Dan has said anything in this conversation; phrases are for things Alfred can do today (e.g. "Wake me at 6:45", "Add milk to the shopping list", "Text Kate I'm running late", "What's on tomorrow?"). Footer: "Tap to finish, or just stop talking".
- **Thinking:** new, same style: Dan's words in quotes (muted), and a calm animated indicator in accent (e.g. three pulsing dots or the waveform at rest). No text beyond that.
- **Speaking** (`Overlay-Reply.dc.html`): Dan's question in quotes (muted), then Alfred's reply as large text. No result card. The mic button at the bottom to interrupt or follow up, footer "Tap the mic to interrupt or follow up".
- **Draft confirmation:** when `OverlayUi.draft` is set, the M5 draft card restyled: recipient, message, and "Shall I send that?" with the live listening indicator. No new buttons; the confirmation stays spoken.
- **Error:** same panel, the message in text colour with a small error-coloured icon, and a mic button to try again.
- **Done / Idle:** as today.

The transcript of earlier turns stays visible (scrollable, above the current state) as it is today, styled muted for Dan and text colour for Alfred.

## Accessibility

- Every icon-only button has a content description (Tools button, mic, nav items).
- Contrast: check every text/background pair, including muted and faint text, at 4.5:1. Adjust token shades if any fail, and note the change.
- Touch targets 44dp minimum, including list check circles and filter chips.
- Respect the system font scale: layouts must not clip at 1.3×.

## Testing

- Unit tests for the pure logic this adds: greeting by time of day, the "in 38 min" / "9 days" countdown text, merging events and reminders into the Today timeline, picking the next birthday, and the video-link detection for "Join call".
- Compose previews for each screen and overlay state, with fake data in previews only.
- The existing tests keep passing.
- A device check on Dan's S25 at the end: every screen, the mic button, and each overlay state.

## Left to the builder

- Exact spacing and sizes beyond those above: follow the artboards.
- Which Material icon matches each canvas icon.
- How Home gathers its data (one view model with flows from the existing repositories).
- The exact error colour and the faint-text shade, within the contrast rule.
- How the waveform animates from the RMS level.
