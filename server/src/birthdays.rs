//! Birthday dates: when someone's next birthday falls.

use chrono::{Datelike, NaiveDate};

/// The first occurrence of `month`/`day` on or after `today`. A 29 February birthday falls
/// on 28 February in years that are not leap years. A date that does not exist at all
/// (stored birthdays are validated, so this should not happen) comes back as `today`.
pub fn next_birthday(month: u32, day: u32, today: NaiveDate) -> NaiveDate {
    let in_year = |year: i32| {
        NaiveDate::from_ymd_opt(year, month, day).or_else(|| {
            if (month, day) == (2, 29) {
                NaiveDate::from_ymd_opt(year, 2, 28)
            } else {
                None
            }
        })
    };
    match in_year(today.year()) {
        Some(this_year) if this_year >= today => this_year,
        _ => in_year(today.year() + 1).unwrap_or(today),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::NaiveDate;

    fn d(y: i32, m: u32, day: u32) -> NaiveDate {
        NaiveDate::from_ymd_opt(y, m, day).unwrap()
    }

    #[test]
    fn feb29_in_non_leap_year_is_feb28() {
        assert_eq!(next_birthday(2, 29, d(2027, 1, 10)), d(2027, 2, 28));
    }

    #[test]
    fn feb29_in_leap_year_is_feb29() {
        assert_eq!(next_birthday(2, 29, d(2028, 1, 10)), d(2028, 2, 29));
        // Past the 28th of a non-leap year, the next one is the leap day.
        assert_eq!(next_birthday(2, 29, d(2027, 3, 1)), d(2028, 2, 29));
    }

    #[test]
    fn today_counts() {
        assert_eq!(next_birthday(12, 2, d(2026, 12, 2)), d(2026, 12, 2));
    }

    #[test]
    fn past_this_year_rolls_to_next() {
        assert_eq!(next_birthday(3, 14, d(2026, 12, 2)), d(2027, 3, 14));
    }

    #[test]
    fn dec31_from_jan1_window() {
        assert_eq!(next_birthday(12, 31, d(2027, 1, 1)), d(2027, 12, 31));
        assert_eq!(next_birthday(1, 2, d(2026, 12, 31)), d(2027, 1, 2));
    }
}
