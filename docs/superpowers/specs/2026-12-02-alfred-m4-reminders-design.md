# Alfred V2 — Milestone 4 (reminders and birthdays) design

Date: 2026-12-02
Linear: project P-DEV-9, milestone "M4: Reminders, birthdays and notifications", tickets DEV-122, DEV-123, DEV-124. DEV-125 (server push) is deferred.
Builds on M2 (server, rev sync, Room cache) and M3 (people, gift ideas): `docs/superpowers/specs/2026-12-02-alfred-m3-people-memory-design.md`.
Branch: `m4-reminders`, cut from `m3-people-memory` (M3 is PR #4, not yet merged).

## Intent

Dan says "remind me to call the garage at 4pm" and gets a notification at 4pm, even with the app closed and the phone locked. Family and friends' birthdays come up a week ahead, with the gift ideas he has saved, and again on the day. Alfred can answer "what reminders have I got this week?" and "whose birthday is coming up?".

## Decisions Dan made

- **Notification only.** A reminder shows as Alfred's own notification with Done and Snooze. It isn't spoken and doesn't ring like an alarm.
- **No server push (DEV-125 deferred).** Alfred is the only client of the server, so every reminder starts on the phone. Push comes back when something else can add reminders.
- **Birthdays are worked out on the phone from People (approach A).** The server stores no birthday reminders.

## Goals

1. Reminders stored on the server, with voice tools to add, list, cancel and snooze them (DEV-122).
2. Reminders fire on time as notifications with the app closed, survive a restart, and Done and Snooze update the server (DEV-123).
3. Birthday heads-up (default 7 days ahead, with unbought gift ideas) and on-the-day notifications, a setting for the heads-up, and a voice tool for upcoming birthdays (DEV-124).

## Non-goals

- Server push and FCM (DEV-125).
- Spoken or alarm-style reminders.
- Location-based reminders.
- Reminders from the Claude app (no connector yet).
- Changing the existing alarm tool, which still sets clock-app alarms.

## Anti-goals

- A reminder that silently never fires (phone restarted, app killed, exact alarms refused).
- The same occurrence notified twice.
- A cancelled or done reminder that still fires.
- A birthday notification showing out-of-date details (old date, bought gifts).
- Battery drain from frequent background work.

## Approaches considered

| Approach | Trade-off | Outcome |
|---|---|---|
| **A. Phone schedules birthdays from its People cache** | Always current with edits, merges and deletes; no derived rows to keep in step. The server works out "upcoming birthdays" from the same data. | **Chosen by Dan.** |
| B. Server creates two repeating reminders per birthday | Closer to the ticket's wording, but every birthday edit, merge and delete must keep the copies right (M3's merge logic took five review rounds). | Not chosen. |
| Server push to schedule promptly | Nothing off the phone creates reminders yet; needs a Firebase project. | Deferred (DEV-125). |

## Time

- **Dan's zone is Europe/London, fixed** (my call). Both sides use it for wall-clock maths, not the device zone, so a trip abroad doesn't move reminders. The server adds `chrono-tz` and reads the zone from `ALFRED_TZ` (default `Europe/London`); the phone uses `ZoneId.of("Europe/London")`. `due_local` is the source of truth; `due_at` is always derived from it in that zone, so the two can't disagree.
- Reminder times are stored as a UTC instant (`due_at`) plus the local wall-clock time they were set for (`due_local`, a naive ISO date-time in Europe/London). The phone schedules by the UTC instant.
- **Repeats keep the wall-clock time.** "Every day at 9am" stays 9am across the clock change. A monthly reminder set for the 31st fires on the last day of shorter months and goes back to the 31st after; the day of month comes from `anchor_local` (the first occurrence), not from the last one.
- **Repeat rules:** `none`, `daily`, `weekly`, `monthly`, `yearly`. Nothing finer (no "every other Tuesday").
- **Voice times:** Claude turns "4pm" or "tomorrow morning" into a local ISO date-time, using the current time already in the system prompt. A time in the past is refused with a spoken error ("That time has already passed."), so Claude picks the next one.

## Server (`server/`)

### Table (new migration `0004`; same conventions as M2: UUIDv7 id, `rev`, `created_at`, `updated_at`, `deleted_at` tombstone)
- **`reminders`**
  - Fields: `text`; `anchor_local`; `due_local`; `due_at`; `repeat` (`none`/`daily`/`weekly`/`monthly`/`yearly`); `person_id` (nullable); `snoozed_until` (nullable UTC); `done_at` (nullable UTC).
  - The time it next fires is `snoozed_until` if set, else `due_at`.
  - Deleting a person sets their reminders' `person_id` to null (the reminder stays).

### Behaviour
- **Firing a repeating reminder advances it** (my call; otherwise an ignored daily reminder would stay overdue and never fire again). When the phone shows a repeating reminder, it moves `due_local`/`due_at` to the next occurrence strictly after now (missed occurrences are skipped, not fired) and pushes the row. The repeat maths therefore lives on the phone only; the server never computes occurrences and `list_reminders` shows `due_at` as stored.
- **Done** (from the phone): a one-off reminder gets `done_at`. For a repeating one Done just dismisses the notification, because the series already advanced when it fired. Done clears `snoozed_until`.
- **Snooze** sets `snoozed_until` (default 1 hour) and leaves the series alone. For a one-off reminder the fire time is `snoozed_until`; for a repeating one it is the earlier of `snoozed_until` and `due_at` (a fired one-off's `due_at` is already past, so the earlier-of rule would ignore its snooze); when a snoozed re-fire is shown, `snoozed_until` is cleared.
- **Editing** has no tool (my call): "move it to 5pm" is a cancel plus an add, which Claude can do in two calls.
- **Cancel** tombstones the reminder (for a repeating one, the whole series).

### MCP tools
Strict-schema rules from M2 apply. Replies are short spoken sentences with times in the local zone ("Tomorrow at 4pm").
- `add_reminder(text, when, repeat?, person?)`. `when` is a local ISO date-time. `person` matches like M3's people tools.
- `list_reminders(from?, to?)`. Local dates; defaults to today through 7 days ahead. Includes overdue reminders that aren't done, then upcoming ones in time order; a repeating reminder shows only its next occurrence.
- `cancel_reminder(reminder)`. Matches the reminder's text with `matching::find`; more than one hit is an error that lists them.
- `snooze_reminder(reminder, minutes?)`.
- `upcoming_birthdays(days?)`. Default 30 days. Each person: name, date, age they're turning if the year is known, how many days away, and unbought gift ideas.
- **Strict-tool budget.** These five take the total to 22 tools with parameters, over Claude's 20 strict tools. Change `ClaudeMapping.strictToolNames` to drop strict from read-only tools first (names starting `list_`, `recall_`, `find_`, `upcoming_`), then by most optional parameters, so tools that write, such as `add_reminder`, stay strict (my call). Keep the new tools' optional parameters to those listed, and update the limit-guard test and the tool-list fixture.

### Sync
- `GET /api/sync` adds `reminders`; `POST` accepts `reminders?`. M2's rules apply: arrival order, a tombstone wins, replay is idempotent, a 2xx confirms every row. Against an older server, unsent reminders stay dirty (M3 pattern).

## Android (`android/`)

### Cache and sync
- Room v3 migration adds `ReminderEntity` (server columns plus `dirty`, `localVersion`) and a local-only `reminder_notified` table (`key`, `fired_at`) that records which occurrences were already shown. It is never synced. Keys: `r:<reminderId>:<fireAtEpochMillis>` for reminders and `b:<personId>:<yyyy-mm-dd>:<headsup|day>` for birthdays. A local birthday snooze is stored in a small local `birthday_snooze` table (key, until) and its re-fire is allowed once. Dismissing a birthday notification does nothing else; the on-the-day one still comes.
- **Sync promptly after a reminder tool.** `McpToolSource` already records list-tool use for `ListSyncTrigger`; extend it so `add_reminder`, `cancel_reminder` and `snooze_reminder` request a sync as soon as their result returns during a conversation, the phone syncs straight away (not only when the overlay closes), so a reminder for "in two minutes" gets scheduled.
- **Periodic sync** with WorkManager every 30 minutes, needing a network connection. It replaces nothing; the existing triggers stay.

### Scheduling
- One `ReminderScheduler` handles both kinds. It reschedules everything whenever the reminder or people cache changes, after a sync, on boot (`BOOT_COMPLETED`), after an app update (`MY_PACKAGE_REPLACED`), and when the time or zone changes (`TIME_SET`, `TIMEZONE_CHANGED`).
- Each live, not-done reminder gets one alarm at its next fire time with `AlarmManager.setExactAndAllowWhileIdle`. PendingIntents use a stable request code per reminder or birthday occurrence, so rescheduling replaces the alarm and a cancelled one is removed.
- **Exact alarms.** The app isn't on the Play Store, so it declares `USE_EXACT_ALARM` (granted at install) as well as `SCHEDULE_EXACT_ALARM`. If `canScheduleExactAlarms()` is still false, it falls back to `setAndAllowWhileIdle` and the setup checklist shows a warning.
- **Missed reminders.** If a fire time passed while the phone was off or the alarm was lost, the scheduler shows it straight away on the next reschedule, once. `reminder_notified` stops repeats. A missed birthday notification is shown only on the same day.
- **Notification permission** (Android 13+) is asked for the first time Dan opens the app after updating, and the setup checklist shows it if refused.

### Notifications
- Channels: **Reminders** (high importance, heads-up) and **Birthdays** (default importance).
- **Reminder:** title is the reminder text; body is the time, plus the person if linked. Actions: **Done** and **Snooze 1 hour**. Tapping opens the Reminders screen.
- **Birthday heads-up:** "Kate's birthday is on Saturday 14 March (turning 40)", with up to three unbought gift ideas in the expanded text. On the day: "It's Kate's birthday today." Actions: **Snooze 1 hour** (local only, nothing synced) and dismiss.
- Done and Snooze run in a `BroadcastReceiver`. They update Room (dirty), reschedule, cancel the notification and request a sync. They work offline; the change syncs later.
- Birthday times: **9:00 local** for both (my call). The heads-up is skipped if its date has passed but the birthday hasn't.
- **29 February** birthdays are marked on 28 February in non-leap years, on both the phone and in `upcoming_birthdays`.

### Reminders screen (my call)
- A fourth bottom-bar tab, **Reminders**: overdue then upcoming, each row with text, time ("Tomorrow 16:00"), and repeat. Tap Done; swipe to cancel. No add or edit form; reminders are added by voice.

### Settings
- **Birthday heads-up:** days ahead, 0 (off) to 30, default 7. Stored in DataStore with the other settings.

## Testing

- **Server:** reminder store and sync rules (create, snooze, cancel, tombstone wins, replay); tool replies; past-time refusal; `list_reminders` ordering and overdue; `upcoming_birthdays` including 29 February, year rollover and age.
- **Android unit:** next-occurrence maths (daily across both clock changes, monthly on the 31st, yearly, 29 February); birthday occurrence and heads-up skipping; scheduler decisions (what to schedule, what's missed, nothing shown twice); Room migration 2→3; strict-tool guard with the new fixture.
- **Device checklist** (in `android/README.md`): reminder fires with the app closed and phone locked; Done and Snooze from the notification reach the server; a reminder survives a restart; a birthday heads-up shows gift ideas; "whose birthday is coming up?" and "what reminders have I got this week?" answer by voice.

## Order of work

1. Server: migration, store, sync, reminder tools.
2. Server: `upcoming_birthdays`.
3. Android: Room v3, sync, prompt sync after reminder tools, periodic sync.
4. Android: occurrence maths, scheduler, alarms, boot and time receivers, notification permission.
5. Android: notifications with Done and Snooze.
6. Android: birthdays and the heads-up setting.
7. Android: Reminders screen, setup checklist, README checklist.

## Left to the builder

- Exact Kotlin and Rust type and file names, following the M2/M3 layout.
- How the stable request codes are derived.
- Wording of spoken replies, within the style above.
- Layout of the Reminders screen and the setting control.
