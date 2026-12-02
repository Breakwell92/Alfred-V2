//! Wall-clock handling in Dan's zone (Europe/London unless `ALFRED_TZ` says otherwise).
//! Local times are naive ISO strings; the UTC instant is always derived from them.

use anyhow::{Result, anyhow};
use chrono::{
    DateTime, Datelike, Duration, LocalResult, NaiveDate, NaiveDateTime, TimeZone, Timelike,
};
use chrono_tz::Tz;

/// Parses `YYYY-MM-DDTHH:MM` (seconds optional and ignored) in `tz`. Returns the naive time
/// as it will be stored (moved forward if it fell in a clock gap) and the epoch ms.
/// A time in a gap moves forward by the gap; an ambiguous time takes the earlier instant.
pub fn parse_local(s: &str, tz: Tz) -> Result<(NaiveDateTime, i64)> {
    let naive = parse_naive(s)?;
    let mut shifted = naive;
    // Gaps are an hour; the half-hour step covers the odd zone with a shorter one.
    for step in [Duration::zero(), Duration::hours(1), Duration::minutes(30)] {
        shifted = naive + step;
        match tz.from_local_datetime(&shifted) {
            LocalResult::Single(dt) => return Ok((shifted, dt.timestamp_millis())),
            LocalResult::Ambiguous(earlier, _) => {
                return Ok((shifted, earlier.timestamp_millis()));
            }
            LocalResult::None => {}
        }
    }
    Err(anyhow!("That time does not exist in {tz}: {shifted}"))
}

/// Parses `YYYY-MM-DDTHH:MM` (seconds optional and ignored) as written, with no zone and no
/// gap shift.
pub fn parse_naive(s: &str) -> Result<NaiveDateTime> {
    let s = s.trim();
    let bad = || anyhow!("Time must look like 2026-12-02T16:00.");
    let naive = NaiveDateTime::parse_from_str(s, "%Y-%m-%dT%H:%M")
        .or_else(|_| NaiveDateTime::parse_from_str(s, "%Y-%m-%dT%H:%M:%S"))
        .map_err(|_| bad())?;
    naive
        .with_second(0)
        .and_then(|n| n.with_nanosecond(0))
        .ok_or_else(bad)
}

fn at_zone(ms: i64, tz: Tz) -> DateTime<Tz> {
    DateTime::from_timestamp_millis(ms)
        .unwrap_or_default()
        .with_timezone(&tz)
}

/// "4pm", "9:30am".
pub fn spoken_time(h: u32, m: u32) -> String {
    let (h12, suffix) = match h {
        0 => (12, "am"),
        1..=11 => (h, "am"),
        12 => (12, "pm"),
        _ => (h - 12, "pm"),
    };
    if m == 0 {
        format!("{h12}{suffix}")
    } else {
        format!("{h12}:{m:02}{suffix}")
    }
}

/// The calendar date in `tz` at the instant `ms`.
pub fn local_date(ms: i64, tz: Tz) -> NaiveDate {
    at_zone(ms, tz).date_naive()
}

/// "today at 4pm", "yesterday at 4pm", "tomorrow at 9:30am", "Saturday 14 March at 9am". The year is added
/// only when it differs from the year of `now_ms`.
pub fn spoken_when(at_ms: i64, now_ms: i64, tz: Tz) -> String {
    let at = at_zone(at_ms, tz);
    let now = at_zone(now_ms, tz);
    let time = spoken_time(at.hour(), at.minute());
    let days = (at.date_naive() - now.date_naive()).num_days();
    match days {
        -1 => format!("yesterday at {time}"),
        0 => format!("today at {time}"),
        1 => format!("tomorrow at {time}"),
        _ => {
            let date = if at.year() == now.year() {
                at.format("%A %-d %B")
            } else {
                at.format("%A %-d %B %Y")
            };
            format!("{date} at {time}")
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono_tz::Europe::London;

    fn utc_ms(s: &str) -> i64 {
        chrono::DateTime::parse_from_rfc3339(s)
            .unwrap()
            .timestamp_millis()
    }

    #[test]
    fn spring_gap_moves_forward() {
        let (naive, ms) = parse_local("2027-03-28T01:30", London).unwrap();
        assert_eq!(naive.to_string(), "2027-03-28 02:30:00");
        assert_eq!(ms, utc_ms("2027-03-28T01:30:00Z"));
    }

    #[test]
    fn autumn_ambiguity_takes_earlier() {
        let (_, ms) = parse_local("2027-10-31T01:30", London).unwrap();
        assert_eq!(ms, utc_ms("2027-10-31T00:30:00Z"));
    }

    #[test]
    fn seconds_optional_and_ignored() {
        let (_, a) = parse_local("2026-12-02T16:00", London).unwrap();
        let (_, b) = parse_local("2026-12-02T16:00:45", London).unwrap();
        assert_eq!(a, b);
        assert_eq!(a, utc_ms("2026-12-02T16:00:00Z"));
    }

    #[test]
    fn garbage_is_error() {
        assert!(parse_local("tomorrow", London).is_err());
    }

    #[test]
    fn spoken_when_cases() {
        let now = parse_local("2026-12-02T10:00", London).unwrap().1;
        let at = |s: &str| parse_local(s, London).unwrap().1;
        assert_eq!(
            spoken_when(at("2026-12-02T16:00"), now, London),
            "today at 4pm"
        );
        assert_eq!(
            spoken_when(at("2026-12-03T09:30"), now, London),
            "tomorrow at 9:30am"
        );
        assert_eq!(
            spoken_when(at("2026-12-09T09:00"), now, London),
            "Wednesday 9 December at 9am"
        );
        assert_eq!(
            spoken_when(at("2027-03-13T09:00"), now, London),
            "Saturday 13 March 2027 at 9am"
        );
        assert_eq!(
            spoken_when(at("2026-12-01T16:00"), now, London),
            "yesterday at 4pm"
        );
        assert_eq!(
            spoken_when(at("2026-12-02T00:00"), now, London),
            "today at 12am"
        );
        assert_eq!(
            spoken_when(at("2026-12-02T12:05"), now, London),
            "today at 12:05pm"
        );
    }

    #[test]
    fn spoken_when_uses_zone_for_today() {
        // 23:30 UTC on 2 July is already 3 July in London.
        let now = utc_ms("2026-07-02T23:30:00Z");
        let at = parse_local("2026-07-03T09:00", London).unwrap().1;
        assert_eq!(spoken_when(at, now, London), "today at 9am");
    }
}
