mod common;

use alfred_server::reminders::{self, NewReminder};
use alfred_server::time::parse_local;
use chrono_tz::Europe::London;
use common::Client;
use serde_json::json;

/// Wednesday 2 December 2026, 10:00 London (GMT).
fn now() -> i64 {
    at("2026-12-02T10:00")
}

fn at(local: &str) -> i64 {
    parse_local(local, London).unwrap().1
}

async fn client() -> Client {
    Client::connect_at(now()).await
}

/// Puts a reminder straight in the store, as if it were added at `added_at`.
async fn seed(c: &Client, text: &str, when: &str, repeat: &str, added_at: &str) {
    reminders::add_reminder(
        &c.pool,
        London,
        NewReminder {
            text: text.into(),
            when_local: when.into(),
            repeat: repeat.into(),
            person_id: None,
        },
        at(added_at),
    )
    .await
    .unwrap();
}

#[tokio::test]
async fn add_reminder_reply_today_at_4pm() {
    let mut c = client().await;
    assert_eq!(
        c.ok(
            "add_reminder",
            json!({"text": "call the garage", "when": "2026-12-02T16:00"})
        )
        .await,
        "I'll remind you to call the garage today at 4pm."
    );
    assert_eq!(
        c.ok(
            "add_reminder",
            json!({"text": "ring Kate", "when": "2026-12-03T09:30", "repeat": "none"})
        )
        .await,
        "I'll remind you to ring Kate tomorrow at 9:30am."
    );
}

#[tokio::test]
async fn add_reminder_past_is_error() {
    let mut c = client().await;
    let (text, err) = c
        .call(
            "add_reminder",
            json!({"text": "too late", "when": "2026-12-02T09:00"}),
        )
        .await;
    assert!(err);
    assert_eq!(text, "That time has already passed.");
    let (text, err) = c
        .call("add_reminder", json!({"text": "x", "when": "tomorrow"}))
        .await;
    assert!(err);
    assert_eq!(text, "Time must look like 2026-12-02T16:00.");
    let (text, err) = c
        .call(
            "add_reminder",
            json!({"text": "x", "when": "2026-12-05T09:00", "repeat": "hourly"}),
        )
        .await;
    assert!(err);
    assert_eq!(
        text,
        "Repeat must be one of none, daily, weekly, monthly or yearly."
    );
    let (text, err) = c
        .call(
            "add_reminder",
            json!({"text": "  ", "when": "2026-12-05T09:00"}),
        )
        .await;
    assert!(err);
    assert_eq!(text, "What should I remind you about?");
}

#[tokio::test]
async fn add_reminder_with_person_links_it() {
    let mut c = client().await;
    c.ok(
        "add_person",
        json!({"name": "Kate", "relationship": "sister"}),
    )
    .await;
    c.ok(
        "add_reminder",
        json!({"text": "send flowers", "when": "2026-12-05T09:00", "person": "my sister"}),
    )
    .await;
    let kate = alfred_server::people::live_people(&c.pool).await.unwrap();
    let live = reminders::live_reminders(&c.pool).await.unwrap();
    assert_eq!(live.len(), 1);
    assert_eq!(live[0].person_id.as_deref(), Some(kate[0].id.as_str()));

    let (text, err) = c
        .call(
            "add_reminder",
            json!({"text": "x", "when": "2026-12-05T09:00", "person": "Nobody"}),
        )
        .await;
    assert!(err);
    assert_eq!(text, "I don't know anyone called Nobody.");
    assert_eq!(reminders::live_reminders(&c.pool).await.unwrap().len(), 1);
}

#[tokio::test]
async fn add_reminder_monthly_reply() {
    let mut c = client().await;
    let add = |repeat: &'static str, when: &'static str| json!({"text": "call the garage", "when": when, "repeat": repeat});
    assert_eq!(
        c.ok("add_reminder", add("monthly", "2026-12-31T09:00"))
            .await,
        "I'll remind you to call the garage every month on the 31st at 9am."
    );
    assert_eq!(
        c.ok("add_reminder", add("daily", "2026-12-03T09:00")).await,
        "I'll remind you to call the garage every day at 9am."
    );
    assert_eq!(
        c.ok("add_reminder", add("weekly", "2026-12-07T09:00"))
            .await,
        "I'll remind you to call the garage every week on Monday at 9am."
    );
    assert_eq!(
        c.ok("add_reminder", add("yearly", "2027-03-14T09:00"))
            .await,
        "I'll remind you to call the garage every year on 14 March at 9am."
    );
    assert_eq!(
        c.ok("add_reminder", add("monthly", "2026-12-02T15:30"))
            .await,
        "I'll remind you to call the garage every month on the 2nd at 3:30pm."
    );
    assert_eq!(
        c.ok("add_reminder", add("monthly", "2026-12-23T09:00"))
            .await,
        "I'll remind you to call the garage every month on the 23rd at 9am."
    );
    assert_eq!(
        c.ok("add_reminder", add("monthly", "2026-12-11T09:00"))
            .await,
        "I'll remind you to call the garage every month on the 11th at 9am."
    );
}

#[tokio::test]
async fn list_reminders_overdue_first_then_upcoming() {
    let mut c = client().await;
    seed(
        &c,
        "call the garage",
        "2026-12-01T16:00",
        "none",
        "2026-11-30T09:00",
    )
    .await;
    seed(
        &c,
        "ring Kate",
        "2026-12-03T09:30",
        "none",
        "2026-11-30T09:00",
    )
    .await;
    seed(
        &c,
        "buy milk",
        "2026-12-02T16:00",
        "none",
        "2026-11-30T09:00",
    )
    .await;
    seed(
        &c,
        "book dentist",
        "2026-12-20T09:00",
        "none",
        "2026-11-30T09:00",
    )
    .await;
    assert_eq!(
        c.ok("list_reminders", json!({})).await,
        "Overdue: call the garage, yesterday at 4pm. \
         buy milk, today at 4pm. ring Kate, tomorrow at 9:30am."
    );
    // An explicit window reaches the far one; overdue still comes first.
    assert_eq!(
        c.ok(
            "list_reminders",
            json!({"from": "2026-12-10", "to": "2026-12-20"})
        )
        .await,
        "Overdue: call the garage, yesterday at 4pm. \
         book dentist, Sunday 20 December at 9am."
    );
}

#[tokio::test]
async fn list_reminders_empty_reply() {
    let mut c = client().await;
    assert_eq!(
        c.ok("list_reminders", json!({})).await,
        "You've no reminders between those dates."
    );
    seed(
        &c,
        "book dentist",
        "2026-12-20T09:00",
        "none",
        "2026-11-30T09:00",
    )
    .await;
    assert_eq!(
        c.ok("list_reminders", json!({})).await,
        "You've no reminders between those dates."
    );
    let (text, err) = c.call("list_reminders", json!({"from": "soon"})).await;
    assert!(err);
    assert_eq!(text, "Dates must look like 2026-12-05.");
}

#[tokio::test]
async fn cancel_ambiguous_lists_both() {
    let mut c = client().await;
    seed(
        &c,
        "call the garage",
        "2026-12-03T09:00",
        "none",
        "2026-11-30T09:00",
    )
    .await;
    seed(
        &c,
        "call mum",
        "2026-12-04T09:00",
        "none",
        "2026-11-30T09:00",
    )
    .await;
    let (text, err) = c.call("cancel_reminder", json!({"reminder": "call"})).await;
    assert!(err);
    assert_eq!(text, "Which one: call the garage, or call mum?");
    assert_eq!(reminders::live_reminders(&c.pool).await.unwrap().len(), 2);
    assert_eq!(
        c.ok("cancel_reminder", json!({"reminder": "garage"})).await,
        "Cancelled: call the garage."
    );
    let live = reminders::live_reminders(&c.pool).await.unwrap();
    assert_eq!(live.len(), 1);
    assert_eq!(live[0].text, "call mum");
}

#[tokio::test]
async fn cancel_unknown_reply() {
    let mut c = client().await;
    let (text, err) = c
        .call("cancel_reminder", json!({"reminder": "dentist"}))
        .await;
    assert!(err);
    assert_eq!(text, "I couldn't find a reminder like that.");
}

#[tokio::test]
async fn snooze_default_60_counts_from_a_future_one_off_fire_time() {
    let mut c = client().await;
    seed(
        &c,
        "call the garage",
        "2026-12-02T16:00",
        "none",
        "2026-11-30T09:00",
    )
    .await;
    // Due at 4pm, snoozed at 10am: an hour after it would have gone off.
    assert_eq!(
        c.ok("snooze_reminder", json!({"reminder": "garage"})).await,
        "Snoozed until 5pm."
    );
    let live = reminders::live_reminders(&c.pool).await.unwrap();
    assert_eq!(live[0].snoozed_until, Some(at("2026-12-02T17:00")));
    // Snoozed again: from the snoozed fire time.
    assert_eq!(
        c.ok(
            "snooze_reminder",
            json!({"reminder": "garage", "minutes": 420})
        )
        .await,
        "Snoozed until tomorrow at 12am."
    );
    let (text, err) = c
        .call(
            "snooze_reminder",
            json!({"reminder": "garage", "minutes": 0}),
        )
        .await;
    assert!(err);
    assert_eq!(text, "Snooze for at least a minute.");
}

#[tokio::test]
async fn snoozing_a_repeating_reminder_counts_from_now() {
    let mut c = client().await;
    seed(
        &c,
        "take pills",
        "2026-12-02T16:00",
        "daily",
        "2026-11-30T09:00",
    )
    .await;
    assert_eq!(
        c.ok("snooze_reminder", json!({"reminder": "pills"})).await,
        "Snoozed until 11am."
    );
    let live = reminders::live_reminders(&c.pool).await.unwrap();
    assert_eq!(live[0].snoozed_until, Some(at("2026-12-02T11:00")));
}

#[tokio::test]
async fn snoozing_a_repeating_reminder_past_its_next_time_changes_nothing() {
    let mut c = client().await;
    seed(
        &c,
        "take pills",
        "2026-12-03T09:00",
        "daily",
        "2026-11-30T09:00",
    )
    .await;
    assert_eq!(
        c.ok(
            "snooze_reminder",
            json!({"reminder": "pills", "minutes": 1440})
        )
        .await,
        "It already comes up tomorrow at 9am."
    );
    let live = reminders::live_reminders(&c.pool).await.unwrap();
    assert_eq!(live[0].snoozed_until, None);
    // Exactly at the next time also changes nothing.
    assert_eq!(
        c.ok(
            "snooze_reminder",
            json!({"reminder": "pills", "minutes": 1380})
        )
        .await,
        "It already comes up tomorrow at 9am."
    );
    let live = reminders::live_reminders(&c.pool).await.unwrap();
    assert_eq!(live[0].snoozed_until, None);
}

#[tokio::test]
async fn upcoming_birthdays_turning_and_gifts() {
    let mut c = client().await;
    c.ok(
        "add_person",
        json!({"name": "Kate", "birthday": "1987-12-11"}),
    )
    .await;
    c.ok("add_gift_idea", json!({"person": "Kate", "idea": "book"}))
        .await;
    c.ok("add_gift_idea", json!({"person": "Kate", "idea": "scarf"}))
        .await;
    c.ok("add_person", json!({"name": "Sam", "birthday": "12-03"}))
        .await;
    c.ok(
        "add_person",
        json!({"name": "Bo", "birthday": "2000-12-02"}),
    )
    .await;
    c.ok("add_person", json!({"name": "Pat", "birthday": "03-14"}))
        .await;
    c.ok("add_person", json!({"name": "Jo"})).await;
    assert_eq!(
        c.ok("upcoming_birthdays", json!({})).await,
        "Bo, Wednesday 2 December, today, turning 26. \
         Sam, Thursday 3 December, tomorrow. \
         Kate, Friday 11 December, in 9 days, turning 39. Gift ideas: book, scarf."
    );
    assert_eq!(
        c.ok("upcoming_birthdays", json!({"days": 3})).await,
        "Bo, Wednesday 2 December, today, turning 26. \
         Sam, Thursday 3 December, tomorrow."
    );
}

#[tokio::test]
async fn upcoming_birthdays_skips_bought_and_caps_three() {
    let mut c = client().await;
    c.ok("add_person", json!({"name": "Kate", "birthday": "12-11"}))
        .await;
    for idea in ["book", "scarf", "mug", "plant", "socks"] {
        c.ok("add_gift_idea", json!({"person": "Kate", "idea": idea}))
            .await;
    }
    c.ok(
        "mark_gift_bought",
        json!({"person": "Kate", "idea": "scarf"}),
    )
    .await;
    assert_eq!(
        c.ok("upcoming_birthdays", json!({})).await,
        "Kate, Friday 11 December, in 9 days. Gift ideas: book, mug, plant."
    );
}

#[tokio::test]
async fn upcoming_birthdays_empty() {
    let mut c = client().await;
    assert_eq!(
        c.ok("upcoming_birthdays", json!({})).await,
        "No birthdays in the next 30 days."
    );
    c.ok("add_person", json!({"name": "Pat", "birthday": "03-14"}))
        .await;
    assert_eq!(
        c.ok("upcoming_birthdays", json!({"days": 7})).await,
        "No birthdays in the next 7 days."
    );
}

#[tokio::test]
async fn upcoming_birthdays_rolls_over_the_year() {
    let mut c = Client::connect_at(at("2026-12-28T10:00")).await;
    c.ok(
        "add_person",
        json!({"name": "Kit", "birthday": "1990-01-03"}),
    )
    .await;
    assert_eq!(
        c.ok("upcoming_birthdays", json!({})).await,
        "Kit, Sunday 3 January, in 6 days, turning 37."
    );
}

#[tokio::test]
async fn tools_list_contains_five_new_tools_with_strict_safe_schemas() {
    let mut c = client().await;
    let reply = c.rpc("tools/list", json!({})).await;
    let tools = reply["result"]["tools"].as_array().unwrap();
    for name in [
        "add_reminder",
        "list_reminders",
        "cancel_reminder",
        "snooze_reminder",
        "upcoming_birthdays",
    ] {
        let tool = tools
            .iter()
            .find(|t| t["name"] == name)
            .unwrap_or_else(|| panic!("{name} missing"));
        let schema = tool["inputSchema"].to_string();
        for bad in ["minimum", "maximum", "multipleOf", "minLength", "maxLength"] {
            assert!(!schema.contains(bad), "{name} has {bad}: {schema}");
        }
        let required: Vec<&str> = tool["inputSchema"]["required"]
            .as_array()
            .map(|r| r.iter().map(|v| v.as_str().unwrap()).collect())
            .unwrap_or_default();
        for optional in ["repeat", "person", "from", "to", "minutes", "days"] {
            assert!(!required.contains(&optional), "{name} requires {optional}");
        }
    }
    let add = tools.iter().find(|t| t["name"] == "add_reminder").unwrap();
    let when = add["inputSchema"]["properties"]["when"]["description"]
        .as_str()
        .unwrap();
    assert_eq!(
        when,
        "Local date and time in Europe/London as YYYY-MM-DDTHH:MM, e.g. 2027-01-05T16:00"
    );
}

#[tokio::test]
async fn snoozing_an_overdue_one_off_moves_it_to_the_snooze_time() {
    let mut c = client().await;
    seed(
        &c,
        "call the garage",
        "2026-12-01T16:00",
        "none",
        "2026-11-30T09:00",
    )
    .await;
    assert_eq!(
        c.ok("list_reminders", json!({})).await,
        "Overdue: call the garage, yesterday at 4pm."
    );
    assert_eq!(
        c.ok("snooze_reminder", json!({"reminder": "garage"})).await,
        "Snoozed until 11am."
    );
    assert_eq!(
        c.ok("list_reminders", json!({})).await,
        "call the garage, today at 11am."
    );
}
