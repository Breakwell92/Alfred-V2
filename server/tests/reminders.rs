use alfred_server::open_memory_db;
use alfred_server::people::{self, NewPerson};
use alfred_server::reminders::{self, NewReminder};
use chrono_tz::Europe::London;

const NOW: i64 = 1_800_000_000_000; // 2027-01-15 08:00 UTC

fn new(text: &str, when: &str, repeat: &str, person: Option<&str>) -> NewReminder {
    NewReminder {
        text: text.into(),
        when_local: when.into(),
        repeat: repeat.into(),
        person_id: person.map(str::to_string),
    }
}

#[tokio::test]
async fn add_then_live_lists_it() {
    let pool = open_memory_db().await.unwrap();
    let r = reminders::add_reminder(
        &pool,
        London,
        new("call garage", "2027-01-16T16:00", "none", None),
        NOW,
    )
    .await
    .unwrap();
    assert_eq!(r.anchor_local, "2027-01-16T16:00");
    assert_eq!(r.due_local, "2027-01-16T16:00");
    assert_eq!(r.due_at, 1_800_000_000_000 + 32 * 3_600_000);
    assert!(r.rev > 0 && r.done_at.is_none() && r.deleted_at.is_none());
    let live = reminders::live_reminders(&pool).await.unwrap();
    assert_eq!(live, vec![r]);
}

#[tokio::test]
async fn past_time_refused() {
    let pool = open_memory_db().await.unwrap();
    let e = reminders::add_reminder(
        &pool,
        London,
        new("x", "2027-01-15T07:00", "none", None),
        NOW,
    )
    .await
    .unwrap_err();
    assert_eq!(e.to_string(), "That time has already passed.");
    assert!(reminders::live_reminders(&pool).await.unwrap().is_empty());
}

#[tokio::test]
async fn bad_repeat_refused() {
    let pool = open_memory_db().await.unwrap();
    let e = reminders::add_reminder(
        &pool,
        London,
        new("x", "2027-01-16T09:00", "hourly", None),
        NOW,
    )
    .await
    .unwrap_err();
    assert_eq!(
        e.to_string(),
        "Repeat must be one of none, daily, weekly, monthly or yearly."
    );
    for ok in ["none", "daily", "weekly", "monthly", "yearly"] {
        reminders::add_reminder(&pool, London, new("x", "2027-01-16T09:00", ok, None), NOW)
            .await
            .unwrap();
    }
}

#[tokio::test]
async fn snooze_sets_until_and_repeating_fire_at_is_min() {
    let pool = open_memory_db().await.unwrap();
    let r = reminders::add_reminder(
        &pool,
        London,
        new("x", "2027-01-16T09:00", "daily", None),
        NOW,
    )
    .await
    .unwrap();
    assert_eq!(reminders::fire_at(&r), r.due_at);
    let s = reminders::snooze(&pool, &r.id, r.due_at + 3_600_000)
        .await
        .unwrap();
    assert_eq!(s.snoozed_until, Some(r.due_at + 3_600_000));
    assert!(s.rev > r.rev);
    assert_eq!(reminders::fire_at(&s), r.due_at); // series due earlier than snooze
    let s = reminders::snooze(&pool, &r.id, r.due_at - 1000)
        .await
        .unwrap();
    assert_eq!(reminders::fire_at(&s), r.due_at - 1000);
    assert!(reminders::snooze(&pool, "nope", 1).await.is_err());
}

#[tokio::test]
async fn one_off_fire_at_is_the_snooze_time_even_when_overdue() {
    let pool = open_memory_db().await.unwrap();
    let r = reminders::add_reminder(
        &pool,
        London,
        new("x", "2027-01-16T09:00", "none", None),
        NOW,
    )
    .await
    .unwrap();
    assert_eq!(reminders::fire_at(&r), r.due_at);
    // Snoozed from after it was due: fires at the snooze time, not the past due time.
    let later = r.due_at + 3_600_000;
    let s = reminders::snooze(&pool, &r.id, later).await.unwrap();
    assert_eq!(reminders::fire_at(&s), later);
    // And an earlier one-off with no snooze sorts after it by snooze time.
    let other = reminders::add_reminder(
        &pool,
        London,
        new("y", "2027-01-16T09:30", "none", None),
        NOW,
    )
    .await
    .unwrap();
    let live = reminders::live_reminders(&pool).await.unwrap();
    assert_eq!(live[0].id, other.id); // 09:30 fires before the snoozed 10:00
    assert_eq!(live[1].id, r.id);
}

#[tokio::test]
async fn cancel_tombstones_with_new_rev() {
    let pool = open_memory_db().await.unwrap();
    let r = reminders::add_reminder(
        &pool,
        London,
        new("x", "2027-01-16T09:00", "none", None),
        NOW,
    )
    .await
    .unwrap();
    reminders::cancel(&pool, &r.id).await.unwrap();
    assert!(reminders::live_reminders(&pool).await.unwrap().is_empty());
    let row = reminders::get_reminder(&pool, &r.id)
        .await
        .unwrap()
        .unwrap();
    assert!(row.deleted_at.is_some());
    assert!(row.rev > r.rev);
    assert!(reminders::cancel(&pool, &r.id).await.is_err());
}

#[tokio::test]
async fn deleting_person_nulls_reminder_person_id() {
    let pool = open_memory_db().await.unwrap();
    let kate = match people::add_person(
        &pool,
        NewPerson {
            name: "Kate".into(),
            ..Default::default()
        },
    )
    .await
    .unwrap()
    {
        people::AddOutcome::Added(p) | people::AddOutcome::Exists(p) => p,
    };
    let r = reminders::add_reminder(
        &pool,
        London,
        new("x", "2027-01-16T09:00", "none", Some(&kate.id)),
        NOW,
    )
    .await
    .unwrap();
    assert_eq!(r.person_id.as_deref(), Some(kate.id.as_str()));
    people::delete_person(&pool, &kate.id).await.unwrap();
    let row = reminders::get_reminder(&pool, &r.id)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(row.person_id, None);
    assert!(row.rev > r.rev);
    assert!(row.deleted_at.is_none());
}

#[tokio::test]
async fn done_reminders_not_live() {
    let pool = open_memory_db().await.unwrap();
    let r = reminders::add_reminder(
        &pool,
        London,
        new("x", "2027-01-16T09:00", "none", None),
        NOW,
    )
    .await
    .unwrap();
    sqlx::query("UPDATE reminders SET done_at = 5 WHERE id = ?")
        .bind(&r.id)
        .execute(&pool)
        .await
        .unwrap();
    assert!(reminders::live_reminders(&pool).await.unwrap().is_empty());
}

#[tokio::test]
async fn live_ordered_by_fire_time() {
    let pool = open_memory_db().await.unwrap();
    let a = reminders::add_reminder(
        &pool,
        London,
        new("a", "2027-01-18T09:00", "none", None),
        NOW,
    )
    .await
    .unwrap();
    let b = reminders::add_reminder(
        &pool,
        London,
        new("b", "2027-01-17T09:00", "none", None),
        NOW,
    )
    .await
    .unwrap();
    let c = reminders::add_reminder(
        &pool,
        London,
        new("c", "2027-01-19T09:00", "none", None),
        NOW,
    )
    .await
    .unwrap();
    reminders::snooze(&pool, &c.id, b.due_at - 1).await.unwrap();
    let ids: Vec<String> = reminders::live_reminders(&pool)
        .await
        .unwrap()
        .into_iter()
        .map(|r| r.id)
        .collect();
    assert_eq!(ids, vec![c.id, b.id, a.id]);
}
