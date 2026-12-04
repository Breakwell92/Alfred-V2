# Alfred Dark Theme (DEV-147) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Restyle the Alfred Android app and assistant overlay to match the "Alfred App Designs" canvas, using only features and data the app already has.

**Architecture:** An `AlfredTheme` maps the canvas tokens onto Material 3 (`ColorScheme`, `Typography`, `Shapes`), plus an `AlfredColors` CompositionLocal for tokens M3 has no slot for. Shared components in `ui/components` carry the look, and each screen is rebuilt from them. Pure logic for Home (greeting, countdowns, timeline) is in a plain Kotlin file with unit tests.

**Tech Stack:** Kotlin, Jetpack Compose with Material 3 (BOM 2026.11.01), Hilt, Navigation Compose, Room, DataStore, JUnit 4 and Robolectric.

**Spec:** `docs/superpowers/specs/2026-12-04-alfred-dark-theme-design.md`. The artboards are in `docs/superpowers/specs/designs/dev-147/` (`Main.dc.html` is Home). Read the spec section for your screen and open its artboard before building it.

## Global Constraints

- **No placeholder or fake data in the app.** Fake data is allowed only in `@Preview` functions. Sections with no data are hidden or show an honest empty state.
- **Token values (exact):**

  | Token | Value |
  |---|---|
  | background | `#0A0B0A` |
  | surface | `#121412` |
  | surface2 | `#1A1D1A` |
  | navBackground | `#0D0F0D` |
  | hairline | `#1E221E` |
  | outlineStrong | `#262A26` |
  | text | `#F2F5F2` |
  | textMuted | `#8E968E` |
  | textFaint | `#6F786F` (lighten if it fails 4.5:1) |
  | navInactive | `#7E877E` |
  | accent | `#44D62C` |
  | onAccent | `#0A0B0A` |
  | accentSoft | accent at 12% alpha |
  | accentLine | accent at 36% alpha |

- **Green (accent) is allowed only on:** the primary button of a screen or card, the raised mic, the active nav item, live indicators (listening, the Next up dot, the waveform), links, and a focused text field. M3's `primaryContainer`, `secondary` and `tertiary` must be neutral, not green.
- **Fonts:** Space Grotesk (500, 600, 700) for headings and numbers, Inter (400, 500, 600) for everything else. Both are bundled in `res/font`, not downloaded.
- **Accessibility:**
  - Touch targets at least 44dp.
  - Text contrast at least 4.5:1.
  - Every icon-only button has a content description.
  - Layouts don't clip at 1.3× font scale.
- **Dark only.** There is no light theme.
- **Out of scope:**
  - No Rust server changes.
  - No DIY, answer cards, Undo, fact review queue or app icon.
- **Keep everything that works today:** adding and deleting list items, editing people, gift ideas and facts, and every setting.
- **Subagent safety:**
  - Never stop or start Dan's server.
  - Never bind port 8787.
  - Never open `server/data/alfred.db`.
  - Never run `cargo build --release` or `cargo run --release`.
  - Never call real Google or Anthropic in tests.
- **Test command:** from `android/`, run `./gradlew :app:testDebugUnitTest`. It must pass at the end of every task.
- **Commits:** every commit ends with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

1. **All-day events:**
   - Next up skips them.
   - Today lists them first, labelled "All day", and never strikes them through during the day.
2. **An event that has already started:**
   - Next up keeps it until it ends, with the countdown text "Now".
   - Today shows it as current (accent dot), not past.
3. **Remind me when the event is less than 5 minutes away:** hide the button. Never create a reminder in the past.
4. **Birthday countdown at the edges:**
   - Today shows "Today", tomorrow shows "Tomorrow".
   - A 29 February birthday uses `nextBirthday` (`reminders/Occurrences.kt`), which already handles it.
5. **No calendar permission or no server:**
   - Home still renders reminders, tiles and the greeting.
   - The Next up card is hidden.
   - The Remind me button is hidden when the server isn't configured.

Each line has a test in Task 3, except the "no server" part of line 5, which is tested in Task 7.

---

## File Structure

- **`ui/theme/`** (new):
  - `AlfredColors.kt`: tokens and the CompositionLocal.
  - `AlfredType.kt`: fonts and Typography.
  - `AlfredTheme.kt`: ColorScheme, Shapes and the theme composable.
  - `Contrast.kt`: the WCAG contrast ratio helper.
- **`ui/components/`** (new):
  - `AlfredCard.kt`
  - `Sections.kt`: SectionHeader and SectionLabel.
  - `GlanceTile.kt`
  - `AlfredListRow.kt`
  - `AlfredButtons.kt`
  - `AlfredTextField.kt`
  - `AlfredNavBar.kt`
- **`ui/home/`:**
  - `HomeLogic.kt` (new): pure functions.
  - `HomeViewModel.kt` and `HomeScreen.kt`: rewritten.
- **`ui/tools/`** (new, replacing `ui/settings/`): `ToolsScreen.kt` and `ToolsViewModel.kt`. The setup rows move here from Home.
- **`ui/lists/ListsScreen.kt`** (new): the tabbed screen.
- **`ui/people/`, `ui/memory/` and `ui/reminders/`:** restyled in place.
- **`assistant/overlay/OverlayContent.kt`:** restyled. `OverlayState.kt` gains a level.
- **`speech/SpeechInput.kt`:** a `Level` event.
- **`tools/local/calendar/`:** `EventInstance` gains `id` and `description`.
- **`data/SettingsRepository.kt`:** `userName`.
- **`MainActivity.kt`:** theme, navigation and the nav bar.
- **`res/font/`:** the six font files.

Paths below are relative to `android/app/src/main/java/co/dbdigital/alfred/` (main) or `android/app/src/test/java/co/dbdigital/alfred/` (test) unless they start with `android/` or `docs/`.

---

### Task 1: Theme foundation

**Files:**
- Create: `ui/theme/AlfredColors.kt`, `ui/theme/AlfredType.kt`, `ui/theme/AlfredTheme.kt`, `ui/theme/Contrast.kt`
- Create: `android/app/src/main/res/font/space_grotesk_medium.ttf`, `space_grotesk_semibold.ttf`, `space_grotesk_bold.ttf`, `inter_regular.ttf`, `inter_medium.ttf`, `inter_semibold.ttf`, and `android/app/src/main/res/font/OFL.txt` (both families' licence text)
- Modify: `MainActivity.kt`, where the existing `AlfredTheme` (`MaterialTheme(content = content)`) is removed and the new one imported
- Modify: the overlay's root composable (find where `OverlayContent` is hosted in `assistant/`), wrapped in `AlfredTheme`
- Test: `ui/theme/ContrastTest.kt`

**Interfaces:**
- Produces:
  - `data class AlfredColors(background, surface, surface2, navBackground, hairline, outlineStrong, text, textMuted, textFaint, navInactive, accent, onAccent, accentSoft, accentLine, error: Color)`
  - `val DarkAlfredColors: AlfredColors`
  - `@Composable fun AlfredTheme(content: @Composable () -> Unit)`
  - `object AlfredTheme { val colors: AlfredColors @Composable get }`
  - `val SpaceGrotesk: FontFamily`, `val Inter: FontFamily`
  - `fun contrastRatio(fg: Color, bg: Color): Double`

- [ ] **Step 1: Get the fonts.** Download the static TTFs from the official Google Fonts GitHub repositories (`google/fonts`, under `ofl/spacegrotesk` and `ofl/inter`). If only variable fonts are published, use the variable TTF once per family, with `Font(R.font.x, weight = FontWeight(n), variationSettings = FontVariation.Settings(FontVariation.weight(n)))` for each weight. Add the OFL licence text to `OFL.txt`.
- [ ] **Step 2: Write the failing test** `ContrastTest`:
  - `contrastRatio(Color.White, Color.Black)` is within 0.01 of `21.0`.
  - Every text pair passes, with `assertTrue(contrastRatio(fg, bg) >= 4.5)`:
    - text, textMuted, textFaint and navInactive on background.
    - text and textMuted on surface and surface2.
    - onAccent on accent.
    - error on background.
- [ ] **Step 3: Run it and check it fails.**

  Run: `./gradlew :app:testDebugUnitTest --tests '*ContrastTest*'`

  Expected: compile failure (no `contrastRatio`).
- [ ] **Step 4: Implement `contrastRatio`** using the WCAG 2 relative-luminance formula. Then implement `DarkAlfredColors` with the Global Constraints values. Pick `error`: a red such as `#FF6B5E`, adjusted until it passes. If textFaint fails, lighten it until it passes and note the new value in the commit message.
- [ ] **Step 5: Implement `AlfredTheme`:**
  - `darkColorScheme(...)` mapped as the spec says: primary = accent, onPrimary = onAccent, background, surface, surfaceContainer/Low/High from surface and surface2, onSurface = text, onSurfaceVariant = textMuted, outline = outlineStrong, outlineVariant = hairline, error.
  - primaryContainer, secondary, secondaryContainer, tertiary and tertiaryContainer set to surface2, with onX = text.
  - Typography sizes from the spec: displaySmall/headlineMedium 28sp/600 Space Grotesk, titleLarge 22sp/600 Space Grotesk, titleMedium 17sp/600 Space Grotesk, bodyLarge 15sp Inter, bodyMedium 14sp, bodySmall 13sp, labelSmall 11sp/600 with letterSpacing 0.12em.
  - Shapes: small 14dp, medium 20dp, large 22dp.
  - Provide `LocalAlfredColors`.
  - In `MainActivity`, call `enableEdgeToEdge(SystemBarStyle.dark(background), SystemBarStyle.dark(background))` (or the current equivalent) so the system bars are dark with light icons.
- [ ] **Step 6: Run the full test command.** Expected: PASS.
- [ ] **Step 7: Commit:** `feat(android): dark Alfred theme with canvas tokens and bundled fonts`

### Task 2: Shared components

**Files:**
- Create: `ui/components/AlfredCard.kt`, `Sections.kt`, `GlanceTile.kt`, `AlfredListRow.kt`, `AlfredButtons.kt`, `AlfredTextField.kt`, `AlfredNavBar.kt`
- Modify: `android/gradle/libs.versions.toml` and `android/app/build.gradle.kts` to add `androidx.compose.material:material-icons-extended` (BOM-managed, no version)

**Interfaces:**
- Consumes: `AlfredTheme.colors` and the typography from Task 1.
- Produces (all `@Composable`):
  - `AlfredCard(modifier: Modifier = Modifier, highlighted: Boolean = false, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit)`: surface, 1dp hairline border (accentLine when highlighted), 20dp corners, 18dp padding, 14dp spacing.
  - `SectionHeader(title: String, modifier: Modifier = Modifier, action: String? = null, onAction: (() -> Unit)? = null)`
  - `SectionLabel(text: String, modifier: Modifier = Modifier, live: Boolean = false)`: uppercase labelSmall. When `live`, it's in accent with the dot (6dp, ring of accentSoft); otherwise in textMuted.
  - `GlanceTile(icon: ImageVector, value: String, caption: String, onClick: () -> Unit, modifier: Modifier = Modifier, highlighted: Boolean = false)`
  - `AlfredListRow(title: String, modifier: Modifier = Modifier, subtitle: String? = null, faint: Boolean = false, leading: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null)`: minimum height 56dp.
  - `PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true)` and `SecondaryButton(...)` with the same parameters: minimum height 44dp, 14dp corners.
  - `AlfredTextField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, label: String? = null, placeholder: String? = null, singleLine: Boolean = true, visualTransformation: VisualTransformation = VisualTransformation.None, keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: KeyboardActions = KeyboardActions.Default)`: an `OutlinedTextField` with surface container colour, hairline unfocused border, accent focused border and cursor.
  - `data class NavTab(val route: String, val label: String, val icon: ImageVector)`
  - `AlfredNavBar(tabs: List<NavTab>, selectedRoute: String?, onSelect: (String) -> Unit, onMic: () -> Unit)`: the first two tabs, then the mic, then the last two. Background navBackground, hairline top border, height 84dp plus the navigation-bar inset. The mic is a 58dp accent circle raised 24dp, with a 6dp background-colour ring and an accentLine glow, and content description "Talk to Alfred". Each tab is at least 64×44dp. Active: accent icon and label at weight 600. Inactive: navInactive at 500.

- [ ] **Step 1: Implement the components** to the signatures above, following the artboards' measurements. Add one `@Preview(backgroundColor = 0xFF0A0B0A, showBackground = true)` per file, with preview-only sample values.
- [ ] **Step 2: Compile and test.**

  Run: `./gradlew :app:compileDebugKotlin :app:testDebugUnitTest`

  Expected: BUILD SUCCESSFUL.
- [ ] **Step 3: Commit:** `feat(android): shared Alfred components and nav bar`

### Task 3: Home logic

**Files:**
- Create: `ui/home/HomeLogic.kt`
- Test: `ui/home/HomeLogicTest.kt`

**Interfaces:**
- Consumes:
  - `EventInstance` (after Task 4 it has `id: Long` and `description: String?`. This task defines its own input type so it doesn't depend on Task 4.)
  - `nextBirthday(month, day, today): LocalDate` from `reminders/Occurrences.kt`.
- Produces:
  - `enum class DayPart { MORNING, AFTERNOON, EVENING }`, `fun dayPart(time: LocalTime): DayPart`, and `fun greeting(time: LocalTime, name: String?): String`.
  - `fun dateHeader(date: LocalDate): String`.
  - `data class CalEvent(val id: Long, val title: String, val start: ZonedDateTime, val end: ZonedDateTime, val location: String?, val description: String?, val allDay: Boolean)`.
  - `fun nextUp(events: List<CalEvent>, now: ZonedDateTime): CalEvent?`.
  - `fun countdownText(start: ZonedDateTime, now: ZonedDateTime): String`.
  - `fun findVideoLink(location: String?, description: String?): String?`.
  - `fun remindAt(start: ZonedDateTime, now: ZonedDateTime): ZonedDateTime?`.
  - `fun reminderWhenArg(at: ZonedDateTime): String`.
  - `sealed interface TodayEntry { val sortKey: ZonedDateTime }`:
    - `data class Event(val event: CalEvent, val state: EntryState)`
    - `data class Reminder(val id: String, val text: String, val at: ZonedDateTime, val state: EntryState)`
  - `enum class EntryState { PAST, CURRENT, UPCOMING }`.
  - `data class ReminderInput(val id: String, val text: String, val at: ZonedDateTime)`.
  - `fun todayTimeline(events: List<CalEvent>, reminders: List<ReminderInput>, now: ZonedDateTime): List<TodayEntry>`. The caller has already limited events and reminders to today. An event is CURRENT while start ≤ now < end. A reminder is never CURRENT: it's PAST if `at` is before now, otherwise UPCOMING.
  - `fun daysText(days: Long): String`.
  - `data class UpcomingBirthday(val personId: String, val name: String, val date: LocalDate, val days: Long)`.
  - `fun upcomingBirthdays(people: List<PersonEntity>, today: LocalDate, limit: Int): List<UpcomingBirthday>`.

- [ ] **Step 1: Write the failing tests.** Use a London `ZonedDateTime` of 2026-12-04 at 15:22 as `now` unless a test says otherwise. Exact expectations:
  - **Greeting:**
    - `greeting(LocalTime.of(5,0), "Dan") == "Good morning, Dan"`
    - `greeting(LocalTime.of(11,59), null) == "Good morning"`
    - `greeting(LocalTime.of(12,0), "Dan") == "Good afternoon, Dan"`
    - `greeting(LocalTime.of(18,0), "  ") == "Good evening"` (a blank name counts as none)
    - `greeting(LocalTime.of(4,59), "Dan") == "Good evening, Dan"`
  - **Date header:** `dateHeader(LocalDate.of(2026,12,4)) == "Friday 4 December"`.
  - **Countdown:**
    - start 15:22:30 → `"Now"`
    - start 15:00 (already started) → `"Now"`
    - start 16:00 → `"in 38 min"`
    - start 16:22 → `"in 1 h"`
    - start 17:27 → `"in 2 h 5 min"`
    - start tomorrow 09:10 → `"Tomorrow 09:10"`
  - **Next up** (Review Focus 1 and 2):
    - It skips an all-day event.
    - It returns a running event (15:00–16:00) over a later one.
    - It returns null for events that have all ended.
    - It returns null for events after the end of tomorrow.
  - **Video links:**
    - `findVideoLink("https://meet.google.com/abc-defg-hij", null) == "https://meet.google.com/abc-defg-hij"`
    - It finds a `https://us02web.zoom.us/j/123` link inside a description sentence.
    - It finds a `https://teams.microsoft.com/l/meetup-join/...` link.
    - `findVideoLink("Room 4", "Bring notes") == null`
  - **Remind at** (Review Focus 3):
    - `remindAt(start = 16:00, now = 15:22)` is 15:55.
    - `remindAt(start = 15:26, now = 15:22) == null`.
    - `reminderWhenArg` of 15:55 London is `"2026-12-04T15:55"`.
    - A UTC 15:55 in July is `"2026-07-…T16:55"`, converted to Europe/London.
  - **Today timeline:**
    - All-day events come first.
    - Events and reminders are merged by time.
    - A 06:45 reminder is PAST.
    - A 15:00–16:00 event is CURRENT.
    - A 18:00 event is UPCOMING.
    - With an empty events list, it returns the reminders only (Review Focus 5).
  - **Days text** (Review Focus 4): `daysText(0) == "Today"`, `daysText(1) == "Tomorrow"`, `daysText(9) == "9 days"`.
  - **Upcoming birthdays:**
    - People without a birthday are skipped.
    - The result is sorted by days, capped at `limit`.
    - A birthday today has `days == 0`.
- [ ] **Step 2: Run the tests and check they fail.**

  Run: `./gradlew :app:testDebugUnitTest --tests '*HomeLogicTest*'`

  Expected: compile failure.
- [ ] **Step 3: Implement `HomeLogic.kt`:**
  - Times format as `HH:mm`.
  - The date header uses `EEEE d MMMM` with `Locale.UK`.
  - Video-link detection is a regex for `https://` URLs whose host is `meet.google.com`, `*.zoom.us`, `teams.microsoft.com` or `teams.live.com`.
  - The end of tomorrow is the start of the day after tomorrow in `now`'s zone.
  - An all-day event is never PAST during its day.
- [ ] **Step 4: Run the tests and check they pass.**
- [ ] **Step 5: Commit:** `feat(android): Home greeting, countdowns and today timeline logic`

### Task 4: Calendar event id and description

**Files:**
- Modify: `tools/local/calendar/CalendarGateway.kt`, which changes `EventInstance` to `(id: Long, title, start, end, location, description: String?, allDay)`
- Modify: `tools/local/calendar/AndroidCalendarGateway.kt`, which adds `Instances.EVENT_ID` and `Instances.DESCRIPTION` to the projection
- Modify: every `EventInstance(` constructor call in main and test (the `Fake` in `ListEventsToolTest.kt`, among others)
- Create: `ui/home/CalendarIntents.kt` with `fun openEventIntent(eventId: Long, start: ZonedDateTime, end: ZonedDateTime): Intent`
- Test: `ui/home/CalendarIntentsTest.kt` (Robolectric)

**Interfaces:**
- Produces:
  - The new `EventInstance` fields.
  - `fun EventInstance.toCalEvent(): CalEvent`, in `HomeLogic.kt` or next to it.
  - `openEventIntent`: an `ACTION_VIEW` of `CalendarContract.Events.CONTENT_URI/{id}`, with `EXTRA_EVENT_BEGIN_TIME` and `EXTRA_EVENT_END_TIME` set.

- [ ] **Step 1: Write the failing test.** `openEventIntent(42, start, end)` has data `content://com.android.calendar/events/42`, action `Intent.ACTION_VIEW`, and the begin and end extras equal to the epoch millis.
- [ ] **Step 2: Run the test and check it fails.**
- [ ] **Step 3: Implement the change.** Change the data class, the projection and the call sites. `ListEventsTool`'s output must not change: don't add id or description to what Claude sees.
- [ ] **Step 4: Run the full test command.** Expected: PASS, with `ListEventsToolTest` unchanged apart from constructor arguments.
- [ ] **Step 5: Commit:** `feat(android): calendar events carry id and description`

### Task 5: User name setting

**Files:**
- Modify: `data/SettingsRepository.kt`, which adds `val userName: String? = null` to `AlfredSettings`, the key `USER_NAME = stringPreferencesKey("user_name")`, and `suspend fun setUserName(name: String?)`
- Test: `data/SettingsRepositoryTest.kt`

**Interfaces:**
- Produces: `AlfredSettings.userName` and `SettingsRepository.setUserName(name: String?)`. The value is trimmed, and blank is stored as absent.

- [ ] **Step 1: Write the failing tests,** following the existing test file's setup:
  - `setUserName("  Dan ")` gives `current().userName == "Dan"`.
  - `setUserName("")` gives `null`.
  - The default is `null`.
- [ ] **Step 2: Run the tests and check they fail.**
- [ ] **Step 3: Implement the setting.**
- [ ] **Step 4: Run the tests and check they pass.**
- [ ] **Step 5: Commit:** `feat(android): user name setting for the greeting`

### Task 6: Navigation shell

**Files:**
- Modify: `MainActivity.kt`. Replace the `NavigationBar` with `AlfredNavBar`, and change the routes.
- Test: `ui/NavRoutesTest.kt`
- Create: `ui/NavRoutes.kt`

**Interfaces:**
- Consumes: `AlfredNavBar` and `NavTab` (Task 2).
- Produces:
  - Routes `home`, `lists`, `people`, `memory`, `reminders`, `tools`, `list/{id}` and `person/{id}`.
  - `object NavRoutes { val tabs: List<NavTab>; fun showsBar(route: String?): Boolean }`. The bar shows for `home`, `lists`, `people` and `memory` only.
  - `fun backStackForOpenTab(tab: String?): List<String>`. For `"reminders"` it returns `listOf("home", "reminders")`. For a tab route it returns `listOf(tab)`. For null or unknown values it returns `listOf("home")`.

- [ ] **Step 1: Write the failing tests:**
  - `showsBar("home") == true`
  - `showsBar("tools") == false`
  - `showsBar("person/{id}") == false`
  - `showsBar("reminders") == false`
  - `tabs.map { it.route } == listOf("home", "lists", "people", "memory")`
  - `backStackForOpenTab("reminders") == listOf("home", "reminders")`
  - `backStackForOpenTab(null) == listOf("home")`
- [ ] **Step 2: Run the tests and check they fail.**
- [ ] **Step 3: Implement `NavRoutes` and wire up `MainActivity`:**
  - The Scaffold's `bottomBar` shows only when `showsBar(currentRoute)`.
  - The mic calls `this.showAssist(null)`. When that returns false, show a Snackbar: "Make Alfred your digital assistant in Tools to use the mic."
  - The `reminders` intent extra (`ReminderNotifier.EXTRA_OPEN_TAB`) navigates using `backStackForOpenTab`.
  - `tools` replaces `settings`. Until Task 8, point the route at the existing `SettingsScreen`.
  - `lists` points at the existing lists content. Task 10 replaces it.
  - Keep tab state saving (`saveState` and `restoreState`) as today.
- [ ] **Step 4: Run the full test command.** Expected: PASS.
- [ ] **Step 5: Commit:** `feat(android): canvas navigation with the mic in the bar`

### Task 7: Home screen

**Files:**
- Rewrite: `ui/home/HomeViewModel.kt` and `ui/home/HomeScreen.kt`. The setup checklist UI moves out (Task 8). Home keeps only a "Finish setting up" card.
- Create: `ui/home/RemindMe.kt` with `class RemindMe @Inject constructor(mcp: McpToolSource, lists: ListsRepository, settings: SettingsRepository)`
- Test: `ui/home/RemindMeTest.kt`

**Interfaces:**
- Consumes:
  - The `HomeLogic` functions (Task 3).
  - `openEventIntent` and `toCalEvent` (Task 4).
  - `AlfredSettings.userName` (Task 5).
  - The components (Task 2).
  - `CalendarGateway.instances`, `ReminderRepository.live`, `ListsRepository.lists()`, `PeopleRepository.people()`, `MemoryRepository.facts()`, and `SetupStatus` (the existing setup checks).
- Produces:
  - `RemindMe.available(): Flow<Boolean>`: true when the server URL and token are set.
  - `suspend fun RemindMe.create(text: String, at: ZonedDateTime): Boolean`. It calls `add_reminder` with `{"text": text, "when": reminderWhenArg(at)}` and returns `!result.isError`. On success it calls `lists.requestSync()`. On an exception it returns false.

- [ ] **Step 1: Write the failing tests** for `RemindMe`, using a fake `McpClient` behind `McpToolSource` the way `McpToolSourceTest` builds one:
  - It sends tool name `add_reminder` with exactly those two args.
  - It returns false when the result is an error.
  - It returns false when the client throws `IOException`.
  - `available()` emits false when `serverUrl` is null (Review Focus 5).
- [ ] **Step 2: Run the tests and check they fail.**
- [ ] **Step 3: Implement `RemindMe`, the view model and the screen** from `Main.dc.html` and the spec's Home section:
  - Header with the date, greeting and a 44dp round Tools button (content description "Tools and settings").
  - The "Finish setting up" card (accentLine border, "N steps left", taps to Tools). It shows only while setup is incomplete.
  - Next up card:
    - A live `SectionLabel` "NEXT UP" with the countdown.
    - The title, then "16:00 – 16:30 · location".
    - Primary button: "Join call" when a link is found, otherwise "Open".
    - Secondary button "Remind me at HH:MM": shown only when `remindAt` is non-null and `available()` is true. It shows a Snackbar "Reminder set for HH:MM" or "Couldn't set the reminder".
    - The card is hidden on `SecurityException` or when there's no event.
  - Today section:
    - `SectionHeader("Today", action = "See all reminders")`.
    - Timeline rows: time in Space Grotesk 14sp (textFaint when PAST, text otherwise), an 8dp dot (accent for CURRENT or the first UPCOMING, an outline ring otherwise), and a title (struck through when PAST).
    - Trailing: duration ("30 min", "1 h") for events, "Reminder" for reminders, "All day" for all-day events.
    - Empty state: "Nothing else today."
  - Tiles: open to-dos (sum of `openCount`, to Lists), next birthday (`daysText` and "to {name}'s birthday", to that person, or "No birthdays"), facts stored (count, to Memory), and reminders due today (count, to Reminders).
  - The calendar is re-read on resume, and the countdown refreshes every minute.
- [ ] **Step 4: Run the full test command.** Expected: PASS.
- [ ] **Step 5: Commit:** `feat(android): Home in the canvas layout with real data`

### Task 8: Tools screen

**Files:**
- Create: `ui/tools/ToolsScreen.kt` and `ui/tools/ToolsViewModel.kt`, moved from `ui/settings/` (delete the old files; keep every setting and its behaviour)
- Move: the setup rows and their permission and intent helpers from `HomeScreen.kt` into `ui/tools/SetupSection.kt`
- Test: `ui/tools/ServerStatusTest.kt`; move any settings view model tests

**Interfaces:**
- Consumes: `AlfredTextField`, `AlfredCard`, `AlfredListRow`, `PrimaryButton`, `SecondaryButton` and `setUserName`.
- Produces: `enum class ServerState { NOT_SET_UP, CHECKING, ONLINE, OFFLINE }` and `fun serverState(url: String?, token: String?, pingResult: Boolean?): ServerState`. `pingResult` null means the check is still running.

- [ ] **Step 1: Write the failing tests:**
  - `serverState(null, "t", null) == NOT_SET_UP`
  - `serverState("h", null, null) == NOT_SET_UP`
  - `serverState("h", "t", null) == CHECKING`
  - `serverState("h", "t", true) == ONLINE`
  - `serverState("h", "t", false) == OFFLINE`
- [ ] **Step 2: Run the tests and check they fail.**
- [ ] **Step 3: Implement the screen** from `Tools.dc.html`:
  - A back arrow and the title "Tools", with the subtitle "What Alfred can reach, and how."
  - Status rows:
    - Model (the setting's model).
    - Alfred server ("Not set up", "Checking…", "Online", "Offline"). Online uses a small accent dot.
    - Speech ("Android built-in").
  - The server ping runs once when the screen opens, using the existing `testConnection` logic with the saved URL and token.
  - Sections:
    - "Your name": "What should Alfred call you?".
    - "Setup": the moved rows. Done shows a check icon in accent, not "✓".
    - "Claude": API key, model, effort.
    - "Alfred server": address, token, Save, Test connection.
    - "Voice", "Calendar", "Birthdays".
  - Leave out Connections unless the app already stores a Google connection state. It doesn't today, so leave it out.
- [ ] **Step 4: Run the full test command.** Expected: PASS.
- [ ] **Step 5: Commit:** `feat(android): Tools screen replaces Settings and holds setup`

### Task 9: Overlay

**Files:**
- Modify: `speech/SpeechInput.kt` to add `data class Level(val rmsDb: Float) : SpeechEvent`
- Modify: `speech/AndroidSpeechInput.kt` so `onRmsChanged` emits `Level`
- Modify: the `ConversationController` speech-event handling, to ignore `Level` for logic and expose it
- Modify: `assistant/overlay/OverlayState.kt` to add `val level: Float = 0f` to `OverlayUi`, plus `val hasSpoken: Boolean` if needed for the example phrases
- Rewrite: `assistant/overlay/OverlayContent.kt`
- Test: `assistant/overlay/LevelTest.kt`, plus any existing `ConversationController` tests that must cover `Level`

**Interfaces:**
- Produces: `fun levelFromRms(rmsDb: Float): Float`. It maps -2dB to 0f and 10dB to 1f, linearly, clamped to 0..1.

- [ ] **Step 1: Write the failing tests:**
  - `levelFromRms(-2f) == 0f`
  - `levelFromRms(-10f) == 0f`
  - `levelFromRms(4f) == 0.5f`
  - `levelFromRms(10f) == 1f`
  - `levelFromRms(30f) == 1f`
  - A `ConversationController` test: a `Level` event between partials doesn't change the transcript or the state.
- [ ] **Step 2: Run the tests and check they fail.**
- [ ] **Step 3: Implement the overlay** from `Overlay.dc.html` and `Overlay-Reply.dc.html`, plus the spec's Overlay section:
  - The panel uses background colour with 28dp top corners.
  - The header shows "HH:mm" and the state label.
  - **Listening:** the partial in titleLarge, and a waveform (about 24 bars in accent, heights from `level` with smoothing).
    - "Try saying" with "Wake me at 6:45", "Add milk to the shopping list", "Text Kate I'm running late" and "What's on tomorrow?". These show only before Dan's first utterance in this conversation.
    - Footer: "Tap to finish, or just stop talking".
  - **Thinking:** Dan's last words in quotes (textMuted) and three pulsing accent dots.
  - **Speaking:** the quote, then the reply in titleLarge, the mic button, and the footer "Tap the mic to interrupt or follow up".
  - **Draft:** restyle the M5 draft card:
    - The recipient and message in an `AlfredCard`.
    - "Shall I send that?" with a live dot.
    - No buttons.
  - **Error:** the message in text colour, a small error-coloured icon, and the mic to retry.
  - Earlier turns stay scrollable above: Dan's in textMuted, Alfred's in text.
- [ ] **Step 4: Run the full test command.** Expected: PASS.
- [ ] **Step 5: Commit:** `feat(android): overlay restyled with waveform, thinking and error states`

### Task 10: Lists screen

**Files:**
- Create: `ui/lists/ListsScreen.kt`
- Modify: `ui/lists/ListsViewModel.kt`
- Modify: `ListDetailScreen.kt`, restyled for deep links
- Delete: `ListsOverview.kt` once it's unused
- Test: `ui/lists/ListsLogicTest.kt`

**Interfaces:**
- Produces:
  - `data class Progress(val done: Int, val total: Int) { val percent: Int }`. `percent` rounds down, and is 0 when total is 0.
  - `fun progressOf(items: List<ItemEntity>): Progress`.
  - `fun orderedItems(items: List<ItemEntity>): List<ItemEntity>`: open items first in their existing order, then done ones.

- [ ] **Step 1: Write the failing tests:**
  - `progressOf` of 3 done out of 7 is `Progress(3, 7)` with `percent == 42`.
  - An empty list gives `Progress(0, 0)` with `percent == 0`.
  - `orderedItems` keeps the open order and puts done items last.
- [ ] **Step 2: Run the tests and check they fail.**
- [ ] **Step 3: Implement the screen** from `Lists.dc.html`, with no DIY tab:
  - The title "Lists", then scrollable tabs, one per list.
  - The selected tab is remembered in `SavedStateHandle`, defaulting to the first list.
  - The progress line "3 of 7 done" with a 4dp bar in accent.
  - Item rows with a round 24dp check inside a 44dp target. Done rows are faint and struck through.
  - Delete as today.
  - An "Add an item" `AlfredTextField` at the bottom, with an Add `PrimaryButton`.
  - The empty state is "No lists yet. Ask Alfred to start one." This is honest: lists are created by voice.
- [ ] **Step 4: Run the full test command.** Expected: PASS.
- [ ] **Step 5: Commit:** `feat(android): tabbed Lists screen in the canvas style`

### Task 11: People and Person

**Files:**
- Modify: `ui/people/PeopleScreen.kt`, `PersonDetailScreen.kt`, `AddPersonSheet.kt` and `PeopleViewModel.kt`
- Test: `ui/people/PeopleFilterTest.kt`

**Interfaces:**
- Consumes: `upcomingBirthdays` and `daysText` (Task 3).
- Produces: `fun filterPeople(people: List<PersonEntity>, query: String): List<PersonEntity>`. The match is case-insensitive on name and nicknames, and a blank query returns everyone.

- [ ] **Step 1: Write the failing tests:**
  - `filterPeople` with "mu" matches "Mum".
  - It matches the nickname "Nana" for the person named "Nan".
  - A blank query returns everyone.
- [ ] **Step 2: Run the tests and check they fail.**
- [ ] **Step 3: Implement the screens** from `People.dc.html` and `Person.dc.html`:
  - **People:**
    - The title, with "+ Add" as a `SecondaryButton`.
    - A search `AlfredTextField`.
    - "COMING UP": the next 3 birthdays, with a 40dp initial avatar on surface2, the name, "Birthday · Fri 11 Dec", and the days in accent.
    - "FAMILY & FRIENDS": everyone, with the initial, name and relationship.
    - Delete as today.
  - **Person:**
    - The header avatar, name and relationship.
    - A Birthday card with the date and `daysText`.
    - Gift ideas: the existing list, with bought (faint and struck), add and delete.
    - "Things to remember": facts whose `personId` matches.
    - The Edit form, restyled with `AlfredTextField`.
    - The bar is hidden, with a back arrow.
  - **Add sheet:** restyled.
- [ ] **Step 4: Run the full test command.** Expected: PASS.
- [ ] **Step 5: Commit:** `feat(android): People and person detail in the canvas style`

### Task 12: Memory and Reminders

**Files:**
- Modify: `ui/memory/MemoryScreen.kt` and `MemoryViewModel.kt`
- Modify: `ui/reminders/RemindersScreen.kt`
- Test: `ui/memory/MemoryFilterTest.kt`

**Interfaces:**
- Produces:
  - `enum class FactFilter { ALL, SAID, EXTRACTED }`.
  - `fun filterFacts(facts: List<FactEntity>, filter: FactFilter, query: String): List<FactEntity>`. SAID means `source != "extracted"`. EXTRACTED means `source == "extracted"`. The query is case-insensitive on key and value.
  - `fun factSubtitle(fact: FactEntity, zone: ZoneId): String`, for example `"Extracted · 3 Nov"` or `"Said · 3 Nov"`, using `updatedAt`.

- [ ] **Step 1: Write the failing tests** for each filter, query matching, and `factSubtitle` with a fixed epoch in London.
- [ ] **Step 2: Run the tests and check they fail.**
- [ ] **Step 3: Implement both screens.**
  - **Memory**, from `Memory.dc.html`:
    - The title and the subtitle "What Alfred knows about you, and where it learned it."
    - Filter chips All, Said and Extracted, replacing the switch. The selected chip uses an accentSoft fill and accent text. Each chip is at least 44dp tall.
    - Search.
    - Fact rows with the value and a `factSubtitle`. Pinned facts show a `PushPin` icon, not the emoji.
    - The Edit dialog restyled, with Forget as today.
    - No review section.
  - **Reminders** (no artboard):
    - A back arrow, then the title "Reminders".
    - Rows with the text and "Fri 4 Dec · 15:55 · weekly".
    - Cancel as today.
    - The empty state is "No reminders. Ask Alfred to remind you of something."
- [ ] **Step 4: Run the full test command.** Expected: PASS.
- [ ] **Step 5: Commit:** `feat(android): Memory and Reminders in the canvas style`

### Task 13: Docs and device checklist

**Files:**
- Modify: `android/README.md` to add a short "Look and feel" section (where the tokens live, and how DEV-140 swaps them) and a device checklist for DEV-147

- [ ] **Step 1: Write the checklist:**
  - Every screen and overlay state against its artboard.
  - The mic in the bar opens the overlay.
  - The Next up buttons (Open, Join call, Remind me).
  - Reminder notification, then back, lands on Home.
  - Font scale 1.3× shows no clipping.
  - TalkBack reads the icon buttons.
- [ ] **Step 2: Build a debug APK.**

  Run: `./gradlew :app:assembleDebug`

  Expected: BUILD SUCCESSFUL.
- [ ] **Step 3: Commit:** `docs(android): dark theme notes and device checklist`
