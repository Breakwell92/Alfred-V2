use chrono::{Datelike, Duration, NaiveDate, NaiveDateTime, Timelike};
use rmcp::handler::server::wrapper::Parameters;
use rmcp::{schemars, tool, tool_router};
use serde::Deserialize;

use super::lists::internal;
use super::{Alfred, Reply};
use crate::birthdays::next_birthday;
use crate::matching::{Match, find};
use crate::people::{self, Person};
use crate::reminders::{self, NewReminder, REPEATS, Reminder, fire_at};
use crate::time::{local_date, parse_local, spoken_time, spoken_when};

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct AddReminderArgs {
    /// What to be reminded of, e.g. "call the garage".
    pub text: String,
    /// Local date and time in Europe/London as YYYY-MM-DDTHH:MM, e.g. 2027-01-05T16:00
    pub when: String,
    /// How often it repeats: none, daily, weekly, monthly or yearly. Defaults to none.
    #[serde(default)]
    pub repeat: Option<String>,
    /// Who the reminder is about: a name, nickname, or "my sister".
    #[serde(default)]
    pub person: Option<String>,
}

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct ListRemindersArgs {
    /// First day to show, as YYYY-MM-DD. Defaults to today.
    #[serde(default)]
    pub from: Option<String>,
    /// Last day to show, as YYYY-MM-DD. Defaults to a week from today.
    #[serde(default)]
    pub to: Option<String>,
}

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct ReminderArgs {
    /// Which reminder, by its text. Near matches are fine.
    pub reminder: String,
}

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct SnoozeArgs {
    /// Which reminder, by its text. Near matches are fine.
    pub reminder: String,
    /// How many minutes to snooze for. Defaults to 60.
    #[serde(default)]
    pub minutes: Option<i64>,
}

#[derive(Debug, Deserialize, schemars::JsonSchema)]
pub struct UpcomingBirthdaysArgs {
    /// How many days ahead to look. Defaults to 30.
    #[serde(default)]
    pub days: Option<i64>,
}

const DEFAULT_SNOOZE_MINUTES: i64 = 60;
const DEFAULT_BIRTHDAY_DAYS: i64 = 30;
const MAX_GIFT_IDEAS: usize = 3;

/// 1st, 2nd, 3rd, 4th, 11th, 21st.
fn ordinal(n: u32) -> String {
    let suffix = match (n % 10, n % 100) {
        (_, 11..=13) => "th",
        (1, _) => "st",
        (2, _) => "nd",
        (3, _) => "rd",
        _ => "th",
    };
    format!("{n}{suffix}")
}

fn parse_date(s: &str) -> Result<NaiveDate, String> {
    NaiveDate::parse_from_str(s.trim(), "%Y-%m-%d")
        .map_err(|_| "Dates must look like 2026-12-05.".to_string())
}

/// The part of a repeating reminder's reply after the text, from its first occurrence:
/// "every week on Monday at 9am".
fn repeat_phrase(r: &Reminder) -> Option<String> {
    let anchor = NaiveDateTime::parse_from_str(&r.anchor_local, "%Y-%m-%dT%H:%M").ok()?;
    let time = spoken_time(anchor.hour(), anchor.minute());
    let date = anchor.date();
    Some(match r.repeat.as_str() {
        "daily" => format!("every day at {time}"),
        "weekly" => format!("every week on {} at {time}", date.format("%A")),
        "monthly" => format!("every month on the {} at {time}", ordinal(date.day())),
        "yearly" => format!("every year on {} at {time}", date.format("%-d %B")),
        _ => return None,
    })
}

impl Alfred {
    fn now_ms(&self) -> i64 {
        (self.now)()
    }

    /// Resolves a live (not cancelled, not done) reminder by its text.
    async fn resolve_reminder(&self, query: &str) -> Result<Reminder, String> {
        let live = reminders::live_reminders(&self.pool)
            .await
            .map_err(internal)?;
        match find(query, &live, |r| &r.text) {
            Match::One(r) => Ok(r.clone()),
            Match::Ambiguous(hits) => Err(self.which_one(&hits)),
            Match::None => Err("I couldn't find a reminder like that.".to_string()),
        }
    }

    /// "Which one: A, or B?" / "A, B, or C?". Identical texts get their time added.
    fn which_one(&self, hits: &[&Reminder]) -> String {
        let distinct = hits
            .iter()
            .all(|a| hits.iter().filter(|b| b.text == a.text).count() == 1);
        let now = self.now_ms();
        let names: Vec<String> = hits
            .iter()
            .map(|r| {
                if distinct {
                    r.text.clone()
                } else {
                    format!("{}, {}", r.text, spoken_when(fire_at(r), now, self.tz))
                }
            })
            .collect();
        let (last, rest) = names.split_last().expect("ambiguous has hits");
        if rest.len() == 1 {
            format!("Which one: {}, or {last}?", rest[0])
        } else {
            format!("Which one: {}, or {last}?", rest.join(", "))
        }
    }
}

#[tool_router(router = reminders_router, vis = "pub(super)")]
impl Alfred {
    #[tool(
        description = "Set a reminder for a specific time, optionally repeating (daily, weekly, monthly or yearly) and optionally about a person. Convert spoken times like \"tomorrow at 4pm\" to a local date and time first."
    )]
    async fn add_reminder(&self, Parameters(args): Parameters<AddReminderArgs>) -> Reply {
        let text = args.text.trim();
        if text.is_empty() {
            return Err("What should I remind you about?".to_string());
        }
        let repeat = args
            .repeat
            .as_deref()
            .map(|r| r.trim().to_lowercase())
            .filter(|r| !r.is_empty())
            .unwrap_or_else(|| "none".to_string());
        if !REPEATS.contains(&repeat.as_str()) {
            return Err(
                "Repeat must be one of none, daily, weekly, monthly or yearly.".to_string(),
            );
        }
        let now = self.now_ms();
        let (_, due_at) = parse_local(&args.when, self.tz).map_err(|e| e.to_string())?;
        if due_at <= now {
            return Err("That time has already passed.".to_string());
        }
        let person_id = match args
            .person
            .as_deref()
            .map(str::trim)
            .filter(|p| !p.is_empty())
        {
            Some(p) => Some(self.resolve_person(p).await?.id),
            None => None,
        };
        let new = NewReminder {
            text: text.to_string(),
            when_local: args.when,
            repeat,
            person_id,
        };
        let r = reminders::add_reminder(&self.pool, self.tz, new, now)
            .await
            .map_err(internal)?;
        let when = repeat_phrase(&r).unwrap_or_else(|| spoken_when(r.due_at, now, self.tz));
        Ok(format!("I'll remind you to {} {when}.", r.text))
    }

    #[tool(
        description = "List reminders. Overdue ones come first, then those falling between from and to (local dates, YYYY-MM-DD); the default is today through a week from today."
    )]
    async fn list_reminders(&self, Parameters(args): Parameters<ListRemindersArgs>) -> Reply {
        let now = self.now_ms();
        let today = local_date(now, self.tz);
        let from = match args
            .from
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
        {
            Some(s) => parse_date(s)?,
            None => today,
        };
        let to = match args.to.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
            Some(s) => parse_date(s)?,
            None => today + Duration::days(7),
        };
        if to < from {
            return Err("The end date is before the start date.".to_string());
        }
        let midnight = |d: NaiveDate| {
            parse_local(&format!("{d}T00:00"), self.tz)
                .map(|(_, ms)| ms)
                .map_err(internal)
        };
        let start = midnight(from)?;
        let end = midnight(to + Duration::days(1))?;
        let live = reminders::live_reminders(&self.pool)
            .await
            .map_err(internal)?;
        let line = |r: &Reminder, prefix: &str| {
            format!(
                "{prefix}{}, {}.",
                r.text,
                spoken_when(fire_at(r), now, self.tz)
            )
        };
        let overdue = live.iter().filter(|r| fire_at(r) < now);
        let upcoming = live
            .iter()
            .filter(|r| fire_at(r) >= now && fire_at(r) >= start && fire_at(r) < end);
        let lines: Vec<String> = overdue
            .map(|r| line(r, "Overdue: "))
            .chain(upcoming.map(|r| line(r, "")))
            .collect();
        if lines.is_empty() {
            return Ok("You've no reminders between those dates.".to_string());
        }
        Ok(lines.join(" "))
    }

    #[tool(
        description = "Cancel a reminder, found by its text. A repeating reminder is cancelled for good, not just once."
    )]
    async fn cancel_reminder(&self, Parameters(args): Parameters<ReminderArgs>) -> Reply {
        let r = self.resolve_reminder(&args.reminder).await?;
        reminders::cancel(&self.pool, &r.id)
            .await
            .map_err(internal)?;
        Ok(format!("Cancelled: {}.", r.text))
    }

    #[tool(
        description = "Snooze a reminder, found by its text, for a number of minutes (default 60). A one-off reminder not yet due is put off from its own time; anything else from now."
    )]
    async fn snooze_reminder(&self, Parameters(args): Parameters<SnoozeArgs>) -> Reply {
        let minutes = args.minutes.unwrap_or(DEFAULT_SNOOZE_MINUTES);
        if minutes < 1 {
            return Err("Snooze for at least a minute.".to_string());
        }
        let now = self.now_ms();
        let r = self.resolve_reminder(&args.reminder).await?;
        // A one-off not yet due is put off from when it would go off; anything else from now.
        let from = if r.repeat == "none" {
            fire_at(&r).max(now)
        } else {
            now
        };
        let until = minutes
            .checked_mul(60_000)
            .and_then(|ms| from.checked_add(ms))
            .ok_or("That's too long to snooze.")?;
        if r.repeat != "none" && until >= r.due_at {
            // A repeating reminder fires at the earlier of its snooze and its next time, so
            // this snooze would never take effect.
            return Ok(format!(
                "It already comes up {}.",
                spoken_when(r.due_at, now, self.tz)
            ));
        }
        reminders::snooze(&self.pool, &r.id, until)
            .await
            .map_err(internal)?;
        let when = spoken_when(until, now, self.tz);
        let when = when.strip_prefix("today at ").unwrap_or(&when);
        Ok(format!("Snoozed until {when}."))
    }

    #[tool(
        description = "List birthdays coming up in the next number of days (default 30), with how far away they are, the age they turn when the year is known, and up to three unbought gift ideas."
    )]
    async fn upcoming_birthdays(
        &self,
        Parameters(args): Parameters<UpcomingBirthdaysArgs>,
    ) -> Reply {
        let days = args.days.unwrap_or(DEFAULT_BIRTHDAY_DAYS);
        if days < 0 {
            return Err("Days must be zero or more.".to_string());
        }
        let today = local_date(self.now_ms(), self.tz);
        let mut due: Vec<(NaiveDate, Person)> = self
            .all_people()
            .await?
            .into_iter()
            .filter_map(|p| {
                let next = next_birthday(
                    u32::try_from(p.birthday_month?).ok()?,
                    u32::try_from(p.birthday_day?).ok()?,
                    today,
                );
                ((next - today).num_days() <= days).then_some((next, p))
            })
            .collect();
        due.sort_by(|a, b| (a.0, &a.1.name).cmp(&(b.0, &b.1.name)));
        if due.is_empty() {
            return Ok(match days {
                0 => "No birthdays today.".to_string(),
                1 => "No birthdays in the next day.".to_string(),
                n => format!("No birthdays in the next {n} days."),
            });
        }
        let mut lines = Vec::new();
        for (date, p) in due {
            let away = match (date - today).num_days() {
                0 => "today".to_string(),
                1 => "tomorrow".to_string(),
                n => format!("in {n} days"),
            };
            let mut s = format!("{}, {}, {away}", p.name, date.format("%A %-d %B"));
            if let Some(year) = p.birthday_year {
                s.push_str(&format!(", turning {}", i64::from(date.year()) - year));
            }
            s.push('.');
            let gifts: Vec<String> = people::gift_ideas(&self.pool, &p.id, false)
                .await
                .map_err(internal)?
                .into_iter()
                .take(MAX_GIFT_IDEAS)
                .map(|g| g.idea)
                .collect();
            if !gifts.is_empty() {
                s.push_str(&format!(" Gift ideas: {}.", gifts.join(", ")));
            }
            lines.push(s);
        }
        Ok(lines.join(" "))
    }
}
