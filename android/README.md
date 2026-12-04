# Alfred V2 (Android)

A personal voice assistant for Android. Long-press the side key, speak, and Alfred answers aloud using Claude. M1 covers the assistant overlay, speech in and out, the Claude provider, a local tool layer, alarms and Google Calendar.

## Prerequisites

```sh
brew install openjdk@21
brew install --cask android-commandlinetools
sdkmanager "platform-tools" "platforms;android-37.2" "build-tools;37.0.0"
```

The project compiles against SDK 37.2 (`minSdk` 29, `targetSdk` 37). Accept the licences with `sdkmanager --licenses` if prompted.

Environment (add to `~/.zshrc`):

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
export PATH="$PATH:$ANDROID_HOME/platform-tools"
```

Create `android/local.properties` (git-ignored) with:

```
sdk.dir=/opt/homebrew/share/android-commandlinetools
```

## Build, test, install

Run from this `android/` directory:

```sh
./gradlew :app:testDebugUnitTest      # unit tests
./gradlew :app:assembleDebug          # build the debug APK
./gradlew :app:installDebug           # install on the connected phone
```

## Preparing the phone

1. Settings → About phone → Software information, then tap **Build number** 7 times to enable Developer options.
2. Settings → Developer options → turn on **USB debugging**.
3. Connect the phone by USB and accept the "Allow USB debugging" prompt.
4. Check `adb devices` lists the phone, then run `./gradlew :app:installDebug`.

## First run

1. Open Alfred.
2. Grant the microphone and calendar permissions when asked.
3. Open Settings in the app and add your Claude API key. It is encrypted with the Android Keystore and stored on the device only, never in the repo.
4. Defaults: model `claude-opus-5-5`, effort `low`. Optionally pick the default calendar there too.

## Setting Alfred as the assistant on Samsung

1. Settings → Apps → Choose default apps → **Digital assistant app** → Alfred.
2. Settings → Advanced features → Side button → **Press and hold** → **Digital assistant**.

The in-app home checklist has buttons that open both of these settings pages and ticks each row once done.

## Lock screen

Unverified: no device has been tested yet. To find out, lock the phone and long-press the side key, then note:

- Does the overlay appear over the lock screen?
- Does asking "show my alarms" (which opens the clock app) prompt for unlock?
- Do the calendar and alarm tools still work while locked?

Record the findings here once known.

## Alfred server (M2)

Alfred can use the Rust server in `../server` for lists and extra tools. Start it first (see `server/README.md`).

1. Install Tailscale on the phone and sign in to the same tailnet as the Mac.
2. In Alfred, open Settings → Alfred server.
3. Enter the `https://<mac>.<tailnet>.ts.net` URL and the token from the server's `.env`.
4. Tap Save server, then Test connection. It should say "Connected".

If the server is unreachable (Mac asleep, Tailscale off), alarms and calendar keep working and Alfred says the list tools are unavailable.

## People and memory (M3)

The app has a bottom bar with Lists, People and Memory.

- People holds family and friends, their birthdays and gift ideas.
- Memory lists every fact Alfred remembers. You can search, filter to "Extracted only", edit a value, pin a fact or swipe to delete it.
- Alfred extracts facts automatically from what you say. This needs the network and the Claude API key, and runs a minute or so after the overlay closes. Extracted facts are marked so you can review them.
- Only pinned facts go into Alfred's prompt at the start of each conversation (kept under 1,200 characters). Pin the ones you want Alfred to always know in the Memory tab; the rest are recalled by tool when needed.
- The server must be rebuilt and restarted for M3 (`cd server && cargo run --release`; migrations run on start). The M2 binary cannot sync people or facts.

## Reminders and birthdays (M4)

The bottom bar gains a Reminders tab.

- Reminders lists what is due, overdue ones first (in red). Tap a one-off to mark it done; tap a repeating one to skip to its next occurrence. Swipe to cancel.
- Reminders and birthdays show as notifications with Done and Snooze buttons. Tapping the notification opens the Reminders tab.
- Birthday heads-up (Settings) sets how many days before a birthday Alfred nudges you with gift ideas. Default 7, 0 turns it off.
- All reminder times are Europe/London, whatever the phone's zone.
- Setup: rebuild and restart the server (`cd server && ~/.cargo/bin/cargo run --release`; migrations run on start), install the app, then allow Notifications when asked on first open (or from the home screen) and, if asked, Exact alarms.

## Texts (M5)

Alfred can read recent texts and send a text by voice. It is not the default SMS app and doesn't become one; texts it sends show in Samsung Messages as normal.

- Because Alfred is sideloaded, Android blocks the SMS permissions until you allow restricted settings: Settings → Apps → Alfred (App info) → ⋮ (top right) → Allow restricted settings, and confirm.
- Then on Alfred's home screen tap **Allow texts** on the Texts row and allow SMS and Contacts. If the dialog doesn't appear, the button opens App info: Permissions → SMS → Allow, and Contacts → Allow.
- "Any new texts?" reads up to 10 unread texts from the last 7 days, newest first, with the contact's name (or "unknown sender" and the number). Reading never marks texts as read.
- Limitation: Alfred reads SMS only. RCS chats (Samsung Messages chat features, shown as "Chat" or with a typing indicator) aren't visible to apps, so they're never read out, and "No unread SMS texts" doesn't mean there are no messages.
- Without the Contacts permission Alfred says "I don't have permission to read your contacts", rather than "I can't find" someone; texts are still read, labelled by number.
- "Text Kate I'm running late": Alfred reads back who it's going to in full (name and "mobile" or "phone", or the number) and the whole message, e.g. "Text Kate Smith, mobile: I'm running late. Shall I send that?", then sends only when you say yes. "No", silence twice, or tapping the card means it isn't sent. If the read-back couldn't be spoken to the end, Alfred doesn't listen for an answer and nothing is sent.
- If Android won't let Alfred send directly, it opens Messages with the text filled in so you can tap send.

## Email (M5)

Alfred reads and sends Gmail through the server. Set it up on the Mac first: see "Gmail" in `server/README.md` (Google Cloud client, `.env` keys, `google-login`), then rebuild and restart the server.

- "Anything important in my email?" summarises unread mail in the Primary inbox from the last 3 days.
- "Reply to Kate's email saying …" or "Email Kate …": Alfred reads back who it's going to (name and address), the subject (if there is one) and the whole email, then sends only when you say yes, exactly like texts. Very long names and subjects are cut short in the spoken read-back; the card on screen shows them in full.
- If Gmail isn't set up, Alfred says "Gmail isn't connected. Run google-login on the Mac."

## Look and feel

Alfred is dark only. The theme code is in `app/src/main/java/co/dbdigital/alfred/ui/theme/`:

- `AlfredColors.kt` holds the colour tokens (`DarkAlfredColors`) and the `LocalAlfredColors` CompositionLocal.
- `AlfredType.kt` holds the type scale.
- `AlfredTheme.kt` provides both and wraps `MaterialTheme`.

The core tokens map onto an M3 `darkColorScheme`. Tokens M3 has no slot for (surface2, hairline, accentSoft, accentLine, textFaint, navInactive and so on) are read through `AlfredTheme.colors`. M3 primaryContainer, secondary and tertiary are neutral on purpose.

Fonts are bundled, not downloaded: Space Grotesk (headings and numbers) and Inter (everything else), as variable TTFs in `res/font`. Their OFL licence is in `assets/licenses`.

Shared components (buttons, cards, list rows, section headers, glance tiles, text field, nav bar) live in `ui/components`. Use them rather than stock M3 widgets.

Green (accent) is used only on the primary button, the mic, the active nav item, live indicators, links and a focused text field.

DEV-140 (the theme picker) changes themes in `AlfredTheme()`. It currently hard-codes `val colors = DarkAlfredColors`, then provides it through `LocalAlfredColors` and converts it with the private `AlfredColors.toMaterialScheme()`. A picker would replace that line with the chosen `AlfredColors` (for example a parameter), and the colour scheme follows from it. `MainActivity` also reads `DarkAlfredColors.background` for the system bar colour, so that needs the same change.

## Architecture

Source is under `app/src/main/java/co/dbdigital/alfred/`:

- `assistant/` voice interaction service, session, overlay UI and `ConversationController` (listen, ask, speak, repeat).
- `speech/` `SpeechInput` and `SpeechOutput` interfaces with Android implementations.
- `llm/` `LlmProvider` interface, Alfred's own request/response types, errors, system prompt; `llm/claude/` is the Claude implementation.
- `tools/` `LocalTool`, `ToolRegistry`, `ToolLoop` (MCP-ready `ToolSource`); `tools/local/` holds time, alarm and calendar tools.
- `data/` settings and the encrypted API key store.
- `ui/` the home checklist and settings screens.
- `di/` Hilt modules wiring it together.

### Adding a local tool

1. Write one class implementing `LocalTool` (a `definition` plus `call(args)`), annotated `@Inject constructor`.
2. Add one `@Binds @IntoSet` function to `di/ToolsModule.kt`:

```kotlin
@Binds @IntoSet
abstract fun myTool(tool: MyTool): LocalTool
```

Tool input schemas must not use `minimum`, `maximum`, `minLength` or `maxLength`, because tools are sent to Claude with strict mode, which rejects them. Validate those bounds in `call` instead.

Claude also limits strict mode to 20 strict tools and 24 optional parameters (properties not in `required`) across all strict tools per request; going over is a 400 on every conversation. So `ClaudeMapping` sends only tools that have parameters as strict (no-argument tools such as `get_current_time` and `list_people` go non-strict), never sends the server's `ping`, and if the limits are still exceeded it drops strict from the tools with the most optional parameters first and logs a warning. `ClaudeStrictLimitsTest` checks the real local tools plus a recorded M3 server `tools/list` (`app/src/test/resources/m3_server_tools_list.json`); refresh that file when server tools change.

## M1 acceptance checklist

### DEV-105 Set up the Alfred V2 Android project
- [ ] The app builds and runs on Dan's phone.
- [ ] The API key can be entered in the app and is stored on the device, never committed to the repo.
- [ ] The package layout (assistant, speech, llm, tools, ui, data) is in place.

### DEV-106 Register Alfred as Android's default digital assistant with an overlay
- [ ] Alfred can be picked as the default digital assistant.
- [ ] Long-pressing power (or the assistant gesture) opens Alfred's overlay from any app, including the home screen.
- [ ] The overlay works with the phone locked and unlocked, or clearly documents what happens on the lock screen.

### DEV-107 Add speech in and speech out
- [ ] Open the overlay, say a sentence, and see it transcribed accurately.
- [ ] A reply is read aloud.
- [ ] Speech can be interrupted.
- [ ] The speech code sits behind small interfaces (SpeechInput, SpeechOutput).

### DEV-108 LLM provider interface with a Claude implementation
- [ ] Sending a plain question returns a short spoken-style answer from Claude.
- [ ] A request that matches a tool returns a tool call in Alfred's own format.
- [ ] Swapping in a dummy provider (for tests) needs no changes outside the llm package.
- [ ] Network and API errors become clear messages Alfred can say out loud.

### DEV-109 MCP-ready tool layer and the tool loop
- [ ] A dummy local tool ("get current time") can be called by Claude end to end.
- [ ] Adding a new local tool means writing one class and registering it, nothing else.
- [ ] Tool errors are returned to Claude as tool results, not crashes.

### DEV-110 Wire up the conversation flow in the overlay
- [ ] Long-press power, ask a general question, hear Claude's answer.
- [ ] A follow-up question uses the context of the first.
- [ ] The overlay closes on its own after a short silence once the conversation ends.

### DEV-111 Alarms tool
- [ ] "Wake me up at 6:30" creates an alarm at 6:30 in the clock app without extra taps.
- [ ] "Set an alarm for 7 on weekdays called gym" sets a repeating alarm with that label.
- [ ] "Show my alarms" opens the alarm list.

### DEV-112 Google Calendar tool
- [ ] "What's on my calendar tomorrow?" reads tomorrow's events aloud in a short summary.
- [ ] "Add lunch with Sam on Friday at 1" creates a one-hour event that appears in Google Calendar.
- [ ] Times are correct for the UK time zone, including across the clock change.

### Extra device checks
- [ ] Settings: enter API key, kill app, reopen; key still set (masked).
- [ ] First live request: if Claude returns HTTP 400, remove the two marked fallback lines in `ClaudeMapping.buildParams`.
- [ ] Overlay: tap outside closes; swipe down anywhere on the card closes it.
- [ ] Revoke mic permission; overlay says "I need microphone permission. Open the Alfred app to allow it."
- [ ] Speech recognition uses Google's recogniser (not Alfred's stub); partial text appears live.
- [ ] "Cancel my 6:30 alarm" and Alfred says it can't.
- [ ] "Show my alarms" — check whether opening the clock hides the overlay before Alfred confirms.
- [ ] Settings: default calendar picker lists writable calendars.
- [ ] Home checklist: each button opens the right settings page and each row ticks after the action.

## M2 acceptance checklist

### DEV-113 Set up the Rust assistant server with a remote MCP server
- [ ] The MCP server is reachable over HTTPS and rejects unauthenticated requests.
- [ ] The test tool can be called from an MCP client (e.g. the MCP Inspector).
- [ ] Deferred (Claude app not in M2): the test tool can be called from the Claude app as a custom connector.

### DEV-114 Add an MCP client tool source to Alfred
- [ ] The Rust server's test tool appears in Alfred's tool list and can be called by voice.
- [ ] Turning off the network or the server doesn't break alarms or calendar.

### DEV-115 Add to-dos and lists to the Rust server with MCP tools
- [ ] "Add milk to the shopping list" and "What's on my to-do list?" work by voice through Alfred.
- [ ] Deferred (Claude app not in M2): the same tools work from the Claude app via the MCP connector.

### DEV-116 Show to-dos and lists in the Alfred app with a Room cache
- [ ] A to-do added by voice appears in the app.
- [ ] Ticking an item in the app updates the Rust server.
- [ ] Lists are readable with no network.

### M2 device checks
- [ ] Settings → Alfred server URL + token → Test connection says "Connected".
- [ ] "Ping the Alfred server" → Alfred says pong.
- [ ] Server stopped (or Mac asleep / Tailscale off): alarms still work and Alfred says the list tools are unavailable.
- [ ] "Create a shopping list" → "Add milk to the shopping list" → the app shows Shopping (1).
- [ ] Tick milk in the app → "What's on my shopping list?" → empty.
- [ ] Airplane mode: tick/untick, reopen the app → the edit is kept and syncs when back online.
- [ ] Swipe an item right-to-left to delete it.
- [ ] Wrong token in Settings → lists screen says "The Alfred server rejected the token. Check it in Settings."

## M3 acceptance checklist

### DEV-117 People (family and friends)
- [ ] "Add my sister Kate, birthday 14th March" creates a person by voice.
- [ ] "Gift idea for Kate: a pottery class" saves a gift idea against her.
- [ ] People and gift ideas show in the app.

### DEV-118 Memory facts
- [ ] "Remember my car reg is AB12 CDE" then "What's my car reg?" works by voice.
- [ ] "I've moved to 10 High Street" updates the address fact rather than adding a second one.
- [ ] "Forget my car reg" removes it.

### DEV-119 Automatic extraction
- [ ] Saying "I've just got a new car, the reg is XY34 ZZZ" in passing updates `car_reg` without an explicit "remember".
- [ ] Asking to set an alarm does not create a fact.
- [ ] Extracted facts are marked as extracted so they can be reviewed.

### DEV-120 Memory at the start of each conversation
- [ ] "How long to get home?" knows where home is without a tool call. Partly: Alfred should know your home address; journey time comes in M6.
- [ ] The summary stays under a set size limit (1,200 characters).

### DEV-121 Memory review screen
- [ ] Every stored fact is visible in the app.
- [ ] Deleting a fact in the app removes it from the Rust server and Alfred no longer recalls it.

### M3 device checks
- [ ] Rebuild and restart the server first (M3 adds new tables; the M2 binary won't sync people or facts): stop the old server, `cd server && ~/.cargo/bin/cargo run --release` (migrations run automatically).
- [ ] After rebuilding the server, have a normal conversation (e.g. ask the time) to confirm Alfred still answers.
- [ ] Your M2 lists are still there after updating the app.
- [ ] People tab: add a person, edit their birthday, add a gift idea, tick it bought, swipe it away; adding a duplicate name says "You already have Kate."
- [ ] Memory tab: search, "Extracted only" filter, edit a value (becomes "Said"), pin a fact, swipe to delete ("Forgotten ...").
- [ ] Pin a fact in the app, then ask about it in a new conversation without saying it.
- [ ] Mention a new fact in passing, close the overlay, wait a minute (needs network and the Claude key), and see it under "Extracted only".
- [ ] Delete a fact in the app; Alfred no longer recalls it.
- [ ] "My mum" with two people whose relationship is mum: Alfred asks which one.

## M4 acceptance checklist

### M4 device checks
- [ ] Rebuild and restart the server first (`cd server && ~/.cargo/bin/cargo run --release`), install the app, and allow Notifications (and Exact alarms) from the home checklist.
- [ ] "Remind me in two minutes to check the oven": the notification fires with the app closed and the phone locked.
- [ ] Tap Done on the notification: the reminder disappears from the Reminders tab and the server (after a sync).
- [ ] Tap Snooze on a notification: it comes back after the snooze and the server sees the new time.
- [ ] Set a reminder, restart the phone: the reminder still fires.
- [ ] Add a person with a birthday a week away and a gift idea: the heads-up notification shows the gift ideas.
- [ ] Birthday heads-up in Settings: 0 shows "Off" and no heads-up fires.
- [ ] Reminders tab: tap a one-off to finish it, tap a repeating one to skip to the next time, swipe to cancel.
- [ ] Ask "Whose birthday is coming up?" by voice and get a spoken answer.
- [ ] Ask "What reminders have I got this week?" by voice and get a spoken answer.
- [ ] Fresh install/update: the notification permission is asked on first open.
- [ ] Settings → Battery → Alfred → Unrestricted (Samsung sleeping apps can delay alarms).
- [ ] Snooze a reminder by voice before it fires: it shows once, at the snooze time.

## M5 acceptance checklist

### M5 SMS device checks
- [ ] App info → ⋮ → Allow restricted settings, then Allow texts on the home checklist grants SMS and Contacts; the Texts row shows ✓.
- [ ] "Any new texts?": Alfred reads unread texts with names (or numbers) and times; they are still unread in Samsung Messages afterwards.
- [ ] "Read my texts from <someone>": only that person's texts are read.
- [ ] "Text <someone> …": Alfred reads back the name, "mobile" (or "phone" for a landline) and the whole message, ending "Shall I send that?".
- [ ] Have someone send you an RCS chat message (Samsung Messages shows it as a chat) and an ordinary SMS: "Any new texts?" reads the SMS only, as documented. If nothing but RCS chats are unread, Alfred says "No unread SMS texts in the last 7 days."
- [ ] Turn off Contacts permission for Alfred, then "Text Kate …": Alfred says it doesn't have permission to read your contacts (not "I can't find Kate"). Turn it back on.
- [ ] Tap the card during the send after saying yes: the text still sends and Alfred says "Sent."
- [ ] During the read-back, ask for a change by voice ("change it to say seven instead"): a new read-back with the change.
- [ ] Say yes: Alfred says "Sent." and the text shows in Samsung Messages in that conversation.
- [ ] Say "no": nothing is sent. Stay silent twice: Alfred says "I haven't sent it." and nothing is sent.
- [ ] "Text Kate …" with two Kates: Alfred asks which one and sends nothing.
- [ ] "Text <your own number> …" said as digits: the read-back says the number as given, and yes sends it to you.
- [ ] Airplane mode on, send a text and say yes: Alfred says it didn't send (or couldn't confirm it went), not "Sent."

### M5 Gmail device checks
- [ ] Set up Gmail on the Mac (`server/README.md` → Gmail), rebuild and restart the server, and run `./target/release/alfred-server google-login` from `server/`: the browser sign-in finishes and the terminal says it's done.
- [ ] Before signing in (or with the `.env` keys removed), "Anything important in my email?": Alfred says "Gmail isn't connected. Run google-login on the Mac."
- [ ] "Anything important in my email?": Alfred summarises your unread Primary mail from the last 3 days.
- [ ] "Read me the email from <someone>": Alfred reads the sender, subject and body.
- [ ] "Reply to that saying …": Alfred reads back "Reply to <name and address>, subject Re: …" and the whole reply; say yes and the reply shows in Gmail in the same thread.
- [ ] "Email <someone> about …": Alfred finds their address in your contacts and reads back the address, subject and body; say "no" and nothing is sent (check Gmail's Sent folder).
- [ ] Ask for a change during an email read-back: a new read-back with the change; then yes sends the changed email.

## DEV-147 device checklist

Dark theme restyle. Run on Dan's S25 with the debug build. Artboards are in `docs/superpowers/specs/designs/dev-147/`.

### Screens against their artboards
- [ ] Home matches `Main.dc.html` (colours, type, spacing, nav bar).
- [ ] Lists matches `Lists.dc.html` (colours, type, spacing, nav bar).
- [ ] People matches `People.dc.html` (colours, type, spacing, nav bar).
- [ ] Memory matches `Memory.dc.html` (colours, type, spacing, nav bar).
- [ ] Person matches `Person.dc.html`; no nav bar, back arrow works.
- [ ] Tools matches `Tools.dc.html`; no nav bar, back arrow works.
- [ ] Reminders (no artboard) uses the same header, rows and colours as Person; no nav bar, back arrow works.

### Overlay states
- [ ] Listening matches `Overlay.dc.html`, and the waveform moves with your voice.
- [ ] Speaking matches `Overlay-Reply.dc.html`.
- [ ] Draft (a text or email read-back) matches `Overlay-Action.dc.html`, without Undo.
- [ ] Thinking (no artboard) shows the thinking state in the same panel.
- [ ] Error (no artboard) shows the error in red; tapping retries.

### Behaviour
- [ ] The mic in the bar opens the overlay.
- [ ] Next up on Home: Open opens the item, Join call opens the video link, Remind me sets a reminder.
- [ ] Tap a reminder notification, then press back: you land on Home.
- [ ] Existing features still work: add and delete list items, edit people, gift ideas, facts, every setting.

### Accessibility
- [ ] Set font scale to 1.3x: no screen or overlay state clips text.
- [ ] TalkBack reads a name for every icon button (Tools, mic, back, nav items).
- [ ] TalkBack reads list check circles and filter chips with their state.
- [ ] Touch targets feel at least 44dp, including list check circles, filter chips and back buttons.
- [ ] Muted and faint text is readable on every background.
- [ ] Green appears only on the primary button, mic, active nav item, live indicators, links and a focused text field.
